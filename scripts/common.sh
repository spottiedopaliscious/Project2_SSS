# Functions shared by demo.sh, integration_test.sh and test_all.sh.
# This file is not a program: each script loads it with "source".
#
# Compatible with the bash 3.2 of macOS and with Linux: no associative arrays,
# no "wait -n", no "${var,,}", no timeout or setsid commands.
#
# When it loads this file, a script:
#   - moves to the root of the repository (the paths are then relative to this root);
#   - sets up the automatic stop of the processes it starts (at the end and on Ctrl+C).

# Root of the repository: the parent folder of scripts/, whatever the current folder.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 1

DEFAULT_PORT=50051
PORT="$DEFAULT_PORT"
ADDR="localhost:$PORT"
PY=".venv/bin/python"
JAR="coordinator/target/coordinator.jar"

# Processes started by the script: three indexed arrays, read in parallel
# (PID, stop signal, displayed name).
STARTED_PIDS=()
STARTED_SIGNALS=()
STARTED_NAMES=()
CLEANUP_DONE=0

# ---------------------------------------------------------------------------
# Options
# ---------------------------------------------------------------------------

# set_port VALUE: checks the port number (1 to 65535) and updates PORT and ADDR.
set_port() {
    case "$1" in
        '' | *[!0-9]*) usage_error "invalid port: \"$1\" (integer between 1 and 65535 expected)" ;;
    esac
    if [ "${#1}" -gt 5 ] || [ "$1" -lt 1 ] || [ "$1" -gt 65535 ]; then
        usage_error "invalid port: \"$1\" (integer between 1 and 65535 expected)"
    fi
    PORT="$1"
    ADDR="localhost:$PORT"
}

# usage_error MESSAGE: invalid option → message, help of the script (usage function), code 2.
usage_error() {
    echo "Error: $1" >&2
    usage >&2
    exit 2
}

# ---------------------------------------------------------------------------
# Checks before starting anything
# ---------------------------------------------------------------------------

# check_prerequisites: coordinator jar, venv and generated Python code; otherwise, points to setup.sh.
check_prerequisites() {
    local missing=""
    command -v java > /dev/null 2>&1 || missing="${missing}  - the java command
"
    [ -f "$JAR" ] || missing="${missing}  - $JAR (the compiled coordinator)
"
    [ -x "$PY" ] || missing="${missing}  - .venv (the project's Python environment)
"
    if [ ! -f generated/federated_pb2.py ] || [ ! -f generated/federated_pb2_grpc.py ]; then
        missing="${missing}  - generated/ (the Python gRPC code)
"
    fi
    if [ -n "$missing" ]; then
        printf 'Error: missing:\n%s' "$missing" >&2
        echo "Run first: scripts/setup.sh" >&2
        exit 1
    fi
    # Simple warning: a jar or generated code older than the sources.
    if [ -n "$(find coordinator/src/main proto \( -name '*.java' -o -name '*.proto' \) -newer "$JAR" 2>/dev/null)" ]; then
        echo "Warning: $JAR is older than the coordinator's code or than proto/federated.proto; run scripts/setup.sh again to rebuild it." >&2
    fi
    if [ -n "$(find proto -name '*.proto' -newer generated/federated_pb2.py 2>/dev/null)" ]; then
        echo "Warning: generated/ is older than proto/federated.proto; run scripts/setup.sh again." >&2
    fi
}

# port_in_use PORT: code 0 if the port is already taken (a server answers on it, or it cannot be reserved).
port_in_use() {
    "$PY" - "$1" <<'EOF'
import socket
import sys

port = int(sys.argv[1])
# Does a server already answer on this port (IPv4 or IPv6)?
try:
    socket.create_connection(("localhost", port), timeout=1).close()
    sys.exit(0)
except OSError:
    pass
# Can the port be reserved? With SO_REUSEADDR, like the gRPC server: an old
# connection that is closing (TIME_WAIT) does not count as "taken".
sock = socket.socket()
sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
try:
    sock.bind(("", port))
except OSError:
    sys.exit(0)
finally:
    sock.close()
sys.exit(1)
EOF
}

# check_port_free: stops (code 1), without starting anything, if the port is already in use.
check_port_free() {
    if port_in_use "$PORT"; then
        echo "Error: port $PORT is already in use (maybe by a coordinator that is already running)." >&2
        echo "The script stops without starting anything: it never uses a coordinator it did not start itself." >&2
        echo "See who uses it: lsof -nP -iTCP:$PORT -sTCP:LISTEN" >&2
        echo "Or choose another port, for example: --port $((PORT < 65535 ? PORT + 1 : PORT - 1))" >&2
        exit 1
    fi
}

