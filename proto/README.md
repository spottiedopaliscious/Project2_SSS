# proto

gRPC contract (Protocol Buffers) shared by all the components: `federated.proto`.
It defines the coordinator's service and the messages exchanged.

- **1 service**, `CoordinatorService`, with **7 unary RPCs**: `RegisterParticipant`, `ListParticipants`,
  `CreateJob`, `StartTraining`, `GetTrainingTask`, `SubmitTrainingResult` and `GetTrainingStatus`;
- one request message and one response message per RPC, plus the `ModelParam`, `Model`,
  `TrainingTask` and `ParticipantInfo` messages;
- 3 enums (`Status`, `TaskType`, `TaskState`), whose value 0 always means "unspecified".

No message contains a participant's local data: only identifiers, names and
model parameters travel. Each RPC and each field is commented in the file.

The Java code and the Python code are **generated** from this file; they are never edited by
hand nor versioned. After a change to the `.proto`, both sides are regenerated:

```bash
scripts/gen_python.sh                       # Python (participants and CLI): generated/ folder
(cd coordinator && mvn generate-sources)    # Java (coordinator): coordinator/target/generated-sources/
```

`scripts/setup.sh` does both (with `mvn package`, which generates, compiles and tests).
