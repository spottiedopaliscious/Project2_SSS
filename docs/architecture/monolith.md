# Stage 2 — Monolithic application design

**Status** · Approved and implemented in Stage 3. Requirements and observable outcomes are in the [Stage 1 analysis](../requirements.md). This design describes local calls and the state they change.

## Architecture diagram

```mermaid
flowchart LR
    User["User"]
    subgraph Process["One application process"]
        Session["Management session"]
        Coordination["Coordinator"]
        Experiment["Experiment state and aggregation"]
        A["Participant A and local data"]
        B["Participant B and local data"]

        Session -->|"Register, create, start, inspect"| Coordination
        Coordination -->|"Own and update"| Experiment
        Session -->|"Deliver task by local call"| A
        Session -->|"Deliver task by local call"| B
        A -->|"Return model contribution"| Session
        B -->|"Return model contribution"| Session
        Session -->|"Record contribution"| Coordination
    end
    User -->|"Enter commands and inspect output"| Session
```

A **logical component** groups responsibilities. A **class** defines the structure and behavior of a kind of object. A **module** organizes related source code. A **service** exposes a capability through an interface. A **process** is a running instance with its own address space. The diagram shows one process and several logical components. Its arrows are local calls and ownership relationships.

The management session accepts user actions and drives local tasks. The coordinator owns the participant registry and experiment records. Each experiment owns its configuration, selected participant IDs, accepted contributions, and global result. A participant owns its local dataset and computes its own scalar contribution. The session passes task and result values between these responsibilities.

## Class diagram

```mermaid
classDiagram
    class ManagementSession {
        do_register()
        do_create()
        do_start()
        do_train()
        do_status()
    }
    class Coordinator {
        _participants
        _experiments
        register_participant()
        participant_for()
        create_experiment()
        start_experiment()
        task_for()
        record_result()
        status_of()
    }
    class Experiment {
        id
        _state
        configuration
        _selected_participants
        _contributions
        _global_parameter
        start()
        accept()
        status()
    }
    class Participant {
        id
        _samples
        train(task)
    }
    class TrainingConfiguration {
        initial_parameter
        step_size
    }
    class TrainingTask {
        experiment_id
        participant_id
        configuration
    }
    class ExperimentStatus {
        experiment_id
        state
        configuration
        received
        expected
        global_parameter
    }
    class TrainingResult {
        experiment_id
        participant_id
        parameter
    }

    ManagementSession "1" --> "1" Coordinator : uses
    ManagementSession ..> Participant : invokes local training
    Coordinator "1" --> "0..*" Participant : registers
    Coordinator "1" *-- "0..*" Experiment : owns
    Experiment "1" *-- "1" TrainingConfiguration : records
    Coordinator ..> TrainingTask : constructs
    TrainingTask --> TrainingConfiguration : carries values
    Participant ..> TrainingResult : produces
    Experiment ..> TrainingResult : validates and records
    Experiment ..> ExperimentStatus : reports
```

| Design element | Purpose |
|---|---|
| Management session | Keeps the interactive workflow inside one process and calls the coordinator and participants. It can execute one task at a time so progress is observable. |
| Coordinator | Finds the experiment and registered participants by ID. It snapshots the participant set at start and delegates experiment-specific state changes to that experiment. |
| Experiment | Enforces its lifecycle and the one-result-per-participant rule. It computes the average when the required set is complete. |
| Participant | Holds its own samples and evaluates a training task using those samples. |
| Configuration, task, and result | Represent values that move between responsibilities. Configuration specifies the local computation. Task and result identify the experiment and participant. |

## Lifecycle and local execution

1. **Register.** The session registers each participant under a distinct ID. Participant inputs are supplied locally.
2. **Create.** The coordinator assigns a new ID and records the validated configuration. The experiment is Created and has no scheduled work.
3. **Start.** The coordinator validates the experiment and snapshots all currently registered participants. The baseline needs at least two registered participants. The experiment enters Running.
4. **Train.** The session obtains a task for one selected participant and invokes its local training. The task carries the experiment's immutable configuration values. The participant returns a result labeled with both IDs.
5. **Collect.** The coordinator looks up the experiment. The experiment accepts at most one result for each selected participant. After the last required result it computes the global parameter and enters Completed.
6. **Inspect.** The session reports the state and contribution count. The global result becomes available on completion.

The phase changes are Created → Running → Completed. Unknown IDs, invalid transitions, submissions from unselected participants, and duplicate results are rejected with no state change. A participant registered after start is eligible for a later experiment. The local session retains its state for the lifetime of the process.

## Training simulation

Let the participant's nonempty local sample set have mean $m_i$. Starting from the shared scalar $w_0$, the participant takes one step of size $\eta$ toward its local mean.

$$
w_i = w_0 + \eta(m_i - w_0), \qquad 0 < \eta \leq 1.
$$

This is one gradient step on the mean squared error divided by two. It makes both configuration fields observable in the computation. Each participant reads only its own data. The experiment averages the returned scalars under the equal sample count assumption in the assignment. The initial fixtures use small finite values. An unequal sample count would require reconsidering the interpretation of an equal-weight average.

For participant samples $[8,12]$ and $[28,32]$, the local means are $10$ and $30$. With $w_0 = 0$ and $\eta = 1$, the expected global value is $20$. At $\eta = 0.5$, the same inputs produce local contributions $5$ and $15$ and a global value of $10$. The Stage 3 command session reproduced both values.

For $p$ participants with $n_i$ samples each, the training and aggregation arithmetic takes $O(\sum_i n_i + p)$ operations. Each sequential task lookup scans the registered order, adding up to $O(p^2)$ membership checks across the round. Experiment storage is $O(p)$ for membership and results, excluding participant datasets. The demo uses two participants and the assignment's worked example uses three.

## Alternatives and limits

- An in-memory management session keeps creation, start, and inspection available as separate actions within one invocation. Durable storage would allow separate invocations to share state and recover after exit, with extra storage and lifecycle decisions. The recommendation for the baseline is an in-memory session.
- A fixed local result would make the expected aggregate easy to verify. The proposed one-step calculation also demonstrates that task configuration and local inputs affect the submitted result.
- Executing all tasks in a single blocking Start action would simplify the interaction. Advancing tasks separately makes the Running state and partial progress observable. The proposal keeps these operations separate within one local session.
- If a selected participant never contributes, the baseline reports incomplete progress. Restart recovery and failure policy will be revisited for the distributed system.

## Validation

- Register distinct participants, create the experiment, and inspect its state before Start.
- Start it and verify that the selected set is fixed even if another participant subsequently registers.
- Submit results in either participant order. Verify partial progress and the same final aggregate.
- Verify that config changes affect results using the two hand-calculated cases.
- Verify rejection of unknown IDs, invalid transitions, invalid configuration, and duplicate or unselected contributions. Check that the existing state and counts are preserved.
- Reuse the fixtures during distributed integration.

Stage 3 ran all ten [tests](../../monolith/test_monolith.py) successfully on Python 3.14.7. The [command session](../../monolith/session.py) reported global value 20 at step size 1 and global value 10 at step size 0.5 for the documented two-participant fixture. The [core implementation](../../monolith/core.py) contains the local coordinator, experiment, participant, and immutable values. The [README](../../README.md) provides the reproduction commands.

The local-call and ownership rationale is grounded in [the course chapter](../lecture-traceability.md). The [decision log](../decisions/001-monolithic-baseline.md) records the approved baseline.

