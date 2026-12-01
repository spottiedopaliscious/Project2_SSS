#!/usr/bin/env bash
# Regenerates the Python gRPC code from proto/federated.proto.
#
# The code is written to a single folder, generated/ (at the root of the repository),
# shared by the participants (participant/) and by the management client (cli/).
# This folder is not versioned (.gitignore): it is recreated with this script,
# for example after each change to the .proto.
#
# Usage, from any folder:
#   scripts/gen_python.sh
#
# The compiler used is the one from grpcio-tools, installed in the project's venv
# (.venv). To use another interpreter: PYTHON=/path/to/python scripts/gen_python.sh

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PYTHON="${PYTHON:-$ROOT/.venv/bin/python}"
PROTO_DIR="$ROOT/proto"
OUT_DIR="$ROOT/generated"

if [ ! -x "$PYTHON" ]; then
    echo "Error: Python interpreter not found: $PYTHON" >&2
    echo "Create the venv then install the dependencies:" >&2
    echo "  python3 -m venv .venv && .venv/bin/python -m pip install -r requirements.txt" >&2
    exit 1
fi

if ! "$PYTHON" -c "import grpc_tools" 2>/dev/null; then
    echo "Error: grpcio-tools is not installed for $PYTHON" >&2
    echo "  $PYTHON -m pip install -r requirements.txt" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"

# federated_pb2.py      : messages and enums
# federated_pb2_grpc.py : CoordinatorServiceStub stub (client)
# federated_pb2.pyi     : types, for the editor
"$PYTHON" -m grpc_tools.protoc \
    -I "$PROTO_DIR" \
    --python_out="$OUT_DIR" \
    --pyi_out="$OUT_DIR" \
    --grpc_python_out="$OUT_DIR" \
    "$PROTO_DIR/federated.proto"

echo "Python code generated in $OUT_DIR:"
ls -1 "$OUT_DIR" | grep '^federated_pb2' | sed 's/^/  /'
