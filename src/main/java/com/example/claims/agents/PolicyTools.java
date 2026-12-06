package com.example.claims.agents;

import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Tools of the coverage agent: a fake policy administration system.
 * <p>
 * The model decides when to call them; the agent's tool call loop executes them and
 * sends the results back to the model.
 */
public class PolicyTools {

	public record Policy(String policyNumber, String holder, String status, String effectiveDate,
			boolean collision, boolean comprehensive, double deductible, double coverageLimit, String vehicle) {
	}

	private static final Map<String, Policy> POLICIES = Map.of(
			"AUTO-1001", new Policy("AUTO-1001", "Jane Smith", "ACTIVE", "2023-03-01", true, true, 500, 25_000,
					"2021 Honda Civic"),
			"AUTO-2002", new Policy("AUTO-2002", "Bob Jones", "ACTIVE", "2026-11-20", true, false, 1_000, 40_000,
					"2024 BMW X5"),
			"AUTO-3003", new Policy("AUTO-3003", "Ana Lopez", "LAPSED", "2022-01-15", true, true, 500, 20_000,
					"2019 Toyota Corolla"));

	@Tool(description = "Look up an auto insurance policy by its policy number: status, effective date, coverages, deductible and limit")
	public Policy lookupPolicy(@ToolParam(description = "The policy number, like AUTO-1001") String policyNumber) {
		Policy policy = POLICIES.get(policyNumber.trim().toUpperCase());
		if (policy == null) {
			return new Policy(policyNumber, null, "NOT_FOUND", null, false, false, 0, 0, null);
		}
		return policy;
	}

}
