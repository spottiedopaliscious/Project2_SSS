# Mapping between the Java classes and the Protocol Buffers messages

This document completes the [class diagram](class-diagram.png) (deliverable 2). It shows how
each data structure of the monolith appears in the gRPC contract
[`proto/federated.proto`](../proto/federated.proto) of the distributed version.

On the Java side, the generated messages are grouped in the `FederatedProto` class (package `miniflower.grpc`),
for example `FederatedProto.TrainingTask`. This keeps them apart from the coordinator's business classes
that have the same name (`miniflower.coordinator.TrainingTask`). The conversion between the two is done in a
single place: `coordinator/.../server/ProtoConverter.java`.
On the Python side (participants, CLI), the messages are generated in `generated/federated_pb2.py`.

## 1. Overview

| Java class (diagram) | Protobuf message | Direction | Note |
|---|---|---|---|
| `Model` | `Model` | coordinator ↔ participant | `List<Param>` → `repeated ModelParam params` |
| `Param` / `ModelParam` | `ModelParam` | coordinator ↔ participant | `type` + `value` |
| `TrainingTask` (+ `Task`) | `TrainingTask` | coordinator → participant | no inheritance in protobuf: the fields of `Task` are copied |
| `Node` | `ParticipantInfo` | coordinator → CLI | id and name only, **never** `localData` |
| `Job` | `GetTrainingStatusResponse` | coordinator → CLI | read-only view of a job |
| `Status` | `Status` | coordinator → CLI | `STATUS_` prefix, value 0 = `STATUS_UNSPECIFIED` |
| `TaskType` | `TaskType` | coordinator → participant | `TASK_TYPE_` prefix, value 0 = `TASK_TYPE_UNSPECIFIED` |
| `TaskPoll` (new, phase 2) | `GetTrainingTaskResponse` + `TaskState` | coordinator → participant | answer to the *polling*: `NOT_REGISTERED`, `NO_TASK` or `TASK` |
| `SubmitOutcome` (new, phase 2) | `SubmitTrainingResultResponse` | coordinator → participant | `accepted` + `message` |
| `AggregationStrategy` | — | — | stays in the coordinator, chosen at startup (`--strategy`) |

## 2. Details, class by class

### `Model` and `ModelParam` → `Model` and `ModelParam`

| Java | Protobuf | Protobuf type |
|---|---|---|
| `Model.listOfParam : List<Param>` | `Model.params` | `repeated ModelParam` |
| `ModelParam.type : String` | `ModelParam.type` | `string` |
| `ModelParam.value : float` | `ModelParam.value` | `float` |

The monolith also handles the model as a `float[]` (`TrainingTask.value`, the results of `submitResult`).
Cell `i` of the array matches the parameter at index `i` of `params`. Example: `[20.0]` ↔ `params = [{type: "w0", value: 20.0}]`.
`Param` is a Java interface: protobuf has no interfaces, so only `ModelParam` exists in the contract.

### `TrainingTask` (+ `Task`) → `TrainingTask`

| Java | Protobuf | Protobuf type |
|---|---|---|
| `Task.taskId : int` | `task_id` | `int32` |
| `Task.type : TaskType` | `type` | `TaskType` |
| `TrainingTask.jobId : int` | `job_id` | `int32` |
| `TrainingTask.round : int` | `round` | `int32` |
| `TrainingTask.value : float[]` | `global_model` | `Model` |
| `TrainingTask.learningRate : float` | `learning_rate` | `float` |
| `Task.nodeId : int` | — | stays in the coordinator: the task is handed over to the participant that asks for it |
| `Task.status : Status` | — | stays in the coordinator (internal tracking of the tasks) |

Protobuf has no inheritance: `TrainingTask extends Task` becomes a single message that contains the useful fields of both classes.

### `Node` → `ParticipantInfo` (and `RegisterParticipantRequest`)

| Java | Protobuf | Protobuf type |
|---|---|---|
| `Node.nodeId : int` | `participant_id` | `int32` |
| `Node.name : String` | `name` | `string` |
| `Node.localData : List<Float>` | — | **never sent**: no field of the contract can carry it |
| `Node.coordinator : Coordinator` | — | in-memory reference, not relevant in the distributed version |
| `Node.taskQueue : BlockingQueue<TrainingTask>` | — | stays in the coordinator, polled by `GetTrainingTask` |

In phase 2, the `Node` is split in two: on the coordinator side, a "representative" (id, name, task queue);
on the participant side (Python process), the `Node` class with `localData`, `train()` and `send_result()`.

### `Job` → `GetTrainingStatusResponse`

