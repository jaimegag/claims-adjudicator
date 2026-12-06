package com.example.claims.web;

import java.util.UUID;

import com.example.claims.domain.ClaimModels.AdjusterDecision;
import com.example.claims.domain.ClaimModels.ClaimantReply;
import com.example.claims.domain.ClaimModels.IntakeRequest;
import com.example.claims.domain.ClaimModels.MissingInfoQuestion;
import com.example.claims.domain.ClaimModels.ReviewRequest;
import com.example.claims.domain.ClaimModels.Settlement;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The REST face of the orchestrator.
 * <p>
 * The claim id is the {@link RunIdentification} of the run: there is no claims table,
 * the paused state of a claim lives in its checkpoints.
 * <ul>
 * <li>{@code POST /claims} starts a run: {@code agent.result(input, runId)}</li>
 * <li>{@code POST /claims/{id}/clarification} and {@code POST /claims/{id}/review} resume
 * it: {@code agent.resumeResult(runId, typedAnswer)}</li>
 * </ul>
 * A run either completes with a {@link Settlement}, or pauses by throwing an
 * {@link InteractionRequiredException} whose payload is the question to ask.
 */
@RestController
@RequestMapping("/claims")
class ClaimsController {

	public record SubmitClaim(String report) {
	}

	public record ClaimResponse(String claimId, String status, Object question, Settlement settlement) {
	}

	private final Agent<IntakeRequest, Settlement> adjudicator;

	ClaimsController(Agent<IntakeRequest, Settlement> adjudicator) {
		this.adjudicator = adjudicator;
	}

	@PostMapping
	ClaimResponse submit(@RequestBody SubmitClaim body) {
		String claimId = UUID.randomUUID().toString();
		return execute(claimId, () -> this.adjudicator.result(IntakeRequest.of(body.report()), runId(claimId)).output());
	}

	@PostMapping("/{claimId}/clarification")
	ClaimResponse clarify(@PathVariable String claimId, @RequestBody ClaimantReply reply) {
		return execute(claimId, () -> this.adjudicator.resumeResult(runId(claimId), reply).output());
	}

	@PostMapping("/{claimId}/review")
	ClaimResponse review(@PathVariable String claimId, @RequestBody AdjusterDecision decision) {
		return execute(claimId, () -> this.adjudicator.resumeResult(runId(claimId), decision).output());
	}

	private static RunIdentification runId(String claimId) {
		return new RunIdentification(claimId, claimId);
	}

	private static ClaimResponse execute(String claimId, java.util.function.Supplier<Settlement> run) {
		try {
			return new ClaimResponse(claimId, "SETTLED", null, run.get());
		}
		catch (InteractionRequiredException paused) {
			String status = switch (paused.getPayload()) {
				case MissingInfoQuestion q -> "WAITING_FOR_CLAIMANT";
				case ReviewRequest r -> "WAITING_FOR_ADJUSTER";
				default -> "WAITING";
			};
			return new ClaimResponse(claimId, status, paused.getPayload(), null);
		}
	}

	/**
	 * E.g. resuming a claim that is not paused, or with the wrong kind of answer. Both
	 * arrive wrapped in a RunException: {@code @ExceptionHandler} also matches the cause.
	 */
	@ExceptionHandler({ IllegalStateException.class, ClassCastException.class })
	ResponseEntity<String> conflict(RuntimeException ex) {
		return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
	}

}
