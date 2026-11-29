#!/usr/bin/env bash
# Prépare tout le projet après un clone du dépôt :
#   1. vérifie que java (17 ou plus), mvn et python3 (3.10 ou plus) sont installés ;
#   2. crée l'environnement Python .venv s'il n'existe pas ;
#   3. installe requirements.txt dans .venv (grpcio, grpcio-tools, protobuf) ;
#   4. génère le code gRPC Python dans generated/ (scripts/gen_python.sh) ;
#   5. compile et teste monolith/ et coordinator/ (mvn package), ce qui produit les jars.
#
# N'installe rien sur le système : seulement dans .venv et dans les dossiers target/.
# Relancé sur un dépôt déjà prêt, il ne casse rien (il refait simplement les étapes 3 à 5).
#
# Utilisation, depuis n'importe quel dossier :
#   scripts/setup.sh
#
# Codes de sortie : 0 = tout est prêt ; 1 = un outil manque ou une étape a échoué.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 1

case "${1:-}" in
    "") ;;
    -h | --help) echo "Utilisation : scripts/setup.sh (aucune option)"; exit 0 ;;
    *) echo "Erreur : option inconnue : $1 (aucune option attendue)" >&2; exit 2 ;;
esac

fail() {
    echo "Erreur : $1" >&2
    exit 1
}

# ---------------------------------------------------------------------------
echo "[1/5] Vérification des outils"
MISSING=""

if command -v java > /dev/null 2>&1; then
    JAVA_MAJOR="$(java -version 2>&1 | sed -n '1s/.*version "\([0-9][0-9]*\).*/\1/p')"
    if [ -z "$JAVA_MAJOR" ] || [ "$JAVA_MAJOR" -lt 17 ]; then
        MISSING="${MISSING}  - Java 17 ou plus récent (version trouvée : $(java -version 2>&1 | sed -n '1p'))
"
    else
        echo "  java    : $(java -version 2>&1 | sed -n '1p')"
    fi
else
    MISSING="${MISSING}  - Java 17 ou plus récent (JDK) : https://adoptium.net, ou « brew install openjdk@21 » (macOS), ou « sudo apt install openjdk-21-jdk » (Linux)
"
fi

if command -v mvn > /dev/null 2>&1; then
    echo "  mvn     : $(mvn -v 2>&1 | sed -n '1p')"
else
    MISSING="${MISSING}  - Maven 3.9.6 ou plus récent : https://maven.apache.org, ou « brew install maven » (macOS), ou « sudo apt install maven » (Linux)
"
fi

if command -v python3 > /dev/null 2>&1; then
    if python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)'; then
        echo "  python3 : $(python3 --version 2>&1)"
    else
        MISSING="${MISSING}  - Python 3.10 ou plus récent (version trouvée : $(python3 --version 2>&1))
"
    fi
else
    MISSING="${MISSING}  - Python 3.10 ou plus récent : https://www.python.org, ou « brew install python » (macOS), ou « sudo apt install python3 python3-venv » (Linux)
"
fi

if [ -n "$MISSING" ]; then
    printf 'Il manque :\n%s' "$MISSING" >&2
    echo "Installez-les, puis relancez scripts/setup.sh." >&2
    exit 1
fi

# ---------------------------------------------------------------------------
echo "[2/5] Environnement Python (.venv)"
if [ -x .venv/bin/python ]; then
    echo "  .venv existe déjà : conservé."
elif [ -e .venv ]; then
    fail ".venv existe mais est incomplet (pas de .venv/bin/python). Supprimez-le (rm -rf .venv), puis relancez scripts/setup.sh."
else
    python3 -m venv .venv || fail "création de .venv impossible (sous Linux, installez le paquet python3-venv)."
    echo "  .venv créé."
fi

# ---------------------------------------------------------------------------
echo "[3/5] Dépendances Python (requirements.txt, dans .venv)"
.venv/bin/python -m pip install --disable-pip-version-check -q -r requirements.txt \
    || fail "installation de requirements.txt impossible (connexion Internet nécessaire la première fois)."
echo "  $(.venv/bin/python -m pip list --disable-pip-version-check 2>/dev/null | grep -E '^(grpcio|grpcio-tools|protobuf) ' | tr -s ' ' | tr '\n' ';' | sed 's/;$//; s/;/ ; /g')"

# ---------------------------------------------------------------------------
echo "[4/5] Code gRPC Python (generated/)"
scripts/gen_python.sh | sed 's/^/  /'
[ "${PIPESTATUS[0]}" -eq 0 ] || fail "génération du code Python impossible."

# ---------------------------------------------------------------------------
echo "[5/5] Compilation et tests Java (mvn package)"
TMP_BASE="${TMPDIR:-/tmp}"
LOG_DIR="$(mktemp -d "${TMP_BASE%/}/miniflower-setup.XXXXXX")" || exit 1
for project in monolith coordinator; do
    printf '  %s/ ... ' "$project"
    if (cd "$project" && mvn -B package) > "$LOG_DIR/$project.log" 2>&1; then
        tests="$(grep -E "Tests run: [0-9]+, Failures" "$LOG_DIR/$project.log" | sed -n '$p' | sed -E 's/.*Tests run: ([0-9]+).*/\1/')"
        jar="$(ls "$project"/target/*.jar 2>/dev/null | grep -v '/original-' | sed -n '1p')"
        echo "OK (${tests:-?} tests, $jar)"
    else
        echo "ÉCHEC"
        sed -n '/ERROR/p' "$LOG_DIR/$project.log" | sed -n '1,15p' | sed 's/^/    /' >&2
        fail "mvn package a échoué dans $project/ (log complet : $LOG_DIR/$project.log ; connexion Internet nécessaire la première fois)."
    fi
done
rm -rf "$LOG_DIR"

echo
echo "Tout est prêt. Pour la suite :"
echo "  scripts/test_all.sh      tous les tests (unitaires et intégration)"
echo "  scripts/demo.sh          la démo finale dans un seul terminal"
