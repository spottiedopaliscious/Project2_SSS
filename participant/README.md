# participant (Python)

Participant Service de la version distribuée (phase 2). Chaque participant est un **processus
indépendant** et un **client gRPC** du coordinateur :

1. il garde ses **données locales** dans son processus (elles ne sont **jamais envoyées**) ;
2. il demande une tâche au coordinateur toutes les secondes (`GetTrainingTask`) ;
3. quand une tâche arrive, il entraîne localement le modèle reçu ;
4. il renvoie son **modèle local** au coordinateur (`SubmitTrainingResult`).

Les messages envoyés ne contiennent que l'id du participant, le job, le round et les paramètres
du modèle (ex. `[w0 = 10.0]`).

## Installation

Une seule fois, depuis la **racine du dépôt** :

```bash
python3 -m venv .venv                         # crée le venv du projet
source .venv/bin/activate                     # l'active (à refaire dans chaque terminal)
python -m pip install -r requirements.txt     # grpcio, grpcio-tools, protobuf
scripts/gen_python.sh                         # génère le code gRPC dans generated/
```

`scripts/gen_python.sh` crée `generated/federated_pb2.py` (messages), `generated/federated_pb2_grpc.py`
(stub du coordinateur) et `generated/federated_pb2.pyi` à partir de `proto/federated.proto`.
Ce dossier `generated/` est **partagé** par les participants et par le client de gestion (`cli/`) :
le code n'existe qu'en un seul exemplaire. Il n'est pas versionné : on le régénère après chaque
modification du `.proto`.

## Lancer un participant

Depuis la racine du dépôt, venv activé :

```bash
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32 --coordinator localhost:50051 --poll-interval 1
```

| Option | Valeur par défaut | Rôle |
|--------|-------------------|------|
| `--id` | (obligatoire) | identifiant du participant ; c'est le même id qu'on inscrit avec la CLI |
| `--data` | (obligatoire) | données locales, une liste de nombres ; elles restent dans ce processus |
| `--coordinator` | `localhost:50051` | adresse du coordinateur |
| `--poll-interval` | `1` | secondes entre deux appels à `GetTrainingTask` |

**Ctrl+C** arrête le participant proprement.

### Ce que fait la boucle

À chaque appel de `GetTrainingTask`, le coordinateur répond par un état :

| Réponse | Ce que fait le participant |
|---------|----------------------------|
| `NOT_REGISTERED` | Affiche « en attente d'inscription », puis réessaie. |
| `NO_TASK` | Affiche « inscrit, en attente de tâche », puis réessaie. |
| `TASK` + `TRAIN` | Entraîne localement, envoie le résultat (`SubmitTrainingResult`), affiche la réponse du coordinateur (`accepted` et `message`). |
| `TASK` + `STOP` | S'arrête. |
| erreur gRPC (ex. `UNAVAILABLE`, coordinateur arrêté) | Affiche l'erreur, puis réessaie sans s'arrêter. |

Chaque message d'état n'est affiché **qu'une fois**, au moment où l'état change : pas une ligne par seconde.
Si l'envoi d'un résultat échoue, le participant l'affiche et continue ; le coordinateur, qui n'a pas reçu
ce résultat, fera passer le job en `FAILED` après son délai par round.

**Entraînement local (simulé)**, pour chaque paramètre `w` du modèle global reçu :
`w_local = w + learningRate × (moyenne(données locales) − w)`.
Avec `learningRate = 1`, le participant renvoie la moyenne de ses données : 10 pour `[8, 10, 12]`.

### Exemple de logs

Les données locales ne sont affichées que dans le terminal du participant.

