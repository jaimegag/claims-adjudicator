package com.example.claims;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.example.claims.agents.ClaimAgents;
import com.example.claims.domain.ClaimModels.AdjusterDecision;
import com.example.claims.domain.ClaimModels.ClaimantReply;
import com.example.claims.domain.ClaimModels.IntakeRequest;
import com.example.claims.domain.ClaimModels.MissingInfoQuestion;
import com.example.claims.domain.ClaimModels.Outcome;
import com.example.claims.domain.ClaimModels.ReviewRequest;
import com.example.claims.domain.ClaimModels.Settlement;
import com.example.claims.workflow.ClaimsWorkflow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.NodeEvent.NodeStartedEvent;
import org.springframework.ai.agent.graph.NodeListener;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.prompt.Prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Runs the whole multi-agent graph offline. {@link ScriptedChatModel} (from
 * spring-ai-agent-test) plays the LLM: each reply is routed by a phrase of the
 * instructions of the agent calling it, so the parallel branches can run in any order.
 */
class ClaimsWorkflowTests {

	// Phrases from the instructions of each agent, see ClaimAgents
	static final String INTAKE = "claims intake specialist";
	static final String COVERAGE = "coverage analyst";
	static final String FRAUD = "fraud investigator";
	static final String DAMAGE = "damage appraiser";
	static final String ADJUDICATOR = "claims adjudicator of";
	static final String LETTER = "settlement letter writer";

	static final String COMPLETE_CLAIM = """
			{"policyNumber":"AUTO-1001","claimantName":"Jane Smith","incidentDate":"2026-11-28",
			 "location":"Main St & 5th Ave, Springfield","description":"Rear-ended at a red light",
			 "vehicle":"2021 Honda Civic","injuries":false,"policeReportNumber":"PR-778"}""";

	@TempDir
	Path checkpoints;

	@Test
	void smallClaimIsSettledAutomatically() {
		ScriptedChatModel model = new ScriptedChatModel().replyWhen(INTAKE, COMPLETE_CLAIM);
		coveredAndLowRisk(model);
		model.replyWhen(ADJUDICATOR, """
				{"outcome":"APPROVE","payout":1300,"rationale":"Covered collision, estimate 1800 minus 500 deductible."}""")
			.replyWhen(LETTER, "Dear Jane, we will pay $1,300.");

		List<String> nodes = new CopyOnWriteArrayList<>();
		Agent<IntakeRequest, Settlement> agent = recordingNodes(model, nodes);

		Settlement settlement = agent.result(IntakeRequest.of("I was rear-ended...")).output();

		assertThat(settlement.decision().outcome()).isEqualTo(Outcome.APPROVE);
		assertThat(settlement.decision().payout()).isEqualTo(1300);
		assertThat(settlement.decision().decidedBy()).isEqualTo("auto-adjudication");
		assertThat(settlement.letter()).isEqualTo("Dear Jane, we will pay $1,300.");
		// The top-level nodes of the orchestrator, in order: no human was asked
		assertThat(nodes).containsExactly("intake", "assess", "adjudicate", "settle");
	}

	/**
	 * Subagents are ISOLATED: the first model call of each agent holds its own
	 * instructions and its typed input only, never the messages of another agent (with
	 * DELEGATED, the intake answer leaked into the coverage prompt, and Anthropic
	 * rejected its thinking block, bound to the intake agent's system prompt and tools).
	 */
	@Test
	void eachAgentOnlySeesItsOwnInput() {
		ScriptedChatModel model = new ScriptedChatModel().replyWhen(INTAKE, COMPLETE_CLAIM);
		coveredAndLowRisk(model);
		model.replyWhen(ADJUDICATOR, """
				{"outcome":"APPROVE","payout":1300,"rationale":"ok"}""").replyWhen(LETTER, "Dear Jane");
		ClaimsWorkflow.agent(new ClaimAgents(model), new InMemoryCheckpointStore())
			.result(IntakeRequest.of("I was rear-ended..."));

		for (String agent : List.of(INTAKE, COVERAGE, FRAUD, DAMAGE, ADJUDICATOR, LETTER)) {
			Prompt first = model.getPrompts().stream().filter(p -> p.getContents().contains(agent)).findFirst().orElseThrow();
			assertThat(first.getInstructions()).as(agent)
				.extracting(Message::getMessageType)
				.containsExactly(MessageType.SYSTEM, MessageType.USER);
		}
	}

