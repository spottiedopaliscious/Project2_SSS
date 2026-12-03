Federated learning protocol

The [Protocol Buffers contract](../../contracts/federated_learning.proto) supports the [Java coordinator, Python workers, and Python CLI](../architecture/distributed.md). The user approved configurable rounds and Mean, Median, Min, and Max aggregation from the [reference diagram](../../distributed/distibuted_arch.jpeg).

## From domain calls to RPCs

An interface definition describes which operations another process can invoke and how to represent their arguments and results. The chapter's client-stub and server-stub example shows request marshaling, server dispatch, and the reply path. Its IDL example shows how one interface description can produce bindings for different languages. Here, gRPC transports calls and their responses, and Protocol Buffers serializes the typed messages into bytes and parses them on the receiving side. Generated Python stubs let the worker and CLI invoke the calls. Generated Java server interfaces let application handlers implement the calls. Training, aggregation, and lifecycle checks remain application responsibilities. [Ch. 4, §4.2.1–4.2.3, printed pp. 192–205 and Figs. 4.6–4.12](../../rpc_lectures/ch4%20rpc.pdf). [gRPC introduction](https://grpc.io/docs/what-is-grpc/introduction/)

## Coordinator operations

| Operation | Request → reply | Contract semantics |
|---|---|---|
| `RegisterParticipant` | `RegisterParticipantRequest → ParticipantInfo` | Record a configured worker ID and return its registration snapshot. Eligibility starts here. The worker opens its stream separately. |
| `ListParticipants` | `ListParticipantsRequest → ListParticipantsResponse` | List registered IDs and whether the coordinator currently holds an open task stream for each. The flag reflects the coordinator's current view of the stream. |
| `CreateJob` | `CreateJobRequest → JobStatus` | Validate and store configuration, assign an opaque job ID, and return a Created snapshot. Membership is chosen at Start. |
| `StartTraining` | `StartTrainingRequest → JobStatus` | Fix membership to registered participant IDs, require at least two, enter Running in round 1, and return the transition snapshot. Dispatch can progress independently of the arrival of this reply at the CLI. |
| `GetTrainingStatus` | `GetTrainingStatusRequest → JobStatus` | Return a consistent snapshot of lifecycle, round, contributions, and latest aggregate. |
| `ConnectParticipant` | `ConnectParticipantRequest → stream TrainingTask` | Open one current coordinator response stream for the registered participant. Push work as it becomes available, including pending work after reconnect. |
| `SubmitTrainingResult` | `TrainingResult → SubmitTrainingResultResponse` | Apply an eligible contribution once. Acknowledge identical accepted retries separately from their initial acceptance. |

The five suggested assignment operations cover registration, start, task retrieval, result submission, and status. This seven-operation contract adds explicit creation to match the demo, adds listing to inspect stream availability, and uses `ConnectParticipant` as the streaming alternative to `GetTrainingTask`. The latter follows the supplied diagram and retains the participant's role as a gRPC client. All other calls are unary. Both call types are compatible with one shared service definition. Assignment pp. 3, 5–6. [gRPC communication patterns](https://grpc.io/docs/what-is-grpc/core-concepts/#service-definition)

## Data diagram

```mermaid
classDiagram
    class ParticipantInfo {
        string participant_id
        bool connected
    }
    class ListParticipantsResponse {
        ParticipantInfo[] participants
    }
    class CreateJobRequest {
        TrainingConfig config
    }
    class TrainingConfig {
        int32 num_rounds
        double initial_parameter
        double step_size
        AggregationStrategy aggregation_strategy
    }
    class JobStatus {
        string job_id
        JobState state
        TrainingConfig config
        string[] selected_participant_ids
        int32 current_round
        int32 received_contributions
        double global_parameter
    }
    class TrainingTask {
        string job_id
        string participant_id
        int32 round_number
        double starting_parameter
        double step_size
    }
    class TrainingResult {
        string job_id
        string participant_id
        int32 round_number
        double local_parameter
    }
    class SubmitTrainingResultResponse {
        SubmissionOutcome outcome
    }
    class AggregationStrategy {
        MEAN
        MEDIAN
        MIN
        MAX
    }
    class JobState {
        CREATED
        RUNNING
        COMPLETED
    }
    class SubmissionOutcome {
        ACCEPTED
        ALREADY_ACCEPTED
    }
    ListParticipantsResponse "1" *-- "0..*" ParticipantInfo : lists
    CreateJobRequest *-- TrainingConfig : submits
    JobStatus *-- TrainingConfig : reports
    JobStatus --> JobState : exposes
    TrainingConfig --> AggregationStrategy : selects
    TrainingTask ..> TrainingConfig : uses step size
    TrainingResult ..> TrainingTask : repeats identity and round
    SubmitTrainingResultResponse --> SubmissionOutcome : acknowledges
```

The schema is the source for field numbers and presence. The diagram shows the main message relationships and omits the zero-valued unspecified enum entries.

