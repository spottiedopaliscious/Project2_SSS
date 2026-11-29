# cli (Python)

Management Client de la version distribuée (phase 2) : un **client gRPC** du coordinateur, en ligne
de commande. Il permet d'inscrire les participants, de les lister, de créer et démarrer une expérience
(un « job »), puis de consulter son statut et le résultat global.

**Une commande = un appel RPC**, puis le programme se termine. Seule exception : `watch`, qui répète
`GetTrainingStatus` chaque seconde jusqu'à la fin du job.

## Installation

Une seule fois, depuis la **racine du dépôt** (même installation que `participant/`) :

```bash
python3 -m venv .venv                         # crée le venv du projet
source .venv/bin/activate                     # l'active (à refaire dans chaque terminal)
python -m pip install -r requirements.txt     # grpcio, grpcio-tools, protobuf
scripts/gen_python.sh                         # génère le code gRPC dans generated/
```

La CLI utilise le code généré du dossier `generated/`, **partagé** avec les participants : il n'existe
qu'en un seul exemplaire. Il faut le régénérer avec `scripts/gen_python.sh` après chaque modification
de `proto/federated.proto`.

## Les commandes

Depuis la racine du dépôt, venv activé, avec le coordinateur lancé
(`java -jar coordinator/target/coordinator.jar`) :

| Commande | RPC appelé | Rôle |
|----------|------------|------|
| `register --id N --name NOM` | `RegisterParticipant` | inscrire un participant (id et nom seulement, jamais ses données) |
| `list` | `ListParticipants` | lister les participants inscrits |
| `create-job --rounds N [--learning-rate X]` | `CreateJob` | créer un job, qui reste `PENDING` jusqu'à `start` ; `--learning-rate` vaut 1.0 par défaut |
| `start --job N` | `StartTraining` | démarrer un job avec tous les participants inscrits |
| `status --job N` | `GetTrainingStatus` | statut, round, participants, résultats reçus, modèle global ; résultat final ou motif de l'échec |
| `watch --job N` | `GetTrainingStatus`, chaque seconde | afficher le statut à chaque changement, jusqu'à `FINISHED` ou `FAILED` |

Option commune à toutes les commandes : `--coordinator HOTE:PORT` (adresse du coordinateur,
`localhost:50051` par défaut). Elle peut se placer avant ou après le nom de la commande :

```bash
python cli/fl_cli.py list --coordinator localhost:50052
python cli/fl_cli.py --coordinator localhost:50052 list
```

`python cli/fl_cli.py --help` (ou `python cli/fl_cli.py start --help`) affiche l'aide.

### Exemples de sortie

Sorties obtenues pendant l'essai de bout en bout, avec le coordinateur et les participants
1 `[8, 10, 12]` et 2 `[28, 30, 32]`.

**register**

```text
$ python cli/fl_cli.py register --id 1 --name A
Participant inscrit : id 1, nom A.
```

**list**

```text
$ python cli/fl_cli.py list
2 participant(s) inscrit(s) :
  id | nom
  ---+----
  1  | A
  2  | B
```

S'il n'y a personne : `Aucun participant inscrit.`

**create-job**

```text
$ python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
Job créé : job_id = 1 (1 round(s), learningRate = 1.0, statut PENDING).
Pour le démarrer : python cli/fl_cli.py start --job 1
```

**start**

```text
$ python cli/fl_cli.py start --job 1
Job 1 démarré : statut IN_PROGRESS, 2 participant(s) : [1, 2].
Pour suivre le job : python cli/fl_cli.py watch --job 1
```

**status** (job terminé)

```text
$ python cli/fl_cli.py status --job 1
Job 1
  Statut          : FINISHED
  Round           : 1 / 1
  learningRate    : 1.0
  Participants    : [1, 2]
  Résultats reçus : 2 / 2 pour le round 1
  Modèle global   : [w0 = 20.0]
Résultat final : w0 = 20.0
```

