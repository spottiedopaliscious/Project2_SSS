"""Management Client (CLI) of the distributed version (phase 2).

gRPC client of the coordinator, used to drive federated learning: register the
participants, list them, create and start a job, then check its status and the
global result.

One command = one RPC call, then the program ends. The only exception: watch, which
repeats GetTrainingStatus every second until the end of the job.

Run it from the root of the repository (venv activated, code generated with scripts/gen_python.sh):
    python cli/fl_cli.py register --id 1 --name A
    python cli/fl_cli.py list
    python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
    python cli/fl_cli.py start --job 1
    python cli/fl_cli.py status --job 1
    python cli/fl_cli.py watch --job 1
"""

import argparse
import sys
import time
from datetime import datetime
from pathlib import Path

# The generated gRPC code is in a single folder, generated/ (at the root of the repository),
# shared with the participants (participant/). It is added to the import path.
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
DEFAULT_LEARNING_RATE = 1.0
# Maximum duration of a gRPC call, in seconds (beyond it: DEADLINE_EXCEEDED).
RPC_TIMEOUT = 5.0
# Seconds between two calls to GetTrainingStatus (watch command).
WATCH_INTERVAL = 1.0

# Exit codes of the program. Code 2 (invalid option) is given by argparse.
EXIT_OK = 0
EXIT_RPC_ERROR = 1
EXIT_INTERRUPTED = 130  # Ctrl+C: shell convention (128 + SIGINT number)

# Limits of the int32 fields of the .proto (id, job, number of rounds).
INT32_MIN, INT32_MAX = -2**31, 2**31 - 1

# Short explanation of the gRPC error codes (section 3 of the distributed architecture).
ERROR_EXPLANATIONS = {
    grpc.StatusCode.ALREADY_EXISTS: "this item already exists",
    grpc.StatusCode.NOT_FOUND: "item not found",
    grpc.StatusCode.FAILED_PRECONDITION: "action not possible in the current state",
    grpc.StatusCode.INVALID_ARGUMENT: "parameter refused by the coordinator",
    grpc.StatusCode.UNAVAILABLE: "coordinator unavailable",
    grpc.StatusCode.DEADLINE_EXCEEDED: "no answer within the delay",
}

# Statuses after which a job no longer changes: the watch command stops.
FINAL_STATUSES = (pb.STATUS_FINISHED, pb.STATUS_FAILED)


# ---------------------------------------------------------------------------
# Display
# ---------------------------------------------------------------------------

def format_number(value):
    """Displays a number received as a 32-bit float.

    0.1 arrives as 0.10000000149...: it is rounded to 6 decimals, for display only.
    """
    return str(round(value, 6))


def format_params(model):
    """The parameters of a model, e.g. "w0 = 20.0" or "w0 = 20.0, w1 = 5.0"."""
    return ", ".join(f"{param.type} = {format_number(param.value)}" for param in model.params)


def format_model(model):
    """A model in square brackets, e.g. "[w0 = 20.0]"."""
    return f"[{format_params(model)}]"


def format_ids(ids):
    """A list of identifiers, e.g. "[1, 2]"."""
    return "[" + ", ".join(str(value) for value in ids) + "]"


def status_name(status):
    """Readable name of a status: STATUS_FINISHED → FINISHED."""
    try:
        return pb.Status.Name(status).removeprefix("STATUS_")
    except ValueError:
        return f"unknown ({status})"


def format_table(headers, rows):
    """A small text table, columns aligned to the left."""
    widths = [max(len(cell) for cell in column) for column in zip(headers, *rows)]

    def line(cells):
        return "  " + " | ".join(cell.ljust(width) for cell, width in zip(cells, widths)).rstrip()

    separator = "  " + "-+-".join("-" * width for width in widths)
    return "\n".join([line(headers), separator] + [line(row) for row in rows])


def final_lines(response):
    """Final result (FINISHED job) or failure reason (FAILED job); nothing for the other statuses."""
    if response.status == pb.STATUS_FINISHED:
        return [f"Final result: {format_params(response.global_model)}"]
    if response.status == pb.STATUS_FAILED:
        return [f"Failure reason: {response.failure_reason or 'not specified'}"]
    return []


