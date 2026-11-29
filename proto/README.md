# proto

Contrat gRPC (Protocol Buffers) partagé par tous les composants : `federated.proto`.
Il définit le service du coordinateur et les messages échangés.

- **1 service**, `CoordinatorService`, avec **7 RPC unaires** : `RegisterParticipant`, `ListParticipants`,
  `CreateJob`, `StartTraining`, `GetTrainingTask`, `SubmitTrainingResult` et `GetTrainingStatus` ;
- un message de requête et un message de réponse par RPC, plus les messages `ModelParam`, `Model`,
  `TrainingTask` et `ParticipantInfo` ;
- 3 enums (`Status`, `TaskType`, `TaskState`), dont la valeur 0 signifie toujours « non précisé ».

Aucun message ne contient les données locales d'un participant : seuls des identifiants, des noms et des
paramètres de modèle circulent. Chaque RPC et chaque champ est commenté dans le fichier.

Le code Java et le code Python sont **générés** à partir de ce fichier ; ils ne sont jamais modifiés à la
main ni versionnés. Après une modification du `.proto`, on régénère les deux côtés :

```bash
scripts/gen_python.sh                       # Python (participants et CLI) : dossier generated/
(cd coordinator && mvn generate-sources)    # Java (coordinateur) : coordinator/target/generated-sources/
```

`scripts/setup.sh` fait les deux (avec `mvn package`, qui génère, compile et teste).
