# Correspondance entre les classes Java et les messages Protocol Buffers

Ce document complète le [diagramme de classes](class-diagram.png) (livrable 2). Il montre comment
chaque structure de données du monolithe se retrouve dans le contrat gRPC
[`proto/federated.proto`](../proto/federated.proto) de la version distribuée.

Côté Java, les messages générés sont regroupés dans la classe `FederatedProto` (paquetage `miniflower.grpc`),
par exemple `FederatedProto.TrainingTask`. Ils ne se confondent pas avec les classes métier du coordinateur
qui portent le même nom (`miniflower.coordinator.TrainingTask`). La conversion entre les deux est faite à un
seul endroit : `coordinator/.../server/ProtoConverter.java`.
Côté Python (participants, CLI), les messages sont générés dans `generated/federated_pb2.py`.

## 1. Vue d'ensemble

| Classe Java (diagramme) | Message protobuf | Sens | Remarque |
|---|---|---|---|
| `Model` | `Model` | coordinateur ↔ participant | `List<Param>` → `repeated ModelParam params` |
| `Param` / `ModelParam` | `ModelParam` | coordinateur ↔ participant | `type` + `value` |
| `TrainingTask` (+ `Task`) | `TrainingTask` | coordinateur → participant | pas d'héritage en protobuf : les champs de `Task` sont recopiés |
| `Node` | `ParticipantInfo` | coordinateur → CLI | id et nom seulement, **jamais** `localData` |
| `Job` | `GetTrainingStatusResponse` | coordinateur → CLI | vue en lecture seule d'un job |
| `Status` | `Status` | coordinateur → CLI | préfixe `STATUS_`, valeur 0 = `STATUS_UNSPECIFIED` |
| `TaskType` | `TaskType` | coordinateur → participant | préfixe `TASK_TYPE_`, valeur 0 = `TASK_TYPE_UNSPECIFIED` |
| `TaskPoll` (nouveau, phase 2) | `GetTrainingTaskResponse` + `TaskState` | coordinateur → participant | réponse au *polling* : `NOT_REGISTERED`, `NO_TASK` ou `TASK` |
| `SubmitOutcome` (nouveau, phase 2) | `SubmitTrainingResultResponse` | coordinateur → participant | `accepted` + `message` |
| `AggregationStrategy` | — | — | reste dans le coordinateur, choisie au démarrage (`--strategy`) |

## 2. Détail, classe par classe

### `Model` et `ModelParam` → `Model` et `ModelParam`

| Java | Protobuf | Type protobuf |
|---|---|---|
| `Model.listOfParam : List<Param>` | `Model.params` | `repeated ModelParam` |
| `ModelParam.type : String` | `ModelParam.type` | `string` |
| `ModelParam.value : float` | `ModelParam.value` | `float` |

Le monolithe manipule aussi le modèle comme un `float[]` (`TrainingTask.value`, les résultats de `submitResult`).
La case `i` du tableau correspond au paramètre d'indice `i` de `params`. Exemple : `[20.0]` ↔ `params = [{type: "w0", value: 20.0}]`.
`Param` est une interface Java : protobuf n'a pas d'interface, seul `ModelParam` existe dans le contrat.

### `TrainingTask` (+ `Task`) → `TrainingTask`

| Java | Protobuf | Type protobuf |
|---|---|---|
| `Task.taskId : int` | `task_id` | `int32` |
| `Task.type : TaskType` | `type` | `TaskType` |
| `TrainingTask.jobId : int` | `job_id` | `int32` |
| `TrainingTask.round : int` | `round` | `int32` |
| `TrainingTask.value : float[]` | `global_model` | `Model` |
| `TrainingTask.learningRate : float` | `learning_rate` | `float` |
| `Task.nodeId : int` | — | reste dans le coordinateur : la tâche est remise au participant qui la demande |
| `Task.status : Status` | — | reste dans le coordinateur (suivi interne des tâches) |

Protobuf n'a pas d'héritage : `TrainingTask extends Task` devient un seul message qui contient les champs utiles des deux classes.

### `Node` → `ParticipantInfo` (et `RegisterParticipantRequest`)

| Java | Protobuf | Type protobuf |
|---|---|---|
| `Node.nodeId : int` | `participant_id` | `int32` |
| `Node.name : String` | `name` | `string` |
| `Node.localData : List<Float>` | — | **jamais envoyé** : aucun champ du contrat ne peut le transporter |
| `Node.coordinator : Coordinator` | — | référence en mémoire, sans objet en distribué |
| `Node.taskQueue : BlockingQueue<TrainingTask>` | — | reste dans le coordinateur, relevée par `GetTrainingTask` |

