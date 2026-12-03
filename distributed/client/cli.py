"""Management CLI for the Java federated learning coordinator."""

import argparse
import sys

import grpc

import federated_learning_pb2 as messages
from federated_learning_pb2_grpc import CoordinatorServiceStub


RPC_TIMEOUT = 5
STRATEGIES = {
    "mean": messages.AGGREGATION_STRATEGY_MEAN,
    "median": messages.AGGREGATION_STRATEGY_MEDIAN,
    "min": messages.AGGREGATION_STRATEGY_MIN,
    "max": messages.AGGREGATION_STRATEGY_MAX,
}


def parse_arguments() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--address", default="127.0.0.1:50051")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("register", help="register a worker's configured ID").add_argument("participant_id")
    commands.add_parser("list", help="list registered participants and open task streams")
    create = commands.add_parser("create", help="create a job and print its ID")
    create.add_argument("--rounds", type=int, default=1)
    create.add_argument("--initial", type=float, default=0.0)
    create.add_argument("--step-size", type=float, default=1.0)
    create.add_argument("--strategy", choices=STRATEGIES, default="mean")
    commands.add_parser("start", help="start a previously created job").add_argument("job_id")
    commands.add_parser("status", help="inspect a job").add_argument("job_id")
    args = parser.parse_args()
    if args.command == "create" and not 1 <= args.rounds <= 2_147_483_647:
        parser.error("--rounds must be between 1 and 2147483647")
    return args


def print_status(status: messages.JobStatus) -> None:
    state = messages.JobState.Name(status.state).removeprefix("JOB_STATE_")
    strategy = messages.AggregationStrategy.Name(status.config.aggregation_strategy)
    print(f"Job ID: {status.job_id}")
    print(f"State: {state}")
    print(f"Strategy: {strategy.removeprefix('AGGREGATION_STRATEGY_')}")
    print(f"Round: {status.current_round}/{status.config.num_rounds}")
    print(f"Contributions: {status.received_contributions}/{len(status.selected_participant_ids)}")
    if status.HasField("global_parameter"):
        print(f"Global parameter: {status.global_parameter:g}")


def run(stub: CoordinatorServiceStub, args: argparse.Namespace) -> None:
    match args.command:
        case "register":
            participant = stub.RegisterParticipant(
                messages.RegisterParticipantRequest(participant_id=args.participant_id),
                timeout=RPC_TIMEOUT,
            )
            print(f"Registered {participant.participant_id}.")
        case "list":
            roster = stub.ListParticipants(messages.ListParticipantsRequest(), timeout=RPC_TIMEOUT)
            if not roster.participants:
                print("No participants registered.")
            for participant in roster.participants:
                link = "connected" if participant.connected else "waiting for stream"
                print(f"{participant.participant_id}: {link}")
        case "create":
            configuration = messages.TrainingConfig(
                num_rounds=args.rounds,
                initial_parameter=args.initial,
                step_size=args.step_size,
                aggregation_strategy=STRATEGIES[args.strategy],
            )
            print_status(stub.CreateJob(
                messages.CreateJobRequest(config=configuration), timeout=RPC_TIMEOUT
            ))
        case "start":
            print_status(stub.StartTraining(
                messages.StartTrainingRequest(job_id=args.job_id), timeout=RPC_TIMEOUT
            ))
        case "status":
            print_status(stub.GetTrainingStatus(
                messages.GetTrainingStatusRequest(job_id=args.job_id), timeout=RPC_TIMEOUT
            ))


def main() -> int:
    args = parse_arguments()
    try:
        with grpc.insecure_channel(args.address) as channel:
            run(CoordinatorServiceStub(channel), args)
    except grpc.RpcError as error:
        print(f"{error.code().name}: {error.details()}", file=sys.stderr)
        if args.command == "create" and error.code() in {
            grpc.StatusCode.UNAVAILABLE, grpc.StatusCode.DEADLINE_EXCEEDED
        }:
            print("Job creation may already have succeeded. Check the coordinator before retrying.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
