"""Tests du Management Client (unittest, sans réseau).

Un faux stub remplace le coordinateur : il renvoie des réponses écrites à l'avance (ou lève
des erreurs gRPC) et garde tous les appels reçus.

Lancement, depuis la racine du dépôt (code généré avec scripts/gen_python.sh) :
    python -m unittest discover -s cli -v
"""

import contextlib
import io
import unittest
from unittest import mock

import grpc

import fl_cli
from fl_cli import pb


class FakeRpcError(grpc.RpcError):
    """Erreur gRPC simulée, comme celles que renvoie le coordinateur."""

    def __init__(self, code, details=""):
        super().__init__()
        self._code = code
        self._details = details

    def code(self):
        return self._code

    def details(self):
        return self._details


class FakeStub:
    """Faux stub du coordinateur : les méthodes de CoordinatorServiceStub utilisées par la CLI.

    Pour chaque RPC, on donne une réponse, une erreur à lever, ou une liste (un élément par appel).
    """

    def __init__(self, **responses):
        self.responses = responses
        # Tous les appels reçus, dans l'ordre : (nom du RPC, requête, timeout).
        self.calls = []

    def _call(self, name, request, timeout):
        self.calls.append((name, request, timeout))
        response = self.responses[name]
        if isinstance(response, list):
            response = response.pop(0)
        if isinstance(response, BaseException):
            raise response
        return response

    def RegisterParticipant(self, request, timeout=None):
        return self._call("RegisterParticipant", request, timeout)

    def ListParticipants(self, request, timeout=None):
        return self._call("ListParticipants", request, timeout)

    def CreateJob(self, request, timeout=None):
        return self._call("CreateJob", request, timeout)

    def StartTraining(self, request, timeout=None):
        return self._call("StartTraining", request, timeout)

    def GetTrainingStatus(self, request, timeout=None):
        return self._call("GetTrainingStatus", request, timeout)


def run_cli(argv, stub):
    """Lance la CLI avec le faux stub. Renvoie (code de sortie, sortie standard, sortie d'erreur)."""
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = fl_cli.main(argv, stub=stub)
    return code, out.getvalue(), err.getvalue()


def status_response(status, current_round=1, num_rounds=1, results=2, weights=(20.0,),
                    learning_rate=1.0, participants=(1, 2), reason=""):
    """Une réponse de GetTrainingStatus, comme celle du coordinateur."""
    params = [pb.ModelParam(type=f"w{i}", value=w) for i, w in enumerate(weights)]
    return pb.GetTrainingStatusResponse(
        job_id=1, status=status, current_round=current_round, num_rounds=num_rounds,
        learning_rate=learning_rate, participant_ids=list(participants), results_received=results,
        global_model=pb.Model(params=params), failure_reason=reason)


FINISHED = status_response(pb.STATUS_FINISHED)
FAILED = status_response(pb.STATUS_FAILED, results=1, weights=(0.0,),
                         reason="round 1 : délai de 30 s dépassé, pas de réponse de : [2]")
PENDING = status_response(pb.STATUS_PENDING, current_round=0, results=0, weights=(0.0,), participants=())


