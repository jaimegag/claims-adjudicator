package com.example.claims.workflow;

import java.util.List;

import com.example.claims.agents.ClaimAgents;
import com.example.claims.domain.ClaimModels.AdjusterDecision;
import com.example.claims.domain.ClaimModels.Adjudication;
import com.example.claims.domain.ClaimModels.Claim;
import com.example.claims.domain.ClaimModels.ClaimAssessment;
import com.example.claims.domain.ClaimModels.ClaimantReply;
import com.example.claims.domain.ClaimModels.CoverageAssessment;
import com.example.claims.domain.ClaimModels.DamageEstimate;
import com.example.claims.domain.ClaimModels.FinalDecision;
import com.example.claims.domain.ClaimModels.FraudAssessment;
import com.example.claims.domain.ClaimModels.IntakeRequest;
import com.example.claims.domain.ClaimModels.IntakeResult;
import com.example.claims.domain.ClaimModels.MissingInfoQuestion;
import com.example.claims.domain.ClaimModels.Settlement;
import com.example.claims.domain.ReviewPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContextPropagation;
import org.springframework.ai.agent.SelectionPolicy;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.NodeEvent.NodeStartedEvent;
import org.springframework.ai.agent.graph.NodeListener;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;

/**
 * The orchestrator: a {@link GraphAgent}, an agent with no model of its own whose graph
 * decides which specialist agent runs next.
 *
 * <pre>
 *  start
 *    │  IntakeRequest
 *    ▼
 *  intake ──(incomplete)──► askClaimant ⏸ ──┐   missing-info loop (a cycle)
 *    ▲                                       │
 *    └───────────── IntakeRequest ◄──────────┘
 *    │ (complete) IntakeResult → Claim
 *    ▼
 *  assess = parallel { claim │ coverage │ fraud │ damage }      SelectionPolicy.all()
 *    │  ClaimAssessment
 *    ▼
 *  adjudicate
 *    │  Adjudication
 *    ├──(needs review)──► humanReview ⏸ ──┐
 *    │ (auto) → FinalDecision              │ FinalDecision
 *    ▼                                     │
 *  settle ◄────────────────────────────────┘
 *    │  Settlement
 *    ▼
 *   end                                    ⏸ = interrupt, resumed with a typed answer
 * </pre>
 */
public final class ClaimsWorkflow {

	private static final Logger logger = LoggerFactory.getLogger(ClaimsWorkflow.class);

	private ClaimsWorkflow() {
	}

	/**
	 * How a subagent's conversation starts. ISOLATED: empty, the agent only knows its
	 * typed input (everything it needs travels along the edges).
	 * <p>
	 * The default, DELEGATED, would copy the orchestrator's conversation into each
	 * subagent, e.g. the intake agent's answer into the coverage agent's prompt. Besides
	 * costing tokens, that breaks with Anthropic models using extended thinking: a
	 * thinking block is bound to the system prompt and tools of the agent that produced
	 * it, and the API rejects it in another agent's conversation.
	 */
	static final ExecutionContextPropagation SUBAGENTS = ExecutionContextPropagation.ISOLATED;

