"""Participant Service de la version distribuée (phase 2).

Chaque participant est un processus indépendant et un client gRPC du coordinateur.
Il garde ses données locales dans ce processus, demande régulièrement une tâche au
coordinateur (GetTrainingTask), entraîne localement le modèle reçu, puis renvoie
son modèle local (SubmitTrainingResult).

Les données locales ne sont JAMAIS envoyées : les messages ne contiennent que
l'id du participant, le job, le round et les paramètres du modèle.

Lancement, depuis la racine du dépôt (venv activé, code généré avec scripts/gen_python.sh) :
    python participant/participant.py --id 1 --data 8 10 12
"""

import argparse
import math
import os
import signal
import sys
import time
from datetime import datetime
from pathlib import Path

# Le code gRPC généré se trouve dans un seul dossier, generated/ (à la racine du dépôt),
# partagé avec le client de gestion (cli/). On l'ajoute au chemin d'import.
GENERATED_DIR = Path(__file__).resolve().parent.parent / "generated"
sys.path.insert(0, str(GENERATED_DIR))

try:
    import grpc
except ImportError:
    sys.exit("Erreur : le module grpc est introuvable. Activez le venv du projet "
             "(source .venv/bin/activate) et installez les dépendances "
             "(python -m pip install -r requirements.txt).")

try:
    import federated_pb2 as pb
    import federated_pb2_grpc as pb_grpc
except ImportError:
    sys.exit(f"Erreur : code gRPC introuvable dans {GENERATED_DIR}. "
             "Générez-le avec : scripts/gen_python.sh")

DEFAULT_COORDINATOR = "localhost:50051"
DEFAULT_POLL_INTERVAL = 1.0
# Durée maximale d'un appel gRPC, en secondes (au-delà : DEADLINE_EXCEEDED).
RPC_TIMEOUT = 5.0


def log(participant_id, message):
    """Affiche un message préfixé par [PARTICIPANT <id>] et l'heure (comme les logs du coordinateur)."""
    now = datetime.now().strftime("%H:%M:%S.%f")[:-3]
    print(f"[PARTICIPANT {participant_id}] {now} {message}", flush=True)


def format_values(values):
    """Affiche une liste de nombres, ex. [10.0, 15.0].

    Les valeurs reçues voyagent en float 32 bits : 0.1 arrive comme 0.10000000149...
    On arrondit à 6 décimales, seulement pour l'affichage.
    """
    return "[" + ", ".join(str(round(value, 6)) for value in values) + "]"


