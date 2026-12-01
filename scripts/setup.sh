#!/usr/bin/env bash
# Prepares the whole project after cloning the repository:
#   1. checks that java (17 or newer), mvn and python3 (3.10 or newer) are installed;
#   2. creates the Python environment .venv if it does not exist;
#   3. installs requirements.txt in .venv (grpcio, grpcio-tools, protobuf);
#   4. generates the Python gRPC code in generated/ (scripts/gen_python.sh);
#   5. compiles and tests monolith/ and coordinator/ (mvn package), which produces the jars.
#
# Installs nothing on the system: only in .venv and in the target/ folders.
# Run again on a repository that is already set up, it breaks nothing (it simply redoes steps 3 to 5).
#
# Usage, from any folder:
#   scripts/setup.sh
#
# Exit codes: 0 = everything is ready; 1 = a tool is missing or a step failed.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 1

case "${1:-}" in
    "") ;;
    -h | --help) echo "Usage: scripts/setup.sh (no option)"; exit 0 ;;
    *) echo "Error: unknown option: $1 (no option expected)" >&2; exit 2 ;;
esac

fail() {
    echo "Error: $1" >&2
    exit 1
}

# ---------------------------------------------------------------------------
echo "[1/5] Checking the tools"
MISSING=""

if command -v java > /dev/null 2>&1; then
    JAVA_MAJOR="$(java -version 2>&1 | sed -n '1s/.*version "\([0-9][0-9]*\).*/\1/p')"
    if [ -z "$JAVA_MAJOR" ] || [ "$JAVA_MAJOR" -lt 17 ]; then
        MISSING="${MISSING}  - Java 17 or newer (version found: $(java -version 2>&1 | sed -n '1p'))
"
    else
        echo "  java    : $(java -version 2>&1 | sed -n '1p')"
    fi
else
    MISSING="${MISSING}  - Java 17 or newer (JDK): https://adoptium.net, or \"brew install openjdk@21\" (macOS), or \"sudo apt install openjdk-21-jdk\" (Linux)
"
fi

if command -v mvn > /dev/null 2>&1; then
    echo "  mvn     : $(mvn -v 2>&1 | sed -n '1p')"
else
    MISSING="${MISSING}  - Maven 3.9.6 or newer: https://maven.apache.org, or \"brew install maven\" (macOS), or \"sudo apt install maven\" (Linux)
"
fi

if command -v python3 > /dev/null 2>&1; then
    if python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)'; then
        echo "  python3 : $(python3 --version 2>&1)"
    else
        MISSING="${MISSING}  - Python 3.10 or newer (version found: $(python3 --version 2>&1))
"
    fi
else
    MISSING="${MISSING}  - Python 3.10 or newer: https://www.python.org, or \"brew install python\" (macOS), or \"sudo apt install python3 python3-venv\" (Linux)
"
fi

if [ -n "$MISSING" ]; then
    printf 'Missing:\n%s' "$MISSING" >&2
    echo "Install them, then run scripts/setup.sh again." >&2
    exit 1
fi

# ---------------------------------------------------------------------------
echo "[2/5] Python environment (.venv)"
if [ -x .venv/bin/python ]; then
    echo "  .venv already exists: kept."
elif [ -e .venv ]; then
    fail ".venv exists but is incomplete (no .venv/bin/python). Delete it (rm -rf .venv), then run scripts/setup.sh again."
else
    python3 -m venv .venv || fail "cannot create .venv (on Linux, install the python3-venv package)."
    echo "  .venv created."
fi

# ---------------------------------------------------------------------------
echo "[3/5] Python dependencies (requirements.txt, in .venv)"
.venv/bin/python -m pip install --disable-pip-version-check -q -r requirements.txt \
    || fail "cannot install requirements.txt (an Internet connection is needed the first time)."
echo "  $(.venv/bin/python -m pip list --disable-pip-version-check 2>/dev/null | grep -E '^(grpcio|grpcio-tools|protobuf) ' | tr -s ' ' | tr '\n' ';' | sed 's/;$//; s/;/ ; /g')"

# ---------------------------------------------------------------------------
echo "[4/5] Python gRPC code (generated/)"
scripts/gen_python.sh | sed 's/^/  /'
[ "${PIPESTATUS[0]}" -eq 0 ] || fail "cannot generate the Python code."

# ---------------------------------------------------------------------------
echo "[5/5] Java build and tests (mvn package)"
TMP_BASE="${TMPDIR:-/tmp}"
LOG_DIR="$(mktemp -d "${TMP_BASE%/}/miniflower-setup.XXXXXX")" || exit 1
for project in monolith coordinator; do
    printf '  %s/ ... ' "$project"
    if (cd "$project" && mvn -B package) > "$LOG_DIR/$project.log" 2>&1; then
        tests="$(grep -E "Tests run: [0-9]+, Failures" "$LOG_DIR/$project.log" | sed -n '$p' | sed -E 's/.*Tests run: ([0-9]+).*/\1/')"
        jar="$(ls "$project"/target/*.jar 2>/dev/null | grep -v '/original-' | sed -n '1p')"
        echo "OK (${tests:-?} tests, $jar)"
    else
        echo "FAILED"
        sed -n '/ERROR/p' "$LOG_DIR/$project.log" | sed -n '1,15p' | sed 's/^/    /' >&2
        fail "mvn package failed in $project/ (full log: $LOG_DIR/$project.log; an Internet connection is needed the first time)."
    fi
done
rm -rf "$LOG_DIR"

echo
echo "Everything is ready. Next:"
echo "  scripts/test_all.sh      all the tests (unit and integration)"
echo "  scripts/demo.sh          the final demo in a single terminal"
