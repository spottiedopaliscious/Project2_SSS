"""In-memory coordinator state. Callers perform each state transition without awaiting."""

from dataclasses import dataclass
from decimal import Decimal, localcontext
from math import copysign, isfinite
from statistics import mean
from uuid import uuid4

import grpc

import federated_learning_pb2 as messages


class Rejected(Exception):
    def __init__(self, code: grpc.StatusCode, details: str):
        super().__init__(details)
        self.code = code
        self.details = details


@dataclass(frozen=True)
class Submission:
    outcome: int
    status: messages.JobStatus
    next_tasks: list[messages.TrainingTask]


def numeric_order(value: float) -> tuple[float, float]:
    return value, copysign(1, value)


def decimal_mean(values: list[float]) -> float:
    # Match the former coordinator's decimal averaging and avoid overflow when summing large values.
    with localcontext(prec=34):
        return float(mean(Decimal(str(value)) for value in values))


def median(values: list[float]) -> float:
    ordered = sorted(values, key=numeric_order)
    middle = len(ordered) // 2
    if len(ordered) % 2:
        return ordered[middle]
    return decimal_mean(ordered[middle - 1:middle + 1])


AGGREGATE = {
    messages.AGGREGATION_STRATEGY_MEAN: decimal_mean,
    messages.AGGREGATION_STRATEGY_MEDIAN: median,
    messages.AGGREGATION_STRATEGY_MIN: lambda values: min(values, key=numeric_order),
    messages.AGGREGATION_STRATEGY_MAX: lambda values: max(values, key=numeric_order),
}


class TrainingJob:
    def __init__(self, job_id: str, config: messages.TrainingConfig):
        self.job_id = job_id
        self.config = config
        self.state = messages.JOB_STATE_CREATED
        self.selected_participants: tuple[str, ...] = ()
        self.current_round = 0
        self.results_by_round: dict[int, dict[str, float]] = {}
        self.global_parameter: float | None = None

    def start(self, participant_ids: tuple[str, ...]) -> list[messages.TrainingTask]:
        if self.state != messages.JOB_STATE_CREATED or len(participant_ids) < 2:
            raise Rejected(grpc.StatusCode.FAILED_PRECONDITION,
                           "Start requires a Created job and at least two registered participants.")
        self.selected_participants = participant_ids
        self.state = messages.JOB_STATE_RUNNING
        return self.open_round()

    def pending_task(self, participant_id: str) -> messages.TrainingTask | None:
        if (self.state == messages.JOB_STATE_RUNNING
                and participant_id in self.selected_participants
                and participant_id not in self.results_by_round[self.current_round]):
            return self.task_for(participant_id)
        return None

    def accept(self, result: messages.TrainingResult) -> Submission:
        participant_id = result.participant_id
        round_results = self.results_by_round.get(result.round_number, {})
        if participant_id in round_results:
            if round_results[participant_id] == result.local_parameter:
                return Submission(messages.SUBMISSION_OUTCOME_ALREADY_ACCEPTED, self.status(), [])
            raise Rejected(grpc.StatusCode.ALREADY_EXISTS,
                           "A different result was already accepted for this participant and round.")

        if (self.state != messages.JOB_STATE_RUNNING or result.round_number != self.current_round
                or participant_id not in self.selected_participants):
            raise Rejected(grpc.StatusCode.FAILED_PRECONDITION,
                           "A new contribution requires a selected participant in the active round.")

        round_results[participant_id] = result.local_parameter
        next_tasks = []
        if len(round_results) == len(self.selected_participants):
            values = [round_results[participant] for participant in self.selected_participants]
            self.global_parameter = AGGREGATE[self.config.aggregation_strategy](values)
            if self.current_round == self.config.num_rounds:
                self.state = messages.JOB_STATE_COMPLETED
            else:
                next_tasks = self.open_round()
        return Submission(messages.SUBMISSION_OUTCOME_ACCEPTED, self.status(), next_tasks)

    def status(self) -> messages.JobStatus:
        status = messages.JobStatus(
            job_id=self.job_id,
            state=self.state,
            config=self.config,
            selected_participant_ids=self.selected_participants,
            current_round=self.current_round,
            received_contributions=len(self.results_by_round.get(self.current_round, {})),
        )
        if self.global_parameter is not None:
            status.global_parameter = self.global_parameter
        return status

    def open_round(self) -> list[messages.TrainingTask]:
        self.current_round += 1
        self.results_by_round[self.current_round] = {}
        return [self.task_for(participant_id) for participant_id in self.selected_participants]

    def task_for(self, participant_id: str) -> messages.TrainingTask:
        starting_parameter = self.global_parameter
        if starting_parameter is None:
            starting_parameter = self.config.initial_parameter
        return messages.TrainingTask(
            job_id=self.job_id,
            participant_id=participant_id,
            round_number=self.current_round,
            starting_parameter=starting_parameter,
            step_size=self.config.step_size,
        )


def require_id(value: str, label: str) -> None:
    if not value or any(character.isspace() for character in value):
        raise Rejected(grpc.StatusCode.INVALID_ARGUMENT, f"{label} must be a nonempty token.")


class CoordinatorState:
    def __init__(self):
        self.participants: dict[str, None] = {}
        self.jobs: dict[str, TrainingJob] = {}

    def register(self, participant_id: str) -> None:
        require_id(participant_id, "Participant ID")
        if participant_id in self.participants:
            raise Rejected(grpc.StatusCode.ALREADY_EXISTS, "Participant is already registered.")
        self.participants[participant_id] = None

    def participant_ids(self) -> tuple[str, ...]:
        return tuple(self.participants)

    def require_participant(self, participant_id: str) -> None:
        require_id(participant_id, "Participant ID")
        if participant_id not in self.participants:
            raise Rejected(grpc.StatusCode.NOT_FOUND, f"Unknown participant {participant_id}")

    def create(self, config: messages.TrainingConfig) -> TrainingJob:
        if (config.num_rounds < 1 or not config.HasField("initial_parameter")
                or not isfinite(config.initial_parameter) or not 0 < config.step_size <= 1
                or config.aggregation_strategy not in AGGREGATE):
            raise Rejected(grpc.StatusCode.INVALID_ARGUMENT,
                           "Provide a positive round count, a finite initial parameter, "
                           "a step size in (0, 1], and a supported aggregation strategy.")
        job_id = f"job-{uuid4()}"
        job = TrainingJob(job_id, config)
        self.jobs[job_id] = job
        return job

    def job(self, job_id: str) -> TrainingJob:
        require_id(job_id, "Job ID")
        job = self.jobs.get(job_id)
        if job is None:
            raise Rejected(grpc.StatusCode.NOT_FOUND, f"Unknown job {job_id}")
        return job

    def submit(self, result: messages.TrainingResult) -> Submission:
        require_id(result.job_id, "Job ID")
        require_id(result.participant_id, "Participant ID")
        if (result.round_number < 1 or not result.HasField("local_parameter")
                or not isfinite(result.local_parameter)):
            raise Rejected(grpc.StatusCode.INVALID_ARGUMENT,
                           "A positive round and a finite model value are required.")
        self.require_participant(result.participant_id)
        return self.job(result.job_id).accept(result)

    def pending_tasks(self, participant_id: str) -> list[messages.TrainingTask]:
        tasks = []
        for job in self.jobs.values():
            task = job.pending_task(participant_id)
            if task is not None:
                tasks.append(task)
        return tasks
