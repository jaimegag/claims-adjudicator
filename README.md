# Claims Adjudicator: learning Spring AI Agent

A multi-agent **auto insurance claims adjudicator** built with
[Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent) 0.8.0
(incubating, on Spring AI 2.1 / Spring Boot 4.2).

> The goal of this project is to understand how Spring AI Agent works, not to build a
> realistic claims system. The domain is kept simple; the code comments explain the
> framework concepts at the place they are used.

## The graph

![The claims graph](docs/claims-graph.svg)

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
| Offline testing with `ScriptedChatModel` | `ClaimsWorkflowTests` (the graph), `ClaimsControllerTests` (the REST contract, with MockMvc) |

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
- **Conversation propagation.** By default a subagent is `DELEGATED`: it starts from a
  copy of the orchestrator's conversation, and its request and answer are added back.
  Here every subagent is `ISOLATED` (`ClaimsWorkflow.SUBAGENTS`): it starts empty and only
  knows its typed input. That fits a graph where values travel along edges, saves tokens,
  and is required with Claude's extended thinking: a thinking block is bound to the system
  prompt and tools of the agent that produced it, and the API rejects it inside another
  agent's conversation (`Invalid signature in thinking block`). Parallel branches are
  `FORKED` copies, never merged back.

## Running it

Requirements: JDK 25 (pinned in `.sdkmanrc`), Maven, and for the live app an Anthropic API
key in the `ANTHROPIC_API_KEY` environment variable. The tests need no key.

```bash
mvn test                # the whole graph, offline (ScriptedChatModel)
mvn spring-boot:run     # the live app; the model is set by spring.ai.anthropic.chat.options.model
```

Keep the key out of the project folder. For example, store it in the macOS Keychain and
export it from `~/.zshrc`:

```bash
security add-generic-password -a "$USER" -s anthropic-api-key -w       # once, paste the key
export ANTHROPIC_API_KEY=$(security find-generic-password -s anthropic-api-key -w 2>/dev/null)
```

(`.env` and `*.local.*` files are git-ignored as a safety net.)

### Walkthrough with curl

Fake data: policy `AUTO-1001` (Jane Smith, active, one small prior claim), `AUTO-2002` (Bob
Jones, policy started 2026-11-20, two big claims in the last year), `AUTO-3003` (lapsed).

Watch the console while you go: the `NodeListener` logs every node with its path, like
`assess[fraud]/fraud/nodeExecuteTool`, so you can see the branches start together and each
agent's tool loop.

**1. Small, complete claim: settled automatically**

```bash
curl -s localhost:8080/claims -H 'Content-Type: application/json' \
  -d '{"report":"Jane Smith, policy AUTO-1001. On 2026-11-28 I was rear-ended at a red light at Main St & 5th Ave, Springfield, in my 2021 Honda Civic. Rear bumper and trunk damaged, no injuries, police report PR-778."}' | jq
# → "status": "SETTLED", "decidedBy": "auto-adjudication"
```

**2. Incomplete claim: the missing-info loop, and a restart**

```bash
curl -s localhost:8080/claims -H 'Content-Type: application/json' \
  -d '{"report":"Policy AUTO-1001, Jane Smith. A truck hit my car yesterday."}' | jq
# → "status": "WAITING_FOR_CLAIMANT", "question": {"missingFields": ["incidentDate", "location", "vehicle"]}
```

The run is now paused at `askClaimant`, and its state is in a checkpoint on disk
(`${java.io.tmpdir}/claims-adjudicator/checkpoints`). To see durability at work, stop and
restart the app now. Nothing happens at startup: a paused claim only resumes when its
answer arrives.

```bash
curl -s localhost:8080/claims/<claimId>/clarification -H 'Content-Type: application/json' \
  -d '{"answer":"It happened on 2026-12-04 at I-95 exit 12, Springfield. My 2021 Honda Civic, the driver side doors are crushed."}' | jq
```

In the console, `askClaimant` runs again (this time returning the answer), the graph loops
back to `intake`, then continues. With a repair estimate above $5,000, the same run pauses a
second time, at `humanReview` (`WAITING_FOR_ADJUSTER`): answer it like in step 3.

**3. Suspicious, large claim: human review**

```bash
curl -s localhost:8080/claims -H 'Content-Type: application/json' \
  -d '{"report":"Bob Jones, policy AUTO-2002. On 2026-11-25 my 2024 BMW X5 was badly damaged in a collision on Highway 1 near Ocean Ave. Front end destroyed, airbags deployed. No police report."}' | jq
# → "status": "WAITING_FOR_ADJUSTER", "question": {"reviewReasons": ["Payout above the authority limit of $5,000", "Fraud risk score .. >= 70"]}

# approve, optionally at another amount ...
curl -s localhost:8080/claims/<claimId>/review -H 'Content-Type: application/json' \
  -d '{"approved":true,"payoutOverride":7800,"notes":"Approved at body shop estimate"}' | jq
# ... or deny
curl -s localhost:8080/claims/<claimId>/review -H 'Content-Type: application/json' \
  -d '{"approved":false,"notes":"Referred to SIU: policy bound 5 days before loss, third claim in 12 months, no police report"}' | jq
```

