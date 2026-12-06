package com.example.claims.web;

import com.example.claims.agents.ClaimAgents;
import com.example.claims.workflow.ClaimsWorkflow;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The REST contract: start a claim, resume it with the right kind of answer, and get a
 * 409 for the wrong kind of answer or a claim that is not paused.
 */
class ClaimsControllerTests {

	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		// A denied claim: it pauses at humanReview
		ScriptedChatModel model = new ScriptedChatModel()
			.replyWhen("claims intake specialist", """
					{"policyNumber":"AUTO-3003","claimantName":"Ana Lopez","incidentDate":"2026-11-28",
					 "location":"Elm St","description":"Hail damage","vehicle":"2019 Toyota Corolla"}""")
			.replyWhen("coverage analyst", """
					{"covered":false,"coverageType":"none","deductible":0,"coverageLimit":0,"reasoning":"Lapsed"}""")
			.replyWhen("fraud investigator", """
					{"riskScore":5,"redFlags":[],"reasoning":"Clean"}""")
			.replyWhen("damage appraiser", """
					{"estimatedRepairCost":2400,"severity":"MODERATE","totalLoss":false,"reasoning":"Dents"}""")
			.replyWhen("claims adjudicator of", """
					{"outcome":"DENY","payout":0,"rationale":"Policy lapsed"}""")
			.replyWhen("settlement letter writer", "Dear Ms. Lopez, we regret...");
		ClaimsController controller = new ClaimsController(
				ClaimsWorkflow.agent(new ClaimAgents(model), new InMemoryCheckpointStore()));
		this.mvc = MockMvcBuilders.standaloneSetup(controller).build();
	}

	@Test
	void pauseForTheAdjusterThenSettle() throws Exception {
		String claimId = submit();

		this.mvc.perform(post("/claims/{id}/review", claimId).contentType(MediaType.APPLICATION_JSON)
			.content("{\"approved\":false,\"notes\":\"Confirmed: lapsed\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("SETTLED"))
			.andExpect(jsonPath("$.settlement.decision.outcome").value("DENY"))
			.andExpect(jsonPath("$.settlement.decision.decidedBy").value("human-adjuster"));
	}

	@Test
	void wrongKindOfAnswerIsAConflict() throws Exception {
		String claimId = submit();

		// The claim waits for an AdjusterDecision, not a ClaimantReply
		this.mvc.perform(post("/claims/{id}/clarification", claimId).contentType(MediaType.APPLICATION_JSON)
			.content("{\"answer\":\"hello\"}"))
			.andExpect(status().isConflict())
			.andExpect(content().string(org.hamcrest.Matchers.containsString("ClassCastException")));
	}

	@Test
	void resumingAClaimThatIsNotPausedIsAConflict() throws Exception {
		this.mvc.perform(post("/claims/{id}/review", "unknown").contentType(MediaType.APPLICATION_JSON)
			.content("{\"approved\":true}"))
			.andExpect(status().isConflict());
	}

	private String submit() throws Exception {
		String body = this.mvc
			.perform(post("/claims").contentType(MediaType.APPLICATION_JSON).content("{\"report\":\"Hail on my Corolla\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("WAITING_FOR_ADJUSTER"))
			.andExpect(jsonPath("$.question.reviewReasons[0]").value("Denials are always reviewed by a human"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		return JsonPath.read(body, "$.claimId");
	}

}
