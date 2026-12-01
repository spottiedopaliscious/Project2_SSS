# cli (Python)

Management Client of the distributed version (phase 2): a command-line **gRPC client** of the
coordinator. It registers the participants, lists them, creates and starts an experiment
(a "job"), then shows its status and the global result.

**One command = one RPC call**, then the program ends. The only exception: `watch`, which repeats
`GetTrainingStatus` every second until the end of the job.

## Installation

Once, from the **root of the repository** (same installation as `participant/`):

```bash
python3 -m venv .venv                         # creates the project's venv
source .venv/bin/activate                     # activates it (to redo in each terminal)
python -m pip install -r requirements.txt     # grpcio, grpcio-tools, protobuf
scripts/gen_python.sh                         # generates the gRPC code in generated/
```

The CLI uses the generated code of the `generated/` folder, **shared** with the participants: it exists
in a single copy. It must be regenerated with `scripts/gen_python.sh` after each change
to `proto/federated.proto`.

## The commands

From the root of the repository, venv activated, with the coordinator running
(`java -jar coordinator/target/coordinator.jar`):

| Command | RPC called | Role |
|---------|------------|------|
| `register --id N --name NAME` | `RegisterParticipant` | register a participant (id and name only, never its data) |
| `list` | `ListParticipants` | list the registered participants |
| `create-job --rounds N [--learning-rate X]` | `CreateJob` | create a job, which stays `PENDING` until `start`; `--learning-rate` is 1.0 by default |
| `start --job N` | `StartTraining` | start a job with all the registered participants |
| `status --job N` | `GetTrainingStatus` | status, round, participants, results received, global model; final result or failure reason |
| `watch --job N` | `GetTrainingStatus`, every second | display the status at each change, until `FINISHED` or `FAILED` |

Option shared by all the commands: `--coordinator HOST:PORT` (address of the coordinator,
`localhost:50051` by default). It can go before or after the command name:

```bash
python cli/fl_cli.py list --coordinator localhost:50052
python cli/fl_cli.py --coordinator localhost:50052 list
```

`python cli/fl_cli.py --help` (or `python cli/fl_cli.py start --help`) displays the help.

### Output examples

With the coordinator and participants 1 `[8, 10, 12]` and 2 `[28, 30, 32]` running.

**register**

```text
$ python cli/fl_cli.py register --id 1 --name A
Participant registered: id 1, name A.
```

**list**

```text
$ python cli/fl_cli.py list
2 participant(s) registered:
  id | name
  ---+-----
  1  | A
  2  | B
```

If there is nobody: `No participant registered.`

**create-job**

```text
$ python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
Job created: job_id = 1 (1 round(s), learningRate = 1.0, status PENDING).
To start it: python cli/fl_cli.py start --job 1
```

**start**

```text
$ python cli/fl_cli.py start --job 1
Job 1 started: status IN_PROGRESS, 2 participant(s): [1, 2].
To follow the job: python cli/fl_cli.py watch --job 1
```

**status** (finished job)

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

**status** (failed job: participant 3 registered, but its process was never started)

```text
$ python cli/fl_cli.py status --job 3
Job 3
  Status           : FAILED
  Round            : 1 / 1
  learningRate     : 1.0
  Participants     : [1, 2, 3]
  Results received : 2 / 3 for round 1
  Global model     : [w0 = 0.0]
Failure reason: round 1: timeout of 5 s exceeded, no answer from: [3]
```

(The coordinator had been started with `--round-timeout 5`; by default, the delay is 30 s.)

**watch** (3 rounds, learningRate 0.5: the model goes from 10 to 15, then 17.5)

```text
$ python cli/fl_cli.py watch --job 2
Following job 2: GetTrainingStatus every 1 s, one line at each change (Ctrl+C to stop).
[11:33:55] Job 2: IN_PROGRESS, round 2/3, results received 0/2, global model [w0 = 10.0]
[11:33:56] Job 2: IN_PROGRESS, round 3/3, results received 0/2, global model [w0 = 15.0]
[11:33:57] Job 2: FINISHED, round 3/3, results received 2/2, global model [w0 = 17.5]
Final result: w0 = 17.5
```

