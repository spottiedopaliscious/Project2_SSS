# participant (Python)

Participant Service of the distributed version (phase 2). Each participant is an **independent
process** and a **gRPC client** of the coordinator:

1. it keeps its **local data** in its process (it is **never sent**);
2. it asks the coordinator for a task every second (`GetTrainingTask`);
3. when a task arrives, it trains the received model locally;
4. it sends back its **local model** to the coordinator (`SubmitTrainingResult`).

The messages sent only contain the participant's id, the job, the round and the model
parameters (e.g. `[w0 = 10.0]`).

## Installation

Once, from the **root of the repository**:

```bash
python3 -m venv .venv                         # creates the project's venv
source .venv/bin/activate                     # activates it (to redo in each terminal)
python -m pip install -r requirements.txt     # grpcio, grpcio-tools, protobuf
scripts/gen_python.sh                         # generates the gRPC code in generated/
```

`scripts/gen_python.sh` creates `generated/federated_pb2.py` (messages), `generated/federated_pb2_grpc.py`
(coordinator stub) and `generated/federated_pb2.pyi` from `proto/federated.proto`.
This `generated/` folder is **shared** by the participants and by the management client (`cli/`):
the code exists in a single copy. It is not versioned: it is regenerated after each
change to the `.proto`.

## Run a participant

From the root of the repository, venv activated:

```bash
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32 --coordinator localhost:50051 --poll-interval 1
```

| Option | Default value | Role |
|--------|---------------|------|
| `--id` | (required) | identifier of the participant; it is the same id that is registered with the CLI |
| `--data` | (required) | local data, a list of numbers; it stays in this process |
| `--coordinator` | `localhost:50051` | address of the coordinator |
| `--poll-interval` | `1` | seconds between two calls to `GetTrainingTask` |

**Ctrl+C** stops the participant cleanly.

### What the loop does

At each call of `GetTrainingTask`, the coordinator answers with a state:

| Response | What the participant does |
|----------|---------------------------|
| `NOT_REGISTERED` | Displays "waiting for registration", then tries again. |
| `NO_TASK` | Displays "registered, waiting for a task", then tries again. |
| `TASK` + `TRAIN` | Trains locally, sends the result (`SubmitTrainingResult`), displays the coordinator's response (`accepted` and `message`). |
| `TASK` + `STOP` | Stops. |
| gRPC error (e.g. `UNAVAILABLE`, coordinator stopped) | Displays the error, then tries again without stopping. |

Each state message is displayed **only once**, when the state changes: not one line per second.
If sending a result fails, the participant displays it and goes on; the coordinator, which did not receive
this result, will set the job to `FAILED` after its delay per round.

**Local training (simulated)**, for each parameter `w` of the received global model:
`w_local = w + learningRate × (mean(local data) − w)`.
With `learningRate = 1`, the participant sends back the mean of its data: 10 for `[8, 10, 12]`.

### Example of logs

The local data is only displayed in the participant's terminal.

```text
[PARTICIPANT 1] 11:59:59.815 Participant Service started (PID 56593).
[PARTICIPANT 1] 11:59:59.815 Coordinator: localhost:50051, calling GetTrainingTask every 1.0 s.
[PARTICIPANT 1] 11:59:59.816 Local data (kept in this process, never sent): [8.0, 10.0, 12.0]
[PARTICIPANT 1] 11:59:59.820 Response NOT_REGISTERED: waiting for registration (id 1 must be registered with the CLI).
[PARTICIPANT 1] 12:00:03.830 Response NO_TASK: registered, waiting for a task.
[PARTICIPANT 1] 12:00:08.824 Task received from the coordinator: job 1, round 1, w = [0.0], learningRate = 1.0
[PARTICIPANT 1] 12:00:08.824 Local training: mean = 10.0 → w_local = [10.0]
[PARTICIPANT 1] 12:00:08.829 Result sent to the coordinator: job 1, round 1, w_local = [10.0]
[PARTICIPANT 1] 12:00:08.829 Coordinator's response: accepted = true, message = "result 1/2 received for round 1"
[PARTICIPANT 1] 12:00:12.072 Shutdown requested (Ctrl+C): stopping the participant.
```

## Test

### Unit tests

From the root of the repository, venv activated (and code generated with `scripts/gen_python.sh`):

```bash
python -m unittest discover -s participant -v
```

The tests do not use the network: a fake stub plays the role of the coordinator.

| Test class | What it checks |
|------------|----------------|
| `TrainTest` | The formula of `train()`: 10 for `[8, 10, 12]` with `learningRate = 1`; 5 with `learningRate = 0.5` from `w = 0`; each parameter of the model is trained. |
| `RunLoopTest` | The loop facing the `NOT_REGISTERED`, `NO_TASK`, `TASK` states (`TRAIN` then `STOP`): each message displayed only once, content of the result sent, order of the messages, unreachable coordinator, several rounds. |
| `PrivacyTest` | No message sent contains the local data (neither in the fields nor in the bytes sent); no public access to the data. |

### Try it with the real coordinator

One terminal per process, from the root of the repository, venv activated. The registration and the job
are done with the management client (see `cli/README.md`):

```bash
# Terminal 1: the coordinator
java -jar coordinator/target/coordinator.jar

# Terminal 2 and terminal 3: the two participants
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32

# Terminal 4: register the participants, create and start a job, read the result
python cli/fl_cli.py register --id 1 --name A
python cli/fl_cli.py register --id 2 --name B
python cli/fl_cli.py create-job --rounds 1
python cli/fl_cli.py start --job 1
python cli/fl_cli.py status --job 1        # FINISHED, Final result: w0 = 20.0
```

Participant 1 sends back 10, participant 2 sends back 30: (10 + 30) / 2 = **20**.
Ctrl+C in each terminal stops the processes.

## Code organization

```
participant/
├── participant.py        options (--id, --data, --coordinator, --poll-interval), Node class, main()
└── test_participant.py   unittest tests with a fake stub of the coordinator
```

The `Node` class follows the diagram in `snake_case`: `node_id`, `local_data` (private), `get_id()`,
`run()`, `train(task)`, `send_result(result)`, plus `current_task` (the current task). Its
`coordinator` attribute is the coordinator's gRPC stub. The messages used (`TrainingTask`, `Model`…) are
those of the generated code: the participant does not need any other class.
