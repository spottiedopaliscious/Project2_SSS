#!/usr/bin/env bash
# Démo finale de l'énoncé dans un seul terminal (solution de secours pour la présentation).
#
# Lance en arrière-plan le coordinateur (stratégie mean) et les participants 1 [8, 10, 12]
# et 2 [28, 30, 32], puis déroule les 9 étapes de la démonstration de l'énoncé avec la CLI.
# Résultat attendu : (10 + 30) / 2 = 20.
#
# Utilisation, depuis n'importe quel dossier :
#   scripts/demo.sh [--port 50051] [--pause]
#
# Codes de sortie : 0 = démo réussie ; 1 = échec ; 2 = option invalide.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

usage() {
    cat <<'EOF'
Utilisation : scripts/demo.sh [--port 50051] [--pause]
  --port N   port du coordinateur lancé par le script (50051 par défaut)
  --pause    attendre la touche Entrée entre deux étapes (présentation en direct)
EOF
}

PAUSE=0
while [ $# -gt 0 ]; do
    case "$1" in
        --port) [ $# -ge 2 ] || usage_error "--port attend un numéro de port"; set_port "$2"; shift 2 ;;
        --port=*) set_port "${1#--port=}"; shift ;;
        --pause) PAUSE=1; shift ;;
        -h | --help) usage; exit 0 ;;
        *) usage_error "option inconnue : $1" ;;
    esac
done

# Option affichée dans les commandes montrées à l'écran (rien pour le port par défaut).
SHOWN_OPT=""
[ "$PORT" = "$DEFAULT_PORT" ] || SHOWN_OPT=" --coordinator $ADDR"

# step NUMERO TITRE TITRE_ANGLAIS : titre d'une étape (et pause avant, avec --pause).
step() {
    if [ "$PAUSE" = 1 ] && [ "$1" -gt 1 ]; then
        printf '\n[Entrée] pour passer à l'\''étape %s/9... ' "$1"
        read -r _ || true
    fi
    echo
    echo "=================================================================="
    echo "Étape $1/9 : $2"
    echo "            ($3)"
    echo "=================================================================="
}

# cli_step ARGUMENTS... : affiche la commande de la CLI, la lance et affiche sa sortie (dans CLI_OUT).
cli_step() {
    echo
    echo "\$ python cli/fl_cli.py $*$SHOWN_OPT"
    CLI_OUT="$("$PY" cli/fl_cli.py --coordinator "$ADDR" "$@" 2>&1)"
    CLI_CODE=$?
    printf '%s\n' "$CLI_OUT"
    return "$CLI_CODE"
}

# fail_demo MESSAGE : échec de la démo (les processus sont arrêtés par stop_all, à la sortie).
fail_demo() {
    echo
    echo "ÉCHEC DE LA DÉMO : $1"
    echo "Logs à lire : $LOG_DIR"
    exit 1
}

check_prerequisites
check_port_free

LOG_DIR="$(make_log_dir demo)" || exit 1
COORD_LOG="$LOG_DIR/coordinator.log"
P1_LOG="$LOG_DIR/participant1.log"
P2_LOG="$LOG_DIR/participant2.log"

echo "Démo finale : mini framework d'apprentissage fédéré (gRPC)"
echo "Port du coordinateur : $PORT"
echo "Logs des processus   : $LOG_DIR"

# ----------------------------------------------------------------------------
step 1 "Démarrer le coordinateur" "Start the coordinator"
echo
echo "\$ java -jar $JAR --port $PORT --strategy mean"
start_process "coordinateur" TERM "$COORD_LOG" java -jar "$JAR" --port "$PORT" --strategy mean
COORD_PID=$LAST_PID
echo "Coordinateur lancé en arrière-plan : PID $COORD_PID, log $COORD_LOG"
echo "Attente de sa réponse (python cli/fl_cli.py list, 15 s au plus)..."
wait_coordinator "$COORD_PID" "$COORD_LOG" 15
case $? in
    0) ;;
    2) cat "$COORD_LOG"; fail_demo "le coordinateur s'est arrêté au démarrage (voir son log ci-dessus)." ;;
    *) fail_demo "le coordinateur ne répond pas après 15 s." ;;
esac
echo "Le coordinateur répond. Son log :"
show_lines "$COORD_LOG" "Coordinator Service démarré|en écoute"

# ----------------------------------------------------------------------------
step 2 "Démarrer deux participants indépendants" "Start two independent participants"
echo
echo "\$ python -u participant/participant.py --id 1 --data 8 10 12$SHOWN_OPT"
start_process "participant 1" INT "$P1_LOG" \
    "$PY" -u participant/participant.py --id 1 --data 8 10 12 --coordinator "$ADDR"
P1_PID=$LAST_PID
echo "Participant 1 lancé en arrière-plan : PID $P1_PID, log $P1_LOG"
echo
echo "\$ python -u participant/participant.py --id 2 --data 28 30 32$SHOWN_OPT"
start_process "participant 2" INT "$P2_LOG" \
    "$PY" -u participant/participant.py --id 2 --data 28 30 32 --coordinator "$ADDR"
P2_PID=$LAST_PID
echo "Participant 2 lancé en arrière-plan : PID $P2_PID, log $P2_LOG"