def format_status(response):
    """Text displayed by the status command, from the GetTrainingStatus response."""
    if response.current_round > 0:
        round_text = f"{response.current_round} / {response.num_rounds}"
        results = (f"{response.results_received} / {len(response.participant_ids)} "
                   f"for round {response.current_round}")
    else:
        round_text = f"0 / {response.num_rounds} (job not started yet)"
        results = "none (job not started yet)"
    participants = (format_ids(response.participant_ids) if response.participant_ids
                    else "none (fixed when the job starts)")
    rows = [
        ("Status", status_name(response.status)),
        ("Round", round_text),
        ("learningRate", format_number(response.learning_rate)),
        ("Participants", participants),
        ("Results received", results),
        ("Global model", format_model(response.global_model)),
    ]
    width = max(len(label) for label, _ in rows)
    lines = [f"Job {response.job_id}"]
    lines += [f"  {label:<{width}} : {value}" for label, value in rows]
    lines += final_lines(response)
    return "\n".join(lines)


def summary_line(response):
    """The status of a job on a single line (watch command)."""
    status = status_name(response.status)
    if response.current_round == 0:
        return f"Job {response.job_id}: {status}, not started yet (waiting for the start command)"
    return (f"Job {response.job_id}: {status}, round {response.current_round}/{response.num_rounds}, "
            f"results received {response.results_received}/{len(response.participant_ids)}, "
            f"global model {format_model(response.global_model)}")


def error_message(error, coordinator):
    """Translates a gRPC error into an understandable message (two lines, no Python traceback)."""
    code = error.code()
    if code == grpc.StatusCode.UNAVAILABLE:
        text = (f"coordinator unreachable at address {coordinator}. "
                "Check that it is running and the value of --coordinator.")
    elif code == grpc.StatusCode.DEADLINE_EXCEEDED:
        text = f"the coordinator ({coordinator}) did not answer within {RPC_TIMEOUT:g} s."
    else:
        # The other messages come from the coordinator
        # (e.g. "No job with id 42.").
        text = error.details() or "error without a description."
    explanation = ERROR_EXPLANATIONS.get(code)
    code_text = f"gRPC code {code.name}" + (f": {explanation}" if explanation else "")
    return f"Error: {text}\n({code_text})"


# ---------------------------------------------------------------------------
# Commands: each one receives the coordinator's stub and the options read
# ---------------------------------------------------------------------------

def next_step(args, command):
    """Command suggested for the next step, with the coordinator's address if it was changed."""
    option = "" if args.coordinator == DEFAULT_COORDINATOR else f" --coordinator {args.coordinator}"
    return f"python cli/fl_cli.py {command}{option}"


def get_status(stub, job_id):
    """Call of the GetTrainingStatus RPC."""
    return stub.GetTrainingStatus(pb.GetTrainingStatusRequest(job_id=job_id), timeout=RPC_TIMEOUT)


def cmd_register(stub, args):
    """register --id N --name NAME → RegisterParticipant (id and name only, never data)."""
    request = pb.RegisterParticipantRequest(participant_id=args.id, name=args.name)
    participant = stub.RegisterParticipant(request, timeout=RPC_TIMEOUT).participant
    print(f"Participant registered: id {participant.participant_id}, name {participant.name}.")
    return EXIT_OK


def cmd_list(stub, args):
    """list → ListParticipants: id / name table."""
    participants = stub.ListParticipants(pb.ListParticipantsRequest(), timeout=RPC_TIMEOUT).participants
    if not participants:
        print("No participant registered.")
        return EXIT_OK
    print(f"{len(participants)} participant(s) registered:")
    print(format_table(["id", "name"], [[str(p.participant_id), p.name] for p in participants]))
    return EXIT_OK


def cmd_create_job(stub, args):
    """create-job --rounds N [--learning-rate X] → CreateJob; displays the job_id."""
    request = pb.CreateJobRequest(num_rounds=args.rounds, learning_rate=args.learning_rate)
    job_id = stub.CreateJob(request, timeout=RPC_TIMEOUT).job_id
    print(f"Job created: job_id = {job_id} ({request.num_rounds} round(s), "
          f"learningRate = {format_number(request.learning_rate)}, status PENDING).")
    print(f"To start it: {next_step(args, f'start --job {job_id}')}")
    return EXIT_OK


def cmd_start(stub, args):
    """start --job N → StartTraining: status and participants of the job."""
    response = stub.StartTraining(pb.StartTrainingRequest(job_id=args.job), timeout=RPC_TIMEOUT)
    print(f"Job {response.job_id} started: status {status_name(response.status)}, "
          f"{len(response.participant_ids)} participant(s): {format_ids(response.participant_ids)}.")
    print(f"To follow the job: {next_step(args, f'watch --job {response.job_id}')}")
    return EXIT_OK


def cmd_status(stub, args):
    """status --job N → GetTrainingStatus: full status, final result or failure reason."""
    print(format_status(get_status(stub, args.job)))
    return EXIT_OK