# make_log_dir NAME: creates a temporary folder for the logs and displays its path.
make_log_dir() {
    local base="${TMPDIR:-/tmp}"
    mktemp -d "${base%/}/miniflower-$1.XXXXXX"
}

# ---------------------------------------------------------------------------
# Starting and stopping the processes
# ---------------------------------------------------------------------------

# start_process NAME SIGNAL LOG_FILE COMMAND...: starts the command in the background,
# with its output in the log file. The PID is in LAST_PID, its number in LAST_INDEX.
start_process() {
    local name="$1" signal="$2" log="$3"
    shift 3
    "$@" < /dev/null > "$log" 2>&1 &
    LAST_PID=$!
    LAST_INDEX=${#STARTED_PIDS[@]}
    STARTED_PIDS+=("$LAST_PID")
    STARTED_SIGNALS+=("$signal")
    STARTED_NAMES+=("$name")
}

# stop_process NUMBER [INDENT]: stops a process started by start_process with its signal
# (INT for a participant, TERM for the coordinator), then kill -KILL after 5 s.
# INDENT: start of the displayed lines (two spaces by default).
stop_process() {
    local pid="${STARTED_PIDS[$1]}" signal="${STARTED_SIGNALS[$1]}" name="${STARTED_NAMES[$1]}" i
    local prefix="${2:-  }"
    if ! kill -0 "$pid" 2>/dev/null; then
        wait "$pid" 2>/dev/null
        echo "$prefix$name (PID $pid): already stopped."
        return 0
    fi
    kill "-$signal" "$pid" 2>/dev/null
    for ((i = 0; i < 25; i++)); do
        kill -0 "$pid" 2>/dev/null || break
        sleep 0.2
    done
    if kill -0 "$pid" 2>/dev/null; then
        kill -KILL "$pid" 2>/dev/null
        echo "$prefix$name (PID $pid): still there after 5 s, forced stop (kill -KILL)."
    else
        echo "$prefix$name (PID $pid): stopped (kill -$signal)."
    fi
    wait "$pid" 2>/dev/null
    return 0
}

# stop_all: stops all the processes started by this script, and only those,
# in the reverse order of their start (participants first, coordinator last).
stop_all() {
    local i n=${#STARTED_PIDS[@]}
    [ "$CLEANUP_DONE" = 1 ] && return 0
    CLEANUP_DONE=1
    [ "$n" -eq 0 ] && return 0
    echo
    echo "Stopping the processes started by this script:"
    for ((i = n - 1; i >= 0; i--)); do
        stop_process "$i"
    done
}

on_interrupt() {
    echo
    echo "Interrupted (Ctrl+C)."
    exit 130
}

trap stop_all EXIT
trap on_interrupt INT
trap 'exit 143' TERM

# ---------------------------------------------------------------------------
# Waits (all with a limit)
# ---------------------------------------------------------------------------

# wait_for_text FILE TEXT SECONDS: waits until a line of the file contains TEXT.
wait_for_text() {
    local file="$1" text="$2" tries=$(($3 * 5)) i
    for ((i = 0; i < tries; i++)); do
        grep -qF -- "$text" "$file" 2>/dev/null && return 0
        sleep 0.2
    done
    return 1
}

# wait_coordinator PID LOG_FILE SECONDS: waits until the coordinator started by this script
# answers "cli list". Codes: 0 ready, 1 delay exceeded, 2 process stopped.
wait_coordinator() {
    local pid="$1" log="$2" deadline=$((SECONDS + $3))
    while [ "$SECONDS" -lt "$deadline" ]; do
        kill -0 "$pid" 2>/dev/null || return 2
        if "$PY" cli/fl_cli.py --coordinator "$ADDR" list > /dev/null 2>&1 \
            && grep -qF "listening on port $PORT" "$log"; then
            return 0
        fi
        sleep 0.5
    done
    return 1
}

# ---------------------------------------------------------------------------
# Display
# ---------------------------------------------------------------------------

# show_lines FILE PATTERN: displays, indented, the lines of the file that match the pattern (grep -E).
show_lines() {
    local lines
    lines="$(grep -E -- "$2" "$1" 2>/dev/null)"
    if [ -n "$lines" ]; then
        printf '%s\n' "$lines" | sed 's/^/    /'
    else
        echo "    (no line found in $1)"
    fi
}
