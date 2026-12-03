"""Exercise the Python coordinator through real gRPC calls and both worker binaries."""

import os
from pathlib import Path
from queue import Empty, Queue
import re
import subprocess
import sys
from threading import Thread
import time
import unittest

import grpc

import federated_learning_pb2 as messages
from federated_learning_pb2_grpc import CoordinatorServiceStub
from distributed.participants.participant import result_for


ROOT = Path(__file__).resolve().parent
DISTRIBUTED = ROOT / "distributed"
PARTICIPANT_JAR = DISTRIBUTED / "participants" / "java" / "target" / "participant.jar"
HIDE_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


class InteropTests(unittest.TestCase):
    def setUp(self) -> None:
        process = subprocess.Popen(
            [sys.executable, "-B", str(DISTRIBUTED / "coordinator" / "coordinator.py"), "0"],
            env={**os.environ, "FL_BIND_ADDRESS": "127.0.0.1"},
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            creationflags=HIDE_WINDOW,
        )
        self.addCleanup(self.stop_process, process)
        self.server_lines = Queue()
        reader = Thread(target=self.read_server, args=(process,), daemon=True)
        reader.start()
        self.address = self.read_address()
        self.channel = grpc.insecure_channel(self.address)
        self.addCleanup(self.channel.close)
        grpc.channel_ready_future(self.channel).result(timeout=8)
        self.stub = CoordinatorServiceStub(self.channel)

    def read_server(self, process: subprocess.Popen) -> None:
        with process.stdout:
            for line in process.stdout:
                self.server_lines.put(line.rstrip())

    def read_address(self) -> str:
        lines = []
        end = time.monotonic() + 10
        try:
            while time.monotonic() < end:
                line = self.server_lines.get(timeout=end - time.monotonic())
                lines.append(line)
                match = re.search(r"Coordinator listening on (127\.0\.0\.1:\d+)", line)
                if match:
                    return match.group(1)
        except Empty:
            pass
        self.fail(f"Coordinator failed to start. Output: {lines}")

    @staticmethod
    def stop_process(process: subprocess.Popen) -> None:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)

    def management(self, *args: str) -> str:
        run = subprocess.run(
            [sys.executable, "-B", str(DISTRIBUTED / "client" / "cli.py"), "--address", self.address, *args],
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=HIDE_WINDOW,
        )
        self.assertEqual(run.returncode, 0, run.stderr)
        return run.stdout

    def wait_for(self, condition, message: str) -> None:
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            if condition():
                return
            time.sleep(0.05)
        self.fail(message)

    def connected_ids(self) -> set[str]:
        roster = self.stub.ListParticipants(messages.ListParticipantsRequest(), timeout=2)
        return {participant.participant_id for participant in roster.participants if participant.connected}

    def open_stream(self, participant_id: str):
        stream = self.stub.ConnectParticipant(
            messages.ConnectParticipantRequest(participant_id=participant_id), timeout=20
        )
        self.addCleanup(stream.cancel)
        return stream

    def register(self, participant_id: str) -> None:
        self.stub.RegisterParticipant(
            messages.RegisterParticipantRequest(participant_id=participant_id), timeout=3
        )

    def create(self, strategy: int, rounds: int = 2):
        config = messages.TrainingConfig(
            num_rounds=rounds, initial_parameter=0, step_size=0.5, aggregation_strategy=strategy
        )
        return self.stub.CreateJob(messages.CreateJobRequest(config=config), timeout=3)

    def get_status(self, job_id: str):
        return self.stub.GetTrainingStatus(messages.GetTrainingStatusRequest(job_id=job_id), timeout=3)

    def start(self, job_id: str):
        return self.stub.StartTraining(messages.StartTrainingRequest(job_id=job_id), timeout=3)

    def test_worker_and_management_processes(self) -> None:
        java = os.environ.get("FL_TEST_JAVA", "java")
        jar = os.environ.get("FL_TEST_PARTICIPANT_JAR", str(PARTICIPANT_JAR))
        python_worker = DISTRIBUTED / "participants" / "participant.py"
        commands = (
            [java, "-jar", jar, "--address", self.address, "--id", "A", "--samples", "8", "12"],
            [sys.executable, "-B", str(python_worker), "--address", self.address,
             "--id", "B", "--samples", "28", "32"],
        )
        for command in commands:
            worker = subprocess.Popen(
                command,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=HIDE_WINDOW,
            )
            self.addCleanup(self.stop_process, worker)
        self.assertIn("Registered A", self.management("register", "A"))
        self.assertIn("Registered B", self.management("register", "B"))
        self.wait_for(lambda: self.connected_ids() == {"A", "B"}, "Workers never connected.")
        self.assertIn("A: connected", self.management("list"))

        created = self.management("create", "--strategy", "mean")
        self.assertIn("State: CREATED", created)
        job_id = re.search(r"Job ID: (\S+)", created)[1]
        self.assertIn("State: RUNNING", self.management("start", job_id))
        self.wait_for(
            lambda: self.get_status(job_id).state == messages.JOB_STATE_COMPLETED,
            "The workers did not finish training.",
        )
        status = self.management("status", job_id)
        self.assertIn("Contributions: 2/2", status)
        self.assertIn("Global parameter: 20", status)

    def test_new_stream_replaces_old_stream_without_losing_pending_work(self) -> None:
        for participant_id in ("A", "B"):
            self.register(participant_id)
        old_stream = self.open_stream("A")
        self.wait_for(lambda: self.connected_ids() == {"A"}, "Original stream never opened.")
        job_id = self.create(messages.AGGREGATION_STRATEGY_MEAN).job_id
        self.start(job_id)
        pending = next(old_stream)

        new_stream = self.open_stream("A")
        self.assertEqual(next(new_stream), pending)
        with self.assertRaises(grpc.RpcError) as replaced:
            next(old_stream)
        self.assertEqual(replaced.exception.code(), grpc.StatusCode.ABORTED)
        self.assertEqual(self.connected_ids(), {"A"})

    def test_two_rounds_with_all_strategies(self) -> None:
        local_means = {"A": 10, "B": 20, "C": 60}
        streams = {}
        for participant_id in local_means:
            self.register(participant_id)
            streams[participant_id] = self.open_stream(participant_id)
        self.wait_for(lambda: self.connected_ids() == set(streams), "Streams never opened.")

        examples = (
            (messages.AGGREGATION_STRATEGY_MEAN, (15, 22.5)),
            (messages.AGGREGATION_STRATEGY_MEDIAN, (10, 15)),
            (messages.AGGREGATION_STRATEGY_MIN, (5, 7.5)),
            (messages.AGGREGATION_STRATEGY_MAX, (30, 45)),
        )
        for strategy, (first, final) in examples:
            with self.subTest(strategy=messages.AggregationStrategy.Name(strategy)):
                created = self.create(strategy)
                self.assertFalse(created.HasField("global_parameter"))
                self.assertTrue(created.config.HasField("initial_parameter"))
                self.start(created.job_id)
                for round_number, starting, aggregate in ((1, 0, first), (2, first, final)):
                    for participant_id in reversed(streams):
                        task = next(streams[participant_id])
                        self.assertEqual(task.job_id, created.job_id)
                        self.assertEqual(task.round_number, round_number)
                        self.assertTrue(task.HasField("starting_parameter"))
                        self.assertEqual(task.starting_parameter, starting)
                        result = result_for(task, participant_id, local_means[participant_id])
                        response = self.stub.SubmitTrainingResult(result, timeout=3)
                        self.assertEqual(response.outcome, messages.SUBMISSION_OUTCOME_ACCEPTED)
                    status = self.get_status(created.job_id)
                    self.assertEqual(status.global_parameter, aggregate)
                    expected_state = messages.JOB_STATE_RUNNING if round_number == 1 else messages.JOB_STATE_COMPLETED
                    self.assertEqual(status.state, expected_state)

    def test_fractional_mean_preserves_decimal_aggregation(self) -> None:
        streams = {}
        for participant_id in ("A", "B"):
            self.register(participant_id)
            streams[participant_id] = self.open_stream(participant_id)
        job_id = self.create(messages.AGGREGATION_STRATEGY_MEAN, rounds=1).job_id
        self.start(job_id)

        for participant_id, value in (("A", 0.1), ("B", 0.2)):
            task = next(streams[participant_id])
            self.stub.SubmitTrainingResult(messages.TrainingResult(
                job_id=task.job_id, participant_id=participant_id, round_number=task.round_number,
                local_parameter=value,
            ), timeout=3)
        self.assertEqual(self.get_status(job_id).global_parameter, 0.15)

    def test_reconnect_and_retry_preserve_round_progress(self) -> None:
        for participant_id in ("A", "B"):
            self.register(participant_id)
        stream_a, stream_b = self.open_stream("A"), self.open_stream("B")
        self.wait_for(lambda: self.connected_ids() == {"A", "B"}, "Streams never opened.")
        job_id = self.create(messages.AGGREGATION_STRATEGY_MEAN).job_id
        self.start(job_id)
        a1 = result_for(next(stream_a), "A", 0)
        self.assertTrue(a1.HasField("local_parameter"))
        self.stub.SubmitTrainingResult(a1, timeout=3)
        before = self.get_status(job_id)
        self.assertEqual(before.received_contributions, 1)
        self.assertFalse(before.HasField("global_parameter"))
        with self.assertRaises(grpc.RpcError) as future_round:
            self.stub.SubmitTrainingResult(messages.TrainingResult(
                job_id=job_id, participant_id="B", round_number=2, local_parameter=15
            ), timeout=3)
        self.assertEqual(future_round.exception.code(), grpc.StatusCode.FAILED_PRECONDITION)
        self.assertEqual(self.get_status(job_id), before)

        pending_b = next(stream_b)
        stream_b.cancel()
        self.wait_for(lambda: self.connected_ids() == {"A"}, "B's cancelled stream was still listed.")
        stream_b = self.open_stream("B")
        self.assertEqual(next(stream_b), pending_b)
        self.stub.SubmitTrainingResult(result_for(pending_b, "B", 30), timeout=3)
        next_round = self.get_status(job_id)
        self.assertEqual((next_round.current_round, next_round.received_contributions), (2, 0))

        replay = self.stub.SubmitTrainingResult(a1, timeout=3)
        self.assertEqual(replay.outcome, messages.SUBMISSION_OUTCOME_ALREADY_ACCEPTED)
        with self.assertRaises(grpc.RpcError) as rejected:
            self.stub.SubmitTrainingResult(messages.TrainingResult(
                job_id=job_id, participant_id="A", round_number=1, local_parameter=123
            ), timeout=3)
        self.assertEqual(rejected.exception.code(), grpc.StatusCode.ALREADY_EXISTS)
        self.assertEqual(self.get_status(job_id), next_round)

        for participant_id, stream, value in (("A", stream_a, 0), ("B", stream_b, 30)):
            self.stub.SubmitTrainingResult(result_for(next(stream), participant_id, value), timeout=3)
        final = self.get_status(job_id)
        self.assertEqual(final.state, messages.JOB_STATE_COMPLETED)
        self.assertEqual(final.global_parameter, 11.25)
        self.assertEqual(
            self.stub.SubmitTrainingResult(a1, timeout=3).outcome,
            messages.SUBMISSION_OUTCOME_ALREADY_ACCEPTED,
        )
        self.assertEqual(self.get_status(job_id), final)


if __name__ == "__main__":
    unittest.main()