def cmd_watch(stub, args):
    """watch --job N → GetTrainingStatus every second, one line at each change,
    until FINISHED or FAILED."""
    print(f"Following job {args.job}: GetTrainingStatus every {WATCH_INTERVAL:g} s, "
          "one line at each change (Ctrl+C to stop).", flush=True)
    last_line = None
    while True:
        response = get_status(stub, args.job)
        line = summary_line(response)
        if line != last_line:
            print(f"[{datetime.now():%H:%M:%S}] {line}", flush=True)
            last_line = line
        if response.status in FINAL_STATUSES:
            for final in final_lines(response):
                print(final)
            return EXIT_OK
        time.sleep(WATCH_INTERVAL)


# ---------------------------------------------------------------------------
# Options and main program
# ---------------------------------------------------------------------------

def int32(text):
    """argparse type: an integer that fits in an int32 field of the .proto."""
    try:
        value = int(text)
    except ValueError:
        raise argparse.ArgumentTypeError(f"\"{text}\" is not an integer") from None
    if not INT32_MIN <= value <= INT32_MAX:
        raise argparse.ArgumentTypeError(
            f"{value} is out of range (integer between {INT32_MIN} and {INT32_MAX} expected)")
    return value


def number(text):
    """argparse type: a number (e.g. 0.5)."""
    try:
        return float(text)
    except ValueError:
        raise argparse.ArgumentTypeError(f"\"{text}\" is not a number") from None


def build_parser():
    coordinator_help = f"address of the coordinator (default: {DEFAULT_COORDINATOR})"
    # --coordinator is accepted before or after the command name. After the command, it has no
    # default value (SUPPRESS): otherwise, it would erase the value given before the command.
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--coordinator", default=argparse.SUPPRESS, help=coordinator_help)

    parser = argparse.ArgumentParser(
        prog="fl_cli.py",
        description="Management Client: gRPC client of the coordinator, to drive federated "
                    "learning. One command = one RPC call.")
    parser.add_argument("--coordinator", default=DEFAULT_COORDINATOR, help=coordinator_help)
    commands = parser.add_subparsers(dest="command", required=True, metavar="command",
                                     title="commands")

    register = commands.add_parser("register", parents=[common],
                                   help="register a participant (RegisterParticipant)")
    register.add_argument("--id", type=int32, required=True,
                          help="identifier of the participant (the same as the participant's --id option)")
    register.add_argument("--name", required=True, help="name of the participant, e.g. A")
    register.set_defaults(handler=cmd_register)

    listing = commands.add_parser("list", parents=[common],
                                  help="list the registered participants (ListParticipants)")
    listing.set_defaults(handler=cmd_list)

    create = commands.add_parser("create-job", parents=[common],
                                 help="create a job, which stays PENDING until start (CreateJob)")
    create.add_argument("--rounds", type=int32, required=True, help="number of rounds (at least 1)")
    create.add_argument("--learning-rate", type=number, default=DEFAULT_LEARNING_RATE,
                        help=f"learning rate, strictly positive (default: {DEFAULT_LEARNING_RATE})")
    create.set_defaults(handler=cmd_create_job)

    start = commands.add_parser("start", parents=[common], help="start a job (StartTraining)")
    start.add_argument("--job", type=int32, required=True, help="identifier of the job (given by create-job)")
    start.set_defaults(handler=cmd_start)

    status = commands.add_parser("status", parents=[common],
                                 help="status and result of a job (GetTrainingStatus)")
    status.add_argument("--job", type=int32, required=True, help="identifier of the job")
    status.set_defaults(handler=cmd_status)

    watch = commands.add_parser("watch", parents=[common],
                                help="follow a job every second until FINISHED or FAILED "
                                     "(repeated GetTrainingStatus)")
    watch.add_argument("--job", type=int32, required=True, help="identifier of the job")
    watch.set_defaults(handler=cmd_watch)
    return parser


def parse_args(argv=None):
    return build_parser().parse_args(argv)


def main(argv=None, stub=None):
    """Reads the options, runs the command and returns the exit code.

    stub: fake stub of the coordinator, for the tests; otherwise, a real gRPC channel to --coordinator.
    """
    args = parse_args(argv)
    channel = None
    try:
        if stub is None:
            channel = grpc.insecure_channel(args.coordinator)
            stub = pb_grpc.CoordinatorServiceStub(channel)
        return args.handler(stub, args)
    except grpc.RpcError as error:
        print(error_message(error, args.coordinator), file=sys.stderr)
        return EXIT_RPC_ERROR
    except KeyboardInterrupt:
        print("Interrupted (Ctrl+C).", file=sys.stderr)
        return EXIT_INTERRUPTED
    finally:
        if channel is not None:
            channel.close()


if __name__ == "__main__":
    sys.exit(main())
