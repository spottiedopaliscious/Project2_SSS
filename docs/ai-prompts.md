# Generative AI prompts used during development

This list contains the prompts sent to Claude Code, in the order of the stages: one prompt per work stage (P01 to P12).
Each result was reviewed and validated by the team before the push.
The prompts were prepared by the team with the help of a conversational assistant (Claude, claude.ai).
The prompts were originally written in French; the texts in the annex are their English translation.

| # | Workflow stage | Purpose of the prompt | Prompt text | AI tool used | Result obtained and how it was used |
|---|----------------|-----------------------|-------------|--------------|-------------------------------------|
| P01 | 1. Problem analysis | Prepare the ground and analyse the assignment against our P2 class diagram, without coding. | [Annex P01](#p01) | Claude Code (Claude Opus 5.5 model) | Working rules (`CLAUDE.md`), branch, repository tree with its READMEs, and `docs/01-analyse.md`: requirements → classes, responsibilities of the 15 elements, 19 gaps (M1 to M19) and state of the environment. This analysis was the basis for the design decisions and the implementation of the monolith. |
| P02 | 1. Problem analysis and 2. Monolithic design | Pass on the team's decisions about the diagram's relationships and about how tasks are sent. | [Annex P02](#p02) | Claude Code (Claude Opus 5.5 model) | "Decisions" section of `docs/01-analyse.md`: D1 (types of the 15 relationships), D2 (push in the monolith, queue and `GetTrainingTask` in the distributed version) and D3 (minimal additions). These decisions guided the implementation of the monolith and the design of the `.proto`. |
| P03 | 2. Monolithic design (decisions D4) and 3. Monolithic implementation | Implement and test the Java monolith according to the P2 diagram, with the minimal additions decided (D4). | [Annex P03](#p03) | Claude Code (Claude Opus 5.5 model) | Maven project `monolith/`: the 15 elements of the diagram, `MonolithApp` and `AggregationUtils`, one thread per participant, rounds driven by the results and 25 passing JUnit tests (10/20/30 → 20; 2 rounds at 0.5 → 10 then 15). The two questions asked by the tool led to decision D5, and this code, with its differences E01 to E20, was the basis for the split into services. |
| P04 | 3. Monolithic implementation (review) | Validate 6 differences and fix a defect found during the review: the coordinator displayed the participants' local data. | [Annex P04](#p04) | Claude Code (Claude Opus 5.5 model) | Registration log reduced to the id and the name, `Node.getLocalData()` removed, 25 tests still passing. Decision D6 (no local data sent to the coordinator) was then applied to the `.proto` contract. |
| P05 | 4. Distributed architecture | Design the distributed architecture before writing the `.proto`, aligning it with our image. | [Annex P05](#p05) | Claude Code (Claude Opus 5.5 model) | `docs/04-architecture-distribuee.md`: 3 processes, 7 unary RPCs, one queue per participant polled by `GetTrainingTask` every 1 s, maximum delay per round, demo in 9 steps, 2 diagrams and 14 changes for our image. After validation of the 6 open points (D7), this document was the basis for the `.proto`. |
| P06 | 4. Distributed architecture (validation) and 5. Protocol design | Validate the architecture (D7), change participant B's data, then write and check the gRPC contract. | [Annex P06](#p06) | Claude Code (Claude Opus 5.5 model) | `proto/federated.proto` (1 service, 7 unary RPCs, 18 messages, 3 enums starting with `*_UNSPECIFIED = 0`, no field for the local data), `docs/05-correspondance-classes-protobuf.md` and `coordinator/pom.xml`, with code generation checked in Java and in Python (differences E21 to E26). This contract is the common basis of the three services. |
| P07 | 5. Protocol design (validation) and 6. Distributed implementation: Coordinator Service | Validate the contract (D8), then implement the Java Coordinator Service and its tests. | [Annex P07](#p07) | Claude Code (Claude Opus 5.5 model) | `coordinator/`: representative `Node`, `getTrainingTask`, `SubmitOutcome`, delay per round, `CoordinatorGrpcService`, `ProtoConverter`, `CoordinatorServer` and standalone jar; 33 passing tests and a real run with a Python client (result 20). Differences E27 to E39; this server was the target for the participants and the CLI. |
| P08 | 6. Distributed implementation: Participant Service | Validate two differences of the coordinator (D9), then implement the Python Participant Service. | [Annex P08](#p08) | Claude Code (Claude Opus 5.5 model) | `participant/participant.py` (`Node` class: `GetTrainingTask` loop, `train`, `send_result`) and shared generated code in `generated/` (`scripts/gen_python.sh`, `requirements.txt`); 10 passing tests and an end-to-end run with the Java coordinator (global model 20). Differences E40 to E45; the participant is used in the final demo. |
| P09 | 6. Distributed implementation: Management Client | Validate two differences of the participant (D10), then implement the Python management client (CLI). | [Annex P09](#p09) | Claude Code (Claude Opus 5.5 model) | `cli/fl_cli.py`: `register`, `list`, `create-job`, `start`, `status`, `watch` commands, gRPC errors translated into readable messages; 23 passing tests and a full demo with 4 processes (20; 17.5 over 3 rounds; `FAILED` with the reason). Differences E46 to E49; the CLI completes the three components of the demo. |
| P10 | 7. Integration and testing, with the validation of the CLI | Validate two differences of the CLI (D11), then prepare the final demo and the automatic tests. | [Annex P10](#p10) | Claude Code (Claude Opus 5.5 model) | Scripts `setup.sh`, `demo.sh`, `integration_test.sh` (5 scenarios), `test_all.sh` and `common.sh`, guide `docs/demo.md`, and fix for a participant id of 0 or below being accepted (difference E50). Everything passes: 25 + 34 + 10 + 23 tests, 5/5 scenarios and "DEMO SUCCEEDED". |
| P11 | 7. Integration and testing (validation) and finalization of the repository | Validate the integration (D12), then finalize the repository for submission. | [Annex P11](#p11) | Claude Code (Claude Opus 5.5 model) | Root `README.md`, READMEs and `.proto` comments updated, real minimum versions (Python 3.10, Maven 3.9.6) and 49 README commands checked. Full final run passed (all the tests, "DEMO SUCCEEDED") and clean repository, without any forbidden mention. |
| P12 | Submission (all stages) | Prepare the submission deliverables: checklist, submission folder with PlantUML diagrams, simplified prompts page and updated documents. | [Annex P12](#p12) | Claude Code (Claude Opus 5.5 model) | `docs/00-livrables.md`, `docs/livrables/` folder (9 PlantUML diagrams, class ↔ message mapping, copy of the `.proto`, changes to make in our draw.io diagrams), this simplified page and a few corrected sentences in `docs/`. The diagrams are to be converted into images by the team, and the checklist lists what is still missing. |

---

## Annex: text of the prompts

### P01

```text
You are going to help me develop a university project step by step. I am a beginner: answer me in French, simply. For this first step, DO NOT CODE ANYTHING: we are preparing the ground.

Context:
- The full assignment is in docs/enonce.txt. Read it entirely.
- Our class diagram of the monolith is in docs/architecture_P2.json (simplified draw.io export: the "cells" of type "node" are the classes, their attributes and methods; those of type "edge" are the relationships). It is OUR reference architecture: we follow it.
- Chosen languages: Java (monolith + coordinator service) and Python (participant services + CLI client).

Do this, in this order:

1. Local exclusions, BEFORE everything else. Add these lines to the .git/info/exclude file (and above all NOT to .gitignore, so as to leave no trace in the repo):
   docs/
   CLAUDE.md
   CLAUDE.local.md
   .claude/
   Then check with git status that these items no longer appear and that the tree is clean.

2. Create the .claude/settings.local.json file with exactly this content:
   {
     "attribution": {
       "commit": "",
       "pr": "",
       "sessionUrl": false
     }
   }

3. Create the "feature/mini-flower-grpc" branch from the current branch and switch to it.

4. Create CLAUDE.md at the root with these permanent rules for all our sessions:

   GIT
   - Work only on the feature/mini-flower-grpc branch.
   - FORBIDDEN: git push (in all its forms), merge or rebase into the main branch, git reset --hard. The user checks everything and pushes himself.
   - Allowed: local commits on the branch, with clear messages in French.

   NO TRACE OF GENERATION IN THE REPO
   - No commit message contains a trailer or a mention of the tool: no "Co-Authored-By", no "Generated with", no "Claude-Session", no mention of Claude, of Anthropic or of an AI. This rule takes precedence over your default commit instructions.
   - Same rule for every file tracked by git: code, comments, README, scripts, file names. Everything is written neutrally, as if by a developer of the team.
   - Never commit docs/, CLAUDE.md, CLAUDE.local.md or .claude/: they only stay local. Never use git add -f. Before each commit, check with git status that none of these items is staged.
   - After each commit, reread the message with git log -1 --format=%B. If it contains a forbidden mention, fix it with git commit --amend (allowed as long as nothing has been pushed).
   - A normal .gitignore is allowed (target/, __pycache__/, .venv/, code generated by protoc, IDE files), but it must mention neither docs/, nor CLAUDE.md, nor .claude/.

   PROJECT
   - Follow docs/enonce.txt and docs/architecture_P2.json. Class and method names as in the diagram; comments and documentation in French.
   - If an element is missing from the diagram but is required by the assignment (or essential for the code to work), make the MINIMAL addition and note it in docs/ecarts-architecture.md (what, why, in which class). For an important change, ask first.
   - Do not install system software without asking.
   - Answer in French, simply: the user is a beginner.
   - At the end of each step: add an entry in docs/prompts-ia.md (workflow stage, purpose, exact text of the prompt received, tool used, result obtained and how it is used), make a local commit that follows the rules above, then give: summary, files created or modified, commands to test, differences added. Then stop and wait for validation.

5. Create the folder structure, with a short neutral README in each one:
   monolith/ (Java), coordinator/ (Java), participant/ (Python), cli/ (Python), proto/, scripts/
   Also add a normal .gitignore for Java and Python.

6. Create docs/prompts-ia.md (a table with the columns required by the assignment) and docs/ecarts-architecture.md. These files stay local.

7. Write docs/01-analyse.md:
   - the 6 functional requirements of the assignment and, for each one, the class or classes of the P2 diagram that implement it;
   - each class of the diagram with its responsibility in one sentence;
   - the gaps between the assignment and the diagram (just list them, do not fix anything).

8. Check my environment (java -version, mvn -v, python3 --version, pip) and tell me what is missing and how to install it. Do not install anything.

Then make the local commit. Check that it contains neither docs/, nor CLAUDE.md, nor .claude/, nor any forbidden mention, and show me the output of git log -1 --format=%B and of git show --stat HEAD. Then stop.
```

### P02

```text
Answers to your two questions. Note them in docs/01-analyse.md, in a "Decisions" section. Do not code anything and do not make a commit (docs/ stays local), then wait for the prompt of step 2.

1. Types of the relationships, confirmed from our original draw.io file:
   - TrainingTask inherits from Task (inheritance).
   - MeanStrategy, MedianStrategy, MinStrategy and MaxStrategy implement AggregationStrategy.
   - ModelParam implements Param.
   - Coordinator ◇— Node: aggregation, "manages", 1 → 0..*.
   - Coordinator ◆— Job: composition, 1 → 0..*.
   - Job ◆— TrainingTask: composition, 1 → 0..*.
   - Model ◇— Param: aggregation, 1 → 1..*.
   - Coordinator → AggregationStrategy: "uses" association.
   - Node → Coordinator: "calls" association.
   - Job → Status, Task → Status, Task → TaskType: associations.
   - Job → Model: "globalModel" association, 1 → 1.
   - Coordinator ┄> TrainingTask: "dispatches" dependency.
   - Node ┄> TrainingTask: "receives" dependency.

2. Sending the tasks:
   - Monolith (step 2): we keep the push of the diagram. dispatchTaskToNode hands the task over to the Node.
   - Phase 2: dispatchTaskToNode will no longer contact the participant directly. It will put the task in a queue specific to each participant, and the participant will come and take it out with GetTrainingTask. We therefore keep the method of the diagram, and the participant remains a gRPC client as the assignment requires.

3. For the 19 gaps: do not fix anything now. During step 2, apply the minimal-additions rule of CLAUDE.md.
```

### P03

```text
Step 2: implementation of the monolith in Java in monolith/.

First, add to docs/01-analyse.md a section "D4 — Decisions for the gaps" that contains the list below. Then implement. Each addition is noted in docs/ecarts-architecture.md. If another important decision is missing, ask me instead of inventing.

Decisions (minimal additions):
- M1: add Coordinator.getJob(jobId): Job, to read the status, the current round and the global model.
- M3: the Node receives its tasks in a queue (BlockingQueue<TrainingTask>), through a receiveTask(task) method called by dispatchTaskToNode. run() loops: take a task; if TRAIN, call train() then sendResult(); if STOP, end the thread.
- M4: submitResult also receives the job and the round: submitResult(nodeId, jobId, round, result). Job.results only contains the results of the current round; a result from another round is ignored, with a message.
- M5: register(node: Node): boolean replaces register(nodeId). Returns false if the id already exists. The id is chosen by the user.
- M6: add Job.participantIds. At start, the job takes all the participants registered at that moment (at least 1, otherwise a clear error). We aggregate when all of them have answered.
- M7: add a main class MonolithApp (--demo mode and a small console menu).
- M8 and M16: the distributed configuration is the TrainingTask (job, round, parameters of the global model), plus a learningRate parameter (1.0 by default) stored in Job and copied into each TrainingTask. Simulated training in Node.train: w_local = w + learningRate × (mean(localData) − w). With learningRate = 1, each participant sends back the mean of its data.
- M9: add Model.toArray(): float[] and a way to create a Model from a float[] (parameters named "w0", "w1", …). Initial model: [0.0].
- M10: ModelParam implements getType() and getValue() of Param. We keep getParamValue(), which returns the same value.
- M11: add to Job the constructors and update methods needed (status, round, tasks, results, global model), and only those.
- M12: the rounds move forward through events, without a blocking loop. startJob sets the job to IN_PROGRESS and distributes round 1. When submitResult receives the last expected result, it calls aggregate(jobId). aggregate updates the global model, then distributes the next round, or sets the job to FINISHED after the last round. All state changes are made under the lock.
- M13: STOP is only used to cleanly stop the Node threads (when the program exits or with removeNode).
- M14: keep the names of the diagram (value attribute, getValues() method).
- M15: a single strategy per coordinator, as in the diagram. It is chosen at startup (MeanStrategy by default).
- M17, M18, M19: handled in steps 4 and 5.

Requirements:
- Maven project (Java 17 or newer), with stable and recent dependency versions. Node extends Thread; the Coordinator's lock is a ReentrantLock.
- Implement all the classes of the diagram (Coordinator, Node, Job, Task, TrainingTask, TaskType, Status, Model, Param, ModelParam, AggregationStrategy, MeanStrategy, MedianStrategy, MinStrategy, MaxStrategy) with the relationships of decision D1, plus the additions above.
- Assignment scenario: A has the data [8, 10, 12], B [18, 20, 22], C [28, 30, 32]. With learningRate = 1 and 1 round, they send back 10, 20 and 30, and MeanStrategy gives 20.
- MonolithApp:
  a) --demo plays this scenario and displays each step with clear logs (registration, job creation, tasks sent, results received, aggregation, final result);
  b) the console menu lets you register a participant (id, name, data), list the participants, create a job (number of rounds, learningRate), start it and see its status.
- JUnit tests:
  - each aggregation strategy;
  - the Model ↔ float[] conversion;
  - the 10/20/30 scenario that gives 20;
  - a test over several rounds: with learningRate = 0.5, the global model is 10 after round 1, then 15 after round 2 (it gets closer to 20).
- Update monolith/README.md: how to build, run the demo, run the menu, run the tests.

Finish as described in CLAUDE.md.
```

Questions asked by the tool during the step, and the team's answers:

```text
Question 1: Java conflict: the Thread class already has a getId() method that returns a long. Since Node extends Thread, the diagram's method "getId(): int" does not compile (same name, different return type). What do we do?
  Options proposed: getNodeId(): int (recommended) / getId(): long
Team's answer: Neither. The diagram only says «Thread»; it is my instruction "Node extends Thread" that creates the conflict. Do this instead: Node implements Runnable, and each Node is started in its own Thread (new Thread(node)). That way we keep getId(): int and run() exactly as in the diagram. Note the difference in ecarts-architecture.md: "Node implements Runnable instead of extends Thread; the «Thread» stereotype is respected, because each Node runs in its own thread".

Question 2: removeNode(nodeId) sends STOP to the participant. If this participant is part of a running job (IN_PROGRESS), the job would wait for its result forever. What should happen?
  Options proposed: Job becomes FAILED (recommended) / Job continues without it / Removal refused
Team's answer: Job becomes FAILED.
```

### P04

```text
Step 2 validated. The 6 "To validate" differences are accepted (E03, E04, E11, E14, E15, E19): set them to "Validated" in docs/ecarts-architecture.md.

A single fix, important for the principle of federated learning: the coordinator must never display or use a participant's local data. Today, its registration log displays "local data: [8.0, 10.0, 12.0]".
- The coordinator's registration log only displays the id and the name (e.g. "Participant 1 (A) registered."), never the data.
- Only the Node can display its own data, in its [Participant …] logs. The MonolithApp menu can redisplay what the user has just typed.
- Check that no part of the Coordinator uses getLocalData(). If getLocalData() is only used by the Node, make it private or remove it, and update E04.

Run mvn test again, then make a small separate local commit. Then stop.
```

### P05

```text
Step 4: design of the distributed architecture. DO NOT CODE ANYTHING: we validate the plan first.

Decisions already taken, to be followed:
- D2: dispatchTaskToNode puts the task in a queue per participant, and the participant takes it out with GetTrainingTask.
- M12: the rounds move forward through events (the last result received triggers aggregate).
- M15: the aggregation strategy is chosen when the coordinator starts.
- Our distributed architecture diagram is docs/architecture_distribuee.png. Align your design with it (same components, same operation names) and list precisely the differences or the additions needed, so that I can update the image.

Write docs/04-architecture-distribuee.md with:
1. The 3 components required by the assignment, each in its own process:
   - Coordinator Service: Java, gRPC server, port 50051;
   - Participant Service: Python, gRPC client, started once per participant with its id and its local data;
   - Management Client: Python, CLI, gRPC client.
2. A table that shows, for each class of the monolith (including the differences of docs/ecarts-architecture.md), which component it goes to, or whether it disappears or becomes a Protobuf message.
3. The list of the RPC operations. Start from those of the assignment (RegisterParticipant, StartTraining, GetTrainingTask, SubmitTrainingResult, GetTrainingStatus) and those of our image (CreateJob), and only add what the final demo requires (for example listing the participants). For each RPC: who calls it, what it sends, what it receives, and its type (unary or streaming).
4. The registration: the CLI registers a participant with its id and its name (RegisterParticipant). The participant process is started with the same id and comes to fetch its tasks; it waits as long as it is not registered. The local data is never sent, not even at registration.
5. The task distribution mode (GetTrainingTask called regularly by each participant), explained simply. Make it clear that the task does leave the coordinator, in the response to GetTrainingTask: this is what the demo must show.
6. The case of a participant that crashes in the middle of a job. In the monolith, removeNode sets the job to FAILED. In the distributed version, a process can disappear without warning: propose a simple solution (for example a maximum delay per round, after which the job becomes FAILED), explain it, and wait for my validation.
7. The exact sequence of the assignment's final demo (its 9 steps), with for each step the command run and the RPC that goes through.
8. A distributed architecture diagram and a sequence diagram of a round, in Mermaid.
9. At the end, an "Image updates" section: the exact list of what must be changed in docs/architecture_distribuee.png so that it matches this design (boxes to add, operation names, response arrows, etc.).

Finish as described in CLAUDE.md, then wait for my validation before writing the .proto.
```

### P06

```text
Step 4 validated. The 6 points are accepted:
1. Maximum delay per round: --round-timeout, 30 s by default, then job FAILED with a reason.
2. ListParticipants is the only RPC added.
3. On the coordinator side, Node becomes the representative of the remote participant (id, name, task queue), without a thread and without data.
4. Adapted copy of the Java classes in coordinator/; the monolith stays intact.
5. Standard gRPC error codes; an ignored result returns accepted = false with the reason.
6. GetTrainingTask called every 1 s; Python method names in snake_case.

One change for the demo: participant B has the data [28, 30, 32] instead of [18, 20, 22]. That way the demo with 2 participants gives (10 + 30) / 2 = 20, like the assignment's example. Update section 7 and the sequence diagram of docs/04-architecture-distribuee.md (and the multi-round variants if the values change).

Note these validations in docs/01-analyse.md, in a section "D7 — Validation of the distributed architecture".

Then move on to step 5: protocol design.

1. Write proto/federated.proto (proto3), following docs/04-architecture-distribuee.md exactly:
   - a CoordinatorService service with the 7 validated unary RPCs;
   - a request message and a response message specific to each RPC (good practice);
   - the messages that match the classes of the monolith: ModelParam, Model, TrainingTask, and the TaskType and Status enums;
   - for GetTrainingTask: a NOT_REGISTERED / NO_TASK / TASK state, plus the TrainingTask when the state is TASK;
   - for GetTrainingStatus: everything listed in section 3, including the failure reason;
   - proto3 good practices: the first value of each enum is 0 and means "unspecified" (e.g. STATUS_UNSPECIFIED = 0); explain this choice in the mapping;
   - numeric types consistent with the diagram (float, like float[]);
   - NO field for the local data, anywhere (D6);
   - a comment in French above each message, each important field and each RPC;
   - the options to generate Java AND Python code (java_package, java_multiple_files, etc.).
2. Write docs/05-correspondance-classes-protobuf.md: a table "monolith class → Protobuf message → RPC that uses it", then the list of what does NOT have a message and why (the participants' local data, the Param interface, AggregationStrategy and the strategies, Coordinator, etc.).
3. Check that the contract compiles:
   - Python: generate the code with grpcio-tools in the project's venv (.venv), in a temporary folder, and check that it imports;
   - Java: create coordinator/pom.xml with the protobuf plugin for Maven (no Java code yet) and check that "mvn generate-sources" does generate the classes.
   The generated code must not be committed (it is in the .gitignore).
4. Explain to me in a few lines how to regenerate the code in each language.

Local commit: proto/federated.proto and coordinator/pom.xml only. Finish as described in CLAUDE.md.
```

### P07

```text
Step 5 validated. Both choices are accepted: java_multiple_files = false (FederatedProto.TrainingTask = network message, TrainingTask = business object), and the versions chosen (gRPC 1.85.1, protobuf 4.36.2, plugin 5.1.12). Note it in docs/01-analyse.md (section "D8 — Validation of the contract").

Move on to step 6: the Coordinator Service in Java, in coordinator/, following docs/04-architecture-distribuee.md (decisions D2, D6, D7) and proto/federated.proto exactly.

1. Business classes (adapted copy of the monolith, which stays intact):
   - Copy the classes of the monolith into a package of the coordinator's own (e.g. miniflower.coordinator).
   - Node becomes the representative of the remote participant: getId(), getName(), task queue, receiveTask(task) and pollTask() (take the next task without waiting). No thread, no local data, no train().
   - Coordinator: add getTrainingTask(nodeId), which returns one of the 3 states (not registered / no task / task). A task that is handed over becomes IN_PROGRESS; a task of a job that is no longer IN_PROGRESS is never handed over.
   - submitResult must now return the result of its checks (accepted or not, with the reason), to fill accepted and message. Choose the simplest form.
   - Delay per round (D7): Job keeps the start time of the round and the failure reason; Coordinator receives roundTimeout and exposes checkRoundTimeouts(), which sets to FAILED, under the lock, every job whose round exceeds the delay, with a reason like "round 1: timeout of 30 s exceeded, no answer from: [2]".
   - The errors follow the table of section 3 of docs/04: choose a simple way of reporting them (for example specific exceptions), which the gRPC layer translates into gRPC codes.

2. gRPC layer (no business logic):
   - CoordinatorGrpcService extends the generated base class CoordinatorServiceGrpc. For each RPC: convert the message into Java objects, call the Coordinator method, convert the response. Translate the errors into gRPC codes: ALREADY_EXISTS, NOT_FOUND, FAILED_PRECONDITION, INVALID_ARGUMENT.
   - Conversions in both directions: Model ↔ FederatedProto.Model, Status ↔ FederatedProto.Status, TaskType ↔ FederatedProto.TaskType.

3. Main program CoordinatorServer:
   - options --port (50051), --strategy (mean | median | min | max, mean by default), --round-timeout (30 s by default);
   - at startup, it displays the PID, the port, the strategy and the delay;
   - it starts the "watcher" (ScheduledExecutorService) that calls checkRoundTimeouts() every second;
   - it stops cleanly with Ctrl+C.
   - "mvn package" must produce target/coordinator.jar, runnable on its own with "java -jar target/coordinator.jar" (all dependencies included).

4. Logs, prefixed with [COORDINATOR], as in sections 5 and 7 of docs/04: participant registered (id and name only), job created, job started, task put in the queue, task handed over via GetTrainingTask (job, round, w, learningRate), result received (1/2, 2/2), result ignored (with the reason), aggregation (strategy, values, global model), job finished, job failed (with the reason). No log for the "no task" answers. Never any local data.

5. Tests:
   - tests of the Coordinator without a network: 2 participants that send back 10 and 30 give 20; the 3 states of getTrainingTask; an ignored result returns "not accepted" with the reason; several rounds (learningRate 0.5: 10 then 15); the delay per round sets the job to FAILED with the right reason (without waiting 30 real seconds);
   - an "in-memory" gRPC test (InProcessServer, without a network port) that calls the 7 RPCs with a real stub, including the error codes.
   - Also run "mvn test" again in monolith/ to check that nothing has changed.

6. coordinator/README.md: build, run (with the options), test.

Note each new element in docs/ecarts-architecture.md (section "Step 6"). Finish as described in CLAUDE.md.
```

### P08

```text
New session. Before anything else, reread: CLAUDE.md, docs/01-analyse.md (decisions D1 to D8), docs/04-architecture-distribuee.md, docs/05-correspondance-classes-protobuf.md, docs/ecarts-architecture.md, proto/federated.proto and coordinator/README.md.

Step 6 validated: E34 (removeNode without STOP) and E37 (ProtoConverter) are accepted. Set them to "Validated" in docs/ecarts-architecture.md and note it in docs/01-analyse.md (section "D9 — Validation of the coordinator").

Then step 7: the Participant Service in Python, in participant/, following sections 4, 5 and 7 of docs/04-architecture-distribuee.md exactly.

1. Generated Python code, shared with the future CLI:
   - a single folder of generated code, used both by participant/ and by cli/ (no duplicate copy); choose the simplest location and explain it;
   - a scripts/gen_python.sh script that regenerates this code from proto/federated.proto with the venv's grpcio-tools;
   - the generated code is not committed (check the .gitignore);
   - a requirements.txt with the versions already installed in .venv (grpcio, grpcio-tools, protobuf).

2. participant/participant.py:
   - options: --id (required), --data (list of numbers, required), --coordinator (localhost:50051 by default), --poll-interval (1 s by default);
   - a Node class that follows the diagram in snake_case: node_id, local_data (private), current_task, run(), train(task), send_result(result);
   - training: w_local = w + learning_rate × (mean(local_data) − w), for each parameter of the received global model;
   - run() loop: call GetTrainingTask every poll-interval seconds.
     NOT_REGISTERED → display "waiting for registration" only once.
     NO_TASK → display "registered, waiting for a task" only once.
     TASK + TRAIN → train, then SubmitTrainingResult, then display the response (accepted and message).
     TASK + STOP → stop cleanly.
   - unreachable coordinator (UNAVAILABLE): display the error only once and try again, without crashing; Ctrl+C stops cleanly;
   - the local data is NEVER sent: only participant_id, job_id, round and the local model.

3. Logs prefixed with [PARTICIPANT <id>]: at startup, the PID, the coordinator's address and the local data (visible only in this terminal); then "Task received from the coordinator: job, round, w, learningRate", "Local training: mean = … → w_local = …", "Result sent", and the coordinator's response.

4. Tests (unittest, without any extra dependency): the formula of train() (10 for [8, 10, 12] with learningRate 1; 5 with learningRate 0.5 from w = 0); the behaviour of the loop facing the 3 states, with a fake stub; and the check that no message sent contains the local data.

5. End-to-end test, without the CLI which does not exist yet: start coordinator/target/coordinator.jar, register participants 1 and 2 and create and start a job with a small direct Python call to the stub, start two participants (--id 1 --data 8 10 12 and --id 2 --data 28 30 32), check with GetTrainingStatus that the global model is 20, then show me the logs of the 3 processes and stop them.

6. participant/README.md: install (venv, requirements.txt, gen_python.sh), run, test.

Note the new elements in docs/ecarts-architecture.md (section "Step 7"). Finish as described in CLAUDE.md.
```

### P09

```text
First reread: CLAUDE.md, docs/01-analyse.md (D1 to D9), docs/04-architecture-distribuee.md (sections 3, 4 and 7), docs/ecarts-architecture.md, proto/federated.proto, participant/README.md and scripts/README.md.

Step 7 validated: E42 and E44 are accepted. Set them to "Validated" in docs/ecarts-architecture.md and note it in docs/01-analyse.md (section "D10 — Validation of the participant").

Then step 8: the Management Client (CLI) in Python, in cli/, following sections 3, 4 and 7 of docs/04-architecture-distribuee.md exactly.

1. cli/fl_cli.py (argparse, sub-commands), which uses the shared generated code of generated/ (same method as participant.py, without a copy):
   - register --id N --name NAME → RegisterParticipant;
   - list → ListParticipants (id / name table);
   - create-job --rounds N --learning-rate X (1.0 by default) → CreateJob, and displays the job_id;
   - start --job N → StartTraining (status and participants of the job);
   - status --job N → GetTrainingStatus: status, current round / number of rounds, learningRate, participants, results received for the current round, global model; the reason if the job is FAILED; a clear line "Final result: w0 = 20.0" if the job is FINISHED;
   - watch --job N → displays the status every second, only when it changes, until FINISHED or FAILED (useful to show the rounds during the demo);
   - --coordinator option (localhost:50051 by default) on all the commands.
2. One command = one RPC call, then the program ends. Clear display, in French. The gRPC errors (ALREADY_EXISTS, NOT_FOUND, FAILED_PRECONDITION, INVALID_ARGUMENT, UNAVAILABLE) give an understandable message, without a Python traceback, and an exit code other than 0.
3. unittest tests with a fake stub: each command calls the right RPC with the right fields; the display of the status (FINISHED with the final result, FAILED with the reason); the translation of the gRPC errors into messages.
4. End-to-end test: the full demo of section 7 of docs/04 (coordinator, participants 1 and 2 with [8, 10, 12] and [28, 30, 32], then register, list, create-job, start, status), expected result 20. Show me the logs of the 4 processes.
   IMPORTANT: do not use port 50051 for your tests (I may have a coordinator running). Take a free port (e.g. 50052), and at the end stop all the processes that YOU started, and only those.
5. cli/README.md: install, all the commands with an example output, test.

Note the new elements in docs/ecarts-architecture.md (section "Step 8"). Finish as described in CLAUDE.md.
```

### P10

```text
First reread: CLAUDE.md, docs/enonce.txt (demonstration section), docs/01-analyse.md (D1 to D10), docs/04-architecture-distribuee.md (sections 3, 6 and 7), docs/ecarts-architecture.md, as well as the READMEs of coordinator/, participant/, cli/ and scripts/.

Step 8 validated: E48 and E49 are accepted as they are (exit codes 0 / 1 / 2 / 130; a FAILED job displayed by status or watch gives 0). Set them to "Validated (step 8, D11)" in docs/ecarts-architecture.md and note it in docs/01-analyse.md (section "D11 — Validation of the management client").

Then step 9: integration and testing ("Integration and testing" in the assignment's workflow). The goal: prepare the final demo and be able to test everything at once.

Rules for all the scripts of scripts/:
- They must work on macOS with the bash 3.2 installed by default (no associative arrays, no wait -n, no ${var,,}), without the timeout and setsid commands (missing on macOS), and also on Linux.
- They work from any folder: they move to the root of the repository themselves.
- --port option (50051 by default). If the port is already in use, the script stops with a clear message, without starting anything: it must never use a coordinator it did not start itself.
- The participants are started with python -u, otherwise their logs redirected to a file do not appear right away.
- At the end, and also on Ctrl+C (trap), the script only stops the processes it started: kill -INT for the participants (they have their handler, E44); kill -TERM for the coordinator (in a script, background processes ignore SIGINT; SIGTERM triggers its shutdown hook); then kill -KILL after 5 s if a process is still there.
- Each wait has a limit (loop + sleep), for example 15 s for the coordinator's startup and 60 s for the end of a job.
- Messages in French, simple. No script installs anything on the system.

1. scripts/setup.sh: prepare everything after cloning the repository. It checks that java, mvn and python3 are present (otherwise it says what to install and stops), creates .venv if it does not exist, installs requirements.txt, runs scripts/gen_python.sh, then mvn package in monolith/ and coordinator/. Run again on a repository that is already set up, it breaks nothing.

2. scripts/demo.sh: the assignment's final demo in a single terminal (fallback for the presentation).
   - It checks the prerequisites (coordinator/target/coordinator.jar, .venv, generated/); if one is missing, it says to run scripts/setup.sh.
   - It starts the coordinator (--strategy mean) and participants 1 [8, 10, 12] and 2 [28, 30, 32] in the background, with their logs in a temporary folder (mktemp -d). It displays the PID of each process and the path of the logs.
   - It waits until the coordinator answers (cli list in a loop).
   - It goes through the 9 steps of the assignment's demonstration. Each step has a title "Step N/9: …" taken from the assignment, then the command run and its output.
   - Steps 6, 7 and 8 (the coordinator sends the tasks via gRPC, the participants send back their updates, the aggregation): it displays the matching lines of the logs ("put in the queue", "handed over … via GetTrainingTask", "Task received from the coordinator", "Result sent", "Result received", "Aggregation").
   - Step 9: status of the job. If the final result is 20.0, it displays "DEMO SUCCEEDED" and exits with code 0; otherwise, a clear message, the path of the logs, and code 1.
   - --pause option: it waits for the Enter key between two steps, to present live.

3. scripts/integration_test.sh: the automatic integration test, without pauses. A single coordinator, started with --round-timeout 5, and participants 1 and 2. Then 5 scenarios, each one displayed OK or FAILED:
   a. job 1: 1 round, learningRate 1.0 → FINISHED, final result 20.0;
   b. job 2: 3 rounds, learningRate 0.5 → FINISHED, final result 17.5;
   c. CLI errors: duplicate register → code 1 and ALREADY_EXISTS; status --job 99 → code 1 and NOT_FOUND; start --job 1 a second time → code 1 and FAILED_PRECONDITION;
   d. privacy: the coordinator's log never contains the local data (neither "8.0, 10.0, 12.0", nor "28.0, 30.0, 32.0", nor "Local data");
   e. failure: it stops participant 2 (kill -INT), then creates and starts job 3 → FAILED in less than 15 s, with a reason that contains "no answer from: [2]".
   At the end: a summary "N/5 scenarios passed"; code 0 if everything is OK, otherwise code 1 and the path of the logs to read.

4. scripts/test_all.sh: runs the 4 unit test suites (mvn test in monolith/ and coordinator/, unittest in participant/ and cli/), then integration_test.sh (with the --port option passed on). It displays a summary (suite, number of tests, OK or FAILED) and exits with code 0 only if everything passes.

5. Two robustness checks, with a coordinator that you start yourself on your test port:
   - create-job --learning-rate nan, then inf, then -inf;
   - register --id 0, then --id -1 (in proto3, 0 is also the value of a field that was not set).
   Tell me what happens. If the coordinator accepts one of these cases, fix it in the Coordinator: minimal addition, refusal with IllegalArgumentException (therefore INVALID_ARGUMENT). Add a JUnit test, run mvn test again, and note the difference "to validate". Do not change anything else in the services.

6. Runs: run scripts/setup.sh yourself, then scripts/test_all.sh --port 50052, then scripts/demo.sh --port 50052 (without --pause). Show me the summary of test_all.sh and the full output of demo.sh.
   IMPORTANT: never port 50051 (I may have a coordinator running). At the end, check that none of the processes you started is still running and that port 50052 is free.

7. docs/demo.md (stays local): my guide to present the demo live, with 4 terminals:
   - a checklist before the demo: scripts/setup.sh done, port 50051 free (lsof command), venv activated in the 3 Python terminals;
   - a table of the 9 steps of the assignment: terminal, exact command, RPC that goes through, log lines to show, and a short sentence to say (e.g. "the task leaves the coordinator, in the response to GetTrainingTask");
   - the variants: 3 rounds at 0.5 followed with watch (10 → 15 → 17.5), and the failure (Ctrl+C on participant 2, new job → FAILED after 30 s, with the reason);
   - "If there is a problem": port in use, UNAVAILABLE, participant stuck on NOT_REGISTERED (it was not registered with the CLI), status still IN_PROGRESS (wait a second and run it again, or use watch);
   - the fallback: scripts/demo.sh --pause.

8. scripts/README.md: what each script is for, its options, and an example.

In docs/ecarts-architecture.md (section "Step 9"), only note what changes the code of the services (for example the fix of point 5). The scripts do not need a difference entry: list them in your summary.

Local commit: scripts/ (plus the Coordinator and its test if you had to fix them). Finish as described in CLAUDE.md.
```

### P11

```text
First reread: CLAUDE.md, docs/enonce.txt, docs/01-analyse.md (D1 to D11), docs/04-architecture-distribuee.md (section 3), docs/05-correspondance-classes-protobuf.md, docs/ecarts-architecture.md, proto/federated.proto, and all the READMEs of the repository (monolith/, coordinator/, participant/, cli/, proto/, scripts/).

Step 9 validated, including scripts/common.sh, the port check in Python and adding coordinator/README.md to the commit. E50 is accepted: set it to "Validated (step 9, D12)" in docs/ecarts-architecture.md and note it in docs/01-analyse.md (section "D12 — Validation of the integration"). Also update the two texts you reported: the comment of RegisterParticipant in proto/federated.proto (id at least 1, name not empty) and the error table of section 3 of docs/04 (and docs/05 if it mentions it). In the .proto, only change comments: no field, no number.

Then step 10: finalize the repository for submission. Do not change the behaviour of the services.

1. README.md at the root of the repository (new), in French, neutral, for someone discovering the project:
   - in 3 or 4 sentences: what the project is (a mini federated learning framework inspired by Flower, with a simulated training) and its two versions (monolith, then distributed version with gRPC);
   - a Mermaid diagram of the 3 components of the distributed version (Java Coordinator Service, Python Participant Service ×2, Python Management Client), with the port, the gRPC calls and the fact that the local data never leaves the participants;
   - a table of the folders (monolith/, coordinator/, participant/, cli/, proto/, scripts/): role, language, link to its README;
   - a table of the 7 RPCs: who calls them, what they are for;
   - the prerequisites (Java, Maven, Python, with the real minimum versions: see point 3);
   - the installation (scripts/setup.sh, and the equivalent commands by hand);
   - the monolith: java -jar monolith/target/monolith.jar --demo, and the menu;
   - the distributed demo in 4 terminals (the exact commands), then scripts/demo.sh as a fallback;
   - the tests: scripts/test_all.sh (and the --port option if 50051 is in use), then the command of each suite;
   - the main choices, in a few lines: the participants come to fetch their tasks with GetTrainingTask (the task leaves the coordinator, in the response), maximum delay per round, aggregation strategies, local data never sent;
   - a note for Windows: the scripts are in bash (use WSL or Git Bash, or the commands by hand).
   No link to docs/ (this folder is not in the repository).

2. Consistency of all the READMEs: each command quoted must work as is from the folder indicated (really run them, on port 50052 for those that start a server), and the numbers of tests must be the right ones (25, 34, 10, 23). Fix what is wrong or outdated, without rewriting what is right.

3. Minimum version of Python: look at the Python version required by grpcio, grpcio-tools and protobuf, at the versions of requirements.txt (Requires-Python metadata of the packages installed in .venv). If it is higher than 3.9, align setup.sh and the READMEs with the real value.

4. Repository checks (show me the output of each one):
   - git ls-files -s scripts/: the scripts that are run directly must be executable (100755); common.sh can stay at 100644;
   - after scripts/setup.sh and scripts/test_all.sh --port 50052, git status --porcelain must display nothing (everything produced is ignored by the .gitignore);
   - no forbidden mention in the tracked files nor in the commit messages of the branch (rules of CLAUDE.md).

5. In docs/demo.md (local): the ps command of section 2 does not work on Linux. Replace it with a command that works on macOS and on Linux (for example ps -ax -o pid,command with grep).

6. Final run: scripts/setup.sh (it must rebuild everything after the change to the .proto, and no warning must be displayed afterwards), then scripts/test_all.sh --port 50052, then scripts/demo.sh --port 50052. Show me the summary of test_all.sh and the end of demo.sh. As always: never port 50051, and at the end, none of your processes must still be running.

Local commit: README.md, proto/federated.proto and the files fixed in points 2 and 3. Finish as described in CLAUDE.md.
```

### P12

```text
First reread: CLAUDE.md, docs/enonce.txt (entirely), docs/01-analyse.md (D1 to D12), docs/04-architecture-distribuee.md, docs/05-correspondance-classes-protobuf.md, docs/ecarts-architecture.md, docs/prompts-ia.md, docs/demo.md, the root README.md, proto/federated.proto and the code of the 4 components (monolith/, coordinator/, participant/, cli/). Also look at the images and the draw.io files present in docs/.

Step 10 validated.

Last step: the submission deliverables. Everything happens in docs/ (local): do not modify any file tracked by git and do not make any commit. If you find an error in the repository, report it without fixing it.

1. docs/00-livrables.md: the submission checklist. Reread the assignment line by line and list EACH deliverable and EACH requirement (phase 1, phase 2, technical requirements, workflow, generative AI, demonstration). For each one: the sentence of the assignment (short), the file or files that answer it, and the state (done / to do / to be checked by the team). End with the list of what is still missing.

2. docs/livrables/: a well-organized submission folder, with a README.md that acts as a table of contents (in the order of the assignment, 2 or 3 sentences per deliverable, and a link to each file).
   The diagrams are in PlantUML (.puml files): just write them, do not install anything to display them (I will have them converted into images). Simple and standard syntax, titles and notes in French, class and method names exactly as in the code.
   a. Phase 1:
      - the architecture of the monolith (MonolithApp, Coordinator, Node threads, strategies, Model…), with the numbered steps of a round;
      - the final class diagram of the monolith, matching the code: the 15 elements of the P2 diagram plus the additions E01 to E20. An added class has another colour; an added member is followed by its difference number (e.g. "receiveTask(task) (E02)"); a legend explains these marks. The relationships of D1 (inheritance, realization, composition, aggregation, associations, dependencies) with their labels and multiplicities.
   b. Phase 2:
      - the distributed architecture: the 3 kinds of processes, the languages, the port, the 7 RPCs, the request and response arrows, and the local data never sent;
      - the sequence of a round (like section 8.2 of docs/04);
      - the class diagram of the coordinator (Java: packages, classes, relationships) and a diagram of the Python modules (participant: Node; CLI: cmd_* functions), each one linked to the generated messages it uses;
      - the diagram of the Protobuf messages and the classes ↔ messages table (taken from docs/05 and updated), plus an up-to-date copy of proto/federated.proto.
   c. Development workflow:
      - an activity diagram with two swimlanes (Team, Claude Code) that shows the loop of each step: the team prepares the prompt of the step → Claude Code codes, tests, documents and makes a local commit → the team reviews the result (tests, logs, differences) → if it is good, it validates (decision D…) and pushes the code itself; otherwise, it sends a correction prompt;
      - a table of the 7 stages of the assignment (problem analysis → monolithic design → monolithic implementation → distributed architecture → protocol design → distributed implementation → integration and testing), with for each one: the artifacts produced (files), the prompts (P…), the decisions (D…) and the differences (E…).
   d. docs/livrables/maj-diagrammes-drawio.md: the exact list of changes to make in our draw.io files so that they match the final code:
      - P2 class diagram: class by class, the attributes and methods to add or change, the classes to add, the relationships;
      - distributed architecture: compare docs/architecture_distribuee.png (and docs/architecture_distribuee.drawio if it exists) with the final code, and list the differences that remain (write "none" if it is already right).

3. docs/prompts-ia.md, simple for the submission:
   - at the top, only 3 or 4 lines: the list contains the prompts sent to Claude Code, in the order of the stages; one prompt per stage; each result was reviewed and validated by the team before the push. Add exactly this sentence: "The prompts were prepared by the team with the help of a conversational assistant (Claude, claude.ai)."
   - a single table, with the columns of the assignment: #, workflow stage, purpose (one sentence), prompt text (link to the annex), AI tool used, result obtained and how it was used (2 sentences at most);
   - the rows P01 to P12 (this prompt included); shorten the current results, which are too long, without inventing anything;
   - the annexes with the exact text of each prompt, unchanged;
   - no other section.

4. Reread the documents of docs/ (01, 04, 05, differences, demo). Only fix the sentences that have become wrong, or that are written in the future tense although it is done. For example: "the future CoordinatorGrpcService class", "To plan for step 6", "The exact names of the commands will be fixed at implementation", the old ps command of section 7 of docs/04, the state of the environment of section 4 of docs/01. Do not rewrite the history of the decisions: add a short "Final state" note if needed.

5. End with: the list of files created or modified, the checklist of point 1 (with what is missing) and the list of .puml files to convert. No commit.
```

Clarification sent by the team during the step:

```text
i can find the diagrams in this part of this branch: https://github.com/spottiedopaliscious/Project2_SSS/tree/feature/docs-and-deliverables/docs
```