`watch` only displays a line if something has changed; a very short round may therefore not
appear (here, round 1 ended before the first call). `watch` can be started before `start`,
in another terminal: it displays `PENDING` then follows the job as soon as it starts.

### Errors and exit codes

An error from the coordinator gives a two-line message (the coordinator's message,
then the gRPC code explained), **without a Python traceback**:

```text
$ python cli/fl_cli.py register --id 1 --name A
Error: Id 1 is already used.
(gRPC code ALREADY_EXISTS: this item already exists)

$ python cli/fl_cli.py status --job 42
Error: No job with id 42.
(gRPC code NOT_FOUND: item not found)

$ python cli/fl_cli.py start --job 1
Error: Job 1 cannot be started: its status is FINISHED (it must be PENDING).
(gRPC code FAILED_PRECONDITION: action not possible in the current state)

$ python cli/fl_cli.py create-job --rounds 0
Error: The number of rounds must be at least 1 (received: 0).
(gRPC code INVALID_ARGUMENT: parameter refused by the coordinator)

$ python cli/fl_cli.py list          # coordinator stopped
Error: coordinator unreachable at address localhost:50051. Check that it is running and the value of --coordinator.
(gRPC code UNAVAILABLE: coordinator unavailable)
```

| Exit code | Meaning |
|-----------|---------|
| 0 | command succeeded (even if the job displayed is `FAILED`: the command itself worked) |
| 1 | gRPC error: request refused by the coordinator, or coordinator unreachable |
| 2 | invalid or missing option (e.g. `--rounds abc`): no RPC call is made |
| 130 | interrupted with Ctrl+C |

Each gRPC call waits at most 5 s for the coordinator's answer (beyond it: `DEADLINE_EXCEEDED`).

## Full demo (4 terminals)

One terminal per process, from the root of the repository, venv activated in the Python terminals:

```bash
# T1: the coordinator
java -jar coordinator/target/coordinator.jar --port 50051 --strategy mean

# T2 and T3: the two participants (they wait for their registration)
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32

# T4: the management client
python cli/fl_cli.py register --id 1 --name A
python cli/fl_cli.py register --id 2 --name B
python cli/fl_cli.py list
python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
python cli/fl_cli.py start --job 1
python cli/fl_cli.py status --job 1        # FINISHED, Final result: w0 = 20.0
```

Participant 1 sends back 10, participant 2 sends back 30: (10 + 30) / 2 = **20**.
If `status` still displays `IN_PROGRESS` (the participants check for their task every second),
just run the command again, or use `watch --job 1`.
Ctrl+C in each terminal stops the processes.

## Test

From the root of the repository, venv activated (and code generated with `scripts/gen_python.sh`):

```bash
python -m unittest discover -s cli -v
```

The tests do not use the network: a fake stub plays the role of the coordinator.

| Test class | What it checks |
|------------|----------------|
| `CommandsTest` | Each command calls the right RPC, only once, with the right fields (and the 5 s delay); `--learning-rate` is 1.0 by default; `--coordinator` before or after the command; invalid option → code 2, no call. |
| `StatusDisplayTest` | The display of `status`: `FINISHED` with "Final result: w0 = 20.0", `FAILED` with the reason, `IN_PROGRESS`, `PENDING`, rounding of 32-bit floats (0.1). |
| `WatchTest` | A line only when the status changes, stop at `FINISHED` or `FAILED`, coordinator stopped during the watch. |
| `ErrorTest` | Translation of `ALREADY_EXISTS`, `NOT_FOUND`, `FAILED_PRECONDITION`, `INVALID_ARGUMENT`, `UNAVAILABLE` (and `DEADLINE_EXCEEDED`) into messages, exit code 1, no Python traceback; Ctrl+C → code 130. |

## Code organization

```
cli/
├── fl_cli.py        options and sub-commands (argparse), one function per command, display, errors
└── test_fl_cli.py   unittest tests with a fake stub of the coordinator
```

Each command is a `cmd_<command>(stub, args)` function: it builds the request, calls the
RPC on the `CoordinatorServiceStub` stub, then displays the response. The gRPC errors are handled in a
single place, in `main()`. The messages used are those of the generated code (`generated/`).
