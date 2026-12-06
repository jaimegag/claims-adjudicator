package com.example.claims.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * The typed values flowing along the edges of the claims graph.
 * <p>
 * Spring AI Agent graphs have no shared mutable "state bag": a value travels from one
 * node to the next along an edge, and the compiler checks that the output type of
 * {@code from} matches the input type of {@code to}. So each record here is the output
 * of one step, and carries what the following steps still need (for example an
 * {@link Adjudication} carries the {@link ClaimAssessment} it was based on).
 * <p>
 * Money is a {@code double} to keep the learning project simple.
 */
public final class ClaimModels {

	private ClaimModels() {
	}

	// ---------------------------------------------------------------- intake

	/** Graph input: the free-text First Notice of Loss, plus answers to follow-up questions. */
	public record IntakeRequest(String report, List<String> clarifications) {

		public IntakeRequest {
			clarifications = (clarifications != null) ? List.copyOf(clarifications) : List.of();
		}

		public static IntakeRequest of(String report) {
			return new IntakeRequest(report, List.of());
		}

		public IntakeRequest withClarification(String answer) {
			List<String> all = new ArrayList<>(this.clarifications);
			all.add(answer);
			return new IntakeRequest(this.report, all);
		}

		public String toPrompt() {
			StringBuilder sb = new StringBuilder("Claim report:\n").append(this.report);
			for (int i = 0; i < this.clarifications.size(); i++) {
				sb.append("\n\nAdditional information #").append(i + 1).append(":\n").append(this.clarifications.get(i));
			}
			return sb.toString();
		}

	}

	/** What the intake agent extracts from the report. Fields it can't find are null. */
	public record Claim(String policyNumber, String claimantName, String incidentDate, String location,
			String description, String vehicle, Boolean injuries, String policeReportNumber) {

		/** Deterministic completeness rule: no LLM needed to decide what is missing. */
		public List<String> missingFields() {
			List<String> missing = new ArrayList<>();
			if (isBlank(this.policyNumber)) {
				missing.add("policyNumber");
			}
			if (isBlank(this.incidentDate)) {
				missing.add("incidentDate");
			}
			if (isBlank(this.location)) {
				missing.add("location");
			}
			if (isBlank(this.description)) {
				missing.add("description");
			}
			if (isBlank(this.vehicle)) {
				missing.add("vehicle");
			}
			return missing;
		}

		public String toPrompt() {
			return """
					Auto claim:
					- policy number: %s
					- claimant: %s
					- incident date: %s
					- location: %s
					- vehicle: %s
					- injuries: %s
					- police report: %s
					- description: %s
					""".formatted(this.policyNumber, this.claimantName, this.incidentDate, this.location, this.vehicle,
					this.injuries, this.policeReportNumber, this.description);
		}

		private static boolean isBlank(String s) {
			return s == null || s.isBlank();
		}

	}

	/** Output of the intake step: the request it read and the claim it extracted. */
	public record IntakeResult(IntakeRequest request, Claim claim) {

		public boolean complete() {
			return this.claim.missingFields().isEmpty();
		}

	}

	/** Interrupt payload: what we ask the claimant when information is missing. */
	public record MissingInfoQuestion(List<String> missingFields, String message) {
	}

	/** Resume value: the claimant's answer. */
	public record ClaimantReply(String answer) {
	}

	// ------------------------------------------------------ parallel assessments

	public record CoverageAssessment(boolean covered, String coverageType, double deductible, double coverageLimit,
			String reasoning) {
	}

	public record FraudAssessment(int riskScore, List<String> redFlags, String reasoning) {
	}

	public record DamageEstimate(double estimatedRepairCost, String severity, boolean totalLoss, String reasoning) {
	}

	/** The join of the parallel node: one value per branch. */
	public record ClaimAssessment(Claim claim, CoverageAssessment coverage, FraudAssessment fraud,
			DamageEstimate damage) {
	}

	// ------------------------------------------------------------ adjudication

	public enum Outcome {

		APPROVE, PARTIAL, DENY

	}

	/** What the adjudicator agent recommends. */
	public record Recommendation(Outcome outcome, double payout, String rationale) {
	}

	public record Adjudication(ClaimAssessment assessment, Recommendation recommendation) {
	}

	/** Interrupt payload: what we show the human adjuster. */
	public record ReviewRequest(String policyNumber, String claimantName, Outcome recommendedOutcome,
			double recommendedPayout, List<String> reviewReasons, String rationale) {
	}

	/** Resume value: the adjuster's decision. {@code payoutOverride} null keeps the recommendation. */
	public record AdjusterDecision(boolean approved, Double payoutOverride, String notes) {
	}

	// --------------------------------------------------------------- settlement

	public record FinalDecision(Adjudication adjudication, Outcome outcome, double payout, String decidedBy,
			String notes) {

		/** Below the authority limit and not flagged: the recommendation stands. */
		public static FinalDecision automatic(Adjudication a) {
			return new FinalDecision(a, a.recommendation().outcome(), a.recommendation().payout(), "auto-adjudication",
					a.recommendation().rationale());
		}

		/** Merge the adjuster's answer with what the adjudicator recommended. */
		public static FinalDecision fromAdjuster(Adjudication a, AdjusterDecision d) {
			if (!d.approved()) {
				return new FinalDecision(a, Outcome.DENY, 0, "human-adjuster", d.notes());
			}
			double payout = (d.payoutOverride() != null) ? d.payoutOverride() : a.recommendation().payout();
			Outcome outcome = (a.recommendation().outcome() == Outcome.DENY) ? Outcome.APPROVE
					: a.recommendation().outcome();
			return new FinalDecision(a, outcome, payout, "human-adjuster", d.notes());
		}

		public String toLetterPrompt() {
			Claim c = this.adjudication.assessment().claim();
			return """
					Write the settlement letter for this auto claim.
					Claimant: %s, policy %s, incident on %s at %s.
					Decision: %s, payout $%.2f, decided by %s.
					Reasoning: %s
					""".formatted(c.claimantName(), c.policyNumber(), c.incidentDate(), c.location(), this.outcome,
					this.payout, this.decidedBy, this.notes);
		}

	}

	/** Graph output. */
	public record Settlement(FinalDecision decision, String letter) {
	}

}