| Monolith concept | Representation in the contract |
|---|---|
| `TrainingConfiguration` | `TrainingConfig` retains initial value and step size and adds round count and strategy. |
| `TrainingTask` | `TrainingTask` retains experiment and participant identity, adds the round number, and carries the current starting parameter and step size. Round count and strategy remain coordinator concerns. |
| `TrainingResult` | `TrainingResult` carries the model value, job ID, participant ID, and round. The participant keeps its local samples in its own process. |
| `ExperimentStatus` and `ExperimentState` | `JobStatus` and `JobState` expose a snapshot. The selected ID list supplies the denominator for progress. The status exposes counts and the latest aggregate. |
| Local participant registry | `ParticipantInfo` exposes the configured ID and current stream availability. |
| Monolith's contribution checks | A contribution is identified by `(job_id, round_number, participant_id)`. The round number extends the original one-round identity. |

IDs are nonempty strings. Round numbers and contribution counts are signed 32-bit integers, which map directly to Java's signed integer type and allow straightforward positive-value checks. Counts use zero before Start or before the first contribution of a round. Scalar parameters are `double`. Explicit presence distinguishes a valid zero from an omitted starting parameter, local result, or aggregate. A Create request needs a configuration, a positive round count, an explicitly present finite initial parameter, a finite step size in $(0,1]$, and a recognized strategy other than Unspecified. Field numbers identify fields on the wire and must stay stable after deployment. [Protocol Buffers scalar types and field cardinality](https://protobuf.dev/programming-guides/proto3/)

## Multi-round semantics

Let $w_0$ be the initial parameter, $m_i$ the mean of participant $i$'s local samples, and $\eta$ the step size. In round $r$, each selected participant receives the same current global parameter $w_{r-1}$. Its contribution is

$$
w_{i,r} = (1-\eta)w_{r-1} + \eta m_i .
$$

The coordinator fixes membership when Start succeeds. Each round collects exactly one valid value from each selected participant before applying its aggregation strategy.

| Strategy | Rule |
|---|---|
| Mean | Arithmetic mean of the participant model values, with equal weight per participant. |
| Median | Middle value in sorted order. For an even number of contributions, use the mean of the two middle values. |
| Min | Smallest participant model value. |
| Max | Largest participant model value. |

The aggregate $w_r$ becomes the starting parameter for round $r+1$. The last round's aggregate becomes the final model. The step size applies consistently to all rounds. With a full step, local values reach their means on the first round and subsequent rounds repeat those means. Fractional steps show the effect of feeding back the previous aggregate.

```mermaid
stateDiagram-v2
    [*] --> Created: CreateJob
    Created --> Running: StartTraining fixes membership and opens round 1
    Running --> Running: Last required result in a nonfinal round
    Running --> Completed: Last required result in the final round
```

Created has round 0, no selected participants, and no global aggregate. Running reports the active round and its contribution count. The count resets when a new round opens. Until round 1 completes, the global parameter is absent. Afterward it is the latest completed round's aggregate. Completed reports the final round and its full count. The coordinator commits acceptance, aggregation, and the transition to the next round or completion together. Task delivery can occur after that state update.

For participants whose local means are 10, 20, and 60, with $w_0=0$ and $\eta=0.5$, the hand-calculated expectations are as follows.

| Strategy | Round 1 | Round 2 |
|---|---:|---:|
| Mean | 15 | 22.5 |
| Median | 10 | 15 |
| Min | 5 | 7.5 |
| Max | 30 | 45 |

Median equals Mean with exactly two contributions. The three-participant fixture distinguishes them. The original two-participant fixture remains the monolith comparison with one round and Mean. It yields 20 at step size 1 and 10 at step size 0.5.

## Errors, reconnection, and retries

| Situation | Outcome |
|---|---|
| Missing or malformed ID, invalid config, round number below 1, omitted or nonfinite model value | `INVALID_ARGUMENT`. |
| Unknown job or participant, including a stream opened before CLI registration | `NOT_FOUND`. A worker waiting for registration can reconnect after a delay. |
| Duplicate registration | `ALREADY_EXISTS`. |
| Start outside Created or with fewer than two registrants, or a new result for an inactive round or unselected participant | `FAILED_PRECONDITION`. The client needs a change in job state or input. |
| A valid contribution has the same value as an already accepted contribution for the same key | Successful reply with `ALREADY_ACCEPTED`. Retain the original value and counts even if training advanced or completed. |
| The key already has a different accepted value | `ALREADY_EXISTS`, with the original contribution preserved. |
| Either side loses communication | The worker can reopen the task stream and retry an uncertain submission with the same key and value. Bound waits and retry transient failures with a delay. A caller deadline can expire after the server changes state. |

For a submission, validate its shape and resolve its IDs, then look for an existing accepted contribution before checking whether the round is active. This ordering lets the coordinator acknowledge a late retry of a prior round without counting it in the new round. Accepted values are retained for the in-memory job lifetime, with $O(pR)$ history for $p$ participants and $R$ rounds. When a participant reconnects, redeliver only current-round work that still awaits its result. A missing participant leaves the job Running and visible. A coordinator restart starts a fresh session with distinct job IDs. The CLI should surface an uncertain Create outcome because retrying Create can generate another job. [gRPC status codes](https://grpc.io/docs/guides/status-codes/)

