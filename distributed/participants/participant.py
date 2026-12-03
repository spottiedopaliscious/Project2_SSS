"""Python participant process that owns its local samples and receives streamed tasks."""

import argparse
from math import isfinite
import os
from statistics import mean
import sys
import time

import grpc

import federated_learning_pb2 as messages
from federated_learning_pb2_grpc import CoordinatorServiceStub


TRANSIENT_CODES = {grpc.StatusCode.UNAVAILABLE, grpc.StatusCode.DEADLINE_EXCEEDED}
RECONNECT_CODES = TRANSIENT_CODES | {grpc.StatusCode.NOT_FOUND, grpc.StatusCode.CANCELLED}
RETRY_DELAY = 0.5
RPC_TIMEOUT = 5


def result_for(task: messages.TrainingTask, participant_id: str, local_mean: float) -> messages.TrainingResult:
    if task.participant_id != participant_id or not task.job_id or task.round_number < 1:
        raise ValueError("The task must identify this participant, a job, and a positive round.")
    if not task.HasField("starting_parameter") or not isfinite(task.starting_parameter):
        raise ValueError("The task must carry a finite starting parameter.")
    if not 0 < task.step_size <= 1:
        raise ValueError("The task step size must be in (0, 1].")

    parameter = (1 - task.step_size) * task.starting_parameter + task.step_size * local_mean
    if not isfinite(parameter):
        raise ValueError("The local model value must be finite.")
    return messages.TrainingResult(
        job_id=task.job_id,
        participant_id=participant_id,
        round_number=task.round_number,
        local_parameter=parameter,
    )


def submit(stub: CoordinatorServiceStub, result: messages.TrainingResult) -> None:
    while True:
        try:
            reply = stub.SubmitTrainingResult(result, timeout=RPC_TIMEOUT)
            outcome = messages.SubmissionOutcome.Name(reply.outcome)
            print(f"{result.job_id} round {result.round_number} submission: {outcome}", flush=True)
            return
        except grpc.RpcError as error:
            if error.code() not in TRANSIENT_CODES:
                print(f"Result rejected: {error.code().name} {error.details()}", file=sys.stderr, flush=True)
                return
            print(f"Retrying the same result after {error.code().name}.", file=sys.stderr, flush=True)
            time.sleep(RETRY_DELAY)


def run_worker(stub: CoordinatorServiceStub, participant_id: str, local_mean: float) -> None:
    request = messages.ConnectParticipantRequest(participant_id=participant_id)
    last_error = None
    while True:
        try:
            for task in stub.ConnectParticipant(request):
                last_error = None
                result = result_for(task, participant_id, local_mean)
                print(
                    f"Received {task.job_id} round {task.round_number}, "
                    f"starting parameter {task.starting_parameter:g}; "
                    f"trained local parameter {result.local_parameter:g}.",
                    flush=True,
                )
                submit(stub, result)
        except grpc.RpcError as error:
            code = error.code()
            if code not in RECONNECT_CODES:
                raise
            if code != last_error:
                print(f"Task stream waiting: {code.name} {error.details()}", file=sys.stderr, flush=True)
                last_error = code
        time.sleep(RETRY_DELAY)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--address", default="127.0.0.1:50051")
    parser.add_argument("--id", required=True, dest="participant_id")
    parser.add_argument("--samples", nargs="+", required=True, type=float)
    args = parser.parse_args()
    if not args.participant_id or any(character.isspace() for character in args.participant_id):
        parser.error("--id must be a nonempty token")
    if not all(isfinite(sample) for sample in args.samples):
        parser.error("--samples must contain only finite numbers")

    print(f"Participant {args.participant_id} (PID {os.getpid()}) connecting to {args.address}.", flush=True)
    try:
        with grpc.insecure_channel(args.address) as channel:
            run_worker(CoordinatorServiceStub(channel), args.participant_id, mean(args.samples))
    except KeyboardInterrupt:
        return 0
    except (ValueError, grpc.RpcError) as error:
        print(f"Participant stopped: {error}", file=sys.stderr, flush=True)
        return 1


if __name__ == "__main__":
    sys.exit(main())
