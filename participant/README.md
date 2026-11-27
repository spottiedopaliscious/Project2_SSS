# participant (Python)

Service participant de la version distribuée (phase 2).
Chaque instance est un processus indépendant qui garde ses données
localement, récupère sa tâche auprès du coordinateur, effectue
l'entraînement local (simulé) et renvoie son résultat via gRPC.

Contenu prévu : client gRPC Python (grpcio).
