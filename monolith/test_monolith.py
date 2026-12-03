import subprocess
import sys
import unittest
from pathlib import Path

from monolith.core import (
    Coordinator,
    ExperimentState,
    Participant,
    TrainingConfiguration,
    TrainingResult,
)


class MonolithTests(unittest.TestCase):
    def setUp(self) -> None:
        self.coordinator = Coordinator()
        self.alice = Participant("A", (8, 12))
        self.bob = Participant("B", (28, 32))
        self.coordinator.register_participant(self.alice)
        self.coordinator.register_participant(self.bob)
        self.configuration = TrainingConfiguration(0, 1)
        self.experiment_id = self.coordinator.create_experiment(self.configuration)

    def test_create_and_start_are_separate(self) -> None:
        created = self.coordinator.status_of(self.experiment_id)
        self.assertEqual(created.state, ExperimentState.CREATED)
        self.assertEqual(created.configuration, self.configuration)
        self.assertEqual((created.received, created.expected), (0, 0))
        self.assertIsNone(created.global_parameter)
        with self.assertRaisesRegex(ValueError, "must be Running"):
            self.coordinator.task_for(self.experiment_id)

        self.coordinator.start_experiment(self.experiment_id)
        running = self.coordinator.status_of(self.experiment_id)
        self.assertEqual(running.state, ExperimentState.RUNNING)
        self.assertEqual((running.received, running.expected), (0, 2))

    def test_results_can_arrive_in_either_order(self) -> None:
        self.coordinator.start_experiment(self.experiment_id)
        for participant, expected_parameter in [(self.bob, 30), (self.alice, 10)]:
            task = self.coordinator.task_for(self.experiment_id, participant.id)
            self.assertEqual(task.configuration, self.configuration)
            result = participant.train(task)
            self.assertEqual(result.parameter, expected_parameter)
            self.coordinator.record_result(result)
            if participant is self.bob:
                status = self.coordinator.status_of(self.experiment_id)
                self.assertEqual(status.state, ExperimentState.RUNNING)
                self.assertEqual((status.received, status.expected), (1, 2))
                self.assertIsNone(status.global_parameter)

        completed = self.coordinator.status_of(self.experiment_id)
        self.assertEqual(completed.state, ExperimentState.COMPLETED)
        self.assertEqual((completed.received, completed.expected), (2, 2))
        self.assertEqual(completed.global_parameter, 20)

    def test_training_uses_the_configuration(self) -> None:
        experiment_id = self.coordinator.create_experiment(TrainingConfiguration(4, 0.5))
        self.coordinator.start_experiment(experiment_id)
        for participant, expected in [(self.alice, 7), (self.bob, 17)]:
            task = self.coordinator.task_for(experiment_id, participant.id)
            result = participant.train(task)
            self.assertEqual(result.parameter, expected)
            self.coordinator.record_result(result)
        self.assertEqual(self.coordinator.status_of(experiment_id).global_parameter, 12)
        self.assertEqual(
            self.coordinator.status_of(self.experiment_id).state, ExperimentState.CREATED
        )

    def test_three_participant_assignment_example(self) -> None:
        participants = (
            Participant("A", (10,)),
            Participant("B", (20,)),
            Participant("C", (30,)),
        )
        coordinator = Coordinator()
        for participant in participants:
            coordinator.register_participant(participant)
        experiment_id = coordinator.create_experiment(self.configuration)
        coordinator.start_experiment(experiment_id)
        for participant in participants:
            task = coordinator.task_for(experiment_id, participant.id)
            coordinator.record_result(participant.train(task))
        self.assertEqual(coordinator.status_of(experiment_id).global_parameter, 20)

    def test_start_requires_two_registered_participants(self) -> None:
        coordinator = Coordinator()
        coordinator.register_participant(self.alice)
        experiment_id = coordinator.create_experiment(self.configuration)
        with self.assertRaisesRegex(ValueError, "at least two"):
            coordinator.start_experiment(experiment_id)
        self.assertEqual(coordinator.status_of(experiment_id).state, ExperimentState.CREATED)

    def test_late_registration_does_not_change_membership(self) -> None:
        self.coordinator.start_experiment(self.experiment_id)
        self.coordinator.register_participant(Participant("C", (50,)))
        before = self.coordinator.status_of(self.experiment_id)
        with self.assertRaisesRegex(ValueError, "not selected"):
            self.coordinator.task_for(self.experiment_id, "C")
        with self.assertRaisesRegex(ValueError, "not selected"):
            self.coordinator.record_result(TrainingResult(self.experiment_id, "C", 50))
        self.assertEqual(self.coordinator.status_of(self.experiment_id), before)

        later_id = self.coordinator.create_experiment(self.configuration)
        self.coordinator.start_experiment(later_id)
        self.assertEqual(self.coordinator.status_of(later_id).expected, 3)

    def test_duplicate_submission_leaves_progress_unchanged(self) -> None:
        self.coordinator.start_experiment(self.experiment_id)
        task = self.coordinator.task_for(self.experiment_id, self.alice.id)
        result = self.alice.train(task)
        self.coordinator.record_result(result)
        before = self.coordinator.status_of(self.experiment_id)
        with self.assertRaisesRegex(ValueError, "already contributed"):
            self.coordinator.record_result(result)
        self.assertEqual(self.coordinator.status_of(self.experiment_id), before)

    def test_invalid_requests_preserve_state(self) -> None:
        self.coordinator.start_experiment(self.experiment_id)
        before = self.coordinator.status_of(self.experiment_id)
        with self.assertRaisesRegex(ValueError, "already registered"):
            self.coordinator.register_participant(Participant("A", (99,)))
        with self.assertRaisesRegex(ValueError, "Created"):
            self.coordinator.start_experiment(self.experiment_id)
        with self.assertRaisesRegex(ValueError, "Unknown experiment"):
            self.coordinator.record_result(TrainingResult("missing", "A", 10))
        with self.assertRaisesRegex(ValueError, "must be finite"):
            self.coordinator.record_result(TrainingResult(self.experiment_id, "A", float("nan")))
        self.assertEqual(self.coordinator.status_of(self.experiment_id), before)
        self.assertIs(self.coordinator.participant_for("A"), self.alice)

    def test_rejects_bad_inputs_and_misaddressed_task(self) -> None:
        with self.assertRaisesRegex(ValueError, "finite"):
            TrainingConfiguration(float("inf"), 1)
        for step_size in (0, 1.5, float("nan")):
            with self.subTest(step_size=step_size):
                with self.assertRaisesRegex(ValueError, "step size"):
                    TrainingConfiguration(0, step_size)
        for samples in ((), (float("inf"),)):
            with self.subTest(samples=samples):
                with self.assertRaisesRegex(ValueError, "finite sample"):
                    Participant("C", samples)

        self.coordinator.start_experiment(self.experiment_id)
        task = self.coordinator.task_for(self.experiment_id, "A")
        with self.assertRaisesRegex(ValueError, "another participant"):
            self.bob.train(task)