```text
[PARTICIPANT 1] 11:59:59.815 Participant Service démarré (PID 56593).
[PARTICIPANT 1] 11:59:59.815 Coordinateur : localhost:50051, appel de GetTrainingTask toutes les 1.0 s.
[PARTICIPANT 1] 11:59:59.816 Données locales (gardées dans ce processus, jamais envoyées) : [8.0, 10.0, 12.0]
[PARTICIPANT 1] 11:59:59.820 Réponse NOT_REGISTERED : en attente d'inscription (l'id 1 doit être inscrit avec la CLI).
[PARTICIPANT 1] 12:00:03.830 Réponse NO_TASK : inscrit, en attente de tâche.
[PARTICIPANT 1] 12:00:08.824 Tâche reçue du coordinateur : job 1, round 1, w = [0.0], learningRate = 1.0
[PARTICIPANT 1] 12:00:08.824 Entraînement local : moyenne = 10.0 → w_local = [10.0]
[PARTICIPANT 1] 12:00:08.829 Résultat envoyé au coordinateur : job 1, round 1, w_local = [10.0]
[PARTICIPANT 1] 12:00:08.829 Réponse du coordinateur : accepted = true, message = « résultat 1/2 reçu pour le round 1 »
[PARTICIPANT 1] 12:00:12.072 Arrêt demandé (Ctrl+C) : fin du participant.
```

## Tester

### Tests unitaires

Depuis la racine du dépôt, venv activé (et code généré avec `scripts/gen_python.sh`) :

```bash
python -m unittest discover -s participant -v
```

Les tests n'utilisent pas le réseau : un faux stub joue le rôle du coordinateur.

| Classe de test | Ce qu'elle vérifie |
|----------------|--------------------|
| `TrainTest` | La formule de `train()` : 10 pour `[8, 10, 12]` avec `learningRate = 1` ; 5 avec `learningRate = 0.5` depuis `w = 0` ; chaque paramètre du modèle est entraîné. |
| `RunLoopTest` | La boucle face aux états `NOT_REGISTERED`, `NO_TASK`, `TASK` (`TRAIN` puis `STOP`) : chaque message affiché une seule fois, contenu du résultat envoyé, ordre des messages, coordinateur injoignable, plusieurs rounds. |
| `PrivacyTest` | Aucun message envoyé ne contient les données locales (ni dans les champs, ni dans les octets envoyés) ; pas d'accès public aux données. |

### Essai avec le vrai coordinateur

En attendant la CLI, l'inscription et le job se font avec un petit appel Python direct au stub.
Un terminal par processus, depuis la racine du dépôt, venv activé :

```bash
# Terminal 1 : le coordinateur
java -jar coordinator/target/coordinator.jar

# Terminal 2 et terminal 3 : les deux participants
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32
```

```bash
# Terminal 4 : inscrire les participants, créer et démarrer un job (1 round, learningRate 1.0)
python - <<'EOF'
import sys; sys.path.insert(0, "generated")
import grpc, federated_pb2 as pb, federated_pb2_grpc as pb_grpc
stub = pb_grpc.CoordinatorServiceStub(grpc.insecure_channel("localhost:50051"))
stub.RegisterParticipant(pb.RegisterParticipantRequest(participant_id=1, name="A"))
stub.RegisterParticipant(pb.RegisterParticipantRequest(participant_id=2, name="B"))
job_id = stub.CreateJob(pb.CreateJobRequest(num_rounds=1, learning_rate=1.0)).job_id
print(stub.StartTraining(pb.StartTrainingRequest(job_id=job_id)))
EOF

# Terminal 4 : statut du job 1 ; résultat attendu : FINISHED, modèle global w0 = 20
python - <<'EOF'
import sys; sys.path.insert(0, "generated")
import grpc, federated_pb2 as pb, federated_pb2_grpc as pb_grpc
stub = pb_grpc.CoordinatorServiceStub(grpc.insecure_channel("localhost:50051"))
print(stub.GetTrainingStatus(pb.GetTrainingStatusRequest(job_id=1)))
EOF
```

Le participant 1 renvoie 10, le participant 2 renvoie 30 : (10 + 30) / 2 = **20**.
Ctrl+C dans chaque terminal arrête les processus.

## Organisation du code

```
participant/
├── participant.py        options (--id, --data, --coordinator, --poll-interval), classe Node, main()
└── test_participant.py   tests unittest avec un faux stub du coordinateur
```

La classe `Node` reprend le diagramme en `snake_case` : `node_id`, `local_data` (privée), `get_id()`,
`run()`, `train(task)`, `send_result(result)`, plus `current_task` (la tâche en cours). Son attribut
`coordinator` est le stub gRPC du coordinateur. Les messages utilisés (`TrainingTask`, `Model`…) sont
ceux du code généré : le participant n'a pas besoin d'autres classes.