The settlement keeps both the adjudicator's recommendation and the adjuster's final
decision (`decidedBy: "human-adjuster"`). Sending the answer to the wrong endpoint (a
`ClaimantReply` to a claim waiting for an adjuster) returns a 409, and so does resuming a
claim that isn't paused.

## What we observed against the real Claude

Notes from running the walkthrough against `claude-sonnet-5-5`. None of these show up in
the offline tests, which is why they're worth writing down.

**1. Sharing a conversation across agents breaks extended thinking.**
The first version used the default `DELEGATED` propagation. On claim 2 it failed with a 400
from the Anthropic API: `Invalid signature in thinking block ... The system prompt and the
tools list both differ from when this block was created.` `DELEGATED` appends the
subagent's final `AssistantMessage` to the orchestrator's conversation as is, including
Claude's signed thinking block, and the next subagent starts from a copy of it. The API
only accepts a thinking block in a conversation with the system prompt and tools of the
agent that produced it. It didn't fail on claim 1, presumably because that intake answer
had no thinking block. The fix is `ISOLATED` for every subagent (`ClaimsWorkflow.SUBAGENTS`), and
the test `eachAgentOnlySeesItsOwnInput` guards it: it fails if you switch back to
`DELEGATED`.

**2. Agents only know what reaches them: their input and their own tools.**
The policy start date (2026-11-20, five days before the BMW loss) is the strongest fraud
signal in claim 3. The coverage agent looked it up, and its reasoning mentions it. But the
fraud agent runs as a parallel branch next to coverage, branches never see each other's
results, and the fraud agent only has the `priorClaims` tool. It said so itself: "I could
not check the policy start date, so I did not factor it in."

**3. An agent's judgement depends on its input.**
The intake agent correctly left `injuries` as `null` when the report didn't mention them, as
its instructions require. The fraud agent then counted "no injuries reported" as a red
flag. A `null` that means "unknown" on one edge was read as "suspicious" on the next.

**4. Deterministic rules on top of model scores are fragile near the threshold.**
Claim 3 scored 72 against a fraud threshold of 70. Model scores vary between runs, so the
same claim could score 65 next time. Here the payout triggered a review anyway, but a hard
cutoff on an LLM score deserves a margin or a second signal.

**5. The model doesn't know today's date.**
"A truck hit my car yesterday" came back with `incidentDate` missing. The intake
instructions forbid inventing dates, and nothing tells the model what "yesterday" is.
That's the right behavior given the prompt, and the missing-info loop handled it.

**6. Prompts need to be precise where the rules are.**
On the $68,000 total loss with a $40,000 limit, the adjudicator capped at the limit and then
subtracted the $1,000 deductible ($39,000). Subtracting the deductible first, then capping,
gives $40,000. The instructions didn't say which order, so the model chose one.

**7. The good parts.**
Typed records give a free audit trail: the final `Settlement` nests every step's output. The
letter writer turned internal adjuster notes ("Referred to SIU") into a customer-facing
letter. And a claim paused, survived a restart, and resumed exactly where it left off,
through two interrupts in one run.

## Exercises

Small changes that address what we observed. Try them yourself; the offline tests are a
good safety net.

1. **Give the fraud agent the policy** (observation 2). Either add `new PolicyTools()` to its
   `.tools(..)` in `ClaimAgents#fraud`, or take it out of the parallel node and run it after
   coverage, with a typed input carrying the `CoverageAssessment`. Which one changes the
   graph, and which one only changes an agent?
2. **Tell the intake agent today's date** (observation 5). Add it to the prompt built by
   `IntakeRequest#toPrompt()`, then check "yesterday" gets resolved. How would you make it
   testable (hint: `java.time.Clock`)?
3. **Add "investigate" as an adjuster answer.** Today `AdjusterDecision` is approve or deny.
   Add a third outcome that loops back to `askClaimant` for documents, the way the
   missing-info loop does. You'll need a new edge with a condition on `humanReview`'s output.
4. **Make the payout rule explicit** (observation 6): deductible first, then the limit. Or
   compute the payout in plain Java from the assessments, and let the model only choose the
   outcome.
5. **Separate "unknown" from "no"** (observation 3): tell the fraud agent that `null` means
   "not stated".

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
7. Try a custom `ExecutionContextPropagation` that keeps `DELEGATED` but strips the
   thinking blocks from the messages it hands over (observation 1).

## References

- Announcement: https://spring.io/blog/2026/12/03/spring-ai-agent-announcement
- Design doc: https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md
- Integration tests (the best examples):
  https://github.com/spring-projects-experimental/spring-ai-agent/tree/main/integration-tests/src/test/java/org/springframework/ai/agent/integration
