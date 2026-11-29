# coordinator (Java)

Coordinator Service de la version distribuée (phase 2) : un **serveur gRPC** (port 50051 par défaut)
qui implémente le service `CoordinatorService` défini dans `proto/federated.proto`.

Il garde en mémoire les participants inscrits et les jobs. Il dépose les tâches d'entraînement dans
la file de chaque participant, les remet quand le participant les demande (`GetTrainingTask`),
collecte les résultats (`SubmitTrainingResult`) et agrège le modèle global.
Il ne reçoit jamais les données locales des participants : seulement leur id, leur nom et les
paramètres qu'ils calculent.

## Prérequis

- Java 17 ou plus récent (`java -version`)
- Maven 3.9.6 ou plus récent (`mvn -v`), exigé par le plugin qui génère le code gRPC

Rien d'autre à installer : Maven télécharge lui-même `protoc` et le plugin gRPC pour générer le code
Java à partir de `../proto/federated.proto`.

Toutes les commandes ci-dessous se lancent depuis le dossier `coordinator/`.

## Compiler

```bash
mvn package
```

Cette commande génère le code gRPC, compile, lance les tests et produit **`target/coordinator.jar`**,
un jar autonome qui contient toutes les dépendances (gRPC, protobuf, Netty).
Pour aller plus vite sans les tests : `mvn package -DskipTests`.
Pour seulement régénérer le code à partir du `.proto` : `mvn generate-sources`
(fichiers dans `target/generated-sources/protobuf/`, jamais modifiés à la main ni commités).

## Lancer le serveur

```bash
java -jar target/coordinator.jar
java -jar target/coordinator.jar --port 50051 --strategy median --round-timeout 10
```

| Option | Valeur par défaut | Rôle |
|--------|-------------------|------|
| `--port` | `50051` | port d'écoute du serveur gRPC |
| `--strategy` | `mean` | stratégie d'agrégation : `mean`, `median`, `min` ou `max` (une seule, choisie au démarrage) |
| `--round-timeout` | `30` | délai maximum d'un round, en secondes ; au-delà, le job passe en `FAILED` |
| `--help` | | affiche l'aide |

La forme `--option=valeur` est aussi acceptée (ex. `--strategy=median`).

Au démarrage, le serveur affiche son PID, son port, sa stratégie et son délai par round.
**Ctrl+C** l'arrête proprement : le veilleur des délais s'arrête, puis le serveur laisse les appels en
cours se terminer (5 s au maximum).

Exemple de logs (démo : A renvoie 10, B renvoie 30) :

```text
[COORDINATOR] 17:10:30.435 Coordinator Service démarré (PID 37741).
[COORDINATOR] 17:10:30.441 Serveur gRPC en écoute sur le port 50051, stratégie MeanStrategy, délai maximum par round : 30 s.
[COORDINATOR] 17:10:31.205 Participant 1 (A) inscrit.
[COORDINATOR] 17:10:31.214 Job 1 démarré avec 2 participant(s) : [1, 2].
[COORDINATOR] 17:10:31.217 Tâche 1 (TRAIN) déposée dans la file du participant 1 (A) : job 1, round 1.
[COORDINATOR] 17:10:31.220 Tâche 1 (TRAIN) remise au participant 1 (A) via GetTrainingTask : job 1, round 1, w = [0.0], learningRate = 1.0.
[COORDINATOR] 17:10:31.224 Résultat reçu (participant 1 (A), job 1, round 1) : [10.0] (1/2).
[COORDINATOR] 17:10:31.227 Résultat reçu (participant 2 (B), job 1, round 1) : [30.0] (2/2).
[COORDINATOR] 17:10:31.228 Agrégation (MeanStrategy) du round 1/1 du job 1 : 1 -> [10.0], 2 -> [30.0] => modèle global = [w0 = 20.0].
[COORDINATOR] 17:10:31.228 Job 1 terminé (1 round(s)). Modèle global final : [w0 = 20.0].
```

Les demandes de tâche sans réponse (« pas de tâche ») ne sont pas journalisées : il y en a une par
seconde et par participant.

## Lancer les tests

