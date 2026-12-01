#!/usr/bin/env bash
# Automatic integration test of the distributed version (without pauses).
#
# Starts a coordinator (--round-timeout 5) and participants 1 [8, 10, 12] and 2 [28, 30, 32],
# registers them with the CLI, then plays 5 scenarios, each one displayed OK or FAILED:
#   a. job 1: 1 round, learningRate 1.0 → FINISHED, final result 20.0
#   b. job 2: 3 rounds, learningRate 0.5 → FINISHED, final result 17.5
#   c. CLI errors: ALREADY_EXISTS, NOT_FOUND, FAILED_PRECONDITION (exit code 1)
#   d. privacy: the coordinator's log never contains the local data
#   e. failure: participant 2 stopped, new job → FAILED in less than 15 s, reason "no answer from: [2]"
#
# Usage, from any folder:
#   scripts/integration_test.sh [--port 50051]
#
# Exit codes: 0 = 5/5 scenarios passed; 1 = at least one failure; 2 = invalid option.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

usage() {
    cat <<'EOF'
Usage: scripts/integration_test.sh [--port 50051]
  --port N   port of the coordinator started by the test (50051 by default)
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --port) [ $# -ge 2 ] || usage_error "--port expects a port number"; set_port "$2"; shift 2 ;;
        --port=*) set_port "${1#--port=}"; shift ;;
        -h | --help) usage; exit 0 ;;
        *) usage_error "unknown option: $1" ;;
    esac
done

ROUND_TIMEOUT=5

# abort MESSAGE: the test cannot go on (start-up problem).
abort() {
    echo "FAILED: $1" >&2
    echo "Logs to read: $LOG_DIR" >&2
    exit 1
}

# cli_run ARGUMENTS...: runs the CLI; output in CLI_OUT, exit code in CLI_CODE.
# Each call is also written to cli.log.
cli_run() {
    CLI_OUT="$("$PY" cli/fl_cli.py --coordinator "$ADDR" "$@" 2>&1)"
    CLI_CODE=$?
    {
        echo "\$ python cli/fl_cli.py $* --coordinator $ADDR   (exit code: $CLI_CODE)"
        printf '%s\n\n' "$CLI_OUT"
    } >> "$CLI_LOG"
}

# field TEXT_BEFORE: the value of a CLI_OUT line that starts with TEXT_BEFORE (e.g. "Final result").
field() {
    printf '%s\n' "$CLI_OUT" | sed -n "s/^$1 *: //p"
}

# wait_job_end JOB SECONDS: calls status every 1 s until FINISHED or FAILED.
# JOB_STATUS = last status read; code 1 if the delay is exceeded.
wait_job_end() {
    local job="$1" deadline=$((SECONDS + $2))
    while :; do
        CLI_OUT="$("$PY" cli/fl_cli.py --coordinator "$ADDR" status --job "$job" 2>&1)"
        JOB_STATUS="$(field "  Status")"
        case "$JOB_STATUS" in
            FINISHED | FAILED) break ;;
        esac
        [ "$SECONDS" -ge "$deadline" ] && break
        sleep 1
    done
    printf '$ python cli/fl_cli.py status --job %s (last call)\n%s\n\n' "$job" "$CLI_OUT" >> "$CLI_LOG"
    case "$JOB_STATUS" in
        FINISHED | FAILED) return 0 ;;
    esac
    return 1
}

# create_and_start ROUNDS LEARNING_RATE: creates and starts a job; its number is in JOB.
create_and_start() {
    JOB=""
    cli_run create-job --rounds "$1" --learning-rate "$2"
    JOB="$(printf '%s\n' "$CLI_OUT" | sed -n 's/.*job_id = \([0-9][0-9]*\).*/\1/p')"
    if [ "$CLI_CODE" -ne 0 ] || [ -z "$JOB" ]; then
        echo "    create-job failed: $CLI_OUT"
        return 1
    fi
    cli_run start --job "$JOB"
    if [ "$CLI_CODE" -ne 0 ]; then
        echo "    start --job $JOB failed: $CLI_OUT"
        return 1
    fi
    echo "    job $JOB created and started ($1 round(s), learningRate $2)"
}

# ---------------------------------------------------------------------------
# Scenarios: each one returns 0 (OK) or 1 (FAILED)
# ---------------------------------------------------------------------------

# scenario_job ROUNDS LEARNING_RATE EXPECTED_RESULT
scenario_job() {
    local final
    create_and_start "$1" "$2" || return 1
    if ! wait_job_end "$JOB" 60; then
        echo "    job $JOB is not finished after 60 s (status: ${JOB_STATUS:-unknown})"
        return 1
    fi
    final="$(field "Final result")"
    echo "    status: $JOB_STATUS, final result: ${final:-none} (expected: w0 = $3)"
    [ "$JOB_STATUS" = FINISHED ] && [ "$final" = "w0 = $3" ]
}

# expect_error GRPC_CODE ARGUMENTS...: the command must end with exit code 1 and this gRPC code.
expect_error() {
    local expected="$1"
    shift
    cli_run "$@"
    if [ "$CLI_CODE" -eq 1 ] && printf '%s\n' "$CLI_OUT" | grep -qF "gRPC code $expected"; then
        echo "    OK      $* → exit code 1, $expected"
        return 0
    fi
    echo "    FAILED  $* → exit code $CLI_CODE (expected: 1, $expected)"
    printf '%s\n' "$CLI_OUT" | sed 's/^/            /'
    return 1
}

scenario_errors() {
    local result=0
    expect_error ALREADY_EXISTS register --id 1 --name A || result=1
    expect_error NOT_FOUND status --job 99 || result=1
    expect_error FAILED_PRECONDITION start --job 1 || result=1
    return "$result"
}

