# monolith (Java)

Monolithic version (phase 1) of the mini federated learning framework.
The coordinator, the participants and the aggregation strategies run
in a single Java application; each participant runs in its own thread.

## Prerequisites

- Java 17 or newer (`java -version`)
- Maven 3.9 or newer (`mvn -v`)

All the commands below are run from the `monolith/` folder.

## Build

```bash
mvn package
```

This command compiles the code, runs the tests and produces `target/monolith.jar`.
To build without running the tests: `mvn package -DskipTests`.

## Run the demo

```bash
java -jar target/monolith.jar --demo
```

Scenario played: three participants A, B and C, with the local data
`[8, 10, 12]`, `[18, 20, 22]` and `[28, 30, 32]`. With 1 round and `learningRate = 1`,
they send back 10, 20 and 30; the coordinator computes the mean `(10 + 20 + 30) / 3 = 20`.
The logs show each step: registration, job creation, tasks sent,
local training, results received, aggregation and final result.

Choose another aggregation strategy (mean by default):

```bash
java -jar target/monolith.jar --demo --strategy=median   # or min, max, mean
```

## Run the console menu

```bash
java -jar target/monolith.jar
```

The menu lets you:

1. register a participant (id, name, local data separated by spaces, e.g. `8 10 12`);
2. list the participants (id and name; the local data stays in each participant);
3. create a job (number of rounds, learningRate; Enter = default values 1 and 1.0);
4. start a job;
5. show the status of a job (status, current round, participants, global model).

`0` (or Ctrl+D) quits the program and cleanly stops the participants' threads.
The `--strategy=...` option also works with the menu.

## Run the tests

```bash
mvn test                          # all the tests
mvn test -Dtest=CoordinatorTest   # a single test class
```

Tests provided:

- `AggregationStrategyTest`: each strategy (mean, median, min, max) and the error cases;
- `ModelTest`: `Model` ↔ `float[]` conversion (parameters `w0`, `w1`, ...);
- `NodeTest`: simulated local training;
- `CoordinatorTest`: scenario 10 / 20 / 30 → 20, several rounds (`learningRate = 0.5`:
  10 after round 1, then 15 after round 2), registration, start and result rules.

## Code organization

```
src/main/java/miniflower/monolith/
├── MonolithApp.java        entry point: --demo and console menu
├── Coordinator.java        participants, jobs, task distribution, results, aggregation
├── Node.java               participant: task queue, local training, sending the result
├── Job.java                a federated training (rounds, status, tasks, results, global model)
├── Task.java               generic task (id, participant, type, status)
├── TrainingTask.java       training task (job, round, model parameters, learningRate)
├── TaskType.java           TRAIN, STOP
├── Status.java             PENDING, IN_PROGRESS, FINISHED, STOPPED, FAILED
├── model/                  Model, Param, ModelParam
└── strategy/               AggregationStrategy, MeanStrategy, MedianStrategy, MinStrategy, MaxStrategy
```

## How it works

1. Each participant (`Node`) is registered with the `Coordinator`, then started in its own thread.
2. `createJob` creates a `PENDING` job with the initial model `[w0 = 0.0]`.
3. `startJob` fixes the list of participants of the job, sets the job to `IN_PROGRESS`
   and sends a `TrainingTask` (round 1) to each participant with `dispatchTaskToNode`.
4. Each participant takes its task from its queue, computes
   `w_local = w + learningRate × (mean(local data) − w)` and sends back the result (`submitResult`).
5. When all the results of the round have arrived, the coordinator aggregates (`aggregate`),
   then sends the next round, or finishes the job (`FINISHED`) after the last round.
6. On exit, a `STOP` task stops each participant thread.

Principle of federated learning: the coordinator never reads, displays or uses a
participant's local data. It only receives the parameters computed by each one;
only the participant displays its own data, in its `[Participant …]` logs.

All the coordinator's state changes are made under a `ReentrantLock`.
If a participant is removed during a running job, that job becomes `FAILED`.
