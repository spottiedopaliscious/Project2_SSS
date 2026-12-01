# Mini Flower: a federated learning framework with gRPC

This project is a small **federated learning** framework, inspired by [Flower](https://flower.ai):
a coordinator spreads the training of a model across several participants. Each participant
trains the model on its own data, which never leaves its machine. The coordinator then aggregates
the local models into a global model. The training is **simulated**: the model is a simple
vector of numbers, which each participant moves towards the mean of its local data.

Example from the assignment: three participants send back 10, 20 and 30, so the global model is
`(10 + 20 + 30) / 3 = 20`.

The project exists in two versions:
1. a Java **monolith**, where everything runs in a single program, with one thread per participant;
2. a **distributed version**, where the coordinator (Java), the participants (Python) and a command-line
   management client (Python) are **independent processes** that communicate through **gRPC**.

| | Phase 1: monolith | Phase 2: distributed |
|---|---|---|
| Folder | `monolith/` | `coordinator/`, `participant/`, `cli/`, `proto/` |
| Processes | a single one (one JVM) | 4 independent processes (coordinator, 2 participants, CLI) |
| Concurrency | one thread per participant | one process per component |
| Communication | in-memory method calls | **gRPC only** (Protocol Buffers) |
| Languages | Java 17 | Java 17 (coordinator) + Python 3 (participants, CLI) |

## Architecture of the distributed version

```mermaid
flowchart LR
    CLI["Management Client (CLI)<br/>Python · cli/fl_cli.py<br/>one command = one RPC call"]

    subgraph COORD["Coordinator Service · Java · gRPC server, port 50051"]
        API["CoordinatorService<br/>7 unary RPCs"]
        CORE["Coordinator<br/>participants, jobs, task queues,<br/>aggregation (mean, median, min, max)"]
        API --> CORE
    end

    subgraph PART1["Participant Service 1 · Python"]
        N1["Node 1<br/>train · send_result"]
        D1[("Local data<br/>[8, 10, 12]<br/>never sent")]
        D1 -.- N1
    end

    subgraph PART2["Participant Service 2 · Python"]
        N2["Node 2<br/>train · send_result"]
        D2[("Local data<br/>[28, 30, 32]<br/>never sent")]
        D2 -.- N2
    end

    CLI -- "RegisterParticipant · ListParticipants<br/>CreateJob · StartTraining · GetTrainingStatus" --> API
    N1 -- "GetTrainingTask (every 1 s)<br/>SubmitTrainingResult (local model)" --> API
    N2 -- "GetTrainingTask (every 1 s)<br/>SubmitTrainingResult (local model)" --> API
```

The arrows always go from a client to the coordinator: it is the **only gRPC server**. The local data
stays in the process of each participant; only identifiers, names and model parameters
(for example `w0 = 10.0`) travel over the network.

The detailed diagrams are in [`docs/`](docs/): [monolithic architecture](docs/architecture-monolith.png),
[distributed architecture](docs/architecture-distributed.png) and [class diagram](docs/class-diagram.png).

## Repository organization

| Folder | Role | Language | Documentation |
|--------|------|----------|---------------|
| `monolith/` | Monolithic version: coordinator, participants (one thread each) and aggregation strategies in a single application. | Java 17 (Maven) | [monolith/README.md](monolith/README.md) |
| `coordinator/` | **Coordinator Service**: gRPC server, registered participants, jobs, task queues, aggregation, delay per round. | Java 17 (Maven, gRPC) | [coordinator/README.md](coordinator/README.md) |
| `participant/` | **Participant Service**: one process per participant; it keeps its data, trains locally and sends back its local model. | Python | [participant/README.md](participant/README.md) |
| `cli/` | **Management Client**: register and list the participants, create and start a job, follow its status. | Python | [cli/README.md](cli/README.md) |
| `proto/` | gRPC contract shared by all the components (`federated.proto`). | Protocol Buffers | [proto/README.md](proto/README.md) |
| `scripts/` | Project setup, demo in a single terminal, integration test, running all the tests. | Bash | [scripts/README.md](scripts/README.md) |
| `docs/` | Deliverables: diagrams, class ↔ protobuf mapping, development workflow. | — | see [Deliverables](#deliverables) |

At the root: `requirements.txt` (Python dependencies). The `.venv/` (Python environment),
`generated/` (Python gRPC code) and `target/` (compiled code, jars) folders are created by the installation and are
not versioned.

## The 7 gRPC operations

All of them are unary (one request, one response), in the `CoordinatorService` service of `proto/federated.proto`.

| RPC | Called by | Role |
|-----|-----------|------|
| `RegisterParticipant` | CLI | Register a participant: its id and its name, never its data. |
| `ListParticipants` | CLI | List the registered participants. |
| `CreateJob` | CLI | Create a job (number of rounds, learningRate), which stays `PENDING` until it is started. |
| `StartTraining` | CLI | Start a job: the coordinator puts a task in the queue of each registered participant. |
| `GetTrainingTask` | Participant, every second | Ask for a task. Answer: `NOT_REGISTERED`, `NO_TASK`, or the task (job, round, global model, learningRate). |
| `SubmitTrainingResult` | Participant | Send back the local model computed for a round. The last expected result triggers the aggregation. |
| `GetTrainingStatus` | CLI | Read the status of a job: current round, results received, global model (the final result), failure reason. |

The correspondence between the Java classes and the protobuf messages is detailed in
[`docs/protobuf-mapping.md`](docs/protobuf-mapping.md).

## Prerequisites

- **Java 17** or newer (a JDK);
- **Maven 3.9.6** or newer (version required by the plugin that generates the Java gRPC code);
- **Python 3.10** or newer, with the `venv` module (version required by `grpcio` 1.85.4,
  `grpcio-tools` 1.85.4 and `protobuf` 7.36.2);
- an Internet connection the first time, to download the Maven and Python dependencies.

Nothing is installed on the system: the Python packages go to `.venv/`, and Maven downloads
the `protoc` compiler itself.

## Run the project on Linux and macOS

### Installation

From the root of the repository:

```bash
scripts/setup.sh
```

The script checks the tools, then does the equivalent of these commands, which can also be run by hand:

```bash
python3 -m venv .venv                                 # project's Python environment
.venv/bin/python -m pip install -r requirements.txt   # grpcio, grpcio-tools, protobuf
scripts/gen_python.sh                                 # Python gRPC code in generated/
(cd monolith && mvn package)                          # tests + monolith/target/monolith.jar
(cd coordinator && mvn package)                       # tests + coordinator/target/coordinator.jar
```

Then, in each terminal where a Python program is run: `source .venv/bin/activate`.

### Monolithic version

```bash
java -jar monolith/target/monolith.jar --demo                    # the assignment's scenario
java -jar monolith/target/monolith.jar --demo --strategy=median  # other strategy (mean, median, min, max)
java -jar monolith/target/monolith.jar                           # console menu
```

The `--demo` mode registers three participants with the data `[8, 10, 12]`, `[18, 20, 22]` and `[28, 30, 32]`.
They send back 10, 20 and 30, and the coordinator computes (10 + 20 + 30) / 3 = **20**. The menu lets you
register a participant, list the participants, create, start and follow a job; `0` quits.

### Demo of the distributed version (4 terminals)

One terminal per process, from the root of the repository. The venv must be activated in terminals 2, 3 and 4.

```bash
# Terminal 1: the coordinator
java -jar coordinator/target/coordinator.jar --port 50051 --strategy mean

# Terminal 2 and terminal 3: two independent participants
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32

# Terminal 4: the management client
python cli/fl_cli.py register --id 1 --name A
python cli/fl_cli.py register --id 2 --name B
python cli/fl_cli.py list
python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
python cli/fl_cli.py start --job 1
python cli/fl_cli.py status --job 1        # FINISHED, "Final result: w0 = 20.0"
```

If `status` still displays `IN_PROGRESS`, just run it again a second later, or use
`python cli/fl_cli.py watch --job 1`. Ctrl+C stops each process.

Variant with 3 rounds, followed live: `create-job --rounds 3 --learning-rate 0.5`, then `start` and `watch`;
the model goes from 10 to 15, then 17.5.

If port 50051 is already in use, start the coordinator with `--port 50052` and add
`--coordinator localhost:50052` to the participants' and the CLI's commands.

**Fallback, in a single terminal:** `scripts/demo.sh` starts the coordinator and the
two participants itself, then goes through the 9 steps of the demo, with the log lines of each step.
It displays "DEMO SUCCEEDED" if the final result is 20.0. Options: `--pause` (Enter between two steps)
and `--port N`.

## Run the project on Windows (Command Prompt, cmd)

The scripts of `scripts/` are written in bash for Linux and macOS: on Windows they do not work as written
(they call `python3` and `.venv/bin/python`, which do not exist there). The commands below do the same
in the Command Prompt (cmd), without bash. They are all run from the root of the repository.
The `REM` lines are comments.

### Prerequisites

- Java 17 or newer (`java -version`)
- Maven 3.9.6 or newer (`mvn -v`), for example with `scoop install maven`
- Python 3.10 or newer (`python --version`)

If `mvn -v` displays a Java version lower than 17, tell Maven which JDK to use for the session
(adapt the path to your installation):

```bat
set JAVA_HOME=C:\Program Files\Java\jdk-21
```

### Setup (once)

```bat
REM 1. Python environment and gRPC dependencies
python -m venv .venv
.venv\Scripts\python.exe -m pip install -r requirements.txt

REM 2. Python gRPC code generated from proto\federated.proto
if not exist generated mkdir generated
.venv\Scripts\python.exe -m grpc_tools.protoc -I proto --python_out=generated --pyi_out=generated --grpc_python_out=generated proto\federated.proto

REM 3. Java build and tests: produces monolith\target\monolith.jar and coordinator\target\coordinator.jar
mvn -f monolith\pom.xml package
mvn -f coordinator\pom.xml package
```

### Monolith (phase 1)

```bat
java -jar monolith\target\monolith.jar --demo
```

### Distributed demo (phase 2): 4 terminals

Open 4 cmd windows at the root of the repository. In each one, `chcp 65001` displays the special
characters (→, ×) correctly.

```bat
REM Terminal 1: the coordinator (Java gRPC server, port 50051)
java -Dstdout.encoding=UTF-8 -jar coordinator\target\coordinator.jar --port 50051 --strategy mean

REM Terminal 2: participant 1 (Python), local data 8 10 12
.venv\Scripts\python.exe participant\participant.py --id 1 --data 8 10 12

REM Terminal 3: participant 2 (Python), local data 28 30 32
.venv\Scripts\python.exe participant\participant.py --id 2 --data 28 30 32

REM Terminal 4: the management client (Python CLI)
.venv\Scripts\python.exe cli\fl_cli.py register --id 1 --name A
.venv\Scripts\python.exe cli\fl_cli.py register --id 2 --name B
.venv\Scripts\python.exe cli\fl_cli.py list
.venv\Scripts\python.exe cli\fl_cli.py create-job --rounds 1 --learning-rate 1.0
.venv\Scripts\python.exe cli\fl_cli.py start --job 1
.venv\Scripts\python.exe cli\fl_cli.py status --job 1
```

Ctrl+C in each terminal stops the processes.

### Tests

```bat
REM Java: monolith and coordinator
mvn -f monolith\pom.xml test
mvn -f coordinator\pom.xml test

REM Python: participant and CLI
.venv\Scripts\python.exe -m unittest discover -s participant
.venv\Scripts\python.exe -m unittest discover -s cli
```

## Expected demo output

Participant 1 computes 10 (mean of 8, 10, 12), participant 2 computes 30, and the coordinator aggregates
(10 + 30) / 2 = **20**. Each process prints its own PID when it starts: they are independent processes.

**Terminal 1, coordinator:**

```text
[COORDINATOR] 12:11:45.742 Coordinator Service started (PID 31580).
[COORDINATOR] 12:11:45.752 gRPC server listening on port 50051, strategy MeanStrategy, maximum delay per round: 30 s.
[COORDINATOR] 12:11:51.810 Participant 1 (A) registered.
[COORDINATOR] 12:11:52.203 Participant 2 (B) registered.
[COORDINATOR] 12:11:52.985 Job 1 created: 1 round(s), learningRate = 1.0, initial model = [w0 = 0.0].
[COORDINATOR] 12:11:53.379 Job 1 started with 2 participant(s): [1, 2].
[COORDINATOR] 12:11:53.390 Task 1 (TRAIN) put in the queue of participant 1 (A): job 1, round 1.
[COORDINATOR] 12:11:53.399 Task 2 (TRAIN) put in the queue of participant 2 (B): job 1, round 1.
[COORDINATOR] 12:11:53.940 Task 2 (TRAIN) handed over to participant 2 (B) via GetTrainingTask: job 1, round 1, w = [0.0], learningRate = 1.0.
[COORDINATOR] 12:11:53.941 Task 1 (TRAIN) handed over to participant 1 (A) via GetTrainingTask: job 1, round 1, w = [0.0], learningRate = 1.0.
[COORDINATOR] 12:11:53.959 Result received (participant 1 (A), job 1, round 1): [10.0] (1/2).
[COORDINATOR] 12:11:53.964 Result received (participant 2 (B), job 1, round 1): [30.0] (2/2).
[COORDINATOR] 12:11:53.971 Aggregation (MeanStrategy) of round 1/1 of job 1: 1 -> [10.0], 2 -> [30.0] => global model = [w0 = 20.0].
[COORDINATOR] 12:11:53.971 Job 1 finished (1 round(s)). Final global model: [w0 = 20.0].
```

**Terminal 2, participant 1** (participant 2 is the same, with 30):

```text
[PARTICIPANT 1] 12:11:49.693 Participant Service started (PID 28020).
[PARTICIPANT 1] 12:11:49.718 Local data (kept in this process, never sent): [8.0, 10.0, 12.0]
[PARTICIPANT 1] 12:11:49.916 Response NOT_REGISTERED: waiting for registration (id 1 must be registered with the CLI).
[PARTICIPANT 1] 12:11:51.926 Response NO_TASK: registered, waiting for a task.
[PARTICIPANT 1] 12:11:53.947 Task received from the coordinator: job 1, round 1, w = [0.0], learningRate = 1.0
[PARTICIPANT 1] 12:11:53.948 Local training: mean = 10.0 → w_local = [10.0]
[PARTICIPANT 1] 12:11:53.966 Result sent to the coordinator: job 1, round 1, w_local = [10.0]
[PARTICIPANT 1] 12:11:53.975 Coordinator's response: accepted = true, message = "result 1/2 received for round 1"
```

**Terminal 4, CLI:**

```text
$ python cli/fl_cli.py status --job 1
Job 1
  Status           : FINISHED
  Round            : 1 / 1
  learningRate     : 1.0
  Participants     : [1, 2]
  Results received : 2 / 2 for round 1
  Global model     : [w0 = 20.0]
Final result: w0 = 20.0
```

## Tests

```bash
scripts/test_all.sh                 # the 4 unit suites, then the integration test (port 50051)
scripts/test_all.sh --port 50052    # if port 50051 is already in use
```

Each suite can also be run on its own:

| Suite | Command | Tests |
|-------|---------|-------|
| Monolith | `cd monolith && mvn test` | 25 |
| Coordinator | `cd coordinator && mvn test` | 34 |
| Participant | `python -m unittest discover -s participant -v` (root of the repository, venv activated) | 10 |
| CLI | `python -m unittest discover -s cli -v` (root of the repository, venv activated) | 23 |
| Integration | `scripts/integration_test.sh --port 50052` (real processes) | 5 scenarios |

The integration test starts a coordinator and two participants, then checks:
- the result 20.0 with 1 round;
- the result 17.5 with 3 rounds at learningRate 0.5;
- the CLI errors;
- the absence of the local data from the coordinator's log;
- the switch to `FAILED` when a participant fails.

## Main design choices

- **The participants fetch their tasks.** They are gRPC clients, as the assignment asks,
  and call `GetTrainingTask` every second. The coordinator puts each task in a queue
  specific to each participant. The task therefore does leave the coordinator, **in the response** to
  `GetTrainingTask`.
- **Rounds driven by the results.** The last expected result triggers the aggregation, then the
  next round, or the end of the job.
- **A maximum delay per round** (`--round-timeout`, 30 s by default). A participant that does not answer
  (process stopped, failure) sets the job to `FAILED`, with a readable reason
  ("no answer from: [2]") returned by `GetTrainingStatus`.
- **Several aggregation strategies** (Strategy pattern): mean (by default), median, minimum,
  maximum, chosen when the coordinator starts (`--strategy`).
- **The local data is never sent.** No message of the contract has a field for it, the
  coordinator never displays it, and tests check it.
- **Simulated training**: for each parameter w of the global model,
  `w_local = w + learningRate × (mean of the local data − w)`.
- **Errors**: standard gRPC status codes (`ALREADY_EXISTS`, `NOT_FOUND`, `FAILED_PRECONDITION`,
  `INVALID_ARGUMENT`), which the CLI translates into readable messages.

## Deliverables

| Deliverable | Location |
|---|---|
| 1. Monolithic and distributed architecture | [`docs/architecture-monolith.png`](docs/architecture-monolith.png), [`docs/architecture-distributed.png`](docs/architecture-distributed.png) |
| 2. Class diagram and correspondence with Protocol Buffers | [`docs/class-diagram.png`](docs/class-diagram.png), [`docs/protobuf-mapping.md`](docs/protobuf-mapping.md) |
| 3. gRPC contract | [`proto/federated.proto`](proto/federated.proto) |
| 4. AI prompts | [`docs/ai-prompts.md`](docs/ai-prompts.md) |
| 5. Development workflow | [`docs/workflow.md`](docs/workflow.md) |
| 6. Source code and instructions | the folders above and this README |
| 7. Demo | sections "Demo of the distributed version", "Run the project on Windows" and "Expected demo output" |