	public static Graph<IntakeRequest, Settlement> graph(ClaimAgents agents) {

		// ---- 1. Intake + missing-info loop -----------------------------------------
		// subAgent: run another agent as a node. Node<I, O> takes the agent's types.
		Node<IntakeRequest, IntakeResult> intake = AgentNodes.subAgent("intake", agents.intake(), SUBAGENTS);

		// Pauses the run with a MissingInfoQuestion; resumed with a ClaimantReply, it
		// outputs a new IntakeRequest including the answer, which loops back to intake.
		Node<IntakeResult, IntakeRequest> askClaimant = Steps.askHuman("askClaimant", IntakeResult.class,
				ClaimantReply.class, IntakeRequest.class,
				r -> new MissingInfoQuestion(r.claim().missingFields(),
						"Please provide the following to continue: " + String.join(", ", r.claim().missingFields())),
				(r, reply) -> r.request().withClarification(reply.answer()));

		// ---- 2. Parallel assessments -------------------------------------------------
		// A graph has a single cursor: parallelism is a composite node whose branches all
		// take the same input (a Claim) and run on their own (virtual) threads, with a
		// FORKED copy of the conversation (empty here: the subagents inside are ISOLATED).
		Node<Claim, CoverageAssessment> coverage = AgentNodes.subAgent("coverage", agents.coverage(), SUBAGENTS);
		Node<Claim, FraudAssessment> fraud = AgentNodes.subAgent("fraud", agents.fraud(), SUBAGENTS);
		// The damage agent is a ChatClientAgent taking a String: a subgraph adapts it,
		// converting the Claim to text before running the agent.
		Node<Claim, DamageEstimate> damage = AgentNodes.subgraph("damage",
				Graph.sequence()
					.inputType(Claim.class)
					.transform(Claim::toPrompt)
					.then(AgentNodes.subAgent("appraiser", agents.damage(), SUBAGENTS))
					.build());
		// A pass-through branch, so the Claim itself reaches the combiner: the combiner
		// only sees the branch outputs, not the parallel node's input.
		Node<Claim, Claim> claim = AgentNodes.builder("claim").inputType(Claim.class).outputType(Claim.class)
			.action(c -> c)
			.build();

		// SelectionPolicy.all(): wait for every branch (a failure fails the node).
		// The combiner receives the outputs in declaration order and builds one typed value.
		Node<Claim, ClaimAssessment> assess = AgentNodes.parallel("assess",
				List.<Node<Claim, ?>>of(claim, coverage, fraud, damage), SelectionPolicy.all(),
				out -> new ClaimAssessment((Claim) out.get(0), (CoverageAssessment) out.get(1),
						(FraudAssessment) out.get(2), (DamageEstimate) out.get(3)),
				ClaimAssessment.class);

		// ---- 3. Adjudication, human review, settlement --------------------------------
		Node<ClaimAssessment, Adjudication> adjudicate = Steps.enrich("adjudicate", ClaimAssessment.class,
				Adjudication.class, agents.adjudicator(), SUBAGENTS, a -> a, Adjudication::new);

		Node<Adjudication, FinalDecision> humanReview = Steps.askHuman("humanReview", Adjudication.class,
				AdjusterDecision.class, FinalDecision.class, ReviewPolicy::reviewRequest, FinalDecision::fromAdjuster);

		Node<FinalDecision, Settlement> settle = Steps.enrich("settle", FinalDecision.class, Settlement.class,
				agents.letterWriter(), SUBAGENTS, FinalDecision::toLetterPrompt, Settlement::new);

		// ---- The graph -------------------------------------------------------------------
		// Graph<IntakeRequest, Settlement>: the compiler checks every edge. For example
		// g.edge(intake, adjudicate) does not compile, an IntakeResult is not a
		// ClaimAssessment. Outgoing edges are tested in the order they are added.
		return Graph.builder().inputType(IntakeRequest.class).outputType(Settlement.class).build(g -> g
			.edge(g.start, intake)
			// conditionalEdge: taken only if the predicate accepts the output of `intake`
			.conditionalEdge(intake, askClaimant, r -> !r.complete())
			// the general form: condition + transformer (IntakeResult -> Claim)
			.edge(intake, assess, IntakeResult::complete, IntakeResult::claim)
			// the cycle back to intake: graphs may loop (bounded by GraphWalker.MAX_ITERATIONS)
			.edge(askClaimant, intake)
			.edge(assess, adjudicate)
			.conditionalEdge(adjudicate, humanReview, ReviewPolicy::requiresHumanReview)
			.edge(adjudicate, settle, a -> !ReviewPolicy.requiresHumanReview(a), FinalDecision::automatic)
			.edge(humanReview, settle)
			.edge(settle, g.end));
	}

	/**
	 * Build the orchestrator agent. Features belong to the run: the ones installed on
	 * the top-level agent also observe the subagents.
	 */
	public static Agent<IntakeRequest, Settlement> agent(ClaimAgents agents, CheckpointStore checkpointStore) {
		return GraphAgent.builder(graph(agents))
			// Saves a checkpoint after each node: needed to resume after an interrupt.
			.enable(new CheckpointFeature(checkpointStore))
			// An asynchronous listener, here a minimal audit trail of the nodes run.
			.listener(new NodeListener() {

				@Override
				public void onNodeStarted(NodeStartedEvent event) {
					logger.info("node {}{}", event.path(), event.node());
				}

			})
			.build();
	}

}