```bash
mvn test                                    # tous les tests (34)
mvn test -Dtest=CoordinatorTest             # une seule classe de test
mvn test -Dtest=CoordinatorGrpcServiceTest
```

| Classe de test | Ce qu'elle vérifie |
|----------------|--------------------|
| `CoordinatorTest` | Sans réseau : A (10) et B (30) donnent 20 ; les 3 états de `getTrainingTask` ; résultats ignorés avec leur raison ; 2 rounds à `learningRate = 0.5` (10 puis 15) ; délai par round dépassé → `FAILED` avec le motif (horloge de test : pas besoin d'attendre 30 s) ; retrait d'un participant ; erreurs (dont un id de participant inférieur à 1, refusé). |
| `CoordinatorGrpcServiceTest` | Vrai serveur et vrai client gRPC « en mémoire » (sans port réseau) : les 7 RPC, les codes d'erreur `ALREADY_EXISTS`, `NOT_FOUND`, `FAILED_PRECONDITION`, `INVALID_ARGUMENT`, et le motif d'échec renvoyé par `GetTrainingStatus`. |
| `ProtoConverterTest` | Conversions `Model` ↔ `FederatedProto.Model`, `Status` ↔ `FederatedProto.Status`, `TaskType` ↔ `FederatedProto.TaskType`. |
| `NodeTest` | La file de tâches du représentant d'un participant. |
| `ModelTest`, `AggregationStrategyTest` | Les mêmes tests que dans le monolithe (classes copiées). |

## Organisation du code

```
src/main/java/miniflower/coordinator/
├── Coordinator.java          participants, jobs, files de tâches, résultats, agrégation, délai par round
├── Node.java                 représentant d'un participant distant : id, nom, file de tâches (pas de données)
├── Job.java                  un entraînement fédéré (rounds, statut, tâches, résultats, modèle, motif d'échec)
├── Task.java, TrainingTask.java, TaskType.java, Status.java
├── TaskPoll.java             réponse de getTrainingTask : NOT_REGISTERED, NO_TASK ou TASK (+ la tâche)
├── SubmitOutcome.java        réponse de submitResult : accepté ou non, avec la raison
├── JobNotFoundException.java job inconnu (devient NOT_FOUND en gRPC)
├── model/                    Model, Param, ModelParam (copiés du monolithe)
├── strategy/                 AggregationStrategy et les 4 stratégies (copiées du monolithe)
└── server/
    ├── CoordinatorServer.java       programme principal : options, serveur gRPC, veilleur, Ctrl+C
    ├── CoordinatorGrpcService.java  couche gRPC : un RPC = un appel au Coordinator (aucune logique métier)
    └── ProtoConverter.java          conversions objets métier ↔ messages FederatedProto
```

Les classes métier sont une copie adaptée de celles du monolithe (`../monolith/`), qui reste inchangé.
Dans le code, `FederatedProto.TrainingTask` est le message réseau et `TrainingTask` l'objet métier.

## Fonctionnement

1. La CLI inscrit un participant (`RegisterParticipant`) : le coordinateur crée son représentant
   (`Node` : id, nom, file vide).
2. `CreateJob` crée un job `PENDING` ; `StartTraining` fixe ses participants, le passe en `IN_PROGRESS`
   et dépose une `TrainingTask` (round 1) dans la file de chacun.
3. Chaque participant appelle `GetTrainingTask` toutes les secondes. Quand une tâche l'attend, elle lui est
   remise **dans la réponse** et passe `IN_PROGRESS`.
4. Le participant renvoie son modèle local (`SubmitTrainingResult`). Le dernier résultat attendu déclenche
   l'agrégation, puis le round suivant ou la fin du job (`FINISHED`).
5. Un « veilleur » vérifie toutes les secondes la durée des rounds : un round qui dépasse `--round-timeout`
   fait passer le job en `FAILED`, avec un motif (ex. « round 1 : délai de 30 s dépassé, pas de réponse
   de : [2] ») renvoyé par `GetTrainingStatus`. Les tâches d'un job en échec ne sont plus remises.

Plusieurs RPC peuvent arriver en même temps : toutes les modifications d'état du `Coordinator` se font
sous un `ReentrantLock`.
