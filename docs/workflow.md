# Workflow de développement

Ce document est le livrable 5 : l'évolution du projet, de l'idée initiale au prototype final, en 7 étapes.
Pour chaque étape : ce qui a été produit et, quand il y en a, les activités assistées par l'IA. Le détail des prompts
utilisés est dans [`ai-prompts.md`](ai-prompts.md).

## Diagramme

```mermaid
%%{init: {"flowchart": {"wrappingWidth": 520, "nodeSpacing": 40, "rankSpacing": 45}}}%%
flowchart TD
    S1["<b>1. Analyse du problème</b><br/>13 – 20 nov.<br/><br/>Résumé du sujet, exigences, dépôt GitHub"]
    S2["<b>2. Conception du monolithe</b><br/>20 nov.<br/><br/>Diagramme de classes, architecture monolithique"]
    S3["<b>3. Implémentation du monolithe</b><br/>27 nov.<br/><br/>monolith/ : Java 17, Maven, 25 tests JUnit"]
    S4["<b>4. Architecture distribuée</b><br/>27 nov.<br/><br/>Diagramme d'architecture distribuée"]
    S5["<b>5. Conception du protocole</b><br/>27 nov.<br/><br/>proto/federated.proto : 1 service, 7 RPC unaires"]
    S6["<b>6. Implémentation distribuée</b><br/>27 – 29 nov.<br/><br/>coordinator/ (Java, 34 tests), participant/ (Python, 10 tests), cli/ (Python, 23 tests)"]
    S7["<b>7. Intégration et tests</b><br/>29 nov.<br/><br/>scripts/ (setup, démo, test d'intégration), démo complète, docs/, README"]

    S1 --> S2 --> S3 --> S4 --> S5 --> S6 --> S7
    S3 -. "réutilisation : Coordinator, Job,<br/>TrainingTask, stratégies d'agrégation" .-> S6

    classDef phase1 fill:#fff2cc,stroke:#d6b656,color:#000000
    classDef design fill:#dae8fc,stroke:#6c8ebf,color:#000000
    classDef phase2 fill:#d5e8d4,stroke:#82b366,color:#000000
    class S1,S2,S3 phase1
    class S4,S5 design
    class S6,S7 phase2
```

Jaune : phase 1 (monolithe) · bleu : conception de la phase 2 · vert : implémentation et tests de la phase 2.
Flèche pointillée : la réutilisation du code du monolithe dans le coordinateur.

## Détail des étapes

| # | Étape | Ce qui a été produit | Activités assistées par l'IA |
|---|---|---|---|
| 1 | Analyse du problème | résumé du sujet, liste des exigences (gRPC + Protocol Buffers, 2 langages, processus indépendants, 2 implémentations), dépôt GitHub | — |
| 2 | Conception du monolithe | [diagramme de classes](class-diagram.png), [architecture monolithique](architecture-monolith.png) | — |
| 3 | Implémentation du monolithe | `monolith/` : un thread par participant, rounds pilotés par les résultats, 25 tests | génération du code Java |
| 4 | Architecture distribuée | [architecture distribuée](architecture-distributed.png) : coordinateur Java, participants et CLI Python | — |
| 5 | Conception du protocole | [`proto/federated.proto`](../proto/federated.proto), [correspondance classes ↔ protobuf](protobuf-mapping.md) | génération du code du contrat : les 7 RPC et leurs messages |
| 6 | Implémentation distribuée | `coordinator/` (serveur gRPC, `ProtoConverter`, délai par round, 34 tests), `participant/` (10 tests), `cli/` (23 tests) | génération du serveur Java et des clients Python |
| 7 | Intégration et tests | `scripts/` (setup, démo, test d'intégration en 5 scénarios), démo complète (résultat 20), `docs/`, README | — |

## Évolution de la conception

- **Du monolithe au distribué :** chaque thread du monolithe devient un processus, et chaque appel de méthode
  devient un appel gRPC. `MonolithApp` devient la CLI, le `Coordinator` devient le Coordinator Service, chaque `Node`
  devient un Participant Service. La logique du `Coordinator` est réutilisée telle quelle.
- **Point faible corrigé :** dans le monolithe, un participant qui ne répond pas bloque le job en `IN_PROGRESS`.
  Le coordinateur distribué ajoute un délai par round (`--round-timeout`, 30 s par défaut) : au-delà, le job passe en `FAILED`.
