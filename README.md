# Claims Adjudicator: learning Spring AI Agent

A multi-agent **auto insurance claims adjudicator** built with
[Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent) 0.8.0
(incubating, on Spring AI 2.1 / Spring Boot 4.2).

> The goal of this project is to understand how Spring AI Agent works, not to build a
> realistic claims system. The domain is kept simple; the code comments explain the
> framework concepts at the place they are used.

## The graph

```mermaid
flowchart TD
    start([start]) -->|IntakeRequest| intake[intake<br/><i>subagent</i>]
    intake -->|"incomplete: IntakeResult"| ask[/askClaimant ⏸<br/><i>interrupt</i>/]
    ask -->|"IntakeRequest + answer"| intake
    intake -->|"complete: IntakeResult → Claim"| assess
    subgraph assess [assess — parallel, SelectionPolicy.all]
        direction LR
        claim[claim<br/>pass-through]
        coverage[coverage<br/>tool: lookupPolicy]
        fraud[fraud<br/>tool: priorClaims]
        damage[damage<br/>ChatClientAgent]
    end
    assess -->|ClaimAssessment| adjudicate[adjudicate<br/><i>subagent</i>]
    adjudicate -->|"needs review: Adjudication"| review[/humanReview ⏸<br/><i>interrupt</i>/]
    adjudicate -->|"auto: Adjudication → FinalDecision"| settle
    review -->|FinalDecision| settle[settle<br/>letter writer]
    settle -->|Settlement| e([end])
```

Human review is needed when the recommendation is a denial, the payout is above the
$5,000 authority limit, or the fraud score is ≥ 70 (`ReviewPolicy`, plain Java).

## Concept map: where each idea lives

| Spring AI Agent concept | Where |
|---|---|
| `Agent<I, O>`: typed input/output, `result(..)` | every agent in `agents/ClaimAgents.java` |
| **`GraphAgent`**: orchestrator with no model, the graph picks the next agent | `workflow/ClaimsWorkflow.java#agent` |
| `ModelGraphAgent` + custom node with `actionWithModel` / `callStructured` | `ClaimAgents#intake` |
| `ModelGraphAgent` + built-in `ToolCallLoop` with typed input/output, `@Tool`s | `ClaimAgents#coverage`, `#fraud`, `#adjudicator` |
| `ChatClientAgent`: a plain `ChatClient` as an agent, structured output | `ClaimAgents#damage`, `#letterWriter` |
| `AgentNodes.subAgent` / `agent.nestedResult(..)` | `ClaimsWorkflow#graph`, `workflow/Steps#enrich` |
| `AgentNodes.subgraph` + `Graph.sequence().transform(..).then(..)` | the `damage` branch |
| `edge`, `conditionalEdge`, edge with condition **and** transformer | `ClaimsWorkflow#graph` (bottom) |
| **Cycles** in a graph (the missing-info loop) | `.edge(askClaimant, intake)` |
| **`AgentNodes.parallel`** + `SelectionPolicy.all()` + combiner | the `assess` node |
| **Human in the loop**: `InteractionRequiredException`, `consumeResumeValue`, `resumeResult` | `Steps#askHuman`, `web/ClaimsController` |
| `CheckpointFeature` + `FileCheckpointStore` (resume after restart) | `ClaimsConfiguration`, 2nd test |
| `RunIdentification` (session id + run id) | `ClaimsController#runId` |
| Listeners (`NodeListener`) and event paths like `assess[fraud]/fraud/nodeExecuteTool` | `ClaimsWorkflow#agent`, 1st test |
| Offline testing with `ScriptedChatModel` | `src/test/.../ClaimsWorkflowTests.java` |

Things worth noticing:

- **Values flow only along edges.** There is no shared state map: a node sees only its
  input. That's why `Adjudication` carries its `ClaimAssessment`, why the parallel node has
  a pass-through `claim` branch, and why `Steps.enrich` and `Steps.askHuman` exist.
  `AgentNodes.subAgent` and `AgentNodes.interrupt` return only the agent's or human's
  answer.
- **The compiler checks the wiring.** Try `g.edge(intake, adjudicate)`: it does not
  compile.
