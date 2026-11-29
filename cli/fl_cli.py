"""Management Client (CLI) de la version distribuée (phase 2).

Client gRPC du coordinateur, utilisé pour piloter l'apprentissage fédéré : inscrire les
participants, les lister, créer et démarrer un job, puis consulter son statut et le
résultat global.

Une commande = un appel RPC, puis le programme se termine. Seule exception : watch, qui
répète GetTrainingStatus chaque seconde jusqu'à la fin du job.

Lancement, depuis la racine du dépôt (venv activé, code généré avec scripts/gen_python.sh) :
    python cli/fl_cli.py register --id 1 --name A
    python cli/fl_cli.py list
    python cli/fl_cli.py create-job --rounds 1 --learning-rate 1.0
    python cli/fl_cli.py start --job 1
    python cli/fl_cli.py status --job 1
    python cli/fl_cli.py watch --job 1
"""

import argparse
import sys
import time
from datetime import datetime
from pathlib import Path

# Le code gRPC généré se trouve dans un seul dossier, generated/ (à la racine du dépôt),
# partagé avec les participants (participant/). On l'ajoute au chemin d'import.
GENERATED_DIR = Path(__file__).resolve().parent.parent / "generated"
sys.path.insert(0, str(GENERATED_DIR))

try:
    import grpc
except ImportError:
    sys.exit("Erreur : le module grpc est introuvable. Activez le venv du projet "
             "(source .venv/bin/activate) et installez les dépendances "
             "(python -m pip install -r requirements.txt).")

try:
    import federated_pb2 as pb
    import federated_pb2_grpc as pb_grpc
except ImportError:
    sys.exit(f"Erreur : code gRPC introuvable dans {GENERATED_DIR}. "
             "Générez-le avec : scripts/gen_python.sh")

DEFAULT_COORDINATOR = "localhost:50051"
DEFAULT_LEARNING_RATE = 1.0
# Durée maximale d'un appel gRPC, en secondes (au-delà : DEADLINE_EXCEEDED).
RPC_TIMEOUT = 5.0
# Secondes entre deux appels à GetTrainingStatus (commande watch).
WATCH_INTERVAL = 1.0

# Codes de sortie du programme. Le code 2 (option invalide) est donné par argparse.
EXIT_OK = 0
EXIT_RPC_ERROR = 1
EXIT_INTERRUPTED = 130  # Ctrl+C : convention des shells (128 + numéro de SIGINT)

# Limites des champs int32 du .proto (id, job, nombre de rounds).
INT32_MIN, INT32_MAX = -2**31, 2**31 - 1

# Explication courte des codes d'erreur gRPC (section 3 de l'architecture distribuée).
ERROR_EXPLANATIONS = {
    grpc.StatusCode.ALREADY_EXISTS: "cet élément existe déjà",
    grpc.StatusCode.NOT_FOUND: "élément introuvable",
    grpc.StatusCode.FAILED_PRECONDITION: "action impossible dans l'état actuel",
    grpc.StatusCode.INVALID_ARGUMENT: "paramètre refusé par le coordinateur",
    grpc.StatusCode.UNAVAILABLE: "coordinateur indisponible",
    grpc.StatusCode.DEADLINE_EXCEEDED: "pas de réponse dans le délai",
}

# Statuts après lesquels un job n'évolue plus : la commande watch s'arrête.
FINAL_STATUSES = (pb.STATUS_FINISHED, pb.STATUS_FAILED)


# ---------------------------------------------------------------------------
# Affichage
# ---------------------------------------------------------------------------

def format_number(value):
    """Affiche un nombre reçu en float 32 bits.

    0.1 arrive comme 0.10000000149... : on arrondit à 6 décimales, seulement pour l'affichage.
    """
    return str(round(value, 6))


def format_params(model):
    """Les paramètres d'un modèle, ex. « w0 = 20.0 » ou « w0 = 20.0, w1 = 5.0 »."""
    return ", ".join(f"{param.type} = {format_number(param.value)}" for param in model.params)