class Node:
    """Un participant de l'apprentissage fédéré (classe Node du diagramme, côté participant).

    Membres du diagramme, en snake_case : node_id, local_data (privée), get_id(), run(),
    train(task) et send_result(result). current_task est la tâche en cours (écart E03).
    L'attribut coordinator est le stub gRPC du coordinateur (relation « calls »).
    Le nom du participant n'est connu que du coordinateur : il est donné à l'inscription, par la CLI.
    """

    def __init__(self, node_id, local_data, coordinator, poll_interval=DEFAULT_POLL_INTERVAL):
        values = [float(value) for value in local_data]
        if not values:
            raise ValueError("Le participant doit avoir au moins une donnée locale.")
        if not all(math.isfinite(value) for value in values):
            raise ValueError("Les données locales doivent être des nombres finis.")
        if poll_interval < 0:
            raise ValueError("L'intervalle entre deux appels ne peut pas être négatif.")
        self.node_id = node_id
        # Données locales, privées : elles ne quittent jamais ce processus.
        # Seul ce Node les lit (train) et les affiche (dans son propre terminal).
        self.__local_data = tuple(values)
        self.coordinator = coordinator
        self.current_task = None
        self.poll_interval = poll_interval
        # Dernier état affiché (NOT_REGISTERED, NO_TASK ou une erreur gRPC) :
        # chaque état n'est affiché qu'une fois, au moment où il change.
        self._last_state = None

    def get_id(self):
        return self.node_id

    def run(self):
        """Boucle principale : appeler GetTrainingTask toutes les poll_interval secondes.

        NOT_REGISTERED → attendre l'inscription ; NO_TASK → attendre une tâche ;
        TASK + TRAIN → entraîner puis envoyer le résultat ; TASK + STOP → fin de run().
        Une erreur gRPC (ex. coordinateur injoignable) est affichée une fois, puis on réessaie.
        """
        self._log(f"Données locales (gardées dans ce processus, jamais envoyées) : "
                  f"{format_values(self.__local_data)}")
        while True:
            try:
                response = self.coordinator.GetTrainingTask(
                    pb.GetTrainingTaskRequest(participant_id=self.node_id), timeout=RPC_TIMEOUT)
            except grpc.RpcError as error:
                self._show_once(error.code(),
                                f"Coordinateur injoignable ou en erreur ({error.code().name} : "
                                f"{error.details()}). Nouvel essai toutes les {self.poll_interval} s.")
            else:
                if response.state == pb.TASK_STATE_NOT_REGISTERED:
                    self._show_once(response.state,
                                    f"Réponse NOT_REGISTERED : en attente d'inscription "
                                    f"(l'id {self.node_id} doit être inscrit avec la CLI).")
                elif response.state == pb.TASK_STATE_NO_TASK:
                    self._show_once(response.state, "Réponse NO_TASK : inscrit, en attente de tâche.")
                elif response.state == pb.TASK_STATE_TASK:
                    if response.task.type == pb.TASK_TYPE_STOP:
                        self._log("Tâche STOP reçue du coordinateur : arrêt du participant.")
                        return
                    self._process(response.task)
                else:
                    self._show_once(response.state,
                                    f"Réponse inattendue du coordinateur (état {response.state}).")
            time.sleep(self.poll_interval)

    def train(self, task):
        """Entraînement local simulé, appliqué à chaque paramètre w du modèle global reçu :
        w_local = w + learning_rate × (moyenne(local_data) − w).

        Avec learning_rate = 1, le participant renvoie la moyenne de ses données.
        """
        mean = sum(self.__local_data) / len(self.__local_data)
        learning_rate = task.learning_rate
        local = [param.value + learning_rate * (mean - param.value)
                 for param in task.global_model.params]
        self._log(f"Entraînement local : moyenne = {round(mean, 6)} → w_local = {format_values(local)}")
        return local

    def send_result(self, result):
        """Envoie au coordinateur le modèle local calculé pour la tâche en cours.

        Le message contient seulement : participant_id, job_id, round et le modèle local.
        """
        task = self.current_task
        if task is None:
            raise RuntimeError("Aucune tâche en cours : aucun résultat à envoyer.")
        # Les paramètres gardent les noms reçus (w0, w1...).
        local_model = pb.Model(params=[pb.ModelParam(type=param.type, value=value)
                                       for param, value in zip(task.global_model.params, result)])
        request = pb.SubmitTrainingResultRequest(participant_id=self.node_id, job_id=task.job_id,
                                                 round=task.round, local_model=local_model)
        response = self.coordinator.SubmitTrainingResult(request, timeout=RPC_TIMEOUT)
        self._log(f"Résultat envoyé au coordinateur : job {task.job_id}, round {task.round}, "
                  f"w_local = {format_values(result)}")
        self._log(f"Réponse du coordinateur : accepted = {str(response.accepted).lower()}, "
                  f"message = « {response.message} »")

    def _process(self, task):
        """Exécute une tâche reçue : TRAIN → train() puis send_result()."""
        weights = [param.value for param in task.global_model.params]
        self._log(f"Tâche reçue du coordinateur : job {task.job_id}, round {task.round}, "
                  f"w = {format_values(weights)}, learningRate = {round(task.learning_rate, 6)}")
        if task.type != pb.TASK_TYPE_TRAIN:
            self._log(f"Type de tâche inconnu ({task.type}) : tâche ignorée.")
            return
        self.current_task = task
        try:
            result = self.train(task)
            self.send_result(result)
        except grpc.RpcError as error:
            self._log(f"Échec de l'envoi du résultat ({error.code().name} : {error.details()}) : "
                      "le coordinateur n'a pas reçu ce résultat.")
        finally:
            self.current_task = None

    def _show_once(self, state, message):
        """Affiche le message seulement si l'état a changé depuis le dernier message d'état."""
        if state != self._last_state:
            self._last_state = state
            self._log(message)

    def _log(self, message):
        log(self.node_id, message)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description="Participant Service : client gRPC du coordinateur, qui garde ses données localement.")
    parser.add_argument("--id", type=int, required=True,
                        help="identifiant du participant (le même que celui inscrit avec la CLI)")
    parser.add_argument("--data", type=float, nargs="+", required=True,
                        help="données locales, une liste de nombres (ex. --data 8 10 12) ; jamais envoyées")
    parser.add_argument("--coordinator", default=DEFAULT_COORDINATOR,
                        help=f"adresse du coordinateur (défaut : {DEFAULT_COORDINATOR})")
    parser.add_argument("--poll-interval", type=float, default=DEFAULT_POLL_INTERVAL,
                        help=f"secondes entre deux appels à GetTrainingTask (défaut : {DEFAULT_POLL_INTERVAL})")
    args = parser.parse_args(argv)
    if not args.poll_interval > 0:
        parser.error("--poll-interval doit être strictement positif")
    if not all(math.isfinite(value) for value in args.data):
        parser.error("--data doit contenir des nombres finis")
    return args


def main(argv=None):
    args = parse_args(argv)
    # Ctrl+C (SIGINT) lève KeyboardInterrupt, même si le processus a été lancé en arrière-plan
    # (dans ce cas, le shell lui fait ignorer SIGINT par défaut).
    signal.signal(signal.SIGINT, signal.default_int_handler)

    log(args.id, f"Participant Service démarré (PID {os.getpid()}).")
    log(args.id, f"Coordinateur : {args.coordinator}, appel de GetTrainingTask "
                 f"toutes les {args.poll_interval} s.")
    channel = grpc.insecure_channel(args.coordinator)
    node = Node(args.id, args.data, pb_grpc.CoordinatorServiceStub(channel), args.poll_interval)
    try:
        node.run()
    except KeyboardInterrupt:
        log(args.id, "Arrêt demandé (Ctrl+C) : fin du participant.")
    finally:
        channel.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
