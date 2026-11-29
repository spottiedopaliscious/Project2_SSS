# miniflower : un mini framework d'apprentissage fédéré avec gRPC

Ce projet est un petit framework d'**apprentissage fédéré**, inspiré de [Flower](https://flower.ai) :
un coordinateur répartit l'entraînement d'un modèle entre plusieurs participants. Chaque participant
entraîne le modèle sur ses propres données, qui ne quittent jamais sa machine. Le coordinateur agrège
ensuite les modèles locaux en un modèle global. L'entraînement est **simulé** : le modèle est un simple
vecteur de nombres, que chaque participant rapproche de la moyenne de ses données locales.

Le projet existe en deux versions :
1. un **monolithe** Java, où tout tourne dans un seul programme, avec un thread par participant ;
2. une **version distribuée**, où le coordinateur (Java), les participants (Python) et un client de
   gestion en ligne de commande (Python) sont des **processus indépendants** qui communiquent par **gRPC**.

## Architecture de la version distribuée

```mermaid
flowchart LR
    CLI["Management Client (CLI)<br/>Python · cli/fl_cli.py<br/>une commande = un appel RPC"]

    subgraph COORD["Coordinator Service · Java · serveur gRPC, port 50051"]
        API["CoordinatorService<br/>7 RPC unaires"]
        CORE["Coordinator<br/>participants, jobs, files de tâches,<br/>agrégation (mean, median, min, max)"]
        API --> CORE
    end

    subgraph PART1["Participant Service 1 · Python"]
        N1["Node 1<br/>train · send_result"]
        D1[("Données locales<br/>[8, 10, 12]<br/>jamais envoyées")]
        D1 -.- N1
    end

    subgraph PART2["Participant Service 2 · Python"]
        N2["Node 2<br/>train · send_result"]
        D2[("Données locales<br/>[28, 30, 32]<br/>jamais envoyées")]
        D2 -.- N2
    end

    CLI -- "RegisterParticipant · ListParticipants<br/>CreateJob · StartTraining · GetTrainingStatus" --> API
    N1 -- "GetTrainingTask (toutes les 1 s)<br/>SubmitTrainingResult (modèle local)" --> API
    N2 -- "GetTrainingTask (toutes les 1 s)<br/>SubmitTrainingResult (modèle local)" --> API
```

Les flèches vont toujours d'un client vers le coordinateur : c'est le **seul serveur** gRPC. Les données
locales restent dans le processus de chaque participant ; sur le réseau ne circulent que des identifiants,
des noms et des paramètres de modèle (par exemple `w0 = 10.0`).

## Organisation du dépôt

| Dossier | Rôle | Langage | Documentation |
|---------|------|---------|---------------|
| `monolith/` | Version monolithique : coordinateur, participants (un thread chacun) et stratégies d'agrégation dans une seule application. | Java 17 (Maven) | [monolith/README.md](monolith/README.md) |
| `coordinator/` | **Coordinator Service** : serveur gRPC, participants inscrits, jobs, files de tâches, agrégation, délai par round. | Java 17 (Maven, gRPC) | [coordinator/README.md](coordinator/README.md) |
| `participant/` | **Participant Service** : un processus par participant ; il garde ses données, entraîne localement et renvoie son modèle local. | Python | [participant/README.md](participant/README.md) |
| `cli/` | **Management Client** : inscrire et lister les participants, créer et démarrer un job, suivre son statut. | Python | [cli/README.md](cli/README.md) |
| `proto/` | Contrat gRPC partagé par tous les composants (`federated.proto`). | Protocol Buffers | [proto/README.md](proto/README.md) |
| `scripts/` | Préparation du projet, démo dans un seul terminal, test d'intégration, lancement de tous les tests. | Bash | [scripts/README.md](scripts/README.md) |

À la racine : `requirements.txt` (dépendances Python). Les dossiers `.venv/` (environnement Python),
`generated/` (code gRPC Python) et `target/` (code compilé, jars) sont créés par l'installation et ne sont
pas versionnés.

## Les 7 opérations gRPC

Toutes sont unaires (une requête, une réponse), dans le service `CoordinatorService` de `proto/federated.proto`.