	@Test
	void missingInfoLoopsBackToIntakeThenAHumanReviewsALargePayout() {
		ScriptedChatModel model = new ScriptedChatModel()
			// 1st intake: no location, no vehicle
			.replyWhen(INTAKE, """
					{"policyNumber":"AUTO-1001","claimantName":"Jane Smith","incidentDate":"2026-11-28",
					 "location":null,"description":"Hit by a truck","vehicle":null,"injuries":false}""")
			// 2nd intake, after the claimant answered
			.replyWhen(INTAKE, COMPLETE_CLAIM);
		coveredAndLowRisk(model);
		model.replyWhen(ADJUDICATOR, """
				{"outcome":"APPROVE","payout":8200,"rationale":"Covered, severe damage."}""")
			.replyWhen(LETTER, "Dear Jane, we will pay $7,500.");
		CheckpointStore store = new FileCheckpointStore(this.checkpoints.toFile());

		// 1. The run pauses at askClaimant: result() throws with the question
		InteractionRequiredException missingInfo = assertThatExceptionOfType(InteractionRequiredException.class)
			.isThrownBy(() -> ClaimsWorkflow.agent(new ClaimAgents(model), store)
				.result(IntakeRequest.of("A truck hit my car")))
			.actual();
		assertThat(missingInfo.getPath()).isEqualTo("askClaimant");
		assertThat(missingInfo.getPayload()).isInstanceOfSatisfying(MissingInfoQuestion.class,
				q -> assertThat(q.missingFields()).containsExactly("location", "vehicle"));

		// 2. Resume with the answer, on an agent built again (like after a restart):
		// the graph loops back to intake, then pauses again at humanReview
		InteractionRequiredException review = assertThatExceptionOfType(InteractionRequiredException.class)
			.isThrownBy(() -> ClaimsWorkflow.agent(new ClaimAgents(model), store)
				.resumeResult(missingInfo.getRunId(),
						new ClaimantReply("Main St & 5th Ave, Springfield. My 2021 Honda Civic.")))
			.actual();
		assertThat(review.getPath()).isEqualTo("humanReview");
		assertThat(review.getPayload()).isInstanceOfSatisfying(ReviewRequest.class,
				r -> assertThat(r.reviewReasons()).containsExactly("Payout above the authority limit of $5,000"));
		// The 2nd intake call saw the claimant's answer
		assertThat(model.getPrompts().stream().filter(p -> p.getContents().contains(INTAKE)).toList()).hasSize(2)
			.last()
			.satisfies(p -> assertThat(p.getContents()).contains("Additional information #1", "Honda Civic"));

		// 3. The adjuster approves a lower amount: the run completes
		Settlement settlement = ClaimsWorkflow.agent(new ClaimAgents(model), store)
			.resumeResult(review.getRunId(), new AdjusterDecision(true, 7500.0, "Approved at independent estimate"))
			.output();
		assertThat(settlement.decision().payout()).isEqualTo(7500);
		assertThat(settlement.decision().decidedBy()).isEqualTo("human-adjuster");
		// Resuming did not re-run the steps already done: one call per agent (+ tool rounds)
		assertThat(model.getPrompts().stream().filter(p -> p.getContents().contains(DAMAGE))).hasSize(1);
	}

	@Test
	void uncoveredClaimIsDeniedAfterReview() {
		ScriptedChatModel model = new ScriptedChatModel().replyWhen(INTAKE, COMPLETE_CLAIM)
			.replyWhen(COVERAGE, toolCall("lookupPolicy", "{\"policyNumber\":\"AUTO-1001\"}"))
			.replyWhen(COVERAGE, """
					{"covered":false,"coverageType":"none","deductible":0,"coverageLimit":0,"reasoning":"Policy lapsed"}""")
			.replyWhen(FRAUD, toolCall("priorClaims", "{\"policyNumber\":\"AUTO-1001\"}"))
			.replyWhen(FRAUD, """
					{"riskScore":20,"redFlags":[],"reasoning":"Clean history"}""")
			.replyWhen(DAMAGE, """
					{"estimatedRepairCost":1800,"severity":"MODERATE","totalLoss":false,"reasoning":"Bumper"}""")
			.replyWhen(ADJUDICATOR, """
					{"outcome":"DENY","payout":0,"rationale":"Not covered."}""")
			.replyWhen(LETTER, "Dear Jane, we regret...");
		Agent<IntakeRequest, Settlement> agent = ClaimsWorkflow.agent(new ClaimAgents(model),
				new InMemoryCheckpointStore());

		InteractionRequiredException review = assertThatExceptionOfType(InteractionRequiredException.class)
			.isThrownBy(() -> agent.result(IntakeRequest.of("I was rear-ended...")))
			.actual();
		assertThat(((ReviewRequest) review.getPayload()).reviewReasons())
			.containsExactly("Denials are always reviewed by a human");

		Settlement settlement = agent
			.resumeResult(review.getRunId(), new AdjusterDecision(false, null, "Confirmed: policy lapsed"))
			.output();
		assertThat(settlement.decision().outcome()).isEqualTo(Outcome.DENY);
		assertThat(settlement.letter()).startsWith("Dear Jane, we regret");
	}

	/** Coverage and fraud each call a tool first, then answer; damage answers directly. */
	private static void coveredAndLowRisk(ScriptedChatModel model) {
		model.replyWhen(COVERAGE, toolCall("lookupPolicy", "{\"policyNumber\":\"AUTO-1001\"}"))
			.replyWhen(COVERAGE, """
					{"covered":true,"coverageType":"collision","deductible":500,"coverageLimit":25000,"reasoning":"Active policy"}""")
			.replyWhen(FRAUD, toolCall("priorClaims", "{\"policyNumber\":\"AUTO-1001\"}"))
			.replyWhen(FRAUD, """
					{"riskScore":10,"redFlags":[],"reasoning":"One small prior claim"}""")
			.replyWhen(DAMAGE, """
					{"estimatedRepairCost":1800,"severity":"MODERATE","totalLoss":false,"reasoning":"Rear bumper"}""");
	}

	private static java.util.function.Supplier<AssistantMessage> toolCall(String name, String arguments) {
		AssistantMessage message = AssistantMessage.builder()
			.content("")
			.properties(Map.of())
			.toolCalls(List.of(new ToolCall("call-" + name, "function", name, arguments)))
			.build();
		return () -> message;
	}

	/** The same graph, with a listener recording the top-level nodes. */
	private static Agent<IntakeRequest, Settlement> recordingNodes(ScriptedChatModel model, List<String> nodes) {
		return GraphAgent.builder(ClaimsWorkflow.graph(new ClaimAgents(model)))
			.enable(new org.springframework.ai.agent.checkpoint.CheckpointFeature(new InMemoryCheckpointStore()))
			.listener(new NodeListener() {

				@Override
				public void onNodeStarted(NodeStartedEvent event) {
					if (event.path().isEmpty()) {
						nodes.add(event.node());
					}
				}

			})
			.build();
	}

}