En phase 2, le `Node` est coupé en deux : côté coordinateur, un « représentant » (id, nom, file de tâches) ;
côté participant (processus Python), la classe `Node` avec `localData`, `train()` et `send_result()`.

### `Job` → `GetTrainingStatusResponse`

| Java | Protobuf | Type protobuf |
|---|---|---|
| `Job.jobId : int` | `job_id` | `int32` |
| `Job.status : Status` | `status` | `Status` |
| `Job.currentRound : int` | `current_round` | `int32` |
| `Job.numRounds : int` | `num_rounds` | `int32` |
| `Job.learningRate : float` | `learning_rate` | `float` |
| `Job.participantIds : List<Integer>` | `participant_ids` | `repeated int32` |
| `Job.results : Map<Integer, float[]>` | `results_received` | `int32` (seulement le nombre de résultats reçus) |
| `Job.globalModel : Model` | `global_model` | `Model` |
| motif d'échec du job (phase 2) | `failure_reason` | `string` (vide sauf si `FAILED`) |
| `Job.tasks : List<TrainingTask>` | — | reste dans le coordinateur |

`Job` n'est jamais envoyé tel quel : `GetTrainingStatus` en renvoie une copie en lecture seule.
Les modèles locaux des participants (`results`) ne sortent pas du coordinateur ; la CLI ne voit que leur nombre.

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

En proto3, un champ jamais rempli vaut 0. La valeur 0 est donc réservée à `*_UNSPECIFIED` : un oubli ne peut pas
être confondu avec un vrai statut. `ProtoConverter` refuse ces valeurs (`IllegalArgumentException`).
Les valeurs sont préfixées par le nom de l'enum, car en protobuf les valeurs des enums d'un même fichier partagent le même espace de noms.

## 3. Méthodes du `Coordinator` et RPC

| Méthode du monolithe | RPC (phase 2) | Appelé par |
|---|---|---|
| `register(node)` | `RegisterParticipant` | CLI |
| `getListOfNodes()` | `ListParticipants` | CLI |
| `createJob(numRounds, learningRate)` | `CreateJob` | CLI |
| `startJob(jobId)` | `StartTraining` | CLI |
| `getJobStatus(jobId)` + `getJob(jobId)` | `GetTrainingStatus` | CLI |
| `dispatchTaskToNode(task)` → `node.receiveTask(task)` | `GetTrainingTask` | participant (toutes les secondes) |
| `sendResult(result)` → `submitResult(nodeId, jobId, round, result)` | `SubmitTrainingResult` | participant |
| `aggregate(jobId)`, `removeNode(nodeId)` | — | internes au coordinateur |

Le principal changement est le sens de la remise des tâches. Dans le monolithe, le coordinateur *pousse* la tâche
(`dispatchTaskToNode` appelle `node.receiveTask`). En distribué, `dispatchTaskToNode` dépose toujours la tâche dans une file,
mais cette file reste dans le coordinateur : c'est le participant qui vient la *relever* avec `GetTrainingTask`.
`submitResult` garde la même signature : ses paramètres sont exactement les champs de `SubmitTrainingResultRequest`
(`participant_id`, `job_id`, `round`, `local_model`).

Les exceptions Java deviennent des codes d'erreur gRPC dans `CoordinatorGrpcService` :

| Exception Java | Code gRPC | Exemple |
|---|---|---|
| `register` renvoie `false` | `ALREADY_EXISTS` | id de participant déjà utilisé |
| `JobNotFoundException` | `NOT_FOUND` | job inconnu |
| `IllegalStateException` | `FAILED_PRECONDITION` | démarrer un job sans participant |
| `IllegalArgumentException` | `INVALID_ARGUMENT` | `num_rounds < 1`, nom vide |

## 4. Ce qui ne passe jamais sur le réseau

- `Node.localData` : les données locales restent dans le processus du participant ; c'est le principe de l'apprentissage fédéré.
- `Job.results` (les modèles locaux de chaque participant) : seul leur nombre est envoyé à la CLI.
- `Coordinator.lock`, `Coordinator.listOfNodes`, `Job.tasks`, `Node.taskQueue`, `Task.status` : état interne du coordinateur.
- `AggregationStrategy` : choisie au démarrage du coordinateur, jamais transmise.