| Java | Protobuf | Protobuf type |
|---|---|---|
| `Job.jobId : int` | `job_id` | `int32` |
| `Job.status : Status` | `status` | `Status` |
| `Job.currentRound : int` | `current_round` | `int32` |
| `Job.numRounds : int` | `num_rounds` | `int32` |
| `Job.learningRate : float` | `learning_rate` | `float` |
| `Job.participantIds : List<Integer>` | `participant_ids` | `repeated int32` |
| `Job.results : Map<Integer, float[]>` | `results_received` | `int32` (only the number of results received) |
| `Job.globalModel : Model` | `global_model` | `Model` |
| failure reason of the job (phase 2) | `failure_reason` | `string` (empty unless `FAILED`) |
| `Job.tasks : List<TrainingTask>` | — | stays in the coordinator |

`Job` is never sent as is: `GetTrainingStatus` returns a read-only copy of it.
The participants' local models (`results`) never leave the coordinator; the CLI only sees how many there are.

### Enums

| Java `Status` | Protobuf `Status` |
|---|---|
| — | `STATUS_UNSPECIFIED = 0` |
| `PENDING` | `STATUS_PENDING = 1` |
| `IN_PROGRESS` | `STATUS_IN_PROGRESS = 2` |
| `FINISHED` | `STATUS_FINISHED = 3` |
| `STOPPED` | `STATUS_STOPPED = 4` |
| `FAILED` | `STATUS_FAILED = 5` |

| Java `TaskType` | Protobuf `TaskType` |
|---|---|
| — | `TASK_TYPE_UNSPECIFIED = 0` |
| `TRAIN` | `TASK_TYPE_TRAIN = 1` |
| `STOP` | `TASK_TYPE_STOP = 2` |

| Java `TaskPoll.State` (phase 2) | Protobuf `TaskState` |
|---|---|
| — | `TASK_STATE_UNSPECIFIED = 0` |
| `NOT_REGISTERED` | `TASK_STATE_NOT_REGISTERED = 1` |
| `NO_TASK` | `TASK_STATE_NO_TASK = 2` |
| `TASK` | `TASK_STATE_TASK = 3` |

In proto3, a field that is never set is 0. The value 0 is therefore reserved for `*_UNSPECIFIED`: a forgotten field
cannot be mistaken for a real status. `ProtoConverter` refuses these values (`IllegalArgumentException`).
The values are prefixed with the enum's name, because in protobuf the enum values of a same file share the same namespace.

## 3. `Coordinator` methods and RPCs

| Monolith method | RPC (phase 2) | Called by |
|---|---|---|
| `register(node)` | `RegisterParticipant` | CLI |
| `getListOfNodes()` | `ListParticipants` | CLI |
| `createJob(numRounds, learningRate)` | `CreateJob` | CLI |
| `startJob(jobId)` | `StartTraining` | CLI |
| `getJobStatus(jobId)` + `getJob(jobId)` | `GetTrainingStatus` | CLI |
| `dispatchTaskToNode(task)` → `node.receiveTask(task)` | `GetTrainingTask` | participant (every second) |
| `sendResult(result)` → `submitResult(nodeId, jobId, round, result)` | `SubmitTrainingResult` | participant |
| `aggregate(jobId)`, `removeNode(nodeId)` | — | internal to the coordinator |

The main change is the direction of the task hand-over. In the monolith, the coordinator *pushes* the task
(`dispatchTaskToNode` calls `node.receiveTask`). In the distributed version, `dispatchTaskToNode` still puts the task in a queue,
but this queue stays in the coordinator: the participant comes to *pull* it with `GetTrainingTask`.
`submitResult` keeps the same signature: its parameters are exactly the fields of `SubmitTrainingResultRequest`
(`participant_id`, `job_id`, `round`, `local_model`).

The Java exceptions become gRPC error codes in `CoordinatorGrpcService`:

| Java exception | gRPC code | Example |
|---|---|---|
| `register` returns `false` | `ALREADY_EXISTS` | participant id already used |
| `JobNotFoundException` | `NOT_FOUND` | unknown job |
| `IllegalStateException` | `FAILED_PRECONDITION` | starting a job without a participant |
| `IllegalArgumentException` | `INVALID_ARGUMENT` | `num_rounds < 1`, empty name |

## 4. What never goes over the network

- `Node.localData`: the local data stays in the participant's process; this is the principle of federated learning.
- `Job.results` (each participant's local model): only their number is sent to the CLI.
- `Coordinator.lock`, `Coordinator.listOfNodes`, `Job.tasks`, `Node.taskQueue`, `Task.status`: internal state of the coordinator.
- `AggregationStrategy`: chosen when the coordinator starts, never sent.
