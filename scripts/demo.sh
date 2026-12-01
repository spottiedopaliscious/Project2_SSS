#!/usr/bin/env bash
# Final demo of the assignment in a single terminal (fallback for the presentation).
#
# Starts in the background the coordinator (mean strategy) and participants 1 [8, 10, 12]
# and 2 [28, 30, 32], then goes through the 9 steps of the assignment's demo with the CLI.
# Expected result: (10 + 30) / 2 = 20.
#
# Usage, from any folder:
#   scripts/demo.sh [--port 50051] [--pause]
#
# Exit codes: 0 = demo succeeded; 1 = failure; 2 = invalid option.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

usage() {
    cat <<'EOF'
Usage: scripts/demo.sh [--port 50051] [--pause]
  --port N   port of the coordinator started by the script (50051 by default)
  --pause    wait for the Enter key between two steps (live presentation)
EOF
}

PAUSE=0
while [ $# -gt 0 ]; do
    case "$1" in
        --port) [ $# -ge 2 ] || usage_error "--port expects a port number"; set_port "$2"; shift 2 ;;
        --port=*) set_port "${1#--port=}"; shift ;;
        --pause) PAUSE=1; shift ;;
        -h | --help) usage; exit 0 ;;
        *) usage_error "unknown option: $1" ;;
    esac
done

# Option shown in the commands displayed on screen (nothing for the default port).
SHOWN_OPT=""
[ "$PORT" = "$DEFAULT_PORT" ] || SHOWN_OPT=" --coordinator $ADDR"

# step NUMBER TITLE: title of a step (and a pause before it, with --pause).
step() {
    if [ "$PAUSE" = 1 ] && [ "$1" -gt 1 ]; then
        printf '\n[Enter] to go to step %s/9... ' "$1"
        read -r _ || true
    fi
    echo
    echo "=================================================================="
    echo "Step $1/9: $2"
    echo "=================================================================="
}

# cli_step ARGUMENTS...: displays the CLI command, runs it and displays its output (in CLI_OUT).
cli_step() {
    echo
    echo "\$ python cli/fl_cli.py $*$SHOWN_OPT"
    CLI_OUT="$("$PY" cli/fl_cli.py --coordinator "$ADDR" "$@" 2>&1)"
    CLI_CODE=$?
    printf '%s\n' "$CLI_OUT"
    return "$CLI_CODE"
}

# fail_demo MESSAGE: the demo failed (the processes are stopped by stop_all, on exit).
fail_demo() {
    echo
    echo "DEMO FAILED: $1"
    echo "Logs to read: $LOG_DIR"
    exit 1
}

check_prerequisites
check_port_free

LOG_DIR="$(make_log_dir demo)" || exit 1
COORD_LOG="$LOG_DIR/coordinator.log"
P1_LOG="$LOG_DIR/participant1.log"
P2_LOG="$LOG_DIR/participant2.log"

echo "Final demo: mini federated learning framework (gRPC)"
echo "Coordinator port: $PORT"
echo "Process logs    : $LOG_DIR"

# ----------------------------------------------------------------------------
step 1 "Start the coordinator"
echo
echo "\$ java -jar $JAR --port $PORT --strategy mean"
start_process "coordinator" TERM "$COORD_LOG" java -jar "$JAR" --port "$PORT" --strategy mean
COORD_PID=$LAST_PID
echo "Coordinator started in the background: PID $COORD_PID, log $COORD_LOG"
echo "Waiting for its answer (python cli/fl_cli.py list, 15 s at most)..."
wait_coordinator "$COORD_PID" "$COORD_LOG" 15
case $? in
    0) ;;
    2) cat "$COORD_LOG"; fail_demo "the coordinator stopped while starting (see its log above)." ;;
    *) fail_demo "the coordinator does not answer after 15 s." ;;
esac
echo "The coordinator answers. Its log:"
show_lines "$COORD_LOG" "Coordinator Service started|listening on port"

# ----------------------------------------------------------------------------
step 2 "Start two independent participants"
echo
echo "\$ python -u participant/participant.py --id 1 --data 8 10 12$SHOWN_OPT"
start_process "participant 1" INT "$P1_LOG" \
    "$PY" -u participant/participant.py --id 1 --data 8 10 12 --coordinator "$ADDR"
P1_PID=$LAST_PID
echo "Participant 1 started in the background: PID $P1_PID, log $P1_LOG"
echo
echo "\$ python -u participant/participant.py --id 2 --data 28 30 32$SHOWN_OPT"
start_process "participant 2" INT "$P2_LOG" \
    "$PY" -u participant/participant.py --id 2 --data 28 30 32 --coordinator "$ADDR"
P2_PID=$LAST_PID
echo "Participant 2 started in the background: PID $P2_PID, log $P2_LOG"

