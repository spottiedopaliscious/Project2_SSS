# coordinator (Java)

Coordinator Service of the distributed version (phase 2): a **gRPC server** (port 50051 by default)
that implements the `CoordinatorService` service defined in `proto/federated.proto`.

It keeps the registered participants and the jobs in memory. It puts the training tasks in
each participant's queue, hands them over when the participant asks for them (`GetTrainingTask`),
collects the results (`SubmitTrainingResult`) and aggregates the global model.
It never receives the participants' local data: only their id, their name and the
parameters they compute.

## Prerequisites

- Java 17 or newer (`java -version`)
- Maven 3.9.6 or newer (`mvn -v`), required by the plugin that generates the gRPC code

Nothing else to install: Maven downloads `protoc` and the gRPC plugin itself to generate the Java
code from `../proto/federated.proto`.

All the commands below are run from the `coordinator/` folder.

## Build

```bash
mvn package
```

This command generates the gRPC code, compiles, runs the tests and produces **`target/coordinator.jar`**,
a standalone jar that contains all the dependencies (gRPC, protobuf, Netty).
To go faster without the tests: `mvn package -DskipTests`.
To only regenerate the code from the `.proto`: `mvn generate-sources`
(files in `target/generated-sources/protobuf/`, never edited by hand nor committed).

## Run the server

```bash
java -jar target/coordinator.jar
java -jar target/coordinator.jar --port 50051 --strategy median --round-timeout 10
```

| Option | Default value | Role |
|--------|---------------|------|
| `--port` | `50051` | listening port of the gRPC server |
| `--strategy` | `mean` | aggregation strategy: `mean`, `median`, `min` or `max` (a single one, chosen at startup) |
| `--round-timeout` | `30` | maximum delay of a round, in seconds; beyond it, the job becomes `FAILED` |
| `--help` | | displays the help |

The `--option=value` form is also accepted (e.g. `--strategy=median`).

At startup, the server displays its PID, its port, its strategy and its delay per round.
**Ctrl+C** stops it cleanly: the timeout watcher stops, then the server lets the running
calls finish (5 s at most).

Example of logs (demo: A sends back 10, B sends back 30):

```text
[COORDINATOR] 17:10:30.435 Coordinator Service started (PID 37741).
[COORDINATOR] 17:10:30.441 gRPC server listening on port 50051, strategy MeanStrategy, maximum delay per round: 30 s.
[COORDINATOR] 17:10:31.205 Participant 1 (A) registered.
[COORDINATOR] 17:10:31.214 Job 1 started with 2 participant(s): [1, 2].
[COORDINATOR] 17:10:31.217 Task 1 (TRAIN) put in the queue of participant 1 (A): job 1, round 1.
[COORDINATOR] 17:10:31.220 Task 1 (TRAIN) handed over to participant 1 (A) via GetTrainingTask: job 1, round 1, w = [0.0], learningRate = 1.0.
[COORDINATOR] 17:10:31.224 Result received (participant 1 (A), job 1, round 1): [10.0] (1/2).
[COORDINATOR] 17:10:31.227 Result received (participant 2 (B), job 1, round 1): [30.0] (2/2).
[COORDINATOR] 17:10:31.228 Aggregation (MeanStrategy) of round 1/1 of job 1: 1 -> [10.0], 2 -> [30.0] => global model = [w0 = 20.0].
[COORDINATOR] 17:10:31.228 Job 1 finished (1 round(s)). Final global model: [w0 = 20.0].
```

Task requests without an answer ("no task") are not logged: there is one per
second and per participant.

## Run the tests

```bash
mvn test                                    # all the tests (34)
mvn test -Dtest=CoordinatorTest             # a single test class
mvn test -Dtest=CoordinatorGrpcServiceTest
```

| Test class | What it checks |
|------------|----------------|
| `CoordinatorTest` | Without a network: A (10) and B (30) give 20; the 3 states of `getTrainingTask`; ignored results with their reason; 2 rounds at `learningRate = 0.5` (10 then 15); round timeout exceeded → `FAILED` with the reason (test clock: no need to wait 30 s); removal of a participant; errors (including a participant id lower than 1, refused). |
| `CoordinatorGrpcServiceTest` | Real gRPC server and real gRPC client "in memory" (without a network port): the 7 RPCs, the error codes `ALREADY_EXISTS`, `NOT_FOUND`, `FAILED_PRECONDITION`, `INVALID_ARGUMENT`, and the failure reason returned by `GetTrainingStatus`. |
| `ProtoConverterTest` | Conversions `Model` ↔ `FederatedProto.Model`, `Status` ↔ `FederatedProto.Status`, `TaskType` ↔ `FederatedProto.TaskType`. |
| `NodeTest` | The task queue of a participant's representative. |
| `ModelTest`, `AggregationStrategyTest` | The same tests as in the monolith (copied classes). |

## Code organization

```
src/main/java/miniflower/coordinator/
├── Coordinator.java          participants, jobs, task queues, results, aggregation, delay per round
├── Node.java                 representative of a remote participant: id, name, task queue (no data)
├── Job.java                  a federated training (rounds, status, tasks, results, model, failure reason)
├── Task.java, TrainingTask.java, TaskType.java, Status.java
├── TaskPoll.java             answer of getTrainingTask: NOT_REGISTERED, NO_TASK or TASK (+ the task)
├── SubmitOutcome.java        answer of submitResult: accepted or not, with the reason
├── JobNotFoundException.java unknown job (becomes NOT_FOUND in gRPC)
├── model/                    Model, Param, ModelParam (copied from the monolith)
├── strategy/                 AggregationStrategy and the 4 strategies (copied from the monolith)
└── server/
    ├── CoordinatorServer.java       main program: options, gRPC server, watcher, Ctrl+C
    ├── CoordinatorGrpcService.java  gRPC layer: one RPC = one call to the Coordinator (no business logic)
    └── ProtoConverter.java          conversions business objects ↔ FederatedProto messages
```

The business classes are an adapted copy of the monolith's (`../monolith/`), which stays unchanged.
In the code, `FederatedProto.TrainingTask` is the network message and `TrainingTask` the business object.

## How it works

1. The CLI registers a participant (`RegisterParticipant`): the coordinator creates its representative
   (`Node`: id, name, empty queue).
2. `CreateJob` creates a `PENDING` job; `StartTraining` fixes its participants, sets it to `IN_PROGRESS`
   and puts a `TrainingTask` (round 1) in the queue of each one.
3. Each participant calls `GetTrainingTask` every second. When a task is waiting for it, it is handed over
   **in the response** and becomes `IN_PROGRESS`.
4. The participant sends back its local model (`SubmitTrainingResult`). The last expected result triggers
   the aggregation, then the next round or the end of the job (`FINISHED`).
5. A "watcher" checks the duration of the rounds every second: a round that exceeds `--round-timeout`
   sets the job to `FAILED`, with a reason (e.g. "round 1: timeout of 30 s exceeded, no answer
   from: [2]") returned by `GetTrainingStatus`. The tasks of a failed job are no longer handed over.

Several RPCs can arrive at the same time: all the state changes of the `Coordinator` are made
under a `ReentrantLock`.