class ManagementSessionTests(unittest.TestCase):
    def test_cli_runs_reference_workflow(self) -> None:
        commands = "\n".join(
            [
                "register",
                "register A 8 12",
                "register B 28 32",
                "create 0 1",
                "status experiment-1",
                "start experiment-1",
                "train experiment-1",
                "",
                "status experiment-1",
                "train experiment-1",
                "status experiment-1",
                "train experiment-1",
                "quit",
                "",
            ]
        )
        run = subprocess.run(
            [sys.executable, "-B", "-m", "monolith"],
            input=commands,
            capture_output=True,
            text=True,
            cwd=Path(__file__).resolve().parents[1],
            timeout=10,
            check=True,
        )
        progress = [
            "Registered A.",
            "Registered B.",
            "experiment-1: Created (0/0 contributions)",
            "experiment-1: Running (0/2 contributions)",
            "A submitted 10.",
            "experiment-1: Running (1/2 contributions)",
            "B submitted 30.",
            "experiment-1: Completed (2/2 contributions)",
            "Global parameter: 20",
        ]
        cursor = 0
        for line in progress:
            cursor = run.stdout.index(line, cursor) + len(line)
        self.assertEqual(run.stdout.count("Running (1/2 contributions)"), 2)
        self.assertEqual(run.stdout.count("submitted"), 2)
        self.assertIn("Error:", run.stdout)
        self.assertEqual(run.stderr, "")


if __name__ == "__main__":
    unittest.main()
