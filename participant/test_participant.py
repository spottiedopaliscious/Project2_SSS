"""Tests of the Participant Service (unittest, without a network).

A fake stub replaces the coordinator: it returns responses written in advance
and keeps all the requests the participant sends to it.

Run them from the root of the repository (code generated with scripts/gen_python.sh):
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
    """A TRAIN task, like the one the coordinator sends."""
    params = [pb.ModelParam(type=f"w{i}", value=w) for i, w in enumerate(weights)]
    return pb.TrainingTask(task_id=task_id, type=pb.TASK_TYPE_TRAIN, job_id=job_id, round=round_number,
                           global_model=pb.Model(params=params), learning_rate=learning_rate)


def task_response(task):
    return pb.GetTrainingTaskResponse(state=pb.TASK_STATE_TASK, task=task)


STOP = task_response(pb.TrainingTask(task_id=99, type=pb.TASK_TYPE_STOP))


class FakeRpcError(grpc.RpcError):
    """Simulated gRPC error (e.g. coordinator unreachable)."""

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
    """Fake stub of the coordinator: same methods as CoordinatorServiceStub."""

    def __init__(self, task_responses):
        self.task_responses = list(task_responses)
        # All the requests received, in order.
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
            accepted=True, message=f"result received for round {request.round}")

    def submitted(self):
        return [r for r in self.requests if isinstance(r, pb.SubmitTrainingResultRequest)]


def quiet(function, *args):
    """Calls the function while capturing what it prints. Returns (result, printed text)."""
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        result = function(*args)
    return result, output.getvalue()


def run_node(local_data, task_responses, node_id=1):
    """Runs run() with the fake stub, without waiting between two calls (poll_interval = 0)."""
    coordinator = FakeCoordinator(task_responses)
    node = Node(node_id, local_data, coordinator, poll_interval=0)
    _, output = quiet(node.run)
    return node, coordinator, output


class TrainTest(unittest.TestCase):
    """The formula: w_local = w + learning_rate × (mean(local_data) − w)."""

    def train(self, local_data, task):
        result, _ = quiet(Node(1, local_data, coordinator=None).train, task)
        return result

    def test_learning_rate_1_gives_the_mean(self):
        self.assertEqual(self.train([8, 10, 12], train_task(learning_rate=1.0)), [10.0])

    def test_learning_rate_0_5_from_w_0(self):
        self.assertEqual(self.train([8, 10, 12], train_task(learning_rate=0.5)), [5.0])

    def test_each_model_parameter_is_trained(self):
        task = train_task(weights=(0.0, 20.0), learning_rate=0.5)
        self.assertEqual(self.train([8, 10, 12], task), [5.0, 15.0])

    def test_local_data_is_required(self):
        with self.assertRaises(ValueError):
            Node(1, [], coordinator=None)


class RunLoopTest(unittest.TestCase):
    """The run() loop facing the NOT_REGISTERED, NO_TASK and TASK states (TRAIN then STOP)."""

    def test_three_states_then_stop(self):
        responses = [NOT_REGISTERED, NOT_REGISTERED, NOT_REGISTERED, NO_TASK, NO_TASK,
                     task_response(train_task()), NO_TASK, STOP]
        node, coordinator, output = run_node([8, 10, 12], responses)

        # Each state is displayed only once, even if it is received several times in a row.
        self.assertEqual(output.count("waiting for registration"), 1)
        self.assertEqual(output.count("registered, waiting for a task"), 1)
        # TASK + TRAIN: training, sending, coordinator's response.
        self.assertIn("Task received from the coordinator: job 1, round 1, w = [0.0], learningRate = 1.0", output)
        self.assertIn("Local training: mean = 10.0 → w_local = [10.0]", output)
        self.assertIn("Result sent to the coordinator: job 1, round 1", output)
        self.assertIn('accepted = true, message = "result received for round 1"', output)
        # TASK + STOP: run() has ended, all the planned responses have been read.
        self.assertIn("STOP task received from the coordinator: stopping the participant.", output)
        self.assertEqual(coordinator.task_responses, [])
        self.assertIsNone(node.current_task)

        submitted = coordinator.submitted()
        self.assertEqual(len(submitted), 1)
        request = submitted[0]
        self.assertEqual((request.participant_id, request.job_id, request.round), (1, 1, 1))
        self.assertEqual([(p.type, p.value) for p in request.local_model.params], [("w0", 10.0)])

    def test_order_of_the_messages(self):
        responses = [NOT_REGISTERED, NO_TASK, task_response(train_task()), STOP]
        _, _, output = run_node([8, 10, 12], responses)
        steps = ["waiting for registration", "registered, waiting for a task", "Task received",
                 "Local training", "Result sent", "Coordinator's response", "STOP task"]
        positions = [output.index(step) for step in steps]
        self.assertEqual(positions, sorted(positions))

    def test_unreachable_coordinator_is_shown_once_and_retried(self):
        responses = [UNAVAILABLE, UNAVAILABLE, UNAVAILABLE, NOT_REGISTERED, STOP]
        _, coordinator, output = run_node([8, 10, 12], responses)

        self.assertEqual(output.count("Coordinator unreachable"), 1)
        self.assertIn("UNAVAILABLE", output)
        # The participant did not crash: it went on until the STOP.
        self.assertEqual(output.count("waiting for registration"), 1)
        self.assertEqual(len(coordinator.requests), 5)

    def test_several_rounds(self):
        # Round 1: w = 0, learningRate 0.5 → 5; round 2: w = 10 (aggregated model) → 10.
        responses = [task_response(train_task(1, (0.0,), 0.5, task_id=1)), NO_TASK,
                     task_response(train_task(2, (10.0,), 0.5, task_id=3)), STOP]
        _, coordinator, _ = run_node([8, 10, 12], responses)
        results = [(r.round, r.local_model.params[0].value) for r in coordinator.submitted()]
        self.assertEqual(results, [(1, 5.0), (2, 10.0)])

    def test_stop_alone_sends_no_result(self):
        _, coordinator, _ = run_node([8, 10, 12], [STOP])
        self.assertEqual(coordinator.submitted(), [])


class PrivacyTest(unittest.TestCase):
    """The local data is never sent to the coordinator."""

    # Mean = 5: none of these three values is an id (1), a round (1, 2) or a result (5).
    LOCAL_DATA = [3.5, 4.5, 7.0]

    ALLOWED_FIELDS = {
        pb.GetTrainingTaskRequest: {"participant_id"},
        pb.SubmitTrainingResultRequest: {"participant_id", "job_id", "round", "local_model"},
    }

    def all_values(self, message):
        """All the simple values of a message, sub-messages included."""
        values = []
        for field, value in message.ListFields():
            items = value if field.is_repeated else [value]
            for item in items:
                if field.type == field.TYPE_MESSAGE:
                    values.extend(self.all_values(item))
                else:
                    values.append(item)
        return values

    def test_no_message_sent_contains_the_local_data(self):
        responses = [NOT_REGISTERED, NO_TASK, task_response(train_task(1, (0.0,), 1.0)),
                     task_response(train_task(2, (5.0,), 0.5, task_id=3)), STOP]
        node, coordinator, _ = run_node(self.LOCAL_DATA, responses)

        self.assertEqual(len(coordinator.submitted()), 2)
        for request in coordinator.requests:
            # Only the two expected kinds of messages, with only the expected fields.
            self.assertIn(type(request), self.ALLOWED_FIELDS)
            names = {field.name for field, _ in request.ListFields()}
            self.assertLessEqual(names, self.ALLOWED_FIELDS[type(request)])
            # No value of the local data, neither in the fields nor in the bytes sent.
            values = self.all_values(request)
            wire = request.SerializeToString()
            for value in self.LOCAL_DATA:
                self.assertNotIn(value, values)
                self.assertNotIn(struct.pack("<f", value), wire)
        for request in coordinator.submitted():
            # The local model has as many parameters as the global model (1), not 3 data values.
            self.assertEqual(len(request.local_model.params), 1)
            self.assertEqual(request.local_model.params[0].value, 5.0)

        # No public access to the local data.
        self.assertFalse(hasattr(node, "local_data"))


if __name__ == "__main__":
    unittest.main()
