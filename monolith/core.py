
from dataclasses import dataclass, field
from enum import Enum
from math import isfinite
from statistics import mean


class ExperimentState(str, Enum):
    CREATED = "Created"
    RUNNING = "Running"
    COMPLETED = "Completed"


@dataclass(frozen=True)
class TrainingConfiguration:
    initial_parameter: float
    step_size: float

    def __post_init__(self) -> None:
        if not isfinite(self.initial_parameter):
            raise ValueError("The initial parameter must be finite.")
        if not 0 < self.step_size <= 1:
            raise ValueError("The step size must be greater than 0 and at most 1.")


@dataclass(frozen=True)
class TrainingTask:
    experiment_id: str
    participant_id: str
    configuration: TrainingConfiguration


@dataclass(frozen=True)
class TrainingResult:
    experiment_id: str
    participant_id: str
    parameter: float


@dataclass(frozen=True)
class Participant:
    id: str
    _samples: tuple[float, ...] = field(repr=False)

    def __post_init__(self) -> None:
        if not self.id or any(character.isspace() for character in self.id):
            raise ValueError("A participant ID must be a nonempty token.")
        if not self._samples or not all(isfinite(sample) for sample in self._samples):
            raise ValueError("A participant needs at least one finite sample and only finite samples.")

    def train(self, task: TrainingTask) -> TrainingResult:
        if task.participant_id != self.id:
            raise ValueError("The task belongs to another participant.")

        local_mean = mean(self._samples)
        configuration = task.configuration
        # Interpolate between the initial parameter and the local mean.
        parameter = (
            (1 - configuration.step_size) * configuration.initial_parameter
            + configuration.step_size * local_mean
        )
        return TrainingResult(task.experiment_id, self.id, parameter)


@dataclass(frozen=True)
class ExperimentStatus:
    experiment_id: str
    state: ExperimentState
    configuration: TrainingConfiguration
    received: int
    expected: int
    global_parameter: float | None


class Experiment:
    def __init__(self, experiment_id: str, configuration: TrainingConfiguration) -> None:
        self.id = experiment_id
        self.configuration = configuration
        self._state = ExperimentState.CREATED
        self._selected_participants: tuple[str, ...] = ()
        self._contributions: dict[str, float] = {}
        self._global_parameter: float | None = None

    def start(self, participant_ids: tuple[str, ...]) -> None:
        if self._state is not ExperimentState.CREATED:
            raise ValueError(f"{self.id} can only be started from the Created state.")
        if len(participant_ids) < 2:
            raise ValueError("Register at least two participants before starting.")

        self._selected_participants = participant_ids
        self._state = ExperimentState.RUNNING

    def task_for(self, participant_id: str | None = None) -> TrainingTask:
        self._require_running()
        if participant_id is None:
            participant_id = next(
                selected_id
                for selected_id in self._selected_participants
                if selected_id not in self._contributions
            )
        self._require_pending_participant(participant_id)
        return TrainingTask(self.id, participant_id, self.configuration)

    def accept(self, result: TrainingResult) -> None:
        self._require_running()
        self._require_pending_participant(result.participant_id)
        if not isfinite(result.parameter):
            raise ValueError("The submitted model parameter must be finite.")

        self._contributions[result.participant_id] = result.parameter
        if len(self._contributions) == len(self._selected_participants):
            self._global_parameter = mean(self._contributions.values())
            self._state = ExperimentState.COMPLETED

    def status(self) -> ExperimentStatus:
        return ExperimentStatus(
            experiment_id=self.id,
            state=self._state,
            configuration=self.configuration,
            received=len(self._contributions),
            expected=len(self._selected_participants),
            global_parameter=self._global_parameter,
        )

    def _require_running(self) -> None:
        if self._state is not ExperimentState.RUNNING:
            raise ValueError(f"{self.id} must be Running to process training work.")

    def _require_pending_participant(self, participant_id: str) -> None:
        if participant_id not in self._selected_participants:
            raise ValueError(f"{participant_id} is not selected for {self.id}.")
        if participant_id in self._contributions:
            raise ValueError(f"{participant_id} has already contributed to {self.id}.")


class Coordinator:
    def __init__(self) -> None:
        self._participants: dict[str, Participant] = {}
        self._experiments: dict[str, Experiment] = {}

    def register_participant(self, participant: Participant) -> None:
        if participant.id in self._participants:
            raise ValueError(f"{participant.id} is already registered.")
        self._participants[participant.id] = participant

    def participant_for(self, participant_id: str) -> Participant:
        participant = self._participants.get(participant_id)
        if participant is None:
            raise ValueError(f"Unknown participant {participant_id}.")
        return participant

    def create_experiment(self, configuration: TrainingConfiguration) -> str:
        experiment_id = f"experiment-{len(self._experiments) + 1}"
        self._experiments[experiment_id] = Experiment(experiment_id, configuration)
        return experiment_id

    def start_experiment(self, experiment_id: str) -> None:
        self._experiment_for(experiment_id).start(tuple(self._participants))

    def task_for(self, experiment_id: str, participant_id: str | None = None) -> TrainingTask:
        return self._experiment_for(experiment_id).task_for(participant_id)

    def record_result(self, result: TrainingResult) -> None:
        self._experiment_for(result.experiment_id).accept(result)

    def status_of(self, experiment_id: str) -> ExperimentStatus:
        return self._experiment_for(experiment_id).status()

    def _experiment_for(self, experiment_id: str) -> Experiment:
        experiment = self._experiments.get(experiment_id)
        if experiment is None:
            raise ValueError(f"Unknown experiment {experiment_id}.")
        return experiment
