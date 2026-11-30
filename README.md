# Mini Flower : un framework minimal d'apprentissage fédéré avec gRPC

## Le projet

Une plateforme d'apprentissage fédéré très simplifiée, inspirée de [Flower](https://flower.ai).
Plusieurs participants gardent leurs données **en local**, s'entraînent en local et n'envoient au
coordinateur que les **paramètres de leur modèle**. Le coordinateur les agrège (FedAvg : la moyenne)
pour obtenir le modèle global.

Le « modèle » est volontairement un seul nombre `w0`. Exemple de l'énoncé : trois participants
renvoient 10, 20 et 30, le modèle global vaut `(10 + 20 + 30) / 3 = 20`.

Le projet existe en deux versions :

| | Phase 1 : monolithe | Phase 2 : distribué |
|---|---|---|
| Dossier | `monolith/` | `coordinator/`, `participant/`, `cli/`, `proto/` |
| Processus | un seul (une JVM) | 4 processus indépendants (coordinateur, 2 participants, CLI) |
| Concurrence | un thread par participant + le coordinateur | un processus par composant |
| Communication | appels de méthodes en mémoire | **uniquement gRPC** (Protocol Buffers) |
| Langages | Java 17 | Java 17 (coordinateur) + Python 3 (participants, CLI) |

Exigences de l'énoncé couvertes par la phase 2 : gRPC + Protocol Buffers, deux langages (Java et Python),
processus indépendants, et les deux implémentations (monolithique et distribuée).

### Architecture distribuée

