"""Tests of the Management Client (unittest, without a network).

A fake stub replaces the coordinator: it returns responses written in advance (or raises
gRPC errors) and keeps all the calls it receives.

Run them from the root of the repository (code generated with scripts/gen_python.sh):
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
    """Simulated gRPC error, like the ones the coordinator returns."""

    def __init__(self, code, details=""):
        super().__init__()
        self._code = code
        self._details = details

    def code(self):
        return self._code

    def details(self):
        return self._details


class FakeStub:
    """Fake stub of the coordinator: the CoordinatorServiceStub methods used by the CLI.

    For each RPC, a response is given, an error to raise, or a list (one item per call).
    """

    def __init__(self, **responses):
        self.responses = responses
        # All the calls received, in order: (RPC name, request, timeout).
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
    """Runs the CLI with the fake stub. Returns (exit code, standard output, error output)."""
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = fl_cli.main(argv, stub=stub)
    return code, out.getvalue(), err.getvalue()


def status_response(status, current_round=1, num_rounds=1, results=2, weights=(20.0,),
                    learning_rate=1.0, participants=(1, 2), reason=""):
    """A GetTrainingStatus response, like the coordinator's."""
    params = [pb.ModelParam(type=f"w{i}", value=w) for i, w in enumerate(weights)]
    return pb.GetTrainingStatusResponse(
        job_id=1, status=status, current_round=current_round, num_rounds=num_rounds,
        learning_rate=learning_rate, participant_ids=list(participants), results_received=results,
        global_model=pb.Model(params=params), failure_reason=reason)


FINISHED = status_response(pb.STATUS_FINISHED)
FAILED = status_response(pb.STATUS_FAILED, results=1, weights=(0.0,),
                         reason="round 1: timeout of 30 s exceeded, no answer from: [2]")
PENDING = status_response(pb.STATUS_PENDING, current_round=0, results=0, weights=(0.0,), participants=())