def format_model(model):
    """Un modèle entre crochets, ex. « [w0 = 20.0] »."""
    return f"[{format_params(model)}]"


def format_ids(ids):
    """Une liste d'identifiants, ex. « [1, 2] »."""
    return "[" + ", ".join(str(value) for value in ids) + "]"


def status_name(status):
    """Nom lisible d'un statut : STATUS_FINISHED → FINISHED."""
    try:
        return pb.Status.Name(status).removeprefix("STATUS_")
    except ValueError:
        return f"inconnu ({status})"


def format_table(headers, rows):
    """Un petit tableau texte, colonnes alignées à gauche."""
    widths = [max(len(cell) for cell in column) for column in zip(headers, *rows)]

    def line(cells):
        return "  " + " | ".join(cell.ljust(width) for cell, width in zip(cells, widths)).rstrip()

    separator = "  " + "-+-".join("-" * width for width in widths)
    return "\n".join([line(headers), separator] + [line(row) for row in rows])


def final_lines(response):
    """Résultat final (job FINISHED) ou motif de l'échec (job FAILED) ; rien pour les autres statuts."""
    if response.status == pb.STATUS_FINISHED:
        return [f"Résultat final : {format_params(response.global_model)}"]
    if response.status == pb.STATUS_FAILED:
        return [f"Motif de l'échec : {response.failure_reason or 'non précisé'}"]
    return []


def format_status(response):
    """Texte affiché par la commande status, à partir de la réponse de GetTrainingStatus."""
    if response.current_round > 0:
        round_text = f"{response.current_round} / {response.num_rounds}"
        results = (f"{response.results_received} / {len(response.participant_ids)} "
                   f"pour le round {response.current_round}")
    else:
        round_text = f"0 / {response.num_rounds} (job pas encore démarré)"
        results = "aucun (job pas encore démarré)"
    participants = (format_ids(response.participant_ids) if response.participant_ids
                    else "aucun (fixés au démarrage du job)")
    rows = [
        ("Statut", status_name(response.status)),
        ("Round", round_text),
        ("learningRate", format_number(response.learning_rate)),
        ("Participants", participants),
        ("Résultats reçus", results),
        ("Modèle global", format_model(response.global_model)),
    ]
    width = max(len(label) for label, _ in rows)
    lines = [f"Job {response.job_id}"]
    lines += [f"  {label:<{width}} : {value}" for label, value in rows]
    lines += final_lines(response)
    return "\n".join(lines)


def summary_line(response):
    """Le statut d'un job sur une seule ligne (commande watch)."""
    status = status_name(response.status)
    if response.current_round == 0:
        return f"Job {response.job_id} : {status}, pas encore démarré (en attente de la commande start)"
    return (f"Job {response.job_id} : {status}, round {response.current_round}/{response.num_rounds}, "
            f"résultats reçus {response.results_received}/{len(response.participant_ids)}, "
            f"modèle global {format_model(response.global_model)}")


def error_message(error, coordinator):
    """Traduit une erreur gRPC en message compréhensible (deux lignes, sans trace Python)."""
    code = error.code()
    if code == grpc.StatusCode.UNAVAILABLE:
        text = (f"coordinateur injoignable à l'adresse {coordinator}. "
                "Vérifiez qu'il est lancé et la valeur de --coordinator.")
    elif code == grpc.StatusCode.DEADLINE_EXCEEDED:
        text = f"le coordinateur ({coordinator}) n'a pas répondu dans les {RPC_TIMEOUT:g} s."
    else:
        # Les autres messages viennent du coordinateur, déjà en français
        # (ex. « Aucun job avec l'id 42. »).
        text = error.details() or "erreur sans description."
    explanation = ERROR_EXPLANATIONS.get(code)
    code_text = f"code gRPC {code.name}" + (f" : {explanation}" if explanation else "")
    return f"Erreur : {text}\n({code_text})"


# ---------------------------------------------------------------------------
# Commandes : chacune reçoit le stub du coordinateur et les options lues
# ---------------------------------------------------------------------------

