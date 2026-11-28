"""Tests du Participant Service (unittest, sans réseau).

Un faux stub remplace le coordinateur : il renvoie des réponses écrites à l'avance
et garde toutes les requêtes que le participant lui envoie.

Lancement, depuis la racine du dépôt (code généré avec scripts/gen_python.sh) :
    python -m unittest discover -s participant -v
"""

import contextlib
import io
import struct
import unittest

import grpc

from participant import Node, pb

NOT_REGISTERED = pb.GetTrainingTaskResponse(state=pb.TASK_STATE_NOT_REGISTERED)
NO_TASK = pb.GetTrainingTaskResponse(state=pb.TASK_STATE_NO_TASK)


def train_task(round_number=1, weights=(0.0,), learning_rate=1.0, job_id=1, task_id=1):
    """Une tâche TRAIN, comme celle que le coordinateur envoie."""
    params = [pb.ModelParam(type=f"w{i}", value=w) for i, w in enumerate(weights)]
    return pb.TrainingTask(task_id=task_id, type=pb.TASK_TYPE_TRAIN, job_id=job_id, round=round_number,
                           global_model=pb.Model(params=params), learning_rate=learning_rate)


def task_response(task):
    return pb.GetTrainingTaskResponse(state=pb.TASK_STATE_TASK, task=task)


STOP = task_response(pb.TrainingTask(task_id=99, type=pb.TASK_TYPE_STOP))


class FakeRpcError(grpc.RpcError):
    """Erreur gRPC simulée (ex. coordinateur injoignable)."""

    def __init__(self, code, details):
        super().__init__()
        self._code = code
        self._details = details

    def code(self):
        return self._code

    def details(self):
        return self._details


UNAVAILABLE = FakeRpcError(grpc.StatusCode.UNAVAILABLE, "failed to connect to all addresses")


class FakeCoordinator:
    """Faux stub du coordinateur : mêmes méthodes que CoordinatorServiceStub."""

    def __init__(self, task_responses):
        self.task_responses = list(task_responses)
        # Toutes les requêtes reçues, dans l'ordre.
        self.requests = []

    def GetTrainingTask(self, request, timeout=None):
        self.requests.append(request)
        response = self.task_responses.pop(0)
        if isinstance(response, Exception):
            raise response
        return response

    def SubmitTrainingResult(self, request, timeout=None):
        self.requests.append(request)
        return pb.SubmitTrainingResultResponse(
            accepted=True, message=f"résultat reçu pour le round {request.round}")

    def submitted(self):
        return [r for r in self.requests if isinstance(r, pb.SubmitTrainingResultRequest)]


def quiet(function, *args):
    """Appelle la fonction en capturant ce qu'elle affiche. Renvoie (résultat, texte affiché)."""
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        result = function(*args)
    return result, output.getvalue()


def run_node(local_data, task_responses, node_id=1):
    """Lance run() avec le faux stub, sans attente entre deux appels (poll_interval = 0)."""
    coordinator = FakeCoordinator(task_responses)
    node = Node(node_id, local_data, coordinator, poll_interval=0)
    _, output = quiet(node.run)
    return node, coordinator, output


class TrainTest(unittest.TestCase):
    """La formule : w_local = w + learning_rate × (moyenne(local_data) − w)."""

    def train(self, local_data, task):
        result, _ = quiet(Node(1, local_data, coordinator=None).train, task)
        return result

    def test_learning_rate_1_donne_la_moyenne(self):
        self.assertEqual(self.train([8, 10, 12], train_task(learning_rate=1.0)), [10.0])

    def test_learning_rate_0_5_depuis_w_0(self):
        self.assertEqual(self.train([8, 10, 12], train_task(learning_rate=0.5)), [5.0])

    def test_chaque_parametre_du_modele_est_entraine(self):
        task = train_task(weights=(0.0, 20.0), learning_rate=0.5)
        self.assertEqual(self.train([8, 10, 12], task), [5.0, 15.0])

    def test_donnees_locales_obligatoires(self):
        with self.assertRaises(ValueError):
            Node(1, [], coordinator=None)