class CommandsTest(unittest.TestCase):
    """Each command calls the right RPC, only once, with the right fields."""

    def assert_one_call(self, stub, name, request):
        self.assertEqual(stub.calls, [(name, request, fl_cli.RPC_TIMEOUT)])

    def test_register(self):
        stub = FakeStub(RegisterParticipant=pb.RegisterParticipantResponse(
            participant=pb.ParticipantInfo(participant_id=1, name="A")))
        code, out, err = run_cli(["register", "--id", "1", "--name", "A"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "RegisterParticipant",
                             pb.RegisterParticipantRequest(participant_id=1, name="A"))
        self.assertEqual(out, "Participant registered: id 1, name A.\n")
        self.assertEqual(err, "")

    def test_list_shows_an_id_name_table(self):
        stub = FakeStub(ListParticipants=pb.ListParticipantsResponse(participants=[
            pb.ParticipantInfo(participant_id=1, name="A"),
            pb.ParticipantInfo(participant_id=12, name="Hospital B")]))
        code, out, _ = run_cli(["list"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "ListParticipants", pb.ListParticipantsRequest())
        self.assertEqual(out, "2 participant(s) registered:\n"
                              "  id | name\n"
                              "  ---+-----------\n"
                              "  1  | A\n"
                              "  12 | Hospital B\n")

    def test_empty_list(self):
        stub = FakeStub(ListParticipants=pb.ListParticipantsResponse())
        _, out, _ = run_cli(["list"], stub)
        self.assertEqual(out, "No participant registered.\n")

    def test_create_job(self):
        stub = FakeStub(CreateJob=pb.CreateJobResponse(job_id=4))
        code, out, _ = run_cli(["create-job", "--rounds", "3", "--learning-rate", "0.5"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "CreateJob", pb.CreateJobRequest(num_rounds=3, learning_rate=0.5))
        self.assertIn("Job created: job_id = 4 (3 round(s), learningRate = 0.5, status PENDING).", out)
        self.assertIn("python cli/fl_cli.py start --job 4", out)

    def test_create_job_learning_rate_1_by_default(self):
        stub = FakeStub(CreateJob=pb.CreateJobResponse(job_id=1))
        run_cli(["create-job", "--rounds", "1"], stub)
        self.assert_one_call(stub, "CreateJob", pb.CreateJobRequest(num_rounds=1, learning_rate=1.0))

    def test_start(self):
        stub = FakeStub(StartTraining=pb.StartTrainingResponse(
            job_id=1, status=pb.STATUS_IN_PROGRESS, participant_ids=[1, 2]))
        code, out, _ = run_cli(["start", "--job", "1"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "StartTraining", pb.StartTrainingRequest(job_id=1))
        self.assertIn("Job 1 started: status IN_PROGRESS, 2 participant(s): [1, 2].", out)

    def test_status(self):
        stub = FakeStub(GetTrainingStatus=FINISHED)
        code, out, _ = run_cli(["status", "--job", "1"], stub)

        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assert_one_call(stub, "GetTrainingStatus", pb.GetTrainingStatusRequest(job_id=1))
        self.assertIn("Final result: w0 = 20.0", out)

    def test_coordinator_option_before_or_after_the_command(self):
        self.assertEqual(fl_cli.parse_args(["list"]).coordinator, "localhost:50051")
        self.assertEqual(fl_cli.parse_args(["--coordinator", "host:1", "list"]).coordinator, "host:1")
        self.assertEqual(fl_cli.parse_args(["status", "--job", "1", "--coordinator", "host:2"]).coordinator,
                         "host:2")

    def test_changed_address_is_repeated_in_the_suggested_command(self):
        stub = FakeStub(CreateJob=pb.CreateJobResponse(job_id=2))
        _, out, _ = run_cli(["create-job", "--rounds", "1", "--coordinator", "localhost:50052"], stub)
        self.assertIn("python cli/fl_cli.py start --job 2 --coordinator localhost:50052", out)

    def test_invalid_option_no_call_and_code_2(self):
        for argv in (["create-job", "--rounds", "abc"],
                     ["start", "--job", "99999999999"],   # out of the int32 range
                     ["register", "--id", "1"],           # --name missing
                     []):                                 # command missing
            with self.subTest(argv=argv):
                stub = FakeStub()
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as raised:
                    fl_cli.main(argv, stub=stub)
                self.assertEqual(raised.exception.code, 2)
                self.assertEqual(stub.calls, [])


class StatusDisplayTest(unittest.TestCase):
    """The display of the status command."""

    def test_finished_shows_the_final_result(self):
        self.assertEqual(fl_cli.format_status(FINISHED),
                         "Job 1\n"
                         "  Status           : FINISHED\n"
                         "  Round            : 1 / 1\n"
                         "  learningRate     : 1.0\n"
                         "  Participants     : [1, 2]\n"
                         "  Results received : 2 / 2 for round 1\n"
                         "  Global model     : [w0 = 20.0]\n"
                         "Final result: w0 = 20.0")

    def test_failed_shows_the_reason(self):
        text = fl_cli.format_status(FAILED)
        self.assertIn("  Status           : FAILED\n", text)
        self.assertIn("  Results received : 1 / 2 for round 1\n", text)
        self.assertTrue(text.endswith(
            "\nFailure reason: round 1: timeout of 30 s exceeded, no answer from: [2]"))
        self.assertNotIn("Final result", text)

    def test_in_progress_neither_final_result_nor_reason(self):
        text = fl_cli.format_status(status_response(pb.STATUS_IN_PROGRESS, 2, 3, 1, (10.0,), 0.5))
        self.assertIn("  Status           : IN_PROGRESS\n", text)
        self.assertIn("  Round            : 2 / 3\n", text)
        self.assertIn("  Results received : 1 / 2 for round 2\n", text)
        self.assertNotIn("Final result", text)
        self.assertNotIn("Failure reason", text)

    def test_pending(self):
        text = fl_cli.format_status(PENDING)
        self.assertIn("  Status           : PENDING\n", text)
        self.assertIn("  Round            : 0 / 1 (job not started yet)\n", text)
        self.assertIn("  Participants     : none (fixed when the job starts)\n", text)

    def test_32_bit_float_values_are_rounded(self):
        # 0.1 and 17.5 travel as 32-bit floats: 0.1 arrives as 0.10000000149...
        text = fl_cli.format_status(status_response(pb.STATUS_FINISHED, 3, 3, weights=(17.5, 0.1),
                                                    learning_rate=0.1))
        self.assertIn("  learningRate     : 0.1\n", text)
        self.assertIn("  Global model     : [w0 = 17.5, w1 = 0.1]\n", text)
        self.assertTrue(text.endswith("Final result: w0 = 17.5, w1 = 0.1"))


class WatchTest(unittest.TestCase):
    """The watch command: one line at each change, stops at FINISHED or FAILED."""

    def watch(self, responses):
        stub = FakeStub(GetTrainingStatus=list(responses))
        with mock.patch.object(fl_cli.time, "sleep") as sleep:
            code, out, err = run_cli(["watch", "--job", "1"], stub)
        return code, out, err, stub, sleep

    def test_shows_only_the_changes_until_finished(self):
        responses = [PENDING, PENDING,
                     status_response(pb.STATUS_IN_PROGRESS, 1, 3, 0, (0.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 1, 3, 0, (0.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 1, 3, 1, (0.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 2, 3, 0, (10.0,), 0.5),
                     status_response(pb.STATUS_IN_PROGRESS, 3, 3, 0, (15.0,), 0.5),
                     status_response(pb.STATUS_FINISHED, 3, 3, 2, (17.5,), 0.5)]
        code, out, _, stub, sleep = self.watch(responses)

        self.assertEqual(code, fl_cli.EXIT_OK)
        # 8 calls, all to GetTrainingStatus for job 1, a pause of 1 s between two calls.
        self.assertEqual(len(stub.calls), 8)
        self.assertTrue(all(name == "GetTrainingStatus" and request.job_id == 1
                            for name, request, _ in stub.calls))
        self.assertEqual(sleep.call_count, 7)
        sleep.assert_called_with(fl_cli.WATCH_INTERVAL)
        # 6 changes out of 8 responses: the two repetitions are not displayed again.
        lines = [line.split("] ", 1)[1] for line in out.splitlines() if line.startswith("[")]
        self.assertEqual(lines, [
            "Job 1: PENDING, not started yet (waiting for the start command)",
            "Job 1: IN_PROGRESS, round 1/3, results received 0/2, global model [w0 = 0.0]",
            "Job 1: IN_PROGRESS, round 1/3, results received 1/2, global model [w0 = 0.0]",
            "Job 1: IN_PROGRESS, round 2/3, results received 0/2, global model [w0 = 10.0]",
            "Job 1: IN_PROGRESS, round 3/3, results received 0/2, global model [w0 = 15.0]",
            "Job 1: FINISHED, round 3/3, results received 2/2, global model [w0 = 17.5]",
        ])
        self.assertTrue(out.endswith("Final result: w0 = 17.5\n"))

    def test_stops_at_failed_with_the_reason(self):
        code, out, _, stub, _ = self.watch(
            [status_response(pb.STATUS_IN_PROGRESS, results=1, weights=(0.0,)), FAILED])
        self.assertEqual(code, fl_cli.EXIT_OK)
        self.assertEqual(len(stub.calls), 2)
        self.assertTrue(out.endswith(
            "Failure reason: round 1: timeout of 30 s exceeded, no answer from: [2]\n"))

    def test_coordinator_stopped_during_the_watch(self):
        unavailable = FakeRpcError(grpc.StatusCode.UNAVAILABLE, "failed to connect to all addresses")
        code, _, err, _, _ = self.watch([PENDING, unavailable])
        self.assertEqual(code, fl_cli.EXIT_RPC_ERROR)
        self.assertIn("coordinator unreachable", err)


class ErrorTest(unittest.TestCase):
    """The gRPC errors become an understandable message and an exit code other than 0."""

    # (command, RPC called, error returned by the coordinator, expected start of the message)
    CASES = [
        (["register", "--id", "1", "--name", "A"], "RegisterParticipant",
         FakeRpcError(grpc.StatusCode.ALREADY_EXISTS, "Id 1 is already used."),
         "Error: Id 1 is already used.\n(gRPC code ALREADY_EXISTS: this item already exists)"),
        (["status", "--job", "42"], "GetTrainingStatus",
         FakeRpcError(grpc.StatusCode.NOT_FOUND, "No job with id 42."),
         "Error: No job with id 42.\n(gRPC code NOT_FOUND: item not found)"),
        (["start", "--job", "1"], "StartTraining",
         FakeRpcError(grpc.StatusCode.FAILED_PRECONDITION,
                      "Cannot start job 1: no participant registered (at least 1 is needed)."),
         "Error: Cannot start job 1: no participant registered (at least 1 is needed).\n"
         "(gRPC code FAILED_PRECONDITION: action not possible in the current state)"),
        (["create-job", "--rounds", "0"], "CreateJob",
         FakeRpcError(grpc.StatusCode.INVALID_ARGUMENT, "The number of rounds must be at least 1 (received: 0)."),
         "Error: The number of rounds must be at least 1 (received: 0).\n"
         "(gRPC code INVALID_ARGUMENT: parameter refused by the coordinator)"),
        (["list"], "ListParticipants",
         FakeRpcError(grpc.StatusCode.UNAVAILABLE, "failed to connect to all addresses"),
         "Error: coordinator unreachable at address localhost:50051. "
         "Check that it is running and the value of --coordinator.\n"
         "(gRPC code UNAVAILABLE: coordinator unavailable)"),
    ]

    def test_grpc_codes_translated_into_messages(self):
        for argv, rpc, error, expected in self.CASES:
            with self.subTest(code=error.code().name):
                stub = FakeStub(**{rpc: error})
                code, out, err = run_cli(argv, stub)

                self.assertEqual(code, fl_cli.EXIT_RPC_ERROR)
                self.assertEqual(len(stub.calls), 1)
                self.assertEqual(out, "")
                self.assertEqual(err, expected + "\n")
                self.assertNotIn("Traceback", err)

    def test_unavailable_repeats_the_address_used(self):
        stub = FakeStub(ListParticipants=FakeRpcError(grpc.StatusCode.UNAVAILABLE, "connection refused"))
        _, _, err = run_cli(["list", "--coordinator", "localhost:50052"], stub)
        self.assertIn("unreachable at address localhost:50052", err)

    def test_deadline_exceeded(self):
        message = fl_cli.error_message(FakeRpcError(grpc.StatusCode.DEADLINE_EXCEEDED, "Deadline Exceeded"),
                                       "localhost:50051")
        self.assertEqual(message, "Error: the coordinator (localhost:50051) did not answer within 5 s.\n"
                                  "(gRPC code DEADLINE_EXCEEDED: no answer within the delay)")

    def test_unexpected_code_keeps_the_server_message(self):
        message = fl_cli.error_message(FakeRpcError(grpc.StatusCode.INTERNAL, "internal failure"), "x:1")
        self.assertEqual(message, "Error: internal failure\n(gRPC code INTERNAL)")

    def test_ctrl_c(self):
        stub = FakeStub(GetTrainingStatus=KeyboardInterrupt())
        code, _, err = run_cli(["status", "--job", "1"], stub)
        self.assertEqual(code, fl_cli.EXIT_INTERRUPTED)
        self.assertEqual(err, "Interrupted (Ctrl+C).\n")


if __name__ == "__main__":
    unittest.main()
