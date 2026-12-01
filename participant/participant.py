"""Participant Service of the distributed version (phase 2).

Each participant is an independent process and a gRPC client of the coordinator.
It keeps its local data in this process, regularly asks the coordinator for a task
(GetTrainingTask), trains the received model locally, then sends back
its local model (SubmitTrainingResult).

The local data is NEVER sent: the messages only contain the participant's id,
the job, the round and the model parameters.

Run it from the root of the repository (venv activated, code generated with scripts/gen_python.sh):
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

# The generated gRPC code is in a single folder, generated/ (at the root of the repository),
# shared with the management client (cli/). It is added to the import path.
GENERATED_DIR = Path(__file__).resolve().parent.parent / "generated"
sys.path.insert(0, str(GENERATED_DIR))

try:
    import grpc
except ImportError:
    sys.exit("Error: the grpc module cannot be found. Activate the project's venv "
             "(source .venv/bin/activate) and install the dependencies "
             "(python -m pip install -r requirements.txt).")

try:
    import federated_pb2 as pb
    import federated_pb2_grpc as pb_grpc
except ImportError:
    sys.exit(f"Error: gRPC code not found in {GENERATED_DIR}. "
             "Generate it with: scripts/gen_python.sh")

DEFAULT_COORDINATOR = "localhost:50051"
DEFAULT_POLL_INTERVAL = 1.0
# Maximum duration of a gRPC call, in seconds (beyond it: DEADLINE_EXCEEDED).
RPC_TIMEOUT = 5.0


def log(participant_id, message):
    """Prints a message prefixed with [PARTICIPANT <id>] and the time (like the coordinator's logs)."""
    now = datetime.now().strftime("%H:%M:%S.%f")[:-3]
    print(f"[PARTICIPANT {participant_id}] {now} {message}", flush=True)


def format_values(values):
    """Displays a list of numbers, e.g. [10.0, 15.0].

    The received values travel as 32-bit floats: 0.1 arrives as 0.10000000149...
    They are rounded to 6 decimals, for display only.
    """
    return "[" + ", ".join(str(round(value, 6)) for value in values) + "]"


class Node:
    """A participant in federated learning (Node class of the diagram, participant side).

    Members of the diagram, in snake_case: node_id, local_data (private), get_id(), run(),
    train(task) and send_result(result). current_task is the current task (difference E03).
    The coordinator attribute is the coordinator's gRPC stub ("calls" relationship).
    The participant's name is only known by the coordinator: it is given at registration, by the CLI.
    """

    def __init__(self, node_id, local_data, coordinator, poll_interval=DEFAULT_POLL_INTERVAL):
        values = [float(value) for value in local_data]
        if not values:
            raise ValueError("The participant must have at least one local data value.")
        if not all(math.isfinite(value) for value in values):
            raise ValueError("The local data must be finite numbers.")
        if poll_interval < 0:
            raise ValueError("The interval between two calls cannot be negative.")
        self.node_id = node_id
        # Local data, private: it never leaves this process.
        # Only this Node reads it (train) and displays it (in its own terminal).
        self.__local_data = tuple(values)
        self.coordinator = coordinator
        self.current_task = None
        self.poll_interval = poll_interval
        # Last state displayed (NOT_REGISTERED, NO_TASK or a gRPC error):
        # each state is displayed only once, when it changes.
        self._last_state = None

    def get_id(self):
        return self.node_id

    def run(self):
        """Main loop: call GetTrainingTask every poll_interval seconds.

        NOT_REGISTERED → wait for the registration; NO_TASK → wait for a task;
        TASK + TRAIN → train then send the result; TASK + STOP → end of run().
        A gRPC error (e.g. coordinator unreachable) is displayed once, then the call is retried.
        """
        self._log(f"Local data (kept in this process, never sent): "
                  f"{format_values(self.__local_data)}")
        while True:
            try:
                response = self.coordinator.GetTrainingTask(
                    pb.GetTrainingTaskRequest(participant_id=self.node_id), timeout=RPC_TIMEOUT)
            except grpc.RpcError as error:
                self._show_once(error.code(),
                                f"Coordinator unreachable or in error ({error.code().name}: "
                                f"{error.details()}). Retrying every {self.poll_interval} s.")
            else:
                if response.state == pb.TASK_STATE_NOT_REGISTERED:
                    self._show_once(response.state,
                                    f"Response NOT_REGISTERED: waiting for registration "
                                    f"(id {self.node_id} must be registered with the CLI).")
                elif response.state == pb.TASK_STATE_NO_TASK:
                    self._show_once(response.state, "Response NO_TASK: registered, waiting for a task.")
                elif response.state == pb.TASK_STATE_TASK:
                    if response.task.type == pb.TASK_TYPE_STOP:
                        self._log("STOP task received from the coordinator: stopping the participant.")
                        return
                    self._process(response.task)
                else:
                    self._show_once(response.state,
                                    f"Unexpected response from the coordinator (state {response.state}).")
            time.sleep(self.poll_interval)

    def train(self, task):
        """Simulated local training, applied to each parameter w of the received global model:
        w_local = w + learning_rate × (mean(local_data) − w).

        With learning_rate = 1, the participant sends back the mean of its data.
        """
        mean = sum(self.__local_data) / len(self.__local_data)
        learning_rate = task.learning_rate
        local = [param.value + learning_rate * (mean - param.value)
                 for param in task.global_model.params]
        self._log(f"Local training: mean = {round(mean, 6)} → w_local = {format_values(local)}")
        return local

    def send_result(self, result):
        """Sends the local model computed for the current task to the coordinator.

        The message only contains: participant_id, job_id, round and the local model.
        """
        task = self.current_task
        if task is None:
            raise RuntimeError("No current task: no result to send.")
        # The parameters keep the names received (w0, w1...).
        local_model = pb.Model(params=[pb.ModelParam(type=param.type, value=value)
                                       for param, value in zip(task.global_model.params, result)])
        request = pb.SubmitTrainingResultRequest(participant_id=self.node_id, job_id=task.job_id,
                                                 round=task.round, local_model=local_model)
        response = self.coordinator.SubmitTrainingResult(request, timeout=RPC_TIMEOUT)
        self._log(f"Result sent to the coordinator: job {task.job_id}, round {task.round}, "
                  f"w_local = {format_values(result)}")
        self._log(f"Coordinator's response: accepted = {str(response.accepted).lower()}, "
                  f"message = \"{response.message}\"")

    def _process(self, task):
        """Runs a received task: TRAIN → train() then send_result()."""
        weights = [param.value for param in task.global_model.params]
        self._log(f"Task received from the coordinator: job {task.job_id}, round {task.round}, "
                  f"w = {format_values(weights)}, learningRate = {round(task.learning_rate, 6)}")
        if task.type != pb.TASK_TYPE_TRAIN:
            self._log(f"Unknown task type ({task.type}): task ignored.")
            return
        self.current_task = task
        try:
            result = self.train(task)
            self.send_result(result)
        except grpc.RpcError as error:
            self._log(f"Failed to send the result ({error.code().name}: {error.details()}): "
                      "the coordinator did not receive this result.")
        finally:
            self.current_task = None

    def _show_once(self, state, message):
        """Displays the message only if the state has changed since the last state message."""
        if state != self._last_state:
            self._last_state = state
            self._log(message)

    def _log(self, message):
        log(self.node_id, message)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description="Participant Service: gRPC client of the coordinator, which keeps its data locally.")
    parser.add_argument("--id", type=int, required=True,
                        help="identifier of the participant (the same as the one registered with the CLI)")
    parser.add_argument("--data", type=float, nargs="+", required=True,
                        help="local data, a list of numbers (e.g. --data 8 10 12); never sent")
    parser.add_argument("--coordinator", default=DEFAULT_COORDINATOR,
                        help=f"address of the coordinator (default: {DEFAULT_COORDINATOR})")
    parser.add_argument("--poll-interval", type=float, default=DEFAULT_POLL_INTERVAL,
                        help=f"seconds between two calls to GetTrainingTask (default: {DEFAULT_POLL_INTERVAL})")
    args = parser.parse_args(argv)
    if not args.poll_interval > 0:
        parser.error("--poll-interval must be strictly positive")
    if not all(math.isfinite(value) for value in args.data):
        parser.error("--data must contain finite numbers")
    return args


def main(argv=None):
    args = parse_args(argv)
    # Ctrl+C (SIGINT) raises KeyboardInterrupt, even if the process was started in the background
    # (in that case, the shell makes it ignore SIGINT by default).
    signal.signal(signal.SIGINT, signal.default_int_handler)

    log(args.id, f"Participant Service started (PID {os.getpid()}).")
    log(args.id, f"Coordinator: {args.coordinator}, calling GetTrainingTask "
                 f"every {args.poll_interval} s.")
    channel = grpc.insecure_channel(args.coordinator)
    node = Node(args.id, args.data, pb_grpc.CoordinatorServiceStub(channel), args.poll_interval)
    try:
        node.run()
    except KeyboardInterrupt:
        log(args.id, "Shutdown requested (Ctrl+C): stopping the participant.")
    finally:
        channel.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
