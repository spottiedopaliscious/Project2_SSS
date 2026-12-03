# Stage 4 — Distributed architecture

The distributed implementation uses a Python coordinator, a Java participant A, a Python participant B, and a Python management CLI. The [assignment](../rpc_lectures/project_assignement.pdf) requires independent processes, gRPC communication, and at least two languages. The [monolith](monolith.md) provides the behavioral and numerical baseline. [Build and run instructions](../../README.md#run-the-distributed-version-wsl--docker-compose)

## Process boundaries and responsibilities

```mermaid
flowchart LR
    User["Operator"]
    subgraph Management["Python management process"]
        CLI["Management CLI"]
    end
    subgraph Coordination["Python coordinator process"]
        Service["CoordinatorService gRPC endpoint"]
        Streams["One active task stream per participant"]
        State["Registry, jobs, tasks, results and aggregation strategy"]
        Service -->|"Local calls"| State
        Service -->|"Opens and manages streams"| Streams
        State -->|"Pending tasks ready for dispatch"| Streams
    end
    subgraph ParticipantA["Java participant A process"]
        WorkerA["Local trainer A"]
        DataA["Local samples A"]
        WorkerA -->|"Local read"| DataA
    end
    subgraph ParticipantB["Python participant B process"]
        WorkerB["Local trainer B"]
        DataB["Local samples B"]
        WorkerB -->|"Local read"| DataB
    end
    User --> CLI
    CLI -->|"Unary gRPC · register, list, create, start, status"| Service
    WorkerA -->|"gRPC · open task stream, submit result"| Service
    WorkerB -->|"gRPC · open task stream, submit result"| Service
    Streams -.->|"Streamed TrainingTask"| WorkerA
    Streams -.->|"Streamed TrainingTask"| WorkerB
```

Solid arrows between processes show which client initiates calls. Dotted arrows show task messages delivered by the coordinator over open streams. Both participants and the CLI connect to the coordinator on port `50051`.

| Component | State it owns | Responsibility moved from the monolith |
|---|---|---|
| Python Coordinator Service | Registry, active streams, experiment configuration, selected participant IDs, pending work, accepted contributions, global result. | Own the experiment lifecycle, dispatch tasks, validate submissions, and aggregate. Only the coordinator serves inbound gRPC calls. |
| Java and Python participants | Configured identity, local samples, local training state, and a result awaiting acknowledgment. | Open a task stream, compute locally when a task arrives, and submit the result automatically. |
| Python Management Client | Operator input and status display. | Register participant IDs, list registrations and stream availability, create and start jobs separately, and query results. |

The coordinator uses one AsyncIO event loop. Each job update runs without yielding, so simultaneous results cannot advance the same round twice. An open task stream waits on its own queue and yields to the event loop while idle. The shared Protocol Buffers definitions generate Java client bindings and Python client and server bindings. [gRPC service definitions and generated code](https://grpc.io/docs/what-is-grpc/introduction/#working-with-protocol-buffers)

## Proposed communication pattern

The implementation uses **server streaming for tasks and separate unary calls for results**. Each participant initiates `ConnectParticipant` using its configured ID. The Python coordinator keeps a response stream open and pushes tasks to that participant after Start. A participant submits its contribution using a separate `SubmitTrainingResult` call. The management commands are unary request–reply interactions.

| Caller | Proposed operation from diagram | Purpose |
|---|---|---|
| Management CLI | `RegisterParticipant` | Record a configured participant ID. |
| Management CLI | `ListParticipants` | Inspect registered IDs and their current task stream availability. |
| Management CLI | `CreateJob` | Record a training configuration and return the new job ID. |
| Management CLI | `StartTraining` | Activate an existing job and make its tasks available for dispatch. |
| Management CLI | `GetTrainingStatus` | Read progress and the final parameter when available. |
| Participant | `ConnectParticipant` | Open the coordinator's server-streaming task response for one participant. |
| Participant | `SubmitTrainingResult` | Send a scalar contribution and receive an acknowledgment. |

Server streaming replaces the initial polling proposal. It allows immediate task push once a stream is open and requires tracking each stream and handling reconnects. A participant initiates the RPC, and the coordinator initiates task delivery on that already-open response stream. A direct coordinator call to a participant would need a separate participant endpoint. Assignment p. 3 describes participant clients and proposes `GetTrainingTask`. The reference replaces that operation with a stream, while giving a visible task push for the demo on p. 5. [gRPC core concepts](https://grpc.io/docs/what-is-grpc/core-concepts/#server-streaming-rpc)

The course basis is [ch4 rpc.pdf](../../rpc_lectures/ch4%20rpc.pdf), §4.1.2, printed pp. 190–192, Fig. 4.4, and §4.2.4, printed pp. 205–207, Figs. 4.14–4.16. The chapter distinguishes the wait for acceptance from the wait for a result and discusses delivery and collecting responses. Its timing distinctions apply here. The server-streaming mechanism is defined by gRPC.

## Successful experiment sequence

```mermaid
sequenceDiagram
    actor U as Operator
    participant M as Python CLI
    participant C as Python Coordinator
    participant A as Java Participant A
    participant B as Python Participant B

    Note over C,B: Coordinator and both workers started independently
    U->>M: Register A and B
    M->>C: RegisterParticipant for A
    C-->>M: Registration recorded
    M->>C: RegisterParticipant for B
    C-->>M: Registration recorded
    A->>C: ConnectParticipant for A
    B->>C: ConnectParticipant for B
    Note over C,B: One open task response stream per participant

    U->>M: Create job
    M->>C: CreateJob with training configuration
    C-->>M: Job ID and Created state
    U->>M: Start that job
    M->>C: StartTraining for the job ID
    Note over C: Fix membership and enter Running
    C-->>M: Start accepted

    C-->>A: Push TrainingTask on A's open stream
    C-->>B: Push TrainingTask on B's open stream
    A->>A: Train on local samples
    B->>B: Train on local samples
    A->>C: SubmitTrainingResult
    C-->>A: Contribution accepted
    opt Operator checks while B is pending
        M->>C: GetTrainingStatus
        C-->>M: Running with one of two contributions
    end
    B->>C: SubmitTrainingResult
    Note over C: Compute the round aggregate and complete if this is the final round
    C-->>B: Contribution accepted
    U->>M: Show result
    M->>C: GetTrainingStatus
    C-->>M: Completed with global parameter
```

The workers can submit in either order. The sequence shows one order. Starting a worker before CLI registration lets it retry the stream connection during startup. The coordinator opens a stream for its registered ID. Registration records eligibility, and an open stream records current task delivery availability. The demo can show both with `ListParticipants`. Registration carries an ID, and training exchanges carry configuration and model contributions. Raw samples are read inside their participant process.

The diagram illustrates a one-round job, where the first round also completes the job. The distributed job supports configurable rounds with Mean, Median, Min, and Max. Start fixes all currently registered participants, with at least two required. Each round waits for one valid result per selected participant and feeds its aggregate into the next round. The final round moves the job to Completed. One round with Mean remains the monolith comparison case. The [protocol design](../protocol/federated-learning.md) specifies the round and strategy semantics.

## Lifecycle, streams, and failures

```mermaid
sequenceDiagram
    participant P as Python Participant
    participant C as Python Coordinator
    P->>C: ConnectParticipant
    C-->>P: Push task for the pending job
    Note over P,C: Task stream closes before a result is accepted
    P->>C: Reopen ConnectParticipant
    C-->>P: Push the still-pending task
    P->>C: SubmitTrainingResult
    Note over C: Record the contribution once
    Note over P,C: Unary acknowledgment misses the client's deadline
    P->>C: Retry identical result for the same job, round, and participant
    C-->>P: Contribution already accepted
```

| Case | Proposed behavior |
|---|---|
| Participant starts before CLI registration | The worker retries connecting with a delay. A successful connection binds stream availability to a registered identity. |
| A participant is absent or disconnects | The coordinator retains pending work for the selected participant and sends it when that participant connects again. Progress stays visible while waiting. |
| Participant reconnects | Retain a single current stream per participant. Close or discard the superseded stream. Only the closure of the current stream clears its availability. |
| Acknowledgment is late or lost | The worker can retry the same result. Identical accepted submissions are acknowledged without changing progress, including after completion. Conflicting results for the same job, round, and participant are rejected. |
| Calls arrive concurrently | Synchronize membership snapshots and the contribution and completion checks. Dispatch tasks outside the state mutation so a slow stream cannot block status or result processing. |
| Coordinator restarts | Coordinator state is in memory. Treat restart as a new session and use distinct job identities so stale work cannot match a new run. |

An RPC deadline affects the caller's wait. The coordinator may already have accepted the result. Unfinished runs retain their counts. The trusted local demonstration uses configured IDs and does not provide production authentication or durable restart recovery. [gRPC deadlines and termination](https://grpc.io/docs/what-is-grpc/core-concepts/#rpc-termination)

## Comparison with the monolith

| Dimension | Python monolith | Java and Python distributed design |
|---|---|---|
| Coupling | Objects and methods share types and an address space. | Components depend on a shared wire contract and agreed operation semantics. |
| Communication | The management session advances participants with local calls. | The coordinator pushes work over open gRPC streams. Participants train independently and submit with unary calls. |
| State ownership | Roles are modeled as objects in one process. | The Python coordinator owns authoritative job state. The Java and Python workers own their local samples. The CLI displays coordinator state. |
| Failure modes | Sequential local execution and validation. | Stream closure, delayed replies, duplicated submissions, concurrent arrival, and coordinator unavailability. |
| Deployment | One process and one run command. | Independently start the Python coordinator, Java worker A, Python worker B, and the Python CLI. [Compose](../../compose.yaml) runs each role in a separate container. |

The demo maintains two open streams and sends two tasks and two submissions for one successful round. In general, $p$ connected participants require up to $p$ active streams. Work dispatch and aggregation depend on the coordinator. These are design estimates.

## Validation to carry into integration

- Show the four independent processes and correlate task and submission logs by job and participant IDs.
- Start both workers and register them from the CLI. Check stream availability, then create and start a job in separate commands.
- Observe two coordinator-pushed tasks, both submitted contributions, and the global result. Record the expected monolith values of 20 at step size 1 and 10 at step size 0.5.
- Exercise reversed submission order and partial progress while a participant is pending.
- Reconnect a selected participant with unfinished work. Retry an accepted result and send a conflicting duplicate. Verify the count and aggregate remain stable.
- Inspect training exchanges for identifiers, configuration, and model contributions while raw samples stay inside their participant process.

The [decision record](../decisions/002-distributed-task-delivery.md) captures the stream design and approved expansion.
