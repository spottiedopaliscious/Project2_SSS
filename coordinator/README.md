# coordinator (Java)

Service coordinateur de la version distribuée (phase 2).
Il expose le service gRPC défini dans `proto/` : enregistrement des
participants, création et démarrage des jobs, distribution des tâches
d'entraînement, réception des résultats et agrégation du modèle global.

Contenu prévu : projet Maven (serveur gRPC Java).