- **Resuming re-executes the interrupting node.** In the logs you'll see `humanReview`
  twice: once to throw the question, once (after `resumeResult`) to return the answer.
  Nothing before it runs again, because of the checkpoints.
- **Routing is deterministic Java, the judgement is the LLM's.** Edge conditions must be
  pure, since a resumed run re-evaluates them.
- **Conversation propagation.** Subagents default to `DELEGATED` (they share the
  orchestrator's conversation, so later agents see earlier exchanges). Parallel branches
  get a `FORKED` copy that is never merged back.

## Running it

Requirements: JDK 25 (pinned in `.sdkmanrc`: run `sdk env`), Maven, and an Anthropic API key for the live app (not for tests).

```bash
mvn test                                   # the whole graph, offline (ScriptedChatModel)

export ANTHROPIC_API_KEY=sk-ant-...
mvn spring-boot:run                        # model: spring.ai.anthropic.chat.options.model
```

### Walkthrough with curl

Fake data: policy `AUTO-1001` (Jane Smith, active, clean history), `AUTO-2002` (Bob Jones,
policy started 2026-11-20, two big recent claims), `AUTO-3003` (lapsed).

**1. Small, complete claim: settled automatically**

```bash
curl -s localhost:8080/claims -H 'Content-Type: application/json' \
  -d '{"report":"Jane Smith, policy AUTO-1001. On 2026-11-28 I was rear-ended at a red light at Main St & 5th Ave, Springfield, in my 2021 Honda Civic. Rear bumper and trunk damaged, no injuries, police report PR-778."}' | jq
```

**2. Incomplete claim: the missing-info loop**

```bash
curl -s localhost:8080/claims -H 'Content-Type: application/json' \
  -d '{"report":"Policy AUTO-1001, Jane Smith. A truck hit my car yesterday."}' | jq
# → "status": "WAITING_FOR_CLAIMANT", "question": {"missingFields": [...]}

curl -s localhost:8080/claims/<claimId>/clarification -H 'Content-Type: application/json' \
  -d '{"answer":"It was on 2026-12-04 at I-95 exit 12, my 2021 Honda Civic, the side doors are crushed."}' | jq
```

**3. Suspicious, large claim: human review**

```bash
curl -s localhost:8080/claims -H 'Content-Type: application/json' \
  -d '{"report":"Bob Jones, policy AUTO-2002. On 2026-11-25 my 2024 BMW X5 was badly damaged in a collision on Highway 1 near Ocean Ave. Front end destroyed, airbags deployed. No police report."}' | jq
# → "status": "WAITING_FOR_ADJUSTER", "question": {"reviewReasons": [...]}

curl -s localhost:8080/claims/<claimId>/review -H 'Content-Type: application/json' \
  -d '{"approved":true,"payoutOverride":6000,"notes":"Verified with body shop"}' | jq
```

Paused claims are stored under `${java.io.tmpdir}/claims-adjudicator/checkpoints`: restart
the app between the two calls, and the claim still resumes.

Watch the console: the `NodeListener` logs every node with its path, so you can see the
branches run at the same time and each agent's tool loop.

## Ideas to explore next

1. Change `SelectionPolicy.all()` to `SelectionPolicy.atLeast(3, Duration.ofSeconds(20))`
   and make a branch slow or failing. What does the combiner receive?
2. Use `agent.run(..)` instead of `result(..)` and stream the `AgentEvent`s
   (`ModelFrameEvent` / `TextDelta`, `RunInterruptedEvent`), for example over SSE.
3. Add a guardrail node inside the adjudicator's own graph (a `ModelGraphAgent` mixing
   model calls and deterministic checks).
4. Expose the fraud agent as a tool of the adjudicator with `AgentTools`.
5. Run the fraud agent as a separate service over A2A (`spring-ai-agent-a2a-*`).
6. Rewrite `ClaimsWorkflow` with the Kotlin `graphAgent { }` DSL.

## References

- Announcement: https://spring.io/blog/2026/12/03/spring-ai-agent-announcement
- Design doc: https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md
- Integration tests (the best examples):
  https://github.com/spring-projects-experimental/spring-ai-agent/tree/main/integration-tests/src/test/java/org/springframework/ai/agent/integration
