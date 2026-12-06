package com.example.claims.workflow;

import java.util.function.BiFunction;
import java.util.function.Function;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContextPropagation;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.graph.Node;
import org.springframework.core.ParameterizedTypeReference;

/**
 * Two small node factories built on the framework's primitives. They exist because
 * values only travel along edges: a node sees nothing but its input, so a step that
 * needs to keep its input has to put it in its output.
 */
final class Steps {

	private Steps() {
	}

	/**
	 * Like {@code AgentNodes.subAgent(name, agent)}, but the node's output combines its
	 * input with the subagent's answer, instead of being the answer alone.
	 * <p>
	 * It is what {@code AgentNodes.subAgent} does internally:
	 * {@code agent.nestedResult(input, ctx, name, propagation)} runs the agent as a
	 * subagent, on a context nested in the node's one (path {@code name/}), so the
	 * orchestrator's listeners and checkpoints see inside it.
	 */
	static <I, A, B, O> Node<I, O> enrich(String name, Class<I> inputType, Class<O> outputType, Agent<A, B> agent,
			ExecutionContextPropagation propagation, Function<I, A> toAgentInput, BiFunction<I, B, O> combine) {
		return AgentNodes.builder(name)
			.inputType(inputType)
			.outputType(outputType)
			.action((input, ctx) -> combine.apply(input,
					agent.nestedResult(toAgentInput.apply(input), ctx, name, propagation).output()))
			.build();
	}

	/**
	 * Human in the loop: like {@code AgentNodes.interrupt(..)}, but the node's output
	 * merges its input with the human's answer, instead of being the answer alone.
	 * <p>
	 * This is how an interrupt works internally:
	 * <ol>
	 * <li>first pass: no resume value, so throw an {@link InteractionRequiredException}
	 * carrying the question. The run stops, and the caller of {@code agent.result(..)} gets
	 * the exception, with the run id to resume.</li>
	 * <li>{@code agent.resumeResult(runId, answer)} restores the run from its last
	 * checkpoint (the output of the previous node, this node's input) and executes this
	 * node again: now {@code consumeResumeValue} returns the answer.</li>
	 * </ol>
	 */
	static <I, A, O> Node<I, O> askHuman(String name, Class<I> inputType, Class<A> answerType, Class<O> outputType,
			Function<I, ?> question, BiFunction<I, A, O> merge) {
		ParameterizedTypeReference<A> answerTypeRef = ParameterizedTypeReference.forType(answerType);
		return AgentNodes.builder(name).inputType(inputType).outputType(outputType).action((input, ctx) -> {
			A answer = ctx.consumeResumeValue(answerTypeRef);
			if (answer != null) {
				return merge.apply(input, answer);
			}
			throw new InteractionRequiredException(question.apply(input), ctx.getRunId(), ctx.getPath() + name);
		}).build();
	}

}
