# Fonctions communes à demo.sh, integration_test.sh et test_all.sh.
# Ce fichier n'est pas un programme : chaque script le charge avec « source ».
#
# Compatible avec le bash 3.2 de macOS et avec Linux : pas de tableaux associatifs,
# pas de « wait -n », pas de « ${var,,} », pas de commandes timeout ni setsid.
#
# En le chargeant, un script :
#   - se place à la racine du dépôt (les chemins sont ensuite relatifs à cette racine) ;
#   - installe l'arrêt automatique des processus qu'il lance (à la fin et sur Ctrl+C).

# Racine du dépôt : le dossier parent de scripts/, quel que soit le dossier courant.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 1

DEFAULT_PORT=50051
PORT="$DEFAULT_PORT"
ADDR="localhost:$PORT"
PY=".venv/bin/python"
JAR="coordinator/target/coordinator.jar"

# Processus lancés par le script : trois tableaux indexés, lus en parallèle
# (PID, signal d'arrêt, nom affiché).
STARTED_PIDS=()
STARTED_SIGNALS=()
STARTED_NAMES=()
CLEANUP_DONE=0

# ---------------------------------------------------------------------------
# Options
# ---------------------------------------------------------------------------

# set_port VALEUR : vérifie le numéro de port (1 à 65535) et met à jour PORT et ADDR.
set_port() {
    case "$1" in
        '' | *[!0-9]*) usage_error "port invalide : « $1 » (entier entre 1 et 65535 attendu)" ;;
    esac
    if [ "${#1}" -gt 5 ] || [ "$1" -lt 1 ] || [ "$1" -gt 65535 ]; then
        usage_error "port invalide : « $1 » (entier entre 1 et 65535 attendu)"
    fi
    PORT="$1"
    ADDR="localhost:$PORT"
}

# usage_error MESSAGE : option invalide → message, aide du script (fonction usage), code 2.
usage_error() {
    echo "Erreur : $1" >&2
    usage >&2
    exit 2
}

# ---------------------------------------------------------------------------
# Vérifications avant de lancer quoi que ce soit
# ---------------------------------------------------------------------------

# check_prerequisites : jar du coordinateur, venv et code Python généré ; sinon, renvoie vers setup.sh.
check_prerequisites() {
    local missing=""
    command -v java > /dev/null 2>&1 || missing="${missing}  - la commande java
"
    [ -f "$JAR" ] || missing="${missing}  - $JAR (le coordinateur compilé)
"
    [ -x "$PY" ] || missing="${missing}  - .venv (l'environnement Python du projet)
"
    if [ ! -f generated/federated_pb2.py ] || [ ! -f generated/federated_pb2_grpc.py ]; then
        missing="${missing}  - generated/ (le code gRPC Python)
"
    fi
    if [ -n "$missing" ]; then
        printf 'Erreur : il manque :\n%s' "$missing" >&2
        echo "Lancez d'abord : scripts/setup.sh" >&2
        exit 1
    fi
    # Simple avertissement : un jar ou un code généré plus ancien que les sources.
    if [ -n "$(find coordinator/src/main proto \( -name '*.java' -o -name '*.proto' \) -newer "$JAR" 2>/dev/null)" ]; then
        echo "Attention : $JAR est plus ancien que le code du coordinateur ou que proto/federated.proto ; relancez scripts/setup.sh pour le reconstruire." >&2
    fi
    if [ -n "$(find proto -name '*.proto' -newer generated/federated_pb2.py 2>/dev/null)" ]; then
        echo "Attention : generated/ est plus ancien que proto/federated.proto ; relancez scripts/setup.sh." >&2
    fi
}

