# scripts

Scripts utilitaires : génération du code gRPC, compilation,
lancement du coordinateur, des participants et du client pour la démonstration.

| Script | Rôle |
|--------|------|
| `gen_python.sh` | Génère le code Python gRPC (`generated/`, partagé par `participant/` et `cli/`) à partir de `proto/federated.proto`, avec le `grpcio-tools` du venv `.venv`. À relancer après chaque modification du `.proto`. |

Le code Java du coordinateur est généré par Maven (`mvn generate-sources`, voir `coordinator/README.md`).
