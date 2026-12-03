"""Interactive management session for the single-process baseline."""

from cmd import Cmd

from .core import Coordinator, ExperimentStatus, Participant, TrainingConfiguration


class ManagementSession(Cmd):
    intro = "Federated learning monolith. Type help for commands."
    prompt = "fl> "

    def __init__(self) -> None:
        super().__init__()
        self._coordinator = Coordinator()

    def do_register(self, argument: str) -> None:
        """register PARTICIPANT_ID SAMPLE [SAMPLE ...]"""
        values = argument.split()
        if len(values) < 2:
            raise ValueError("Usage: register PARTICIPANT_ID SAMPLE [SAMPLE ...]")
        participant_id, *sample_values = values
        participant = Participant(participant_id, tuple(map(float, sample_values)))
        self._coordinator.register_participant(participant)
        print(f"Registered {participant.id}.", file=self.stdout)

    def do_create(self, argument: str) -> None:
        """create INITIAL_PARAMETER STEP_SIZE"""
        values = argument.split()
        if len(values) != 2:
            raise ValueError("Usage: create INITIAL_PARAMETER STEP_SIZE")
        initial_parameter, step_size = map(float, values)
        configuration = TrainingConfiguration(initial_parameter, step_size)
        experiment_id = self._coordinator.create_experiment(configuration)
        self._print_status(self._coordinator.status_of(experiment_id))

    def do_start(self, argument: str) -> None:
        """start EXPERIMENT_ID"""
        experiment_id = self._experiment_id(argument, "start")
        self._coordinator.start_experiment(experiment_id)
        self._print_status(self._coordinator.status_of(experiment_id))

    def do_train(self, argument: str) -> None:
        """train EXPERIMENT_ID -- run one pending participant's local task"""
        experiment_id = self._experiment_id(argument, "train")
        task = self._coordinator.task_for(experiment_id)
        participant = self._coordinator.participant_for(task.participant_id)
        result = participant.train(task)
        self._coordinator.record_result(result)
        print(f"{result.participant_id} submitted {result.parameter:g}.", file=self.stdout)
        self._print_status(self._coordinator.status_of(experiment_id))

    def do_status(self, argument: str) -> None:
        """status EXPERIMENT_ID"""
        experiment_id = self._experiment_id(argument, "status")
        self._print_status(self._coordinator.status_of(experiment_id))

    def do_quit(self, argument: str) -> bool:
        """quit -- end the current session"""
        return True

    def do_EOF(self, argument: str) -> bool:
        print(file=self.stdout)
        return True

    def emptyline(self) -> None:
        """Leave state unchanged on a blank command."""

    def onecmd(self, line: str) -> bool | None:
        try:
            return super().onecmd(line)
        except ValueError as error:
            print(f"Error: {error}", file=self.stdout)
            return None

    def _print_status(self, status: ExperimentStatus) -> None:
        print(
            f"{status.experiment_id}: {status.state.value} "
            f"({status.received}/{status.expected} contributions)",
            file=self.stdout,
        )
        print(
            f"  Initial parameter: {status.configuration.initial_parameter:g}, "
            f"step size: {status.configuration.step_size:g}",
            file=self.stdout,
        )
        if status.global_parameter is not None:
            print(f"  Global parameter: {status.global_parameter:g}", file=self.stdout)

    @staticmethod
    def _experiment_id(argument: str, command: str) -> str:
        parts = argument.split()
        if len(parts) != 1:
            raise ValueError(f"Usage: {command} EXPERIMENT_ID")
        return parts[0]
