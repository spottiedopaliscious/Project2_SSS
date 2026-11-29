#!/usr/bin/env bash
# Lance tous les tests du projet d'un coup :
#   1. monolith/    : mvn test (tests JUnit du monolithe)
#   2. coordinator/ : mvn test (tests JUnit du coordinateur)
#   3. participant/ : python -m unittest
#   4. cli/         : python -m unittest
#   5. le test d'intégration (scripts/integration_test.sh), avec l'option --port transmise
# puis affiche un récapitulatif (suite, nombre de tests, OK ou ÉCHEC).
#
# Utilisation, depuis n'importe quel dossier :
#   scripts/test_all.sh [--port 50051]
#
# Codes de sortie : 0 = tout passe ; 1 = au moins une suite en échec ; 2 = option invalide.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

usage() {
    cat <<'EOF'
Utilisation : scripts/test_all.sh [--port 50051]
  --port N   port utilisé par le test d'intégration (50051 par défaut)
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --port) [ $# -ge 2 ] || usage_error "--port attend un numéro de port"; set_port "$2"; shift 2 ;;
        --port=*) set_port "${1#--port=}"; shift ;;
        -h | --help) usage; exit 0 ;;
        *) usage_error "option inconnue : $1" ;;
    esac
done

if ! command -v mvn > /dev/null 2>&1 || [ ! -x "$PY" ] || [ ! -f generated/federated_pb2.py ]; then
    echo "Erreur : Maven, .venv ou generated/ manquant. Lancez d'abord : scripts/setup.sh" >&2
    exit 1
fi

LOG_DIR="$(make_log_dir tests)" || exit 1
echo "Tous les tests du projet (logs : $LOG_DIR)"

# Lignes du récapitulatif, et nombre de suites en échec.
SUMMARY=""
FAILURES=0

# run_suite NUMERO NOM FICHIER_LOG COMMANDE... : lance une suite, sa sortie dans le fichier de log.
# Le nombre de tests est lu ensuite dans le log (fonction count_*).
run_suite() {
    local number="$1" name="$2" log="$3"
    shift 3
    printf '[%s/5] %s ... ' "$number" "$name"
    "$@" > "$log" 2>&1
    SUITE_CODE=$?
    if [ "$SUITE_CODE" -eq 0 ]; then echo "OK"; else echo "ÉCHEC (log : $log)"; fi
}

# add_result NOM NOMBRE_DE_TESTS : ajoute une ligne au récapitulatif, selon SUITE_CODE.
add_result() {
    local result="OK   "
    if [ "$SUITE_CODE" -ne 0 ]; then
        result="ÉCHEC"
        FAILURES=$((FAILURES + 1))
    fi
    SUMMARY="${SUMMARY}$(printf '  %s     %5s  %s' "$result" "${2:-?}" "$1")
"
}

# Nombre de tests dans un log Maven : la dernière ligne « Tests run: N, ... » (le total).
count_maven() {
    grep -E "Tests run: [0-9]+, Failures" "$1" | sed -n '$p' | sed -E 's/.*Tests run: ([0-9]+).*/\1/'
}

# Nombre de tests dans un log unittest : la ligne « Ran N tests ».
count_unittest() {
    grep -E "^Ran [0-9]+ test" "$1" | sed -n '$p' | sed -E 's/^Ran ([0-9]+).*/\1/'
}

LOG="$LOG_DIR/monolith.log"
run_suite 1 "monolith/ : mvn test" "$LOG" sh -c 'cd monolith && mvn -B test'
add_result "monolith/ (mvn test)" "$(count_maven "$LOG")"

LOG="$LOG_DIR/coordinator.log"
run_suite 2 "coordinator/ : mvn test" "$LOG" sh -c 'cd coordinator && mvn -B test'
add_result "coordinator/ (mvn test)" "$(count_maven "$LOG")"

LOG="$LOG_DIR/participant.log"
run_suite 3 "participant/ : unittest" "$LOG" "$PY" -m unittest discover -s participant -v
add_result "participant/ (unittest)" "$(count_unittest "$LOG")"

LOG="$LOG_DIR/cli.log"
run_suite 4 "cli/ : unittest" "$LOG" "$PY" -m unittest discover -s cli -v
add_result "cli/ (unittest)" "$(count_unittest "$LOG")"

LOG="$LOG_DIR/integration.log"
run_suite 5 "intégration : scripts/integration_test.sh --port $PORT" "$LOG" \
    "$BASH" scripts/integration_test.sh --port "$PORT"
add_result "intégration (scripts/integration_test.sh --port $PORT)" \
    "$(sed -n 's/^Récapitulatif : \([0-9]*\/[0-9]*\) scénarios réussis.*/\1/p' "$LOG")"

echo
echo "Récapitulatif"
echo "  Résultat  Tests  Suite"
printf '%s' "$SUMMARY"
echo
if [ "$FAILURES" -eq 0 ]; then
    echo "Toutes les suites sont passées."
    exit 0
fi
echo "$FAILURES suite(s) en échec. Logs à lire : $LOG_DIR"
exit 1