# port_in_use PORT : code 0 si le port est déjà pris (un serveur y répond, ou il ne peut pas être réservé).
port_in_use() {
    "$PY" - "$1" <<'EOF'
import socket
import sys

port = int(sys.argv[1])
# Un serveur répond-il déjà sur ce port (IPv4 ou IPv6) ?
try:
    socket.create_connection(("localhost", port), timeout=1).close()
    sys.exit(0)
except OSError:
    pass
# Le port peut-il être réservé ? Avec SO_REUSEADDR, comme le serveur gRPC : une ancienne
# connexion qui se termine (TIME_WAIT) ne compte pas comme « occupé ».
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

# check_port_free : s'arrête (code 1), sans rien lancer, si le port est déjà utilisé.
check_port_free() {
    if port_in_use "$PORT"; then
        echo "Erreur : le port $PORT est déjà utilisé (peut-être par un coordinateur déjà lancé)." >&2
        echo "Le script s'arrête sans rien lancer : il n'utilise jamais un coordinateur qu'il n'a pas lancé lui-même." >&2
        echo "Voir qui l'utilise : lsof -nP -iTCP:$PORT -sTCP:LISTEN" >&2
        echo "Ou choisir un autre port, par exemple : --port $((PORT < 65535 ? PORT + 1 : PORT - 1))" >&2
        exit 1
    fi
}

# make_log_dir NOM : crée un dossier temporaire pour les logs et affiche son chemin.
make_log_dir() {
    local base="${TMPDIR:-/tmp}"
    mktemp -d "${base%/}/miniflower-$1.XXXXXX"
}

# ---------------------------------------------------------------------------
# Lancement et arrêt des processus
# ---------------------------------------------------------------------------

# start_process NOM SIGNAL FICHIER_LOG COMMANDE... : lance la commande en arrière-plan,
# avec ses sorties dans le fichier de log. Le PID est dans LAST_PID, son numéro dans LAST_INDEX.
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

# stop_process NUMERO [DECALAGE] : arrête un processus lancé par start_process avec son signal
# (INT pour un participant, TERM pour le coordinateur), puis kill -KILL après 5 s.
# DECALAGE : début des lignes affichées (deux espaces par défaut).
stop_process() {
    local pid="${STARTED_PIDS[$1]}" signal="${STARTED_SIGNALS[$1]}" name="${STARTED_NAMES[$1]}" i
    local prefix="${2:-  }"
    if ! kill -0 "$pid" 2>/dev/null; then
        wait "$pid" 2>/dev/null
        echo "$prefix$name (PID $pid) : déjà arrêté."
        return 0
    fi
    kill "-$signal" "$pid" 2>/dev/null
    for ((i = 0; i < 25; i++)); do
        kill -0 "$pid" 2>/dev/null || break
        sleep 0.2
    done
    if kill -0 "$pid" 2>/dev/null; then
        kill -KILL "$pid" 2>/dev/null
        echo "$prefix$name (PID $pid) : toujours là après 5 s, arrêt forcé (kill -KILL)."
    else
        echo "$prefix$name (PID $pid) : arrêté (kill -$signal)."
    fi
    wait "$pid" 2>/dev/null
    return 0
}

# stop_all : arrête tous les processus lancés par ce script, et seulement ceux-là,
# dans l'ordre inverse du lancement (participants d'abord, coordinateur en dernier).
stop_all() {
    local i n=${#STARTED_PIDS[@]}
    [ "$CLEANUP_DONE" = 1 ] && return 0
    CLEANUP_DONE=1
    [ "$n" -eq 0 ] && return 0
    echo
    echo "Arrêt des processus lancés par ce script :"
    for ((i = n - 1; i >= 0; i--)); do
        stop_process "$i"
    done
}

on_interrupt() {
    echo
    echo "Interruption (Ctrl+C)."
    exit 130
}

trap stop_all EXIT
trap on_interrupt INT
trap 'exit 143' TERM

# ---------------------------------------------------------------------------
# Attentes (toutes avec une limite)
# ---------------------------------------------------------------------------

# wait_for_text FICHIER TEXTE SECONDES : attend qu'une ligne du fichier contienne TEXTE.
wait_for_text() {
    local file="$1" text="$2" tries=$(($3 * 5)) i
    for ((i = 0; i < tries; i++)); do
        grep -qF -- "$text" "$file" 2>/dev/null && return 0
        sleep 0.2
    done
    return 1
}

# wait_coordinator PID FICHIER_LOG SECONDES : attend que le coordinateur lancé par ce script
# réponde à « cli list ». Codes : 0 prêt, 1 délai dépassé, 2 processus arrêté.
wait_coordinator() {
    local pid="$1" log="$2" deadline=$((SECONDS + $3))
    while [ "$SECONDS" -lt "$deadline" ]; do
        kill -0 "$pid" 2>/dev/null || return 2
        if "$PY" cli/fl_cli.py --coordinator "$ADDR" list > /dev/null 2>&1 \
            && grep -qF "en écoute sur le port $PORT" "$log"; then
            return 0
        fi
        sleep 0.5
    done
    return 1
}

# ---------------------------------------------------------------------------
# Affichage
# ---------------------------------------------------------------------------

# show_lines FICHIER MOTIF : affiche, décalées, les lignes du fichier qui correspondent au motif (grep -E).
show_lines() {
    local lines
    lines="$(grep -E -- "$2" "$1" 2>/dev/null)"
    if [ -n "$lines" ]; then
        printf '%s\n' "$lines" | sed 's/^/    /'
    else
        echo "    (aucune ligne trouvée dans $1)"
    fi
}
