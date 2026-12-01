# Development workflow

This document is deliverable 5: the evolution of the project, from the initial idea to the final prototype, in 7 stages.
For each stage: what was produced and, when there are any, the AI-assisted activities. The details of the prompts
used are in [`ai-prompts.md`](ai-prompts.md).

## Diagram

```mermaid
%%{init: {"flowchart": {"wrappingWidth": 520, "nodeSpacing": 40, "rankSpacing": 45}}}%%
flowchart TD
    S1["<b>1. Problem analysis</b><br/>13 – 20 Nov.<br/><br/>Summary of the assignment, requirements, GitHub repository"]
    S2["<b>2. Monolithic design</b><br/>20 Nov.<br/><br/>Class diagram, monolithic architecture"]
    S3["<b>3. Monolithic implementation</b><br/>27 Nov.<br/><br/>monolith/: Java 17, Maven, 25 JUnit tests"]
    S4["<b>4. Distributed architecture</b><br/>27 Nov.<br/><br/>Distributed architecture diagram"]
    S5["<b>5. Protocol design</b><br/>27 Nov.<br/><br/>proto/federated.proto: 1 service, 7 unary RPCs"]
    S6["<b>6. Distributed implementation</b><br/>27 – 29 Nov.<br/><br/>coordinator/ (Java, 34 tests), participant/ (Python, 10 tests), cli/ (Python, 23 tests)"]
    S7["<b>7. Integration and testing</b><br/>29 Nov.<br/><br/>scripts/ (setup, demo, integration test), full demo, docs/, README"]

    S1 --> S2 --> S3 --> S4 --> S5 --> S6 --> S7
    S3 -. "reuse: Coordinator, Job,<br/>TrainingTask, aggregation strategies" .-> S6

    classDef phase1 fill:#fff2cc,stroke:#d6b656,color:#000000
    classDef design fill:#dae8fc,stroke:#6c8ebf,color:#000000
    classDef phase2 fill:#d5e8d4,stroke:#82b366,color:#000000
    class S1,S2,S3 phase1
    class S4,S5 design
    class S6,S7 phase2
```

Yellow: phase 1 (monolith) · blue: design of phase 2 · green: implementation and testing of phase 2.
Dashed arrow: the reuse of the monolith's code in the coordinator.

## Stage details

| # | Stage | What was produced | AI-assisted activities |
|---|---|---|---|
| 1 | Problem analysis | summary of the assignment, list of the requirements (gRPC + Protocol Buffers, 2 languages, independent processes, 2 implementations), GitHub repository | — |
| 2 | Monolithic design | [class diagram](class-diagram.png), [monolithic architecture](architecture-monolith.png) | — |
| 3 | Monolithic implementation | `monolith/`: one thread per participant, rounds driven by the results, 25 tests | generation of the Java code |
| 4 | Distributed architecture | [distributed architecture](architecture-distributed.png): Java coordinator, Python participants and CLI | — |
| 5 | Protocol design | [`proto/federated.proto`](../proto/federated.proto), [class ↔ protobuf mapping](protobuf-mapping.md) | generation of the contract code: the 7 RPCs and their messages |
| 6 | Distributed implementation | `coordinator/` (gRPC server, `ProtoConverter`, delay per round, 34 tests), `participant/` (10 tests), `cli/` (23 tests) | generation of the Java server and of the Python clients |
| 7 | Integration and testing | `scripts/` (setup, demo, integration test with 5 scenarios), full demo (result 20), `docs/`, README | — |

## How the design evolved

- **From the monolith to the distributed version:** each thread of the monolith becomes a process, and each method call
  becomes a gRPC call. `MonolithApp` becomes the CLI, the `Coordinator` becomes the Coordinator Service, each `Node`
  becomes a Participant Service. The logic of the `Coordinator` is reused as is.
- **Weakness fixed:** in the monolith, a participant that does not answer leaves the job stuck in `IN_PROGRESS`.
  The distributed coordinator adds a delay per round (`--round-timeout`, 30 s by default): beyond it, the job becomes `FAILED`.
