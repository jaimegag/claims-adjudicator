package com.example.claims.agents;

import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Tools of the fraud agent: a fake claims history database.
 */
public class ClaimsHistoryTools {

	public record PriorClaim(String date, String type, double paid) {
	}

	private static final Map<String, List<PriorClaim>> HISTORY = Map.of(
			"AUTO-1001", List.of(new PriorClaim("2024-06-10", "windshield", 350)),
			"AUTO-2002", List.of(new PriorClaim("2025-12-02", "collision", 9_800),
					new PriorClaim("2026-05-17", "theft", 15_000)));

	@Tool(description = "List the prior claims filed on a policy, most recent last")
	public List<PriorClaim> priorClaims(@ToolParam(description = "The policy number") String policyNumber) {
		return HISTORY.getOrDefault(policyNumber.trim().toUpperCase(), List.of());
	}

}
