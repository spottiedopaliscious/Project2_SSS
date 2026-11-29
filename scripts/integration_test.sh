#!/usr/bin/env bash
# Test d'intégration automatique de la version distribuée (sans pause).
#
# Lance un coordinateur (--round-timeout 5) et les participants 1 [8, 10, 12] et 2 [28, 30, 32],
# les inscrit avec la CLI, puis joue 5 scénarios, chacun affiché OK ou ÉCHEC :
#   a. job 1 : 1 round, learningRate 1.0 → FINISHED, résultat final 20.0
#   b. job 2 : 3 rounds, learningRate 0.5 → FINISHED, résultat final 17.5
#   c. erreurs de la CLI : ALREADY_EXISTS, NOT_FOUND, FAILED_PRECONDITION (code de sortie 1)
#   d. confidentialité : le log du coordinateur ne contient jamais les données locales
#   e. panne : participant 2 arrêté, nouveau job → FAILED en moins de 15 s, motif « pas de réponse de : [2] »
#
# Utilisation, depuis n'importe quel dossier :
#   scripts/integration_test.sh [--port 50051]
#
# Codes de sortie : 0 = 5/5 scénarios réussis ; 1 = au moins un échec ; 2 = option invalide.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

usage() {
    cat <<'EOF'
Utilisation : scripts/integration_test.sh [--port 50051]
  --port N   port du coordinateur lancé par le test (50051 par défaut)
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

ROUND_TIMEOUT=5

# abort MESSAGE : le test ne peut pas continuer (problème de lancement).
abort() {
    echo "ÉCHEC : $1" >&2
    echo "Logs à lire : $LOG_DIR" >&2
    exit 1
}

# cli_run ARGUMENTS... : lance la CLI ; sortie dans CLI_OUT, code de sortie dans CLI_CODE.
# Chaque appel est aussi noté dans cli.log.
cli_run() {
    CLI_OUT="$("$PY" cli/fl_cli.py --coordinator "$ADDR" "$@" 2>&1)"
    CLI_CODE=$?
    {
        echo "\$ python cli/fl_cli.py $* --coordinator $ADDR   (code de sortie : $CLI_CODE)"
        printf '%s\n\n' "$CLI_OUT"
    } >> "$CLI_LOG"
}

# field TEXTE_AVANT : la valeur d'une ligne de CLI_OUT qui commence par TEXTE_AVANT (ex. « Résultat final : »).
field() {
    printf '%s\n' "$CLI_OUT" | sed -n "s/^$1 *: //p"
}

# wait_job_end JOB SECONDES : appelle status toutes les 1 s jusqu'à FINISHED ou FAILED.
# JOB_STATUS = dernier statut lu ; code 1 si le délai est dépassé.
wait_job_end() {
    local job="$1" deadline=$((SECONDS + $2))
    while :; do
        CLI_OUT="$("$PY" cli/fl_cli.py --coordinator "$ADDR" status --job "$job" 2>&1)"
        JOB_STATUS="$(field "  Statut")"
        case "$JOB_STATUS" in
            FINISHED | FAILED) break ;;
        esac
        [ "$SECONDS" -ge "$deadline" ] && break
        sleep 1
    done
    printf '$ python cli/fl_cli.py status --job %s (dernier appel)\n%s\n\n' "$job" "$CLI_OUT" >> "$CLI_LOG"
    case "$JOB_STATUS" in
        FINISHED | FAILED) return 0 ;;
    esac
    return 1
}

# create_and_start ROUNDS LEARNING_RATE : crée et démarre un job ; son numéro est dans JOB.
create_and_start() {
    JOB=""
    cli_run create-job --rounds "$1" --learning-rate "$2"
    JOB="$(printf '%s\n' "$CLI_OUT" | sed -n 's/.*job_id = \([0-9][0-9]*\).*/\1/p')"
    if [ "$CLI_CODE" -ne 0 ] || [ -z "$JOB" ]; then
        echo "    create-job a échoué : $CLI_OUT"
        return 1
    fi
    cli_run start --job "$JOB"
    if [ "$CLI_CODE" -ne 0 ]; then
        echo "    start --job $JOB a échoué : $CLI_OUT"
        return 1
    fi
    echo "    job $JOB créé et démarré ($1 round(s), learningRate $2)"
}

# ---------------------------------------------------------------------------
# Scénarios : chacun renvoie 0 (OK) ou 1 (ÉCHEC)
# ---------------------------------------------------------------------------

# scenario_job ROUNDS LEARNING_RATE RESULTAT_ATTENDU
scenario_job() {
    local final
    create_and_start "$1" "$2" || return 1
    if ! wait_job_end "$JOB" 60; then
        echo "    le job $JOB n'est pas terminé après 60 s (statut : ${JOB_STATUS:-inconnu})"
        return 1
    fi
    final="$(field "Résultat final")"
    echo "    statut : $JOB_STATUS, résultat final : ${final:-aucun} (attendu : w0 = $3)"
    [ "$JOB_STATUS" = FINISHED ] && [ "$final" = "w0 = $3" ]
}