wait_for_text "$P1_LOG" "NOT_REGISTERED" 10 || fail_demo "le participant 1 ne contacte pas le coordinateur."
wait_for_text "$P2_LOG" "NOT_REGISTERED" 10 || fail_demo "le participant 2 ne contacte pas le coordinateur."
echo
echo "Log du participant 1 (ses données ne sont affichées que dans son propre terminal) :"
show_lines "$P1_LOG" "."
echo "Log du participant 2 :"
show_lines "$P2_LOG" "."
echo
echo "Trois processus indépendants, un PID chacun, qui ne communiquent que par gRPC ($ADDR) :"
# Liste réelle des processus (ps), avec seulement le nom du programme au lieu de son chemin complet.
ps -o pid,command -p "$COORD_PID,$P1_PID,$P2_PID" \
    | awk 'NR == 1 { print; next } { pid = $1; n = split($2, part, "/"); $1 = ""; $2 = part[n]; printf "%5s%s\n", pid, $0 }' \
    | sed 's/^/    /'

# ----------------------------------------------------------------------------
step 3 "Inscrire les deux participants avec la CLI" "Register both participants using the CLI"
cli_step register --id 1 --name A || fail_demo "l'inscription du participant 1 a échoué."
cli_step register --id 2 --name B || fail_demo "l'inscription du participant 2 a échoué."
cli_step list || fail_demo "la liste des participants n'a pas pu être lue."
wait_for_text "$P1_LOG" "NO_TASK" 5
wait_for_text "$P2_LOG" "NO_TASK" 5
echo
echo "Log du coordinateur (id et nom seulement, jamais de données) :"
show_lines "$COORD_LOG" "inscrit\."
echo "Logs des participants (réponse NO_TASK : inscrits, en attente de tâche) :"
show_lines "$P1_LOG" "NO_TASK"
show_lines "$P2_LOG" "NO_TASK"

# ----------------------------------------------------------------------------
step 4 "Créer une expérience" "Create a Federated Learning experiment"
cli_step create-job --rounds 1 --learning-rate 1.0 || fail_demo "la création du job a échoué."
JOB="$(printf '%s\n' "$CLI_OUT" | sed -n 's/.*job_id = \([0-9][0-9]*\).*/\1/p')"
[ -n "$JOB" ] || fail_demo "numéro de job introuvable dans la réponse de create-job."
echo
echo "Log du coordinateur :"
show_lines "$COORD_LOG" "Job $JOB créé"

# ----------------------------------------------------------------------------
step 5 "Démarrer l'expérience" "Start the experiment"
cli_step start --job "$JOB" || fail_demo "le démarrage du job $JOB a échoué."
echo
echo "Log du coordinateur :"
show_lines "$COORD_LOG" "Job $JOB démarré"
echo
echo "Attente de la fin du job $JOB (60 s au plus)..."
if wait_for_text "$COORD_LOG" "Job $JOB terminé" 60; then
    echo "Le job $JOB est terminé."
elif grep -qF "Job $JOB en échec" "$COORD_LOG"; then
    echo "Le job $JOB est en échec (voir l'étape 9)."
else
    echo "Le job $JOB n'est pas terminé après 60 s (voir l'étape 9)."
fi

# ----------------------------------------------------------------------------
step 6 "Montrer que le coordinateur envoie les demandes d'entraînement via gRPC" \
    "Show how the coordinator sends training requests using gRPC"
echo
echo "La tâche part du coordinateur : il la dépose dans la file de chaque participant,"
echo "puis la remet dans la réponse à GetTrainingTask (les participants sont des clients gRPC)."
echo
echo "Log du coordinateur :"
show_lines "$COORD_LOG" "(déposée dans la file|remise .*via GetTrainingTask).* job $JOB, "
echo "Logs des participants :"
show_lines "$P1_LOG" "Tâche reçue du coordinateur : job $JOB,"
show_lines "$P2_LOG" "Tâche reçue du coordinateur : job $JOB,"

# ----------------------------------------------------------------------------
step 7 "Montrer que les participants renvoient leur mise à jour locale" \
    "Show how participants return their local model updates"
echo
echo "Chaque participant entraîne le modèle sur ses données, qui restent chez lui, et renvoie"
echo "seulement son modèle local (w_local) avec SubmitTrainingResult."
echo
echo "Logs des participants :"
show_lines "$P1_LOG" "Entraînement local|Résultat envoyé au coordinateur : job $JOB,|Réponse du coordinateur"
show_lines "$P2_LOG" "Entraînement local|Résultat envoyé au coordinateur : job $JOB,|Réponse du coordinateur"
echo "Log du coordinateur :"
show_lines "$COORD_LOG" "Résultat reçu .*job $JOB,"

# ----------------------------------------------------------------------------
step 8 "Montrer l'agrégation par le coordinateur" "Show how the coordinator aggregates the updates"
echo
echo "Le dernier résultat reçu déclenche l'agrégation (MeanStrategy) : (10 + 30) / 2 = 20."
echo
echo "Log du coordinateur :"
show_lines "$COORD_LOG" "Agrégation .*du job $JOB |Job $JOB terminé"

# ----------------------------------------------------------------------------
step 9 "Afficher le résultat final" "Display the final experiment results"
cli_step status --job "$JOB"
if [ "$CLI_CODE" -eq 0 ] && printf '%s\n' "$CLI_OUT" | grep -qxF "Résultat final : w0 = 20.0"; then
    echo
    echo "******************************"
    echo "*       DÉMO RÉUSSIE         *"
    echo "******************************"
    stop_all
    echo
    echo "Logs conservés dans : $LOG_DIR"
    exit 0
fi
fail_demo "le résultat final attendu est « w0 = 20.0 » (voir la sortie de status ci-dessus)."
