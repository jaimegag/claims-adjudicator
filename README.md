# Claims Adjudicator: learning Spring AI Agent

A multi-agent **auto insurance claims adjudicator** built with
[Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent) 0.8.0
(incubating, on Spring AI 2.1 / Spring Boot 4.2).

> The goal of this project is to understand how Spring AI Agent works, not to build a
> realistic claims system. The domain is kept simple; the code comments explain the
> framework concepts at the place they are used.

> [!NOTE]
> This is an enablement sample, not a claims product. All policies, people and claims
> are fictitious, and nothing here is insurance, legal or financial advice. It is built
> on Spring AI Agent 0.8.0, an incubating project whose API may change before it merges
> into Spring AI.

## What a graph is, and why this project is one

In Spring AI Agent, a **graph** (`Graph<I, O>`) is a typed flowchart that a program walks
step by step:

- **Nodes** (`Node<I, O>`) are the steps. A node takes one typed input and returns one
  typed output. It can be plain Java, a model call, another agent, a nested graph, a
  group of nodes run at the same time, or a pause for a human.
- **Edges** connect a node's output to the next node's input. An edge can be
  unconditional, conditional (taken only if a predicate on the output matches), or
  transforming (converting the output to the next node's input type). Edges are tested in
  the order they were added, and they may loop back.
- A **single cursor** walks the graph from `start` to `end`, one node at a time. The value
  on the cursor is the only state: there is no shared state map.
- Because nodes and edges are typed, the compiler rejects an edge between incompatible
  steps.

The framework uses graphs in two ways (see [Key ideas](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#key-ideas)):

1. **Multi-agent orchestration**: a `GraphAgent` has no model of its own. Its nodes run
   other agents, each with its own model, instructions and tools, and the graph decides
   which one runs next. This project's orchestrator is one.
2. **An agent as a graph**: a `ModelGraphAgent` is an agent whose own loop is a graph of
   model calls, tool calls and other steps. The coverage, fraud and adjudicator agents
   here are `ModelGraphAgent`s running the built-in `ToolCallLoop` graph, which is why the
   logs show paths like `assess[fraud]/fraud/nodeExecuteTool`: graphs inside graphs.

**Why a graph for claims adjudication.** The process has a fixed shape with judgement
calls inside it. The graph keeps the shape in code (intake before assessment, review
above a limit, settlement last) and leaves the judgement to the agents. The business
rules that route a claim are edge conditions in plain Java, so routing is predictable
and testable. And the framework builds its other features on the graph structure:
checkpoints are saved after each node, a paused run resumes at the node that paused it,
and the parallel assessments are one composite node.

**How.** The `graph` method of [`ClaimsWorkflow`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) builds a
`Graph<IntakeRequest, Settlement>`, and its `agent` method wraps it in a `GraphAgent` with
checkpointing and a listener:

![The claims graph](docs/claims-graph.svg)

A claim goes to human review when the recommendation is a denial, the payout is above
the $5,000 authority limit, or the fraud score is 70 or more (`ReviewPolicy`, plain Java).

## Concept map

Where each Spring AI Agent concept is used in this project, and where to read about it.
"Design doc" links point to sections of the framework's [DESIGN.md](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md); "tests" are its
integration tests, the best runnable examples.

| Concept | In this project | Framework docs |
|---|---|---|
| `Agent<I, O>`: typed input and output, `result(..)` | [`ClaimAgents`](src/main/java/com/example/claims/agents/ClaimAgents.java) | [Agents](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#agents), [`HelloAgentsTests`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration/HelloAgentsTests.java) |
| `Graph<I, O>`, `Node<I, O>`, `Graph.builder()` | [`ClaimsWorkflow#graph`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [Graphs](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#graphs) |
| Edges: `edge`, `conditionalEdge`, condition plus transformer | [`ClaimsWorkflow#graph`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) (bottom) | [Graphs](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#graphs) |
| Cycles: the missing-info loop | `.edge(askClaimant, intake)` in [`ClaimsWorkflow`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [Graphs](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#graphs) |
| `GraphAgent`: orchestrator with no model | [`ClaimsWorkflow#agent`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [Key ideas](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#key-ideas), [`MultiAgentCompositionTests`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration/MultiAgentCompositionTests.java) |
| `ModelGraphAgent` with a custom node: `actionWithModel`, `callStructured` | [`ClaimAgents#intake`](src/main/java/com/example/claims/agents/ClaimAgents.java) | [Graphs](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#graphs), [`StructuredOutputTests`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration/StructuredOutputTests.java) |
| `ModelGraphAgent` with the built-in `ToolCallLoop` and `@Tool` methods | [`ClaimAgents#coverage`, `#fraud`, `#adjudicator`](src/main/java/com/example/claims/agents/ClaimAgents.java), [`PolicyTools`](src/main/java/com/example/claims/agents/PolicyTools.java) | [Graphs](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#graphs), [Spring AI tools](https://docs.spring.io/spring-ai/reference/api/tools.html) |
| `ChatClientAgent`: a `ChatClient` as an agent, with structured output | [`ClaimAgents#damage`, `#letterWriter`](src/main/java/com/example/claims/agents/ClaimAgents.java) | [Integration with `ChatClient`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#integration-with-chatclient), [Spring AI `ChatClient`](https://docs.spring.io/spring-ai/reference/api/chatclient.html) |
| Subagents: `AgentNodes.subAgent`, `agent.nestedResult(..)` | [`ClaimsWorkflow#graph`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java), [`Steps#enrich`](src/main/java/com/example/claims/workflow/Steps.java) | [Subagents](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#subagents) |
| Conversation propagation: `ISOLATED`, `DELEGATED`, `FORKED` | `ClaimsWorkflow.SUBAGENTS` in [`ClaimsWorkflow`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [`ExecutionContext` propagation](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#executioncontext-propagation) |
| Subgraphs and sequences: `AgentNodes.subgraph`, `Graph.sequence().transform(..).then(..)` | the `damage` branch in [`ClaimsWorkflow`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [Graphs](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#graphs) |
| Parallel execution: `AgentNodes.parallel`, `SelectionPolicy.all()`, combiner | the `assess` node in [`ClaimsWorkflow`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [Parallel execution](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#parallel-execution), [`ParallelTests`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration/ParallelTests.java) |
| Human in the loop: `InteractionRequiredException`, `consumeResumeValue`, `resumeResult` | [`Steps#askHuman`](src/main/java/com/example/claims/workflow/Steps.java), [`ClaimsController`](src/main/java/com/example/claims/web/ClaimsController.java) | [Durability and human in the loop](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#durability-and-human-in-the-loop), [`HumanInTheLoopTests`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration/HumanInTheLoopTests.java) |
| Checkpoints: `CheckpointFeature`, `FileCheckpointStore` | [`ClaimsConfiguration`](src/main/java/com/example/claims/ClaimsConfiguration.java), [`ClaimsWorkflowTests`](src/test/java/com/example/claims/ClaimsWorkflowTests.java) | [Durability and human in the loop](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#durability-and-human-in-the-loop) |
| Run identity: `RunIdentification` (session id and run id) | `ClaimsController#runId` in [`ClaimsController`](src/main/java/com/example/claims/web/ClaimsController.java) | [`RunIdentityTests`](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration/RunIdentityTests.java) |
| Features and listeners: `NodeListener`, event paths | [`ClaimsWorkflow#agent`](src/main/java/com/example/claims/workflow/ClaimsWorkflow.java) | [Features](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#features), [Listeners](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md#listeners) |
| Offline testing: `ScriptedChatModel` | [`ClaimsWorkflowTests`](src/test/java/com/example/claims/ClaimsWorkflowTests.java), [`ClaimsControllerTests`](src/test/java/com/example/claims/web/ClaimsControllerTests.java) | [Integration tests](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/integration-tests/src/test/java/org/springframework/ai/agent/integration) |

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
  agent's conversation (`Invalid signature in thinking block`, reported as
  [spring-ai-agent#36](https://github.com/spring-projects-experimental/spring-ai-agent/issues/36)). Parallel branches are `FORKED` copies, never merged back.

## Running it

Requirements: JDK 25 (pinned in `.sdkmanrc`), Maven, and for the live app an Anthropic API
key in the `ANTHROPIC_API_KEY` environment variable. The tests need no key.

```bash
mvn test                # the whole graph, offline (ScriptedChatModel)
mvn spring-boot:run     # the live app; the model is set by spring.ai.anthropic.chat.model
```

Keep the key out of the project folder. For example, store it in the macOS Keychain and
export it from `~/.zshrc`:

```bash
security add-generic-password -a "$USER" -s anthropic-api-key -w       # once, paste the key
export ANTHROPIC_API_KEY=$(security find-generic-password -s anthropic-api-key -w 2>/dev/null)
```

(`.env` and `*.local.*` files are git-ignored as a safety net.)

### Choosing the model

This version of the app tests Spring AI Agent with **Anthropic's Claude models**, through
Spring AI's Anthropic starter (`spring-ai-starter-model-anthropic`). The model setting
below only accepts Claude models.

The agents use **Claude Sonnet 5.5** (`claude-sonnet-5-5`). Anthropic's recommended default
is Claude Opus 5.5, but Sonnet 5.5 is a deliberate cost and speed trade-off here: six
agents do fairly simple work (extraction, short structured judgements, a letter), and one
claim makes about eight model calls.

To use another Claude model, change `spring.ai.anthropic.chat.model` in
`src/main/resources/application.yaml`, or override it for one run:

```bash
SPRING_AI_ANTHROPIC_CHAT_MODEL=claude-opus-5-5 mvn spring-boot:run
# or
mvn spring-boot:run -Dspring-boot.run.arguments=--spring.ai.anthropic.chat.model=claude-opus-5-5
```

All six agents share the one `ChatModel` the starter creates, so they all switch together.
Thinking is on by default on every current Claude model, so keep the subagents
`ISOLATED` whichever model you pick (see observation 1 below).

Another provider (OpenAI, Ollama, ...) would mean replacing the Anthropic starter and its
`spring.ai.anthropic.*` properties with that provider's. The agent code only depends on
Spring AI's `ChatModel`, but this project has not been tried with any other provider.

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
`DELEGATED`. We reported the problem to the framework as
[spring-ai-agent#36](https://github.com/spring-projects-experimental/spring-ai-agent/issues/36), with this project as the reproduction.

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

## Exercises: fix what we observed

Small changes to the claims flow, each addressing an observation above. Try them yourself;
the offline tests are a good safety net.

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
6. **Share a conversation without the thinking blocks** (observation 1). Write a custom
   `ExecutionContextPropagation` (`ExecutionContextPropagation.builder().messages(..)`)
   that hands over the orchestrator's messages without Claude's thinking blocks, use it for
   one subagent, and check the run no longer fails the way `DELEGATED` did. This is one of
   the directions suggested in [spring-ai-agent#36](https://github.com/spring-projects-experimental/spring-ai-agent/issues/36).

## Next: framework features we haven't used yet

Parts of Spring AI Agent this project doesn't touch, to explore once the basics are clear.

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

## License

Released under the [Apache License 2.0](LICENSE), the same license as Spring AI Agent.
