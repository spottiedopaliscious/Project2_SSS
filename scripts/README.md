# scripts

Scripts to prepare the project, run the final demo and test everything at once.

All the scripts:
- work from **any folder**: they move to the root of the repository themselves;
- work on macOS (with the bash 3.2 installed by default) and on Linux;
- install **nothing on the system**: only in `.venv/` and in the `target/` folders.

On Windows, these bash scripts do not work as written (they call `python3` and `.venv/bin/python`,
which do not exist there): use the Windows commands of the root `README.md` instead.

`demo.sh`, `integration_test.sh` and `test_all.sh` take the `--port` option (50051 by default).
If this port is already in use, they stop with a message, **without starting anything**: they never use
a coordinator they did not start themselves. At the end, and also on Ctrl+C, they stop
the processes they started, and only those: `kill -INT` for the participants, `kill -TERM`
for the coordinator, then `kill -KILL` if a process is still there after 5 s.

| Script | Role | Options |
|--------|------|---------|
| `setup.sh` | Prepares everything after a clone: checks `java` (17+), `mvn` and `python3` (3.10+), creates `.venv`, installs `requirements.txt`, generates the Python code (`gen_python.sh`), then `mvn package` in `monolith/` and `coordinator/`. Can be run again safely. | none |
| `demo.sh` | The assignment's final demo in **a single terminal** (fallback): starts the coordinator and participants 1 `[8, 10, 12]` and 2 `[28, 30, 32]` in the background, then goes through the 9 steps with the CLI and the log lines of each step. Displays "DEMO SUCCEEDED" if the final result is 20.0. | `--port N`, `--pause` (Enter between two steps) |
| `integration_test.sh` | Automatic integration test: a coordinator (`--round-timeout 5`) and two participants, then 5 scenarios (1 round → 20.0; 3 rounds at 0.5 → 17.5; CLI errors; data privacy; failure of a participant → `FAILED`). | `--port N` |
| `test_all.sh` | The 4 unit test suites (`mvn test` in `monolith/` and `coordinator/`, `unittest` in `participant/` and `cli/`), then `integration_test.sh`. Summary at the end. | `--port N` (passed on to the integration test) |
| `gen_python.sh` | Regenerates the Python gRPC code (`generated/`, shared by `participant/` and `cli/`) from `proto/federated.proto`. To run again after each change to the `.proto` (`setup.sh` does it). | none (`PYTHON` variable for another interpreter) |
| `common.sh` | Shared functions (options, port check, starting and stopping the processes, waits with a limit). It is not a program: the other scripts load it. | — |

Exit codes: **0** = success; **1** = failure (missing tool or file, port in use, test or demo
failed); **2** = invalid option; **130** = interrupted with Ctrl+C.

The logs of the started processes go to a temporary folder (`mktemp -d`), whose path is displayed;
they are kept after the end of the script.

## Examples

```bash
scripts/setup.sh                     # once after the clone (then after a change to the code)
scripts/test_all.sh                  # all the tests; the integration test uses port 50051
scripts/test_all.sh --port 50052     # same, on another port (if a coordinator already runs on 50051)
scripts/integration_test.sh          # only the integration test
scripts/demo.sh                      # the demo, in one go
scripts/demo.sh --pause              # the demo, step by step (Enter to continue)
```

### Example: `setup.sh`

```text
[1/5] Checking the tools
  java    : openjdk version "21.0.5" 2024-10-15 LTS
  mvn     : Apache Maven 3.9.9 (8e8579a9e76f7d015ee5ec7bfcdc97d260186937)
  python3 : Python 3.14.3
[2/5] Python environment (.venv)
  .venv already exists: kept.
[3/5] Python dependencies (requirements.txt, in .venv)
  grpcio 1.85.4 ; grpcio-tools 1.85.4 ; protobuf 7.36.2
[4/5] Python gRPC code (generated/)
  ...
[5/5] Java build and tests (mvn package)
  monolith/ ... OK (25 tests, monolith/target/monolith.jar)
  coordinator/ ... OK (34 tests, coordinator/target/coordinator.jar)

Everything is ready.
```

If a tool is missing, the script says what to install (for example `brew install maven` on macOS,
`sudo apt install maven` on Linux) and stops.

### Example: `test_all.sh --port 50052`

```text
Summary
  Result  Tests  Suite
  OK         25  monolith/ (mvn test)
  OK         34  coordinator/ (mvn test)
  OK         10  participant/ (unittest)
  OK         23  cli/ (unittest)
  OK        5/5  integration (scripts/integration_test.sh --port 50052)

All the suites passed.
```

### Example: `integration_test.sh` (excerpt)

```text
Scenario e: failure of participant 2 → job FAILED in less than 15 s, with the reason
    participant 2 (PID 52709): stopped (kill -INT).
    job 3 created and started (1 round(s), learningRate 1.0)
    status: FAILED after about 5 s (limit: 15 s)
    reason: round 1: timeout of 5 s exceeded, no answer from: [2]
  → OK

Summary: 5/5 scenarios passed
```

### Example: `demo.sh` (excerpt)

```text
==================================================================
Step 8/9: Show how the coordinator aggregates the updates
==================================================================

The last result received triggers the aggregation (MeanStrategy): (10 + 30) / 2 = 20.

Log of the coordinator:
    [COORDINATOR] 12:47:12.167 Aggregation (MeanStrategy) of round 1/1 of job 1: 1 -> [10.0], 2 -> [30.0] => global model = [w0 = 20.0].
    [COORDINATOR] 12:47:12.167 Job 1 finished (1 round(s)). Final global model: [w0 = 20.0].
...
Final result: w0 = 20.0

******************************
*      DEMO SUCCEEDED        *
******************************
```

After a change to the coordinator's code or to the `.proto`, run `setup.sh` again: `demo.sh` and
`integration_test.sh` use `coordinator/target/coordinator.jar` and the `generated/` folder
(they display a warning if these are older than the code).