- **Coordinator Service** (Java, serveur gRPC sur le port 50051) : inscrit les participants, gère les jobs,
  dépose les tâches d'entraînement, agrège les résultats (`--strategy mean|median|min|max`).
  Il réutilise la logique du monolithe (`Coordinator`, `Job`, `TrainingTask`, stratégies d'agrégation).
- **Participant Service** (Python) : garde ses données locales dans son processus, demande une tâche
  au coordinateur toutes les secondes (`GetTrainingTask`), s'entraîne et renvoie son modèle local
  (`SubmitTrainingResult`).
- **Management Client** (CLI Python) : inscrit les participants, crée et démarre les jobs, affiche leur statut.

## Organisation du dépôt

```
monolith/      Phase 1 : le monolithe Java (Maven, JUnit)
proto/         Le contrat gRPC partagé : federated.proto
coordinator/   Phase 2 : le Coordinator Service Java (serveur gRPC)
participant/   Phase 2 : le Participant Service Python (client gRPC)
cli/           Phase 2 : le Management Client Python (client gRPC)
scripts/       Préparation, tests et démo (bash, Linux et macOS)
docs/          Diagrammes, correspondance classes / protobuf, workflow, prompts IA
```

Chaque dossier a son propre README avec les détails (options, organisation du code, tests).

## Le contrat gRPC

Le fichier [`proto/federated.proto`](proto/federated.proto) définit un service, `CoordinatorService`,
avec 7 RPC unaires. Il génère le code Java du coordinateur et le code Python des participants et de la CLI.

| RPC | Appelé par | Rôle |
|---|---|---|
| `RegisterParticipant` | CLI | inscrire un participant (id et nom, jamais ses données) |
| `ListParticipants` | CLI | lister les participants inscrits |
| `CreateJob` | CLI | créer un job (nombre de rounds, learning rate) |
| `StartTraining` | CLI | démarrer un job : une tâche est déposée pour chaque participant |
| `GetTrainingStatus` | CLI | statut, round courant et modèle global d'un job |
| `GetTrainingTask` | participant | relever sa tâche : `TASK`, `NO_TASK` ou `NOT_REGISTERED` |
| `SubmitTrainingResult` | participant | renvoyer le modèle local calculé pour un round |

## Lancer le projet sous Linux et macOS

Prérequis : Java 17 ou plus récent, Maven, Python 3.9 ou plus récent.

```bash
scripts/setup.sh       # une seule fois : .venv, dépendances, code gRPC Python, compilation et tests Java
scripts/demo.sh        # la démo complète dans un seul terminal
scripts/test_all.sh    # tous les tests (unitaires et intégration)
```

Monolithe seul :

```bash
java -jar monolith/target/monolith.jar --demo
```

Démo distribuée dans 4 terminaux (venv activé avec `source .venv/bin/activate`) :

```bash
# Terminal 1 : le coordinateur
java -jar coordinator/target/coordinator.jar --port 50051 --strategy mean

# Terminaux 2 et 3 : les deux participants
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32

# Terminal 4 : la CLI
python cli/fl_cli.py register --id 1 --name A
python cli/fl_cli.py register --id 2 --name B
python cli/fl_cli.py list
python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
python cli/fl_cli.py start --job 1
python cli/fl_cli.py status --job 1
```

Voir [`scripts/README.md`](scripts/README.md) pour les options des scripts.

## Lancer le projet sous Windows (invite de commandes cmd)

Les scripts de `scripts/` (`setup.sh`, `demo.sh`, `test_all.sh`) sont écrits pour Linux et macOS.
Sous Windows, les commandes ci-dessous font la même chose dans l'invite de commandes (cmd), sans bash.
Toutes se lancent depuis la racine du dépôt. Les lignes `REM` sont des commentaires.

### Prérequis

- Java 17 ou plus récent (`java -version`)
- Maven (`mvn -v`), par exemple avec `scoop install maven`
- Python 3.9 ou plus récent (`python --version`)

Si `mvn -v` affiche une version de Java inférieure à 17, indiquez à Maven le bon JDK pour la session
(adaptez le chemin à votre installation) :

```bat
set JAVA_HOME=C:\Program Files\Java\jdk-21
```

### Préparation (une seule fois)

```bat
REM 1. Environnement Python et dépendances gRPC
python -m venv .venv
.venv\Scripts\python.exe -m pip install -r requirements.txt

REM 2. Code gRPC Python généré à partir de proto\federated.proto
if not exist generated mkdir generated
.venv\Scripts\python.exe -m grpc_tools.protoc -I proto --python_out=generated --pyi_out=generated --grpc_python_out=generated proto\federated.proto

REM 3. Compilation et tests Java : produit monolith\target\monolith.jar et coordinator\target\coordinator.jar
mvn -f monolith\pom.xml package
mvn -f coordinator\pom.xml package
```

### Monolithe (phase 1)

```bat
java -jar monolith\target\monolith.jar --demo
```

### Démo distribuée (phase 2) : 4 terminaux

Ouvrez 4 fenêtres cmd à la racine du dépôt. Dans chacune, `chcp 65001` affiche correctement les accents.

```bat
REM Terminal 1 : le coordinateur (serveur gRPC Java, port 50051)
java -Dstdout.encoding=UTF-8 -jar coordinator\target\coordinator.jar --port 50051 --strategy mean

REM Terminal 2 : participant 1 (Python), données locales 8 10 12
.venv\Scripts\python.exe participant\participant.py --id 1 --data 8 10 12

REM Terminal 3 : participant 2 (Python), données locales 28 30 32
.venv\Scripts\python.exe participant\participant.py --id 2 --data 28 30 32

REM Terminal 4 : le client de gestion (CLI Python)
.venv\Scripts\python.exe cli\fl_cli.py register --id 1 --name A
.venv\Scripts\python.exe cli\fl_cli.py register --id 2 --name B
.venv\Scripts\python.exe cli\fl_cli.py list
.venv\Scripts\python.exe cli\fl_cli.py create-job --rounds 1 --learning-rate 1.0
.venv\Scripts\python.exe cli\fl_cli.py start --job 1
.venv\Scripts\python.exe cli\fl_cli.py status --job 1
```

Ctrl+C dans chaque terminal arrête les processus.

### Tests

```bat
REM Java : monolithe et coordinateur
mvn -f monolith\pom.xml test
mvn -f coordinator\pom.xml test

REM Python : participant et CLI
.venv\Scripts\python.exe -m unittest discover -s participant
.venv\Scripts\python.exe -m unittest discover -s cli
```

## Résultat attendu de la démo

Le participant 1 calcule 10 (moyenne de 8, 10, 12), le participant 2 calcule 30, le coordinateur agrège
`(10 + 30) / 2 = 20`. Si `status` affiche encore `IN_PROGRESS`, relancez la commande. Extrait des logs :

```
[COORDINATOR] Serveur gRPC en écoute sur le port 50051, stratégie MeanStrategy, délai maximum par round : 30 s.
[PARTICIPANT 1] Réponse NOT_REGISTERED : en attente d'inscription (l'id 1 doit être inscrit avec la CLI).
[COORDINATOR] Participant 1 (A) inscrit.
[COORDINATOR] Participant 2 (B) inscrit.
[COORDINATOR] Job 1 créé : 1 round(s), learningRate = 1.0, modèle initial = [w0 = 0.0].
[COORDINATOR] Job 1 démarré avec 2 participant(s) : [1, 2].
[COORDINATOR] Tâche 1 (TRAIN) remise au participant 1 (A) via GetTrainingTask : job 1, round 1, w = [0.0], learningRate = 1.0.
[PARTICIPANT 1] Entraînement local : moyenne = 10.0 → w_local = [10.0]
[PARTICIPANT 1] Résultat envoyé au coordinateur : job 1, round 1, w_local = [10.0]
[PARTICIPANT 2] Résultat envoyé au coordinateur : job 1, round 1, w_local = [30.0]
[COORDINATOR] Agrégation (MeanStrategy) du round 1/1 du job 1 : 1 -> [10.0], 2 -> [30.0] => modèle global = [w0 = 20.0].
[COORDINATOR] Job 1 terminé (1 round(s)). Modèle global final : [w0 = 20.0].
```

Côté CLI, `status --job 1` affiche `Statut : FINISHED` et `Résultat final : w0 = 20.0`.
Chaque processus affiche son PID au démarrage : ce sont bien des processus indépendants.

## Tests

| Composant | Tests | Outil |
|---|---|---|
| `monolith/` | 25 | JUnit (`mvn test`) |
| `coordinator/` | 34 | JUnit (`mvn test`) |
| `participant/` | 10 | `unittest` |
| `cli/` | 23 | `unittest` |
| intégration | 5 scénarios | `scripts/integration_test.sh` (Linux, macOS) |

## Livrables

| Livrable | Emplacement |
|---|---|
| 1. Architecture monolithique et distribuée | [`docs/architecture-monolith.png`](docs/architecture-monolith.png), [`docs/architecture-distributed.png`](docs/architecture-distributed.png) |
| 2. Diagramme de classes et correspondance avec Protocol Buffers | [`docs/class-diagram.png`](docs/class-diagram.png), [`docs/protobuf-mapping.md`](docs/protobuf-mapping.md) |
| 3. Contrat gRPC | [`proto/federated.proto`](proto/federated.proto) |
| 4. Prompts IA | [`docs/ai-prompts.md`](docs/ai-prompts.md) |
| 5. Workflow de développement | [`docs/workflow.md`](docs/workflow.md) |
| 6. Code source et instructions | les dossiers ci-dessus et ce README |
| 7. Démo | sections « Lancer le projet » et « Résultat attendu de la démo » |
