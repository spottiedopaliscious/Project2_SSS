# scripts

Scripts pour préparer le projet, lancer la démo finale et tout tester d'un coup.

Tous les scripts :
- marchent depuis **n'importe quel dossier** : ils se placent eux-mêmes à la racine du dépôt ;
- marchent sur macOS (avec le bash 3.2 installé par défaut) et sous Linux ;
- n'installent **rien sur le système** : seulement dans `.venv/` et dans les dossiers `target/`.

`demo.sh`, `integration_test.sh` et `test_all.sh` prennent l'option `--port` (50051 par défaut).
Si ce port est déjà occupé, ils s'arrêtent avec un message, **sans rien lancer** : ils n'utilisent
jamais un coordinateur qu'ils n'ont pas lancé eux-mêmes. À la fin, et aussi sur Ctrl+C, ils arrêtent
les processus qu'ils ont lancés, et seulement ceux-là : `kill -INT` pour les participants, `kill -TERM`
pour le coordinateur, puis `kill -KILL` si un processus est encore là après 5 s.

| Script | Rôle | Options |
|--------|------|---------|
| `setup.sh` | Tout préparer après un clone : vérifie `java` (17+), `mvn` et `python3` (3.10+), crée `.venv`, installe `requirements.txt`, génère le code Python (`gen_python.sh`), puis `mvn package` dans `monolith/` et `coordinator/`. Peut être relancé sans risque. | aucune |
| `demo.sh` | La démo finale de l'énoncé dans **un seul terminal** (solution de secours) : lance le coordinateur et les participants 1 `[8, 10, 12]` et 2 `[28, 30, 32]` en arrière-plan, puis déroule les 9 étapes avec la CLI et les lignes de log de chaque étape. Affiche « DÉMO RÉUSSIE » si le résultat final vaut 20.0. | `--port N`, `--pause` (Entrée entre deux étapes) |
| `integration_test.sh` | Test d'intégration automatique : un coordinateur (`--round-timeout 5`) et deux participants, puis 5 scénarios (1 round → 20.0 ; 3 rounds à 0.5 → 17.5 ; erreurs de la CLI ; confidentialité des données ; panne d'un participant → `FAILED`). | `--port N` |
| `test_all.sh` | Les 4 suites de tests unitaires (`mvn test` dans `monolith/` et `coordinator/`, `unittest` dans `participant/` et `cli/`), puis `integration_test.sh`. Récapitulatif à la fin. | `--port N` (transmis au test d'intégration) |
| `gen_python.sh` | Régénère le code Python gRPC (`generated/`, partagé par `participant/` et `cli/`) à partir de `proto/federated.proto`. À relancer après chaque modification du `.proto` (`setup.sh` le fait). | aucune (variable `PYTHON` pour un autre interpréteur) |
| `common.sh` | Fonctions communes (options, vérification du port, lancement et arrêt des processus, attentes limitées). Ce n'est pas un programme : les autres scripts le chargent. | — |

Codes de sortie : **0** = réussite ; **1** = échec (outil ou fichier manquant, port occupé, test ou démo
en échec) ; **2** = option invalide ; **130** = interrompu avec Ctrl+C.

Les logs des processus lancés vont dans un dossier temporaire (`mktemp -d`), dont le chemin est affiché ;
ils sont conservés après la fin du script.

## Exemples

```bash
scripts/setup.sh                     # une seule fois après le clone (puis après une modification du code)
scripts/test_all.sh                  # tous les tests ; le test d'intégration utilise le port 50051
scripts/test_all.sh --port 50052     # idem, sur un autre port (si un coordinateur tourne déjà sur 50051)
scripts/integration_test.sh          # seulement le test d'intégration
scripts/demo.sh                      # la démo, d'une traite
scripts/demo.sh --pause              # la démo, étape par étape (Entrée pour continuer)
```

### Exemple : `setup.sh`

```text
[1/5] Vérification des outils
  java    : openjdk version "21.0.5" 2024-10-15 LTS
  mvn     : Apache Maven 3.9.9 (8e8579a9e76f7d015ee5ec7bfcdc97d260186937)
  python3 : Python 3.14.3
[2/5] Environnement Python (.venv)
  .venv existe déjà : conservé.
[3/5] Dépendances Python (requirements.txt, dans .venv)
  grpcio 1.85.4 ; grpcio-tools 1.85.4 ; protobuf 7.36.2
[4/5] Code gRPC Python (generated/)
  ...
[5/5] Compilation et tests Java (mvn package)
  monolith/ ... OK (25 tests, monolith/target/monolith.jar)
  coordinator/ ... OK (34 tests, coordinator/target/coordinator.jar)

Tout est prêt.
```

Si un outil manque, le script dit quoi installer (par exemple `brew install maven` sur macOS,
`sudo apt install maven` sous Linux) et s'arrête.

### Exemple : `test_all.sh --port 50052`

```text
Récapitulatif
  Résultat  Tests  Suite
  OK           25  monolith/ (mvn test)
  OK           34  coordinator/ (mvn test)
  OK           10  participant/ (unittest)
  OK           23  cli/ (unittest)
  OK          5/5  intégration (scripts/integration_test.sh --port 50052)

Toutes les suites sont passées.
```

### Exemple : `integration_test.sh` (extrait)

```text
Scénario e : panne du participant 2 → job FAILED en moins de 15 s, avec le motif
    participant 2 (PID 52709) : arrêté (kill -INT).
    job 3 créé et démarré (1 round(s), learningRate 1.0)
    statut : FAILED après environ 5 s (limite : 15 s)
    motif : round 1 : délai de 5 s dépassé, pas de réponse de : [2]
  → OK

Récapitulatif : 5/5 scénarios réussis
```

### Exemple : `demo.sh` (extrait)

```text
==================================================================
Étape 8/9 : Montrer l'agrégation par le coordinateur
            (Show how the coordinator aggregates the updates)
==================================================================

Le dernier résultat reçu déclenche l'agrégation (MeanStrategy) : (10 + 30) / 2 = 20.

Log du coordinateur :
    [COORDINATOR] 12:47:12.167 Agrégation (MeanStrategy) du round 1/1 du job 1 : 1 -> [10.0], 2 -> [30.0] => modèle global = [w0 = 20.0].
    [COORDINATOR] 12:47:12.167 Job 1 terminé (1 round(s)). Modèle global final : [w0 = 20.0].
...
Résultat final : w0 = 20.0

******************************
*       DÉMO RÉUSSIE         *
******************************
```

Après une modification du code du coordinateur ou du `.proto`, relancez `setup.sh` : `demo.sh` et
`integration_test.sh` utilisent `coordinator/target/coordinator.jar` et le dossier `generated/`
(ils affichent un avertissement s'ils sont plus anciens que le code).