**status** (job en échec : participant 3 inscrit, mais son processus n'a jamais été lancé)

```text
$ python cli/fl_cli.py status --job 3
Job 3
  Statut          : FAILED
  Round           : 1 / 1
  learningRate    : 1.0
  Participants    : [1, 2, 3]
  Résultats reçus : 2 / 3 pour le round 1
  Modèle global   : [w0 = 0.0]
Motif de l'échec : round 1 : délai de 5 s dépassé, pas de réponse de : [3]
```

(Le coordinateur avait été lancé avec `--round-timeout 5` ; par défaut, le délai est de 30 s.)

**watch** (3 rounds, learningRate 0.5 : le modèle passe de 10 à 15, puis 17.5)

```text
$ python cli/fl_cli.py watch --job 2
Suivi du job 2 : GetTrainingStatus toutes les 1 s, une ligne à chaque changement (Ctrl+C pour arrêter).
[11:33:55] Job 2 : IN_PROGRESS, round 2/3, résultats reçus 0/2, modèle global [w0 = 10.0]
[11:33:56] Job 2 : IN_PROGRESS, round 3/3, résultats reçus 0/2, modèle global [w0 = 15.0]
[11:33:57] Job 2 : FINISHED, round 3/3, résultats reçus 2/2, modèle global [w0 = 17.5]
Résultat final : w0 = 17.5
```

`watch` n'affiche une ligne que si quelque chose a changé ; un round très court peut donc ne pas
apparaître (ici, le round 1 s'est terminé avant le premier appel). On peut lancer `watch` avant `start`,
dans un autre terminal : il affiche `PENDING` puis suit le job dès son démarrage.

### Erreurs et codes de sortie

Une erreur du coordinateur donne un message en français sur deux lignes (le message du coordinateur,
puis le code gRPC expliqué), **sans trace d'erreur Python** :

```text
$ python cli/fl_cli.py register --id 1 --name A
Erreur : L'id 1 est déjà utilisé.
(code gRPC ALREADY_EXISTS : cet élément existe déjà)

$ python cli/fl_cli.py status --job 42
Erreur : Aucun job avec l'id 42.
(code gRPC NOT_FOUND : élément introuvable)

$ python cli/fl_cli.py start --job 1
Erreur : Le job 1 ne peut pas être démarré : son statut est FINISHED (il doit être PENDING).
(code gRPC FAILED_PRECONDITION : action impossible dans l'état actuel)

$ python cli/fl_cli.py create-job --rounds 0
Erreur : Le nombre de rounds doit être au moins 1 (reçu : 0).
(code gRPC INVALID_ARGUMENT : paramètre refusé par le coordinateur)

$ python cli/fl_cli.py list          # coordinateur arrêté
Erreur : coordinateur injoignable à l'adresse localhost:50051. Vérifiez qu'il est lancé et la valeur de --coordinator.
(code gRPC UNAVAILABLE : coordinateur indisponible)
```

| Code de sortie | Signification |
|----------------|---------------|
| 0 | commande réussie (même si le job affiché est `FAILED` : la commande, elle, a fonctionné) |
| 1 | erreur gRPC : demande refusée par le coordinateur, ou coordinateur injoignable |
| 2 | option invalide ou manquante (ex. `--rounds abc`) : aucun appel RPC n'est fait |
| 130 | interrompu avec Ctrl+C |

Chaque appel gRPC attend au plus 5 s la réponse du coordinateur (au-delà : `DEADLINE_EXCEEDED`).

## Démo complète (4 terminaux)

Le déroulé de la section 7 de l'architecture distribuée. Un terminal par processus, depuis la racine
du dépôt, venv activé dans les terminaux Python :

```bash
# T1 : le coordinateur
java -jar coordinator/target/coordinator.jar --port 50051 --strategy mean

# T2 et T3 : les deux participants (ils attendent leur inscription)
python participant/participant.py --id 1 --data 8 10 12
python participant/participant.py --id 2 --data 28 30 32

# T4 : le client de gestion
python cli/fl_cli.py register --id 1 --name A
python cli/fl_cli.py register --id 2 --name B
python cli/fl_cli.py list
python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
python cli/fl_cli.py start --job 1
python cli/fl_cli.py status --job 1        # FINISHED, Résultat final : w0 = 20.0
```

Le participant 1 renvoie 10, le participant 2 renvoie 30 : (10 + 30) / 2 = **20**.
Si `status` affiche encore `IN_PROGRESS` (les participants relèvent leur tâche toutes les secondes),
il suffit de relancer la commande, ou d'utiliser `watch --job 1`.
Ctrl+C dans chaque terminal arrête les processus.

## Tester

Depuis la racine du dépôt, venv activé (et code généré avec `scripts/gen_python.sh`) :

```bash
python -m unittest discover -s cli -v
```

Les tests n'utilisent pas le réseau : un faux stub joue le rôle du coordinateur.

| Classe de test | Ce qu'elle vérifie |
|----------------|--------------------|
| `CommandsTest` | Chaque commande appelle le bon RPC, une seule fois, avec les bons champs (et le délai de 5 s) ; `--learning-rate` vaut 1.0 par défaut ; `--coordinator` avant ou après la commande ; option invalide → code 2, aucun appel. |
| `StatusDisplayTest` | L'affichage de `status` : `FINISHED` avec « Résultat final : w0 = 20.0 », `FAILED` avec le motif, `IN_PROGRESS`, `PENDING`, arrondi des floats 32 bits (0.1). |
| `WatchTest` | Une ligne seulement quand le statut change, arrêt à `FINISHED` ou `FAILED`, coordinateur arrêté pendant le suivi. |
| `ErrorTest` | Traduction de `ALREADY_EXISTS`, `NOT_FOUND`, `FAILED_PRECONDITION`, `INVALID_ARGUMENT`, `UNAVAILABLE` (et `DEADLINE_EXCEEDED`) en messages, code de sortie 1, aucune trace Python ; Ctrl+C → code 130. |

## Organisation du code

```
cli/
├── fl_cli.py        options et sous-commandes (argparse), une fonction par commande, affichage, erreurs
└── test_fl_cli.py   tests unittest avec un faux stub du coordinateur
```

Chaque commande est une fonction `cmd_<commande>(stub, args)` : elle construit la requête, appelle le
RPC sur le stub `CoordinatorServiceStub`, puis affiche la réponse. Les erreurs gRPC sont traitées à un
seul endroit, dans `main()`. Les messages utilisés sont ceux du code généré (`generated/`).
