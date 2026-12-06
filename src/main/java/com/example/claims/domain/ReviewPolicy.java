package com.example.claims.domain;

import java.util.ArrayList;
import java.util.List;

import com.example.claims.domain.ClaimModels.Adjudication;
import com.example.claims.domain.ClaimModels.Outcome;
import com.example.claims.domain.ClaimModels.ReviewRequest;

/**
 * Deterministic business rules deciding whether a human adjuster must sign off.
 * <p>
 * These are plain Java, used as edge conditions in the graph: routing stays
 * predictable and testable, and the LLMs only do the judgement calls. Edge conditions
 * must be pure functions, because a resumed run re-evaluates them.
 */
public final class ReviewPolicy {

	/** Auto-adjudication may pay out up to this amount. */
	public static final double AUTHORITY_LIMIT = 5_000;

	/** Fraud risk score (0-100) from which a human must look at the claim. */
	public static final int FRAUD_THRESHOLD = 70;

	private ReviewPolicy() {
	}

	public static List<String> reasons(Adjudication a) {
		List<String> reasons = new ArrayList<>();
		if (a.recommendation().outcome() == Outcome.DENY) {
			reasons.add("Denials are always reviewed by a human");
		}
		if (a.recommendation().payout() > AUTHORITY_LIMIT) {
			reasons.add("Payout above the authority limit of $%,.0f".formatted(AUTHORITY_LIMIT));
		}
		if (a.assessment().fraud().riskScore() >= FRAUD_THRESHOLD) {
			reasons.add("Fraud risk score %d >= %d".formatted(a.assessment().fraud().riskScore(), FRAUD_THRESHOLD));
		}
		return reasons;
	}

	public static boolean requiresHumanReview(Adjudication a) {
		return !reasons(a).isEmpty();
	}

	public static ReviewRequest reviewRequest(Adjudication a) {
		var claim = a.assessment().claim();
		return new ReviewRequest(claim.policyNumber(), claim.claimantName(), a.recommendation().outcome(),
				a.recommendation().payout(), reasons(a), a.recommendation().rationale());
	}

}