# expect_error CODE_GRPC ARGUMENTS... : la commande doit finir avec le code 1 et ce code gRPC.
expect_error() {
    local expected="$1"
    shift
    cli_run "$@"
    if [ "$CLI_CODE" -eq 1 ] && printf '%s\n' "$CLI_OUT" | grep -qF "code gRPC $expected"; then
        echo "    OK     $* → code de sortie 1, $expected"
        return 0
    fi
    echo "    ÉCHEC  $* → code de sortie $CLI_CODE (attendu : 1, $expected)"
    printf '%s\n' "$CLI_OUT" | sed 's/^/           /'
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
    for text in "8.0, 10.0, 12.0" "28.0, 30.0, 32.0" "Données locales"; do
        if grep -qF -- "$text" "$COORD_LOG"; then
            echo "    ÉCHEC  « $text » trouvé dans le log du coordinateur"
            result=1
        else
            echo "    OK     « $text » absent du log du coordinateur"
        fi
    done
    # Contrôle du test lui-même : ces textes existent bien, mais seulement chez les participants.
    if grep -qF "Données locales (gardées dans ce processus, jamais envoyées) : [8.0, 10.0, 12.0]" "$P1_LOG" \
        && grep -qF "Données locales (gardées dans ce processus, jamais envoyées) : [28.0, 30.0, 32.0]" "$P2_LOG"; then
        echo "    OK     les données locales n'apparaissent que dans le log de leur participant"
    else
        echo "    ÉCHEC  contrôle impossible : données locales absentes des logs des participants"
        result=1
    fi
    return "$result"
}

scenario_failure() {
    local start elapsed reason
    stop_process "$P2_INDEX" "    "
    if kill -0 "$P2_PID" 2>/dev/null; then
        echo "    le participant 2 tourne encore"
        return 1
    fi
    create_and_start 1 1.0 || return 1
    start=$SECONDS
    wait_job_end "$JOB" 15
    elapsed=$((SECONDS - start))
    reason="$(field "Motif de l'échec")"
    echo "    statut : ${JOB_STATUS:-inconnu} après environ $elapsed s (limite : 15 s)"
    echo "    motif : ${reason:-aucun}"
    [ "$JOB_STATUS" = FAILED ] || return 1
    [ "$elapsed" -lt 15 ] || return 1
    case "$reason" in
        *"pas de réponse de : [2]"*) return 0 ;;
    esac
    return 1
}

# ---------------------------------------------------------------------------
# Lancement
# ---------------------------------------------------------------------------

check_prerequisites
check_port_free

LOG_DIR="$(make_log_dir integration)" || exit 1
COORD_LOG="$LOG_DIR/coordinator.log"
P1_LOG="$LOG_DIR/participant1.log"
P2_LOG="$LOG_DIR/participant2.log"
CLI_LOG="$LOG_DIR/cli.log"
: > "$CLI_LOG"

echo "Test d'intégration de la version distribuée"
echo "Port : $PORT ; logs : $LOG_DIR"
echo

start_process "coordinateur" TERM "$COORD_LOG" \
    java -jar "$JAR" --port "$PORT" --strategy mean --round-timeout "$ROUND_TIMEOUT"
COORD_PID=$LAST_PID
wait_coordinator "$COORD_PID" "$COORD_LOG" 15
case $? in
    0) ;;
    2) abort "le coordinateur s'est arrêté au démarrage (voir $COORD_LOG)." ;;
    *) abort "le coordinateur ne répond pas après 15 s." ;;
esac
echo "Coordinateur lancé : PID $COORD_PID (--round-timeout $ROUND_TIMEOUT)"

start_process "participant 1" INT "$P1_LOG" \
    "$PY" -u participant/participant.py --id 1 --data 8 10 12 --coordinator "$ADDR"
P1_PID=$LAST_PID
start_process "participant 2" INT "$P2_LOG" \
    "$PY" -u participant/participant.py --id 2 --data 28 30 32 --coordinator "$ADDR"
P2_PID=$LAST_PID
P2_INDEX=$LAST_INDEX
wait_for_text "$P1_LOG" "NOT_REGISTERED" 10 || abort "le participant 1 ne contacte pas le coordinateur."
wait_for_text "$P2_LOG" "NOT_REGISTERED" 10 || abort "le participant 2 ne contacte pas le coordinateur."
echo "Participants lancés : 1 [8, 10, 12] (PID $P1_PID), 2 [28, 30, 32] (PID $P2_PID)"

cli_run register --id 1 --name A
[ "$CLI_CODE" -eq 0 ] || abort "inscription du participant 1 impossible : $CLI_OUT"
cli_run register --id 2 --name B
[ "$CLI_CODE" -eq 0 ] || abort "inscription du participant 2 impossible : $CLI_OUT"
echo "Participants 1 (A) et 2 (B) inscrits avec la CLI"

# ---------------------------------------------------------------------------
# Les 5 scénarios
# ---------------------------------------------------------------------------

PASSED=0
FAILED_LIST=""

# run_scenario LETTRE TITRE FONCTION [ARGUMENTS...]
run_scenario() {
    local letter="$1" title="$2"
    shift 2
    echo
    echo "Scénario $letter : $title"
    if "$@"; then
        echo "  → OK"
        PASSED=$((PASSED + 1))
    else
        echo "  → ÉCHEC"
        FAILED_LIST="$FAILED_LIST $letter"
    fi
}

run_scenario a "job 1 : 1 round, learningRate 1.0 → FINISHED, résultat final 20.0" scenario_job 1 1.0 20.0
run_scenario b "job 2 : 3 rounds, learningRate 0.5 → FINISHED, résultat final 17.5" scenario_job 3 0.5 17.5
run_scenario c "erreurs de la CLI (code de sortie 1 et code gRPC)" scenario_errors
run_scenario d "confidentialité : pas de données locales dans le log du coordinateur" scenario_privacy
run_scenario e "panne du participant 2 → job FAILED en moins de 15 s, avec le motif" scenario_failure

stop_all
echo
echo "Récapitulatif : $PASSED/5 scénarios réussis"
if [ "$PASSED" -eq 5 ]; then
    echo "Logs : $LOG_DIR"
    exit 0
fi
echo "Scénario(s) en échec :$FAILED_LIST"
echo "Logs à lire : $LOG_DIR (coordinator.log, participant1.log, participant2.log, cli.log)"
exit 1
