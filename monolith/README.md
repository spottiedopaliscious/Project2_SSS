# monolith (Java)

Version monolithique (phase 1) du mini framework d'apprentissage fédéré.
Le coordinateur, les participants et les stratégies d'agrégation tournent
dans une seule application Java ; chaque participant s'exécute dans son propre thread.

## Prérequis

- Java 17 ou plus récent (`java -version`)
- Maven 3.9 ou plus récent (`mvn -v`)

Toutes les commandes ci-dessous se lancent depuis le dossier `monolith/`.

## Compiler

```bash
mvn package
```

Cette commande compile le code, lance les tests et produit `target/monolith.jar`.
Pour compiler sans lancer les tests : `mvn package -DskipTests`.

## Lancer la démonstration

```bash
java -jar target/monolith.jar --demo
```

Scénario joué : trois participants A, B et C, avec les données locales
`[8, 10, 12]`, `[18, 20, 22]` et `[28, 30, 32]`. Avec 1 round et `learningRate = 1`,
ils renvoient 10, 20 et 30 ; le coordinateur calcule la moyenne `(10 + 20 + 30) / 3 = 20`.
Les logs montrent chaque étape : inscription, création du job, tâches envoyées,
entraînement local, résultats reçus, agrégation et résultat final.

Choisir une autre stratégie d'agrégation (moyenne par défaut) :

```bash
java -jar target/monolith.jar --demo --strategy=median   # ou min, max, mean
```

## Lancer le menu console

```bash
java -jar target/monolith.jar
```

Le menu permet de :

1. inscrire un participant (id, nom, données locales séparées par des espaces, ex. `8 10 12`) ;
2. lister les participants (id et nom ; les données locales restent dans chaque participant) ;
3. créer un job (nombre de rounds, learningRate ; Entrée = valeurs par défaut 1 et 1.0) ;
4. démarrer un job ;
5. voir le statut d'un job (statut, round courant, participants, modèle global).

`0` (ou Ctrl+D) quitte le programme et arrête proprement les threads des participants.
L'option `--strategy=...` fonctionne aussi avec le menu.

## Lancer les tests

```bash
mvn test                          # tous les tests
mvn test -Dtest=CoordinatorTest   # une seule classe de test
```

Tests fournis :

- `AggregationStrategyTest` : chaque stratégie (moyenne, médiane, min, max) et les cas d'erreur ;
- `ModelTest` : conversion `Model` ↔ `float[]` (paramètres `w0`, `w1`, ...) ;
- `NodeTest` : entraînement local simulé ;
- `CoordinatorTest` : scénario 10 / 20 / 30 → 20, plusieurs rounds (`learningRate = 0.5` :
  10 après le round 1, puis 15 après le round 2), règles d'inscription, de démarrage et de résultats.

## Organisation du code

```
src/main/java/miniflower/monolith/
├── MonolithApp.java        point d'entrée : --demo et menu console
├── Coordinator.java        participants, jobs, distribution des tâches, résultats, agrégation
├── Node.java               participant : file de tâches, entraînement local, envoi du résultat
├── Job.java                un entraînement fédéré (rounds, statut, tâches, résultats, modèle global)
├── Task.java               tâche générique (id, participant, type, statut)
├── TrainingTask.java       tâche d'entraînement (job, round, paramètres du modèle, learningRate)
├── TaskType.java           TRAIN, STOP
├── Status.java             PENDING, IN_PROGRESS, FINISHED, STOPPED, FAILED
├── model/                  Model, Param, ModelParam
└── strategy/               AggregationStrategy, MeanStrategy, MedianStrategy, MinStrategy, MaxStrategy
```

## Fonctionnement

1. Chaque participant (`Node`) est inscrit auprès du `Coordinator`, puis lancé dans son propre thread.
2. `createJob` crée un job `PENDING` avec le modèle initial `[w0 = 0.0]`.
3. `startJob` fixe la liste des participants du job, passe le job en `IN_PROGRESS`
   et envoie une `TrainingTask` (round 1) à chaque participant avec `dispatchTaskToNode`.
4. Chaque participant prend sa tâche dans sa file, calcule
   `w_local = w + learningRate × (moyenne(données locales) − w)` et renvoie le résultat (`submitResult`).
5. Quand tous les résultats du round sont arrivés, le coordinateur agrège (`aggregate`),
   puis envoie le round suivant, ou termine le job (`FINISHED`) après le dernier round.
6. À la sortie, une tâche `STOP` arrête chaque thread participant.

Principe de l'apprentissage fédéré : le coordinateur ne lit, n'affiche et n'utilise jamais les
données locales d'un participant. Il ne reçoit que les paramètres calculés par chacun ;
seul le participant affiche ses propres données, dans ses logs `[Participant …]`.

Toutes les modifications d'état du coordinateur se font sous un `ReentrantLock`.
Si un participant est retiré pendant un job en cours, ce job passe en `FAILED`.
