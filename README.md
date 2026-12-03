# Minimal Federated Learning Framework

Prototype of a Federated Learning platform with two implementations:
- `monolith/` — single-process Python baseline (standard library only)
- `distributed/` + `contracts/` — distributed gRPC system with a **Python** coordinator, a **Java** participant A, a **Python** participant B, and a **Python** management CLI

## Run the distributed version (WSL + Docker Compose)

Requires Docker Desktop with WSL integration enabled for your Ubuntu distro (Java, Maven, and Python gRPC tools are built inside the containers).

```powershell
# From Windows PowerShell, enter the repo and start WSL
cd D:\GitHub\Project2_SSS
wsl
```

```bash
# 1. Build (first run or after changes) and start the coordinator + two participants
docker compose up -d --build coordinator participant-a participant-b

# 2. Register both participants and check their stream connections
docker compose run --rm --build cli register A
docker compose run --rm cli register B
docker compose run --rm cli list

# 3. Create a job (prints Job ID), start it, and check status
docker compose run --rm cli create --rounds 1 --initial 0 --step-size 1 --strategy mean
JOB_ID='paste-full-job-id-here'
docker compose run --rm cli start "$JOB_ID"
docker compose run --rm cli status "$JOB_ID"

# 4. View coordinator & participant logs, then stop everything
docker compose logs coordinator participant-a participant-b
docker compose down
```

Participant A (Java) uses samples `8, 12` (local mean `10`) and participant B (Python) uses `28, 32` (local mean `30`), giving global parameter `20`. Both workers receive tasks over gRPC and send back their own local parameter. `create` also supports `--rounds N` and `--strategy mean|median|min|max`.

## Run the distributed interoperability tests locally

With Python, the packages in `requirements.txt`, Java 21, and Maven installed, run these commands from the repository root in PowerShell:

```powershell
mvn -f distributed/participants/java/pom.xml package
$generatedStubs = (New-Item -ItemType Directory -Force .venv/generated-stubs).FullName
python -m grpc_tools.protoc -I contracts "--python_out=$generatedStubs" "--grpc_python_out=$generatedStubs" contracts/federated_learning.proto
$env:PYTHONPATH = $generatedStubs
python -B -m unittest -v test_interop
```

## Run the monolith

### Locally with Python (3.10+)

```powershell
python -B -m unittest monolith.test_monolith -v
python -B -m monolith
```

### Or with Docker Compose

```bash
docker compose run --rm --build monolith
```

Sample interactive session (matches the distributed demo above):

```text
register A 8 12
register B 28 32
create 0 1
status experiment-1
start experiment-1
train experiment-1
status experiment-1
train experiment-1
status experiment-1
quit
```

## Project map

- [compose.yaml](compose.yaml) — orchestrates the coordinator, participants, CLI, and monolith containers
- [contracts/federated_learning.proto](contracts/federated_learning.proto) — shared gRPC service and Protocol Buffers messages
- [distributed/coordinator/](distributed/coordinator/coordinator.py) — Python gRPC coordinator and job state
- [distributed/participants/java/](distributed/participants/java/Dockerfile) — Java worker A (`Dockerfile` + `pom.xml`)
- [distributed/participants/](distributed/participants/participant.py) — Python worker B
- [distributed/client/](distributed/client/Dockerfile) — Python management CLI (`cli.py` + `Dockerfile`)
- [monolith/](monolith/Dockerfile) — single-process Python baseline, unit tests, and `Dockerfile`
- [requirements.txt](requirements.txt) — Python dependencies (`grpcio`, `protobuf`, `grpcio-tools`)
- `docs/diagrams/` — draw.io architecture, class, protocol, sequence, and workflow diagrams
- [docs/ai-prompts.md](docs/ai-prompts.md) — AI prompt log (deliverable to fill before submission)