| RPC | Appelé par | Rôle |
|-----|------------|------|
| `RegisterParticipant` | CLI | Inscrire un participant : son id et son nom, jamais ses données. |
| `ListParticipants` | CLI | Lister les participants inscrits. |
| `CreateJob` | CLI | Créer un job (nombre de rounds, learningRate), qui reste `PENDING` jusqu'à son démarrage. |
| `StartTraining` | CLI | Démarrer un job : le coordinateur dépose une tâche dans la file de chaque participant inscrit. |
| `GetTrainingTask` | Participant, toutes les secondes | Demander une tâche. Réponse : `NOT_REGISTERED`, `NO_TASK`, ou la tâche (job, round, modèle global, learningRate). |
| `SubmitTrainingResult` | Participant | Renvoyer le modèle local calculé pour un round. Le dernier résultat attendu déclenche l'agrégation. |
| `GetTrainingStatus` | CLI | Lire le statut d'un job : round courant, résultats reçus, modèle global (le résultat final), motif d'échec. |

## Prérequis

- **Java 17** ou plus récent (un JDK) ;
- **Maven 3.9.6** ou plus récent (version exigée par le plugin qui génère le code gRPC Java) ;
- **Python 3.10** ou plus récent, avec le module `venv` (version exigée par `grpcio` 1.85.4,
  `grpcio-tools` 1.85.4 et `protobuf` 7.36.2) ;
- une connexion Internet la première fois, pour télécharger les dépendances Maven et Python.

Rien n'est installé sur le système : les paquets Python vont dans `.venv/`, et Maven télécharge lui-même
le compilateur `protoc`.

## Installation

Depuis la racine du dépôt :

```bash
scripts/setup.sh
```

Le script vérifie les outils, puis fait l'équivalent de ces commandes, que l'on peut aussi lancer à la main :

```bash
python3 -m venv .venv                                 # environnement Python du projet
.venv/bin/python -m pip install -r requirements.txt   # grpcio, grpcio-tools, protobuf
scripts/gen_python.sh                                 # code gRPC Python dans generated/
(cd monolith && mvn package)                          # tests + monolith/target/monolith.jar
(cd coordinator && mvn package)                       # tests + coordinator/target/coordinator.jar
```

Ensuite, dans chaque terminal où l'on lance un programme Python : `source .venv/bin/activate`.

## Version monolithique

```bash
java -jar monolith/target/monolith.jar --demo                    # scénario de l'énoncé
java -jar monolith/target/monolith.jar --demo --strategy=median  # autre stratégie (mean, median, min, max)
java -jar monolith/target/monolith.jar                           # menu console
```

Le mode `--demo` inscrit trois participants avec les données `[8, 10, 12]`, `[18, 20, 22]` et `[28, 30, 32]`.
Ils renvoient 10, 20 et 30, et le coordinateur calcule (10 + 20 + 30) / 3 = **20**. Le menu permet
d'inscrire un participant, de lister les participants, de créer, démarrer et suivre un job ; `0` quitte.

## Démo de la version distribuée (4 terminaux)

Un terminal par processus, depuis la racine du dépôt. Le venv doit être activé dans les terminaux 2, 3 et 4.

```bash
# Terminal 1 : le coordinateur
java -jar coordinator/target/coordinator.jar --port 50051 --strategy mean

# Terminal 2 et terminal 3 : deux participants indépendants
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32

# Terminal 4 : le client de gestion
python cli/fl_cli.py register --id 1 --name A
python cli/fl_cli.py register --id 2 --name B
python cli/fl_cli.py list
python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
python cli/fl_cli.py start --job 1
python cli/fl_cli.py status --job 1        # FINISHED, « Résultat final : w0 = 20.0 »
```

Le participant 1 renvoie 10, le participant 2 renvoie 30 : (10 + 30) / 2 = **20**. Les logs de chaque terminal
montrent les tâches remises par le coordinateur, l'entraînement local, les résultats reçus et l'agrégation.
Si `status` affiche encore `IN_PROGRESS`, il suffit de le relancer une seconde plus tard, ou d'utiliser
`python cli/fl_cli.py watch --job 1`. Ctrl+C arrête chaque processus.