def next_step(args, command):
    """Commande suggérée pour l'étape suivante, avec l'adresse du coordinateur si elle a été changée."""
    option = "" if args.coordinator == DEFAULT_COORDINATOR else f" --coordinator {args.coordinator}"
    return f"python cli/fl_cli.py {command}{option}"


def get_status(stub, job_id):
    """Appel du RPC GetTrainingStatus."""
    return stub.GetTrainingStatus(pb.GetTrainingStatusRequest(job_id=job_id), timeout=RPC_TIMEOUT)


def cmd_register(stub, args):
    """register --id N --name NOM → RegisterParticipant (id et nom seulement, jamais de données)."""
    request = pb.RegisterParticipantRequest(participant_id=args.id, name=args.name)
    participant = stub.RegisterParticipant(request, timeout=RPC_TIMEOUT).participant
    print(f"Participant inscrit : id {participant.participant_id}, nom {participant.name}.")
    return EXIT_OK


def cmd_list(stub, args):
    """list → ListParticipants : tableau id / nom."""
    participants = stub.ListParticipants(pb.ListParticipantsRequest(), timeout=RPC_TIMEOUT).participants
    if not participants:
        print("Aucun participant inscrit.")
        return EXIT_OK
    print(f"{len(participants)} participant(s) inscrit(s) :")
    print(format_table(["id", "nom"], [[str(p.participant_id), p.name] for p in participants]))
    return EXIT_OK


def cmd_create_job(stub, args):
    """create-job --rounds N [--learning-rate X] → CreateJob ; affiche le job_id."""
    request = pb.CreateJobRequest(num_rounds=args.rounds, learning_rate=args.learning_rate)
    job_id = stub.CreateJob(request, timeout=RPC_TIMEOUT).job_id
    print(f"Job créé : job_id = {job_id} ({request.num_rounds} round(s), "
          f"learningRate = {format_number(request.learning_rate)}, statut PENDING).")
    print(f"Pour le démarrer : {next_step(args, f'start --job {job_id}')}")
    return EXIT_OK


def cmd_start(stub, args):
    """start --job N → StartTraining : statut et participants du job."""
    response = stub.StartTraining(pb.StartTrainingRequest(job_id=args.job), timeout=RPC_TIMEOUT)
    print(f"Job {response.job_id} démarré : statut {status_name(response.status)}, "
          f"{len(response.participant_ids)} participant(s) : {format_ids(response.participant_ids)}.")
    print(f"Pour suivre le job : {next_step(args, f'watch --job {response.job_id}')}")
    return EXIT_OK


def cmd_status(stub, args):
    """status --job N → GetTrainingStatus : statut complet, résultat final ou motif de l'échec."""
    print(format_status(get_status(stub, args.job)))
    return EXIT_OK


def cmd_watch(stub, args):
    """watch --job N → GetTrainingStatus chaque seconde, une ligne à chaque changement,
    jusqu'à FINISHED ou FAILED."""
    print(f"Suivi du job {args.job} : GetTrainingStatus toutes les {WATCH_INTERVAL:g} s, "
          "une ligne à chaque changement (Ctrl+C pour arrêter).", flush=True)
    last_line = None
    while True:
        response = get_status(stub, args.job)
        line = summary_line(response)
        if line != last_line:
            print(f"[{datetime.now():%H:%M:%S}] {line}", flush=True)
            last_line = line
        if response.status in FINAL_STATUSES:
            for final in final_lines(response):
                print(final)
            return EXIT_OK
        time.sleep(WATCH_INTERVAL)


# ---------------------------------------------------------------------------
# Options et programme principal
# ---------------------------------------------------------------------------

def int32(text):
    """Type argparse : un entier qui tient dans un champ int32 du .proto."""
    try:
        value = int(text)
    except ValueError:
        raise argparse.ArgumentTypeError(f"« {text} » n'est pas un nombre entier") from None
    if not INT32_MIN <= value <= INT32_MAX:
        raise argparse.ArgumentTypeError(
            f"{value} est hors limites (entier entre {INT32_MIN} et {INT32_MAX} attendu)")
    return value


