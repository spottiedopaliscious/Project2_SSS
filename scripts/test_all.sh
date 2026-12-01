#!/usr/bin/env bash
# Runs all the tests of the project at once:
#   1. monolith/    : mvn test (JUnit tests of the monolith)
#   2. coordinator/ : mvn test (JUnit tests of the coordinator)
#   3. participant/ : python -m unittest
#   4. cli/         : python -m unittest
#   5. the integration test (scripts/integration_test.sh), with the --port option passed on
# then displays a summary (suite, number of tests, OK or FAILED).
#
# Usage, from any folder:
#   scripts/test_all.sh [--port 50051]
#
# Exit codes: 0 = everything passes; 1 = at least one suite failed; 2 = invalid option.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

usage() {
    cat <<'EOF'
Usage: scripts/test_all.sh [--port 50051]
  --port N   port used by the integration test (50051 by default)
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

if ! command -v mvn > /dev/null 2>&1 || [ ! -x "$PY" ] || [ ! -f generated/federated_pb2.py ]; then
    echo "Error: Maven, .venv or generated/ missing. Run first: scripts/setup.sh" >&2
    exit 1
fi

LOG_DIR="$(make_log_dir tests)" || exit 1
echo "All the tests of the project (logs: $LOG_DIR)"

# Lines of the summary, and number of failed suites.
SUMMARY=""
FAILURES=0

# run_suite NUMBER NAME LOG_FILE COMMAND...: runs a suite, its output in the log file.
# The number of tests is then read from the log (count_* functions).
run_suite() {
    local number="$1" name="$2" log="$3"
    shift 3
    printf '[%s/5] %s ... ' "$number" "$name"
    "$@" > "$log" 2>&1
    SUITE_CODE=$?
    if [ "$SUITE_CODE" -eq 0 ]; then echo "OK"; else echo "FAILED (log: $log)"; fi
}

# add_result NAME NUMBER_OF_TESTS: adds a line to the summary, according to SUITE_CODE.
add_result() {
    local result="OK    "
    if [ "$SUITE_CODE" -ne 0 ]; then
        result="FAILED"
        FAILURES=$((FAILURES + 1))
    fi
    SUMMARY="${SUMMARY}$(printf '  %s  %5s  %s' "$result" "${2:-?}" "$1")
"
}

# Number of tests in a Maven log: the last "Tests run: N, ..." line (the total).
count_maven() {
    grep -E "Tests run: [0-9]+, Failures" "$1" | sed -n '$p' | sed -E 's/.*Tests run: ([0-9]+).*/\1/'
}

# Number of tests in a unittest log: the "Ran N tests" line.
count_unittest() {
    grep -E "^Ran [0-9]+ test" "$1" | sed -n '$p' | sed -E 's/^Ran ([0-9]+).*/\1/'
}

LOG="$LOG_DIR/monolith.log"
run_suite 1 "monolith/: mvn test" "$LOG" sh -c 'cd monolith && mvn -B test'
add_result "monolith/ (mvn test)" "$(count_maven "$LOG")"

LOG="$LOG_DIR/coordinator.log"
run_suite 2 "coordinator/: mvn test" "$LOG" sh -c 'cd coordinator && mvn -B test'
add_result "coordinator/ (mvn test)" "$(count_maven "$LOG")"

LOG="$LOG_DIR/participant.log"
run_suite 3 "participant/: unittest" "$LOG" "$PY" -m unittest discover -s participant -v
add_result "participant/ (unittest)" "$(count_unittest "$LOG")"

LOG="$LOG_DIR/cli.log"
run_suite 4 "cli/: unittest" "$LOG" "$PY" -m unittest discover -s cli -v
add_result "cli/ (unittest)" "$(count_unittest "$LOG")"

LOG="$LOG_DIR/integration.log"
run_suite 5 "integration: scripts/integration_test.sh --port $PORT" "$LOG" \
    "$BASH" scripts/integration_test.sh --port "$PORT"
add_result "integration (scripts/integration_test.sh --port $PORT)" \
    "$(sed -n 's/^Summary: \([0-9]*\/[0-9]*\) scenarios passed.*/\1/p' "$LOG")"

echo
echo "Summary"
echo "  Result  Tests  Suite"
printf '%s' "$SUMMARY"
echo
if [ "$FAILURES" -eq 0 ]; then
    echo "All the suites passed."
    exit 0
fi
echo "$FAILURES suite(s) failed. Logs to read: $LOG_DIR"
exit 1
