package com.example.claims;

import java.io.File;

import com.example.claims.agents.ClaimAgents;
import com.example.claims.domain.ClaimModels.IntakeRequest;
import com.example.claims.domain.ClaimModels.Settlement;
import com.example.claims.workflow.ClaimsWorkflow;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring wiring. Spring AI Agent has no auto-configuration (0.8.0): agents are plain
 * objects you build and expose as beans. The {@link ChatModel} comes from the Anthropic
 * starter.
 */
@Configuration(proxyBeanMethods = false)
class ClaimsConfiguration {

	/**
	 * A file-based store: a paused claim survives an application restart, and is resumed
	 * by a freshly built agent.
	 */
	@Bean
	CheckpointStore checkpointStore(@Value("${claims.checkpoint-dir}") File dir) {
		return new FileCheckpointStore(dir);
	}

	@Bean
	Agent<IntakeRequest, Settlement> claimsAdjudicator(ChatModel chatModel, CheckpointStore checkpointStore) {
		return ClaimsWorkflow.agent(new ClaimAgents(chatModel), checkpointStore);
	}

}