def number(text):
    """Type argparse : un nombre (ex. 0.5)."""
    try:
        return float(text)
    except ValueError:
        raise argparse.ArgumentTypeError(f"« {text} » n'est pas un nombre") from None


def build_parser():
    coordinator_help = f"adresse du coordinateur (défaut : {DEFAULT_COORDINATOR})"
    # --coordinator est accepté avant ou après le nom de la commande. Après la commande, il n'a pas
    # de valeur par défaut (SUPPRESS) : sinon, il effacerait la valeur donnée avant la commande.
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--coordinator", default=argparse.SUPPRESS, help=coordinator_help)

    parser = argparse.ArgumentParser(
        prog="fl_cli.py",
        description="Management Client : client gRPC du coordinateur, pour piloter l'apprentissage "
                    "fédéré. Une commande = un appel RPC.")
    parser.add_argument("--coordinator", default=DEFAULT_COORDINATOR, help=coordinator_help)
    commands = parser.add_subparsers(dest="command", required=True, metavar="commande",
                                     title="commandes")

    register = commands.add_parser("register", parents=[common],
                                   help="inscrire un participant (RegisterParticipant)")
    register.add_argument("--id", type=int32, required=True,
                          help="identifiant du participant (le même que l'option --id du participant)")
    register.add_argument("--name", required=True, help="nom du participant, ex. A")
    register.set_defaults(handler=cmd_register)

    listing = commands.add_parser("list", parents=[common],
                                  help="lister les participants inscrits (ListParticipants)")
    listing.set_defaults(handler=cmd_list)

    create = commands.add_parser("create-job", parents=[common],
                                 help="créer un job, qui reste PENDING jusqu'à start (CreateJob)")
    create.add_argument("--rounds", type=int32, required=True, help="nombre de rounds (au moins 1)")
    create.add_argument("--learning-rate", type=number, default=DEFAULT_LEARNING_RATE,
                        help=f"taux d'apprentissage, strictement positif (défaut : {DEFAULT_LEARNING_RATE})")
    create.set_defaults(handler=cmd_create_job)

    start = commands.add_parser("start", parents=[common], help="démarrer un job (StartTraining)")
    start.add_argument("--job", type=int32, required=True, help="identifiant du job (donné par create-job)")
    start.set_defaults(handler=cmd_start)

    status = commands.add_parser("status", parents=[common],
                                 help="statut et résultat d'un job (GetTrainingStatus)")
    status.add_argument("--job", type=int32, required=True, help="identifiant du job")
    status.set_defaults(handler=cmd_status)

    watch = commands.add_parser("watch", parents=[common],
                                help="suivre un job chaque seconde jusqu'à FINISHED ou FAILED "
                                     "(GetTrainingStatus répété)")
    watch.add_argument("--job", type=int32, required=True, help="identifiant du job")
    watch.set_defaults(handler=cmd_watch)
    return parser


def parse_args(argv=None):
    return build_parser().parse_args(argv)


def main(argv=None, stub=None):
    """Lit les options, exécute la commande et renvoie le code de sortie.

    stub : faux stub du coordinateur, pour les tests ; sinon, un vrai canal gRPC vers --coordinator.
    """
    args = parse_args(argv)
    channel = None
    try:
        if stub is None:
            channel = grpc.insecure_channel(args.coordinator)
            stub = pb_grpc.CoordinatorServiceStub(channel)
        return args.handler(stub, args)
    except grpc.RpcError as error:
        print(error_message(error, args.coordinator), file=sys.stderr)
        return EXIT_RPC_ERROR
    except KeyboardInterrupt:
        print("Interrompu (Ctrl+C).", file=sys.stderr)
        return EXIT_INTERRUPTED
    finally:
        if channel is not None:
            channel.close()


if __name__ == "__main__":
    sys.exit(main())