class CommandsTest(unittest.TestCase):
    """Chaque commande appelle le bon RPC, une seule fois, avec les bons champs."""

    def assert_one_call(self, stub, name, request):
        self.assertEqual(stub.calls, [(name, request, fl_cli.RPC_TIMEOUT)])

    def test_register(self):
        stub = FakeStub(RegisterParticipant=pb.RegisterParticipantResponse(
            participant=pb.ParticipantInfo(participant_id=1, name="A")))
        code, out, err = run_cli(["register", "--id", "1", "--name", "A"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "RegisterParticipant",
                             pb.RegisterParticipantRequest(participant_id=1, name="A"))
        self.assertEqual(out, "Participant inscrit : id 1, nom A.\n")
        self.assertEqual(err, "")

    def test_list_affiche_un_tableau_id_nom(self):
        stub = FakeStub(ListParticipants=pb.ListParticipantsResponse(participants=[
            pb.ParticipantInfo(participant_id=1, name="A"),
            pb.ParticipantInfo(participant_id=12, name="Hôpital B")]))
        code, out, _ = run_cli(["list"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "ListParticipants", pb.ListParticipantsRequest())
        self.assertEqual(out, "2 participant(s) inscrit(s) :\n"
                              "  id | nom\n"
                              "  ---+----------\n"
                              "  1  | A\n"
                              "  12 | Hôpital B\n")

    def test_list_vide(self):
        stub = FakeStub(ListParticipants=pb.ListParticipantsResponse())
        _, out, _ = run_cli(["list"], stub)
        self.assertEqual(out, "Aucun participant inscrit.\n")

    def test_create_job(self):
        stub = FakeStub(CreateJob=pb.CreateJobResponse(job_id=4))
        code, out, _ = run_cli(["create-job", "--rounds", "3", "--learning-rate", "0.5"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "CreateJob", pb.CreateJobRequest(num_rounds=3, learning_rate=0.5))
        self.assertIn("Job créé : job_id = 4 (3 round(s), learningRate = 0.5, statut PENDING).", out)
        self.assertIn("python cli/fl_cli.py start --job 4", out)

    def test_create_job_learning_rate_1_par_defaut(self):
        stub = FakeStub(CreateJob=pb.CreateJobResponse(job_id=1))
        run_cli(["create-job", "--rounds", "1"], stub)
        self.assert_one_call(stub, "CreateJob", pb.CreateJobRequest(num_rounds=1, learning_rate=1.0))

    def test_start(self):
        stub = FakeStub(StartTraining=pb.StartTrainingResponse(
            job_id=1, status=pb.STATUS_IN_PROGRESS, participant_ids=[1, 2]))
        code, out, _ = run_cli(["start", "--job", "1"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "StartTraining", pb.StartTrainingRequest(job_id=1))
        self.assertIn("Job 1 démarré : statut IN_PROGRESS, 2 participant(s) : [1, 2].", out)

    def test_status(self):
        stub = FakeStub(GetTrainingStatus=FINISHED)
        code, out, _ = run_cli(["status", "--job", "1"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "GetTrainingStatus", pb.GetTrainingStatusRequest(job_id=1))
        self.assertIn("Résultat final : w0 = 20.0", out)

    def test_option_coordinator_avant_ou_apres_la_commande(self):
        self.assertEqual(fl_cli.parse_args(["list"]).coordinator, "localhost:50051")
        self.assertEqual(fl_cli.parse_args(["--coordinator", "host:1", "list"]).coordinator, "host:1")
        self.assertEqual(fl_cli.parse_args(["status", "--job", "1", "--coordinator", "host:2"]).coordinator,
                         "host:2")

    def test_l_adresse_changee_est_reprise_dans_la_commande_suggeree(self):
        stub = FakeStub(CreateJob=pb.CreateJobResponse(job_id=2))
        _, out, _ = run_cli(["create-job", "--rounds", "1", "--coordinator", "localhost:50052"], stub)
        self.assertIn("python cli/fl_cli.py start --job 2 --coordinator localhost:50052", out)

    def test_option_invalide_aucun_appel_et_code_2(self):
        for argv in (["create-job", "--rounds", "abc"],
                     ["start", "--job", "99999999999"],   # hors des limites d'un int32
                     ["register", "--id", "1"],           # --name manquant
                     []):                                 # commande manquante
            with self.subTest(argv=argv):
                stub = FakeStub()
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as raised:
                    fl_cli.main(argv, stub=stub)
                self.assertEqual(raised.exception.code, 2)
                self.assertEqual(stub.calls, [])


class StatusDisplayTest(unittest.TestCase):
    """L'affichage de la commande status."""

    def test_finished_affiche_le_resultat_final(self):
        self.assertEqual(fl_cli.format_status(FINISHED),
                         "Job 1\n"
                         "  Statut          : FINISHED\n"
                         "  Round           : 1 / 1\n"
                         "  learningRate    : 1.0\n"
                         "  Participants    : [1, 2]\n"
                         "  Résultats reçus : 2 / 2 pour le round 1\n"
                         "  Modèle global   : [w0 = 20.0]\n"
                         "Résultat final : w0 = 20.0")

    def test_failed_affiche_le_motif(self):
        text = fl_cli.format_status(FAILED)
        self.assertIn("  Statut          : FAILED\n", text)
        self.assertIn("  Résultats reçus : 1 / 2 pour le round 1\n", text)
        self.assertTrue(text.endswith(
            "\nMotif de l'échec : round 1 : délai de 30 s dépassé, pas de réponse de : [2]"))
        self.assertNotIn("Résultat final", text)

    def test_in_progress_ni_resultat_final_ni_motif(self):
        text = fl_cli.format_status(status_response(pb.STATUS_IN_PROGRESS, 2, 3, 1, (10.0,), 0.5))
        self.assertIn("  Statut          : IN_PROGRESS\n", text)
        self.assertIn("  Round           : 2 / 3\n", text)
        self.assertIn("  Résultats reçus : 1 / 2 pour le round 2\n", text)
        self.assertNotIn("Résultat final", text)
        self.assertNotIn("Motif", text)

    def test_pending(self):
        text = fl_cli.format_status(PENDING)
        self.assertIn("  Statut          : PENDING\n", text)
        self.assertIn("  Round           : 0 / 1 (job pas encore démarré)\n", text)
        self.assertIn("  Participants    : aucun (fixés au démarrage du job)\n", text)

    def test_valeurs_float_32_bits_arrondies(self):
        # 0.1 et 17.5 voyagent en float 32 bits : 0.1 arrive comme 0.10000000149...
        text = fl_cli.format_status(status_response(pb.STATUS_FINISHED, 3, 3, weights=(17.5, 0.1),
                                                    learning_rate=0.1))
        self.assertIn("  learningRate    : 0.1\n", text)
        self.assertIn("  Modèle global   : [w0 = 17.5, w1 = 0.1]\n", text)
        self.assertTrue(text.endswith("Résultat final : w0 = 17.5, w1 = 0.1"))


class WatchTest(unittest.TestCase):
    """La commande watch : une ligne à chaque changement, arrêt à FINISHED ou FAILED."""

    def watch(self, responses):
        stub = FakeStub(GetTrainingStatus=list(responses))
        with mock.patch.object(fl_cli.time, "sleep") as sleep:
            code, out, err = run_cli(["watch", "--job", "1"], stub)
        return code, out, err, stub, sleep

    def test_affiche_seulement_les_changements_jusqu_a_finished(self):
        responses = [PENDING, PENDING,
                     status_response(pb.STATUS_IN_PROGRESS, 1, 3, 0, (0.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 1, 3, 0, (0.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 1, 3, 1, (0.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 2, 3, 0, (10.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 3, 3, 0, (15.0,), 0.5),
                     status_response(pb.STATUS_FINISHED, 3, 3, 2, (17.5,), 0.5)]
        code, out, _, stub, sleep = self.watch(responses)

        self.assertEqual(code, fl_cli.EXIT_OK)
        # 8 appels, tous à GetTrainingStatus pour le job 1, une pause de 1 s entre deux appels.
        self.assertEqual(len(stub.calls), 8)
        self.assertTrue(all(name == "GetTrainingStatus" and request.job_id == 1
                            for name, request, _ in stub.calls))
        self.assertEqual(sleep.call_count, 7)
        sleep.assert_called_with(fl_cli.WATCH_INTERVAL)
        # 6 changements sur 8 réponses : les deux répétitions ne sont pas réaffichées.
        lines = [line.split("] ", 1)[1] for line in out.splitlines() if line.startswith("[")]
        self.assertEqual(lines, [
            "Job 1 : PENDING, pas encore démarré (en attente de la commande start)",
            "Job 1 : IN_PROGRESS, round 1/3, résultats reçus 0/2, modèle global [w0 = 0.0]",
            "Job 1 : IN_PROGRESS, round 1/3, résultats reçus 1/2, modèle global [w0 = 0.0]",
            "Job 1 : IN_PROGRESS, round 2/3, résultats reçus 0/2, modèle global [w0 = 10.0]",
            "Job 1 : IN_PROGRESS, round 3/3, résultats reçus 0/2, modèle global [w0 = 15.0]",
            "Job 1 : FINISHED, round 3/3, résultats reçus 2/2, modèle global [w0 = 17.5]",
        ])
        self.assertTrue(out.endswith("Résultat final : w0 = 17.5\n"))

    def test_s_arrete_a_failed_avec_le_motif(self):
        code, out, _, stub, _ = self.watch(
            [status_response(pb.STATUS_IN_PROGRESS, results=1, weights=(0.0,)), FAILED])
        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assertEqual(len(stub.calls), 2)
        self.assertTrue(out.endswith(
            "Motif de l'échec : round 1 : délai de 30 s dépassé, pas de réponse de : [2]\n"))

    def test_coordinateur_arrete_pendant_le_suivi(self):
        unavailable = FakeRpcError(grpc.StatusCode.UNAVAILABLE, "failed to connect to all addresses")
        code, _, err, _, _ = self.watch([PENDING, unavailable])
        self.assertEqual(code, fl_cli.EXIT_RPC_ERROR)
        self.assertIn("coordinateur injoignable", err)


class ErrorTest(unittest.TestCase):
    """Les erreurs gRPC deviennent un message compréhensible et un code de sortie différent de 0."""

    # (commande, RPC appelé, erreur renvoyée par le coordinateur, début du message attendu)
    CASES = [
        (["register", "--id", "1", "--name", "A"], "RegisterParticipant",
         FakeRpcError(grpc.StatusCode.ALREADY_EXISTS, "L'id 1 est déjà utilisé."),
         "Erreur : L'id 1 est déjà utilisé.\n(code gRPC ALREADY_EXISTS : cet élément existe déjà)"),
        (["status", "--job", "42"], "GetTrainingStatus",
         FakeRpcError(grpc.StatusCode.NOT_FOUND, "Aucun job avec l'id 42."),
         "Erreur : Aucun job avec l'id 42.\n(code gRPC NOT_FOUND : élément introuvable)"),
        (["start", "--job", "1"], "StartTraining",
         FakeRpcError(grpc.StatusCode.FAILED_PRECONDITION,
                      "Impossible de démarrer le job 1 : aucun participant inscrit (il en faut au moins 1)."),
         "Erreur : Impossible de démarrer le job 1 : aucun participant inscrit (il en faut au moins 1).\n"
         "(code gRPC FAILED_PRECONDITION : action impossible dans l'état actuel)"),
        (["create-job", "--rounds", "0"], "CreateJob",
         FakeRpcError(grpc.StatusCode.INVALID_ARGUMENT, "Le nombre de rounds doit être au moins 1 (reçu : 0)."),
         "Erreur : Le nombre de rounds doit être au moins 1 (reçu : 0).\n"
         "(code gRPC INVALID_ARGUMENT : paramètre refusé par le coordinateur)"),
        (["list"], "ListParticipants",
         FakeRpcError(grpc.StatusCode.UNAVAILABLE, "failed to connect to all addresses"),
         "Erreur : coordinateur injoignable à l'adresse localhost:50051. "
         "Vérifiez qu'il est lancé et la valeur de --coordinator.\n"
         "(code gRPC UNAVAILABLE : coordinateur indisponible)"),
    ]

    def test_codes_grpc_traduits_en_messages(self):
        for argv, rpc, error, expected in self.CASES:
            with self.subTest(code=error.code().name):
                stub = FakeStub(**{rpc: error})
                code, out, err = run_cli(argv, stub)

                self.assertEqual(code, fl_cli.EXIT_RPC_ERROR)
                self.assertEqual(len(stub.calls), 1)
                self.assertEqual(out, "")
                self.assertEqual(err, expected + "\n")
                self.assertNotIn("Traceback", err)

    def test_unavailable_rappelle_l_adresse_utilisee(self):
        stub = FakeStub(ListParticipants=FakeRpcError(grpc.StatusCode.UNAVAILABLE, "connection refused"))
        _, _, err = run_cli(["list", "--coordinator", "localhost:50052"], stub)
        self.assertIn("injoignable à l'adresse localhost:50052", err)

    def test_delai_depasse(self):
        message = fl_cli.error_message(FakeRpcError(grpc.StatusCode.DEADLINE_EXCEEDED, "Deadline Exceeded"),
                                       "localhost:50051")
        self.assertEqual(message, "Erreur : le coordinateur (localhost:50051) n'a pas répondu dans les 5 s.\n"
                                  "(code gRPC DEADLINE_EXCEEDED : pas de réponse dans le délai)")

    def test_code_inattendu_garde_le_message_du_serveur(self):
        message = fl_cli.error_message(FakeRpcError(grpc.StatusCode.INTERNAL, "panne interne"), "x:1")
        self.assertEqual(message, "Erreur : panne interne\n(code gRPC INTERNAL)")

    def test_ctrl_c(self):
        stub = FakeStub(GetTrainingStatus=KeyboardInterrupt())
        code, _, err = run_cli(["status", "--job", "1"], stub)
        self.assertEqual(code, fl_cli.EXIT_INTERRUPTED)
        self.assertEqual(err, "Interrompu (Ctrl+C).\n")


if __name__ == "__main__":
    unittest.main()