Variante à 3 rounds, suivie en direct : `create-job --rounds 3 --learning-rate 0.5`, puis `start` et `watch` ;
le modèle passe de 10 à 15, puis 17.5.

Si le port 50051 est déjà occupé, lancer le coordinateur avec `--port 50052` et ajouter
`--coordinator localhost:50052` aux commandes des participants et de la CLI.

**Solution de secours, dans un seul terminal :** `scripts/demo.sh` lance lui-même le coordinateur et les
deux participants, puis déroule les 9 étapes de la démonstration, avec les lignes de log de chaque étape.
Il affiche « DÉMO RÉUSSIE » si le résultat final vaut 20.0. Options : `--pause` (Entrée entre deux étapes)
et `--port N`.

## Tests

```bash
scripts/test_all.sh                 # les 4 suites unitaires, puis le test d'intégration (port 50051)
scripts/test_all.sh --port 50052    # si le port 50051 est déjà occupé
```

Chaque suite peut aussi être lancée seule :

| Suite | Commande | Tests |
|-------|----------|-------|
| Monolithe | `cd monolith && mvn test` | 25 |
| Coordinateur | `cd coordinator && mvn test` | 34 |
| Participant | `python -m unittest discover -s participant -v` (racine du dépôt, venv activé) | 10 |
| CLI | `python -m unittest discover -s cli -v` (racine du dépôt, venv activé) | 23 |
| Intégration | `scripts/integration_test.sh --port 50052` (vrais processus) | 5 scénarios |

Le test d'intégration lance un coordinateur et deux participants, puis vérifie :
- le résultat 20.0 avec 1 round ;
- le résultat 17.5 avec 3 rounds à learningRate 0.5 ;
- les erreurs de la CLI ;
- l'absence des données locales dans le log du coordinateur ;
- le passage en `FAILED` quand un participant tombe en panne.

## Choix principaux

- **Les participants viennent chercher leurs tâches.** Ils sont des clients gRPC, comme le demande
  l'énoncé, et appellent `GetTrainingTask` toutes les secondes. Le coordinateur dépose chaque tâche dans
  une file propre à chaque participant. La tâche part donc bien du coordinateur, **dans la réponse** à
  `GetTrainingTask`.
- **Des rounds pilotés par les résultats.** Le dernier résultat attendu déclenche l'agrégation, puis le
  round suivant, ou la fin du job.
- **Un délai maximum par round** (`--round-timeout`, 30 s par défaut). Un participant qui ne répond pas
  (processus arrêté, panne) fait passer le job en `FAILED`, avec un motif lisible
  (« pas de réponse de : [2] ») renvoyé par `GetTrainingStatus`.
- **Plusieurs stratégies d'agrégation** (patron Stratégie) : moyenne (par défaut), médiane, minimum,
  maximum, choisies au démarrage du coordinateur (`--strategy`).
- **Les données locales ne sont jamais envoyées.** Aucun message du contrat n'a de champ pour elles, le
  coordinateur ne les affiche jamais, et des tests le vérifient.
- **Entraînement simulé** : pour chaque paramètre w du modèle global,
  `w_local = w + learningRate × (moyenne des données locales − w)`.
- **Erreurs** : codes de statut gRPC standard (`ALREADY_EXISTS`, `NOT_FOUND`, `FAILED_PRECONDITION`,
  `INVALID_ARGUMENT`), que la CLI traduit en messages en français.

## Windows

Les scripts de `scripts/` sont écrits en bash. Sous Windows, il faut utiliser **WSL** ou **Git Bash**, ou
lancer les commandes à la main :
- créer et activer le venv : `python -m venv .venv`, puis `.venv\Scripts\activate` ;
- installer les dépendances : `python -m pip install -r requirements.txt` ;
- générer le code Python (l'équivalent de `scripts/gen_python.sh`), une fois le dossier `generated` créé :
  `python -m grpc_tools.protoc -I proto --python_out=generated --pyi_out=generated --grpc_python_out=generated proto/federated.proto` ;
- compiler : `cd monolith` puis `mvn package`, et de même dans `coordinator`.

Les commandes `java -jar …`, `python participant/participant.py …` et `python cli/fl_cli.py …` restent les mêmes.
