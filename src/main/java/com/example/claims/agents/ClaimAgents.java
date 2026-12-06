package com.example.claims.agents;

import com.example.claims.domain.ClaimModels.Claim;
import com.example.claims.domain.ClaimModels.ClaimAssessment;
import com.example.claims.domain.ClaimModels.CoverageAssessment;
import com.example.claims.domain.ClaimModels.DamageEstimate;
import com.example.claims.domain.ClaimModels.FraudAssessment;
import com.example.claims.domain.ClaimModels.IntakeRequest;
import com.example.claims.domain.ClaimModels.IntakeResult;
import com.example.claims.domain.ClaimModels.Recommendation;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.graph.builtins.ToolCallLoop;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;

/**
 * The specialist agents. Each one is an {@code Agent<I, O>}: typed input, typed output,
 * its own instructions and tools. The orchestrator (see {@code ClaimsWorkflow}) runs them
 * as subagents and never talks to a model itself.
 * <p>
 * They are deliberately built three different ways, to show the three ways to make an
 * agent in Spring AI Agent:
 * <ol>
 * <li>{@link ModelGraphAgent} with a custom node calling the model ({@link #intake()}),</li>
 * <li>{@link ModelGraphAgent} with the built-in {@link ToolCallLoop} graph and tools
 * ({@link #coverage()}, {@link #fraud()}, {@link #adjudicator()}),</li>
 * <li>{@link ChatClientAgent} wrapping a plain Spring AI {@link ChatClient}
 * ({@link #damage()}, {@link #letterWriter()}).</li>
 * </ol>
 * All agents share one {@link ChatModel} here, but each could use a different model.
 */
public class ClaimAgents {

	private final ChatModel chatModel;

	public ClaimAgents(ChatModel chatModel) {
		this.chatModel = chatModel;
	}

	/**
	 * Free text to a structured {@link Claim}.
	 * <p>
	 * Style 1, "agent as a graph": a one-node graph whose node calls the model with
	 * {@code actionWithModel}. Writing the node ourselves lets us return both the request
	 * and the claim, which the missing-info loop needs.
	 */
	public Agent<IntakeRequest, IntakeResult> intake() {
		Node<IntakeRequest, IntakeResult> extract = AgentNodes.builder("extract")
			.inputType(IntakeRequest.class)
			.outputType(IntakeResult.class)
			.actionWithModel((request, ctx) -> {
				Claim claim = ctx.callStructured(new UserMessage(request.toPrompt()), Claim.class).value();
				return new IntakeResult(request, claim);
			})
			.build();
		return ModelGraphAgent.builder(Graph.sequence(extract).build(), this.chatModel)
			.instructions("""
					You are the claims intake specialist of an auto insurer.
					Extract the claim details from the claimant's report and any additional information.
					Use null for any field that is not explicitly stated; never invent a policy number,
					date, location or vehicle. Dates use the ISO format yyyy-MM-dd.
					""")
			.build();
	}

	/**
	 * Style 2: the built-in {@link ToolCallLoop} graph (call model, run requested tools,
	 * send results, repeat until the model answers) with typed input and output.
	 */
	public Agent<Claim, CoverageAssessment> coverage() {
		return ModelGraphAgent
			.builder(ToolCallLoop.builder()
				.inputType(Claim.class, Claim::toPrompt)
				.outputType(CoverageAssessment.class)
				.build(), this.chatModel)
			.instructions("""
					You are the coverage analyst of an auto insurer.
					Look up the policy with your tool, then decide whether the incident is covered:
					the policy must be ACTIVE and the incident must be after its effective date;
					collisions need collision coverage, theft, weather and glass need comprehensive.
					Report the applicable deductible and coverage limit.
					""")
			.tools(new PolicyTools())
			.build();
	}

	/** Style 2 again, with another set of tools. */
	public Agent<Claim, FraudAssessment> fraud() {
		return ModelGraphAgent
			.builder(ToolCallLoop.builder()
				.inputType(Claim.class, Claim::toPrompt)
				.outputType(FraudAssessment.class)
				.build(), this.chatModel)
			.instructions("""
					You are the fraud investigator of an auto insurer.
					Check the prior claims of the policy with your tool, then score the fraud risk
					from 0 (none) to 100 (almost certain). Typical red flags: several recent claims,
					a policy started shortly before the incident, no police report for a large loss,
					vague or inconsistent descriptions.
					""")
			.tools(new ClaimsHistoryTools())
			.build();
	}

	/**
	 * Style 3: an existing {@link ChatClient} exposed as an agent. A
	 * {@code ChatClientAgent} takes a {@code String}; the orchestrator converts the
	 * {@link Claim} to text before calling it.
	 */
	public Agent<String, DamageEstimate> damage() {
		ChatClient client = ChatClient.builder(this.chatModel).defaultSystem("""
				You are the damage appraiser of an auto insurer.
				Estimate the repair cost in US dollars from the description of the incident and the vehicle,
				the severity (MINOR, MODERATE, SEVERE) and whether the vehicle is a total loss.
				""").build();
		return ChatClientAgent.of(client, DamageEstimate.class);
	}

	/**
	 * The adjudicator: a tool call loop without tools is simply "one structured model
	 * call", and the {@link ClaimAssessment} input is sent to the model as JSON.
	 */
	public Agent<ClaimAssessment, Recommendation> adjudicator() {
		return ModelGraphAgent
			.builder(ToolCallLoop.builder()
				.inputType(ClaimAssessment.class)
				.outputType(Recommendation.class)
				.build(), this.chatModel)
			.instructions("""
					You are the claims adjudicator of an auto insurer.
					From the claim and the coverage, fraud and damage assessments, recommend an outcome:
					APPROVE (pay the estimate minus the deductible, up to the limit),
					PARTIAL (pay part of it, explain why) or DENY (not covered, payout 0).
					Explain your rationale in two or three sentences.
					""")
			.build();
	}

	/** Style 3 again: plain text in, plain text out. */
	public Agent<String, String> letterWriter() {
		ChatClient client = ChatClient.builder(this.chatModel).defaultSystem("""
				You are the settlement letter writer of an auto insurer.
				Write a short, polite letter to the claimant announcing the decision. Plain text, no placeholders.
				""").build();
		return ChatClientAgent.of(client);
	}

}