class RunLoopTest(unittest.TestCase):
    """La boucle run() face aux états NOT_REGISTERED, NO_TASK et TASK (TRAIN puis STOP)."""

    def test_trois_etats_puis_stop(self):
        responses = [NOT_REGISTERED, NOT_REGISTERED, NOT_REGISTERED, NO_TASK, NO_TASK,
                     task_response(train_task()), NO_TASK, STOP]
        node, coordinator, output = run_node([8, 10, 12], responses)

        # Chaque état n'est affiché qu'une fois, même s'il est reçu plusieurs fois de suite.
        self.assertEqual(output.count("en attente d'inscription"), 1)
        self.assertEqual(output.count("inscrit, en attente de tâche"), 1)
        # TASK + TRAIN : entraînement, envoi, réponse du coordinateur.
        self.assertIn("Tâche reçue du coordinateur : job 1, round 1, w = [0.0], learningRate = 1.0", output)
        self.assertIn("Entraînement local : moyenne = 10.0 → w_local = [10.0]", output)
        self.assertIn("Résultat envoyé au coordinateur : job 1, round 1", output)
        self.assertIn("accepted = true, message = « résultat reçu pour le round 1 »", output)
        # TASK + STOP : run() s'est terminé, toutes les réponses prévues ont été lues.
        self.assertIn("Tâche STOP reçue du coordinateur : arrêt du participant.", output)
        self.assertEqual(coordinator.task_responses, [])
        self.assertIsNone(node.current_task)

        submitted = coordinator.submitted()
        self.assertEqual(len(submitted), 1)
        request = submitted[0]
        self.assertEqual((request.participant_id, request.job_id, request.round), (1, 1, 1))
        self.assertEqual([(p.type, p.value) for p in request.local_model.params], [("w0", 10.0)])

    def test_ordre_des_messages(self):
        responses = [NOT_REGISTERED, NO_TASK, task_response(train_task()), STOP]
        _, _, output = run_node([8, 10, 12], responses)
        steps = ["en attente d'inscription", "inscrit, en attente de tâche", "Tâche reçue",
                 "Entraînement local", "Résultat envoyé", "Réponse du coordinateur", "Tâche STOP"]
        positions = [output.index(step) for step in steps]
        self.assertEqual(positions, sorted(positions))

    def test_coordinateur_injoignable_affiche_une_fois_et_reessaie(self):
        responses = [UNAVAILABLE, UNAVAILABLE, UNAVAILABLE, NOT_REGISTERED, STOP]
        _, coordinator, output = run_node([8, 10, 12], responses)

        self.assertEqual(output.count("Coordinateur injoignable"), 1)
        self.assertIn("UNAVAILABLE", output)
        # Le participant n'a pas planté : il a continué jusqu'au STOP.
        self.assertEqual(output.count("en attente d'inscription"), 1)
        self.assertEqual(len(coordinator.requests), 5)

    def test_plusieurs_rounds(self):
        # Round 1 : w = 0, learningRate 0.5 → 5 ; round 2 : w = 10 (modèle agrégé) → 10.
        responses = [task_response(train_task(1, (0.0,), 0.5, task_id=1)), NO_TASK,
                     task_response(train_task(2, (10.0,), 0.5, task_id=3)), STOP]
        _, coordinator, _ = run_node([8, 10, 12], responses)
        results = [(r.round, r.local_model.params[0].value) for r in coordinator.submitted()]
        self.assertEqual(results, [(1, 5.0), (2, 10.0)])

    def test_stop_seul_n_envoie_aucun_resultat(self):
        _, coordinator, _ = run_node([8, 10, 12], [STOP])
        self.assertEqual(coordinator.submitted(), [])


class PrivacyTest(unittest.TestCase):
    """Les données locales ne sont jamais envoyées au coordinateur."""

    # Moyenne = 5 : aucune de ces trois valeurs n'est un id (1), un round (1, 2) ou un résultat (5).
    LOCAL_DATA = [3.5, 4.5, 7.0]

    ALLOWED_FIELDS = {
        pb.GetTrainingTaskRequest: {"participant_id"},
        pb.SubmitTrainingResultRequest: {"participant_id", "job_id", "round", "local_model"},
    }

    def all_values(self, message):
        """Toutes les valeurs simples d'un message, sous-messages compris."""
        values = []
        for field, value in message.ListFields():
            items = value if field.is_repeated else [value]
            for item in items:
                if field.type == field.TYPE_MESSAGE:
                    values.extend(self.all_values(item))
                else:
                    values.append(item)
        return values

    def test_aucun_message_envoye_ne_contient_les_donnees_locales(self):
        responses = [NOT_REGISTERED, NO_TASK, task_response(train_task(1, (0.0,), 1.0)),
                     task_response(train_task(2, (5.0,), 0.5, task_id=3)), STOP]
        node, coordinator, _ = run_node(self.LOCAL_DATA, responses)

        self.assertEqual(len(coordinator.submitted()), 2)
        for request in coordinator.requests:
            # Seulement les deux sortes de messages prévues, avec seulement les champs prévus.
            self.assertIn(type(request), self.ALLOWED_FIELDS)
            names = {field.name for field, _ in request.ListFields()}
            self.assertLessEqual(names, self.ALLOWED_FIELDS[type(request)])
            # Aucune valeur des données locales, ni dans les champs, ni dans les octets envoyés.
            values = self.all_values(request)
            wire = request.SerializeToString()
            for value in self.LOCAL_DATA:
                self.assertNotIn(value, values)
                self.assertNotIn(struct.pack("<f", value), wire)
        for request in coordinator.submitted():
            # Le modèle local a autant de paramètres que le modèle global (1), pas 3 données.
            self.assertEqual(len(request.local_model.params), 1)
            self.assertEqual(request.local_model.params[0].value, 5.0)

        # Aucun accès public aux données locales.
        self.assertFalse(hasattr(node, "local_data"))


if __name__ == "__main__":
    unittest.main()