scenario_privacy() {
    local result=0 text
    for text in "8.0, 10.0, 12.0" "28.0, 30.0, 32.0" "Local data"; do
        if grep -qF -- "$text" "$COORD_LOG"; then
            echo "    FAILED  \"$text\" found in the coordinator's log"
            result=1
        else
            echo "    OK      \"$text\" absent from the coordinator's log"
        fi
    done
    # Check of the test itself: these texts do exist, but only on the participants' side.
    if grep -qF "Local data (kept in this process, never sent): [8.0, 10.0, 12.0]" "$P1_LOG" \
        && grep -qF "Local data (kept in this process, never sent): [28.0, 30.0, 32.0]" "$P2_LOG"; then
        echo "    OK      the local data only appears in the log of its participant"
    else
        echo "    FAILED  check not possible: local data missing from the participants' logs"
        result=1
    fi
    return "$result"
}

scenario_failure() {
    local start elapsed reason
    stop_process "$P2_INDEX" "    "
    if kill -0 "$P2_PID" 2>/dev/null; then
        echo "    participant 2 is still running"
        return 1
    fi
    create_and_start 1 1.0 || return 1
    start=$SECONDS
    wait_job_end "$JOB" 15
    elapsed=$((SECONDS - start))
    reason="$(field "Failure reason")"
    echo "    status: ${JOB_STATUS:-unknown} after about $elapsed s (limit: 15 s)"
    echo "    reason: ${reason:-none}"
    [ "$JOB_STATUS" = FAILED ] || return 1
    [ "$elapsed" -lt 15 ] || return 1
    case "$reason" in
        *"no answer from: [2]"*) return 0 ;;
    esac
    return 1
}

# ---------------------------------------------------------------------------
# Start-up
# ---------------------------------------------------------------------------

check_prerequisites
check_port_free

LOG_DIR="$(make_log_dir integration)" || exit 1
COORD_LOG="$LOG_DIR/coordinator.log"
P1_LOG="$LOG_DIR/participant1.log"
P2_LOG="$LOG_DIR/participant2.log"
CLI_LOG="$LOG_DIR/cli.log"
: > "$CLI_LOG"

echo "Integration test of the distributed version"
echo "Port: $PORT; logs: $LOG_DIR"
echo

start_process "coordinator" TERM "$COORD_LOG" \
    java -jar "$JAR" --port "$PORT" --strategy mean --round-timeout "$ROUND_TIMEOUT"
COORD_PID=$LAST_PID
wait_coordinator "$COORD_PID" "$COORD_LOG" 15
case $? in
    0) ;;
    2) abort "the coordinator stopped while starting (see $COORD_LOG)." ;;
    *) abort "the coordinator does not answer after 15 s." ;;
esac
echo "Coordinator started: PID $COORD_PID (--round-timeout $ROUND_TIMEOUT)"

start_process "participant 1" INT "$P1_LOG" \
    "$PY" -u participant/participant.py --id 1 --data 8 10 12 --coordinator "$ADDR"
P1_PID=$LAST_PID
start_process "participant 2" INT "$P2_LOG" \
    "$PY" -u participant/participant.py --id 2 --data 28 30 32 --coordinator "$ADDR"
P2_PID=$LAST_PID
P2_INDEX=$LAST_INDEX
wait_for_text "$P1_LOG" "NOT_REGISTERED" 10 || abort "participant 1 does not contact the coordinator."
wait_for_text "$P2_LOG" "NOT_REGISTERED" 10 || abort "participant 2 does not contact the coordinator."
echo "Participants started: 1 [8, 10, 12] (PID $P1_PID), 2 [28, 30, 32] (PID $P2_PID)"

cli_run register --id 1 --name A
[ "$CLI_CODE" -eq 0 ] || abort "cannot register participant 1: $CLI_OUT"
cli_run register --id 2 --name B
[ "$CLI_CODE" -eq 0 ] || abort "cannot register participant 2: $CLI_OUT"
echo "Participants 1 (A) and 2 (B) registered with the CLI"

# ---------------------------------------------------------------------------
# The 5 scenarios
# ---------------------------------------------------------------------------

PASSED=0
FAILED_LIST=""

# run_scenario LETTER TITLE FUNCTION [ARGUMENTS...]
run_scenario() {
    local letter="$1" title="$2"
    shift 2
    echo
    echo "Scenario $letter: $title"
    if "$@"; then
        echo "  → OK"
        PASSED=$((PASSED + 1))
    else
        echo "  → FAILED"
        FAILED_LIST="$FAILED_LIST $letter"
    fi
}

run_scenario a "job 1: 1 round, learningRate 1.0 → FINISHED, final result 20.0" scenario_job 1 1.0 20.0
run_scenario b "job 2: 3 rounds, learningRate 0.5 → FINISHED, final result 17.5" scenario_job 3 0.5 17.5
run_scenario c "CLI errors (exit code 1 and gRPC code)" scenario_errors
run_scenario d "privacy: no local data in the coordinator's log" scenario_privacy
run_scenario e "failure of participant 2 → job FAILED in less than 15 s, with the reason" scenario_failure

stop_all
echo
echo "Summary: $PASSED/5 scenarios passed"
if [ "$PASSED" -eq 5 ]; then
    echo "Logs: $LOG_DIR"
    exit 0
fi
echo "Failed scenario(s):$FAILED_LIST"
echo "Logs to read: $LOG_DIR (coordinator.log, participant1.log, participant2.log, cli.log)"
exit 1