wait_for_text "$P1_LOG" "NOT_REGISTERED" 10 || fail_demo "participant 1 does not contact the coordinator."
wait_for_text "$P2_LOG" "NOT_REGISTERED" 10 || fail_demo "participant 2 does not contact the coordinator."
echo
echo "Log of participant 1 (its data is only displayed in its own terminal):"
show_lines "$P1_LOG" "."
echo "Log of participant 2:"
show_lines "$P2_LOG" "."
echo
echo "Three independent processes, one PID each, which only communicate through gRPC ($ADDR):"
# Real list of the processes (ps), with only the program name instead of its full path.
ps -o pid,command -p "$COORD_PID,$P1_PID,$P2_PID" \
    | awk 'NR == 1 { print; next } { pid = $1; n = split($2, part, "/"); $1 = ""; $2 = part[n]; printf "%5s%s\n", pid, $0 }' \
    | sed 's/^/    /'

# ----------------------------------------------------------------------------
step 3 "Register both participants using the CLI"
cli_step register --id 1 --name A || fail_demo "the registration of participant 1 failed."
cli_step register --id 2 --name B || fail_demo "the registration of participant 2 failed."
cli_step list || fail_demo "the list of participants could not be read."
wait_for_text "$P1_LOG" "NO_TASK" 5
wait_for_text "$P2_LOG" "NO_TASK" 5
echo
echo "Log of the coordinator (id and name only, never data):"
show_lines "$COORD_LOG" "registered\."
echo "Logs of the participants (response NO_TASK: registered, waiting for a task):"
show_lines "$P1_LOG" "NO_TASK"
show_lines "$P2_LOG" "NO_TASK"

# ----------------------------------------------------------------------------
step 4 "Create a Federated Learning experiment"
cli_step create-job --rounds 1 --learning-rate 1.0 || fail_demo "the creation of the job failed."
JOB="$(printf '%s\n' "$CLI_OUT" | sed -n 's/.*job_id = \([0-9][0-9]*\).*/\1/p')"
[ -n "$JOB" ] || fail_demo "job number not found in the create-job response."
echo
echo "Log of the coordinator:"
show_lines "$COORD_LOG" "Job $JOB created"

# ----------------------------------------------------------------------------
step 5 "Start the experiment"
cli_step start --job "$JOB" || fail_demo "the start of job $JOB failed."
echo
echo "Log of the coordinator:"
show_lines "$COORD_LOG" "Job $JOB started"
echo
echo "Waiting for the end of job $JOB (60 s at most)..."
if wait_for_text "$COORD_LOG" "Job $JOB finished" 60; then
    echo "Job $JOB is finished."
elif grep -qF "Job $JOB failed" "$COORD_LOG"; then
    echo "Job $JOB failed (see step 9)."
else
    echo "Job $JOB is not finished after 60 s (see step 9)."
fi

# ----------------------------------------------------------------------------
step 6 "Show how the coordinator sends training requests using gRPC"
echo
echo "The task leaves the coordinator: it puts it in the queue of each participant,"
echo "then hands it over in the response to GetTrainingTask (the participants are gRPC clients)."
echo
echo "Log of the coordinator:"
show_lines "$COORD_LOG" "(put in the queue|handed over .*via GetTrainingTask).* job $JOB, "
echo "Logs of the participants:"
show_lines "$P1_LOG" "Task received from the coordinator: job $JOB,"
show_lines "$P2_LOG" "Task received from the coordinator: job $JOB,"

# ----------------------------------------------------------------------------
step 7 "Show how participants return their local model updates"
echo
echo "Each participant trains the model on its data, which stays with it, and sends back"
echo "only its local model (w_local) with SubmitTrainingResult."
echo
echo "Logs of the participants:"
show_lines "$P1_LOG" "Local training|Result sent to the coordinator: job $JOB,|Coordinator's response"
show_lines "$P2_LOG" "Local training|Result sent to the coordinator: job $JOB,|Coordinator's response"
echo "Log of the coordinator:"
show_lines "$COORD_LOG" "Result received .*job $JOB,"

# ----------------------------------------------------------------------------
step 8 "Show how the coordinator aggregates the updates"
echo
echo "The last result received triggers the aggregation (MeanStrategy): (10 + 30) / 2 = 20."
echo
echo "Log of the coordinator:"
show_lines "$COORD_LOG" "Aggregation .*of job $JOB:|Job $JOB finished"

# ----------------------------------------------------------------------------
step 9 "Display the final experiment results"
cli_step status --job "$JOB"
if [ "$CLI_CODE" -eq 0 ] && printf '%s\n' "$CLI_OUT" | grep -qxF "Final result: w0 = 20.0"; then
    echo
    echo "******************************"
    echo "*      DEMO SUCCEEDED        *"
    echo "******************************"
    stop_all
    echo
    echo "Logs kept in: $LOG_DIR"
    exit 0
fi
fail_demo "the expected final result is \"w0 = 20.0\" (see the status output above)."
