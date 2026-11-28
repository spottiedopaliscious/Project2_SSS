#!/usr/bin/env bash
# Régénère le code Python gRPC à partir de proto/federated.proto.
#
# Le code est écrit dans un seul dossier, generated/ (à la racine du dépôt),
# partagé par les participants (participant/) et par le client de gestion (cli/).
# Ce dossier n'est pas versionné (.gitignore) : on le recrée avec ce script,
# par exemple après chaque modification du .proto.
#
# Utilisation, depuis n'importe quel dossier :
#   scripts/gen_python.sh
#
# Le compilateur utilisé est celui de grpcio-tools, installé dans le venv du projet
# (.venv). Pour utiliser un autre interpréteur : PYTHON=/chemin/vers/python scripts/gen_python.sh

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PYTHON="${PYTHON:-$ROOT/.venv/bin/python}"
PROTO_DIR="$ROOT/proto"
OUT_DIR="$ROOT/generated"

if [ ! -x "$PYTHON" ]; then
    echo "Erreur : interpréteur Python introuvable : $PYTHON" >&2
    echo "Créez le venv puis installez les dépendances :" >&2
    echo "  python3 -m venv .venv && .venv/bin/python -m pip install -r requirements.txt" >&2
    exit 1
fi

if ! "$PYTHON" -c "import grpc_tools" 2>/dev/null; then
    echo "Erreur : grpcio-tools n'est pas installé pour $PYTHON" >&2
    echo "  $PYTHON -m pip install -r requirements.txt" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"

# federated_pb2.py      : messages et enums
# federated_pb2_grpc.py : stub CoordinatorServiceStub (client)
# federated_pb2.pyi     : types, pour l'éditeur
"$PYTHON" -m grpc_tools.protoc \
    -I "$PROTO_DIR" \
    --python_out="$OUT_DIR" \
    --pyi_out="$OUT_DIR" \
    --grpc_python_out="$OUT_DIR" \
    "$PROTO_DIR/federated.proto"

echo "Code Python généré dans $OUT_DIR :"
ls -1 "$OUT_DIR" | grep '^federated_pb2' | sed 's/^/  /'
