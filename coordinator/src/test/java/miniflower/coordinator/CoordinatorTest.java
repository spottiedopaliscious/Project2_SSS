package miniflower.coordinator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import miniflower.coordinator.strategy.MeanStrategy;

/**
 * Tests of the Coordinator without a network: the participants are simulated by direct calls
 * to getTrainingTask and submitResult (what the RPCs of the same name do).
 */
class CoordinatorTest {

    private static final float DELTA = 1e-6f;

    private final ManualClock clock = new ManualClock();
    private final Coordinator coordinator = new Coordinator(new MeanStrategy(), Duration.ofSeconds(30), clock);

    // ----- Helpers -----

    /** Registers A (id 1) and B (id 2), then creates and starts a job. */
    private int startJobWithAandB(int numRounds, float learningRate) {
        assertTrue(coordinator.register(new Node(1, "A")));
        assertTrue(coordinator.register(new Node(2, "B")));
        int jobId = coordinator.createJob(numRounds, learningRate);
        coordinator.startJob(jobId);
        return jobId;
    }

    /**
     * Simulated local training (done by the Python participant in the real system):
     * w_local = w + learningRate × (mean of the local data − w).
     */
    private static float[] localUpdate(TrainingTask task, float localMean) {
        float[] w = task.getValues();
        float[] local = new float[w.length];
        for (int i = 0; i < w.length; i++) {
            local[i] = w[i] + task.getLearningRate() * (localMean - w[i]);
        }
        return local;
    }

    /** A participant checks its queue, trains and sends back its result. */
    private SubmitOutcome participantPlaysRound(int nodeId, float localMean) {
        TaskPoll poll = coordinator.getTrainingTask(nodeId);
        assertEquals(TaskPoll.State.TASK, poll.state(), "participant " + nodeId + " should receive a task");
        TrainingTask task = poll.task();
        return coordinator.submitResult(nodeId, task.getJobId(), task.getRound(), localUpdate(task, localMean));
    }

    private static float w0(Job job) {
        return job.getGlobalModel().toArray()[0];
    }

    // ----- Scenarios -----

    @Test
    @DisplayName("Demo: A sends back 10, B sends back 30, the global model is (10 + 30) / 2 = 20")
    void twoParticipantsGive20() {
        int jobId = startJobWithAandB(1, 1.0f);

        SubmitOutcome a = participantPlaysRound(1, 10f);
        assertTrue(a.accepted());
        assertTrue(a.message().contains("1/2"), a.message());
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId));

        SubmitOutcome b = participantPlaysRound(2, 30f);
        assertTrue(b.accepted());
        assertTrue(b.message().contains("2/2"), b.message());

        Job job = coordinator.getJob(jobId);
        assertEquals(Status.FINISHED, job.getStatus());
        assertEquals(20f, w0(job), DELTA);
        assertEquals(2, job.getResultCount());
        assertNull(job.getFailureReason());
        for (TrainingTask task : job.getTasks()) {
            assertEquals(Status.FINISHED, task.getTaskStatus());
        }
    }

    @Test
    @DisplayName("getTrainingTask: not registered, then no task, then a task (which becomes IN_PROGRESS and leaves the queue)")
    void getTrainingTaskThreeStates() {
        TaskPoll unknown = coordinator.getTrainingTask(1);
        assertEquals(TaskPoll.State.NOT_REGISTERED, unknown.state());
        assertNull(unknown.task());

        coordinator.register(new Node(1, "A"));
        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(1).state());

        int jobId = coordinator.createJob(1, 1.0f);
        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(1).state(), "job created but not started");
        coordinator.startJob(jobId);
        TrainingTask deposited = coordinator.getJob(jobId).getTasks().get(0);
        assertEquals(Status.PENDING, deposited.getTaskStatus(), "in the queue, the task waits");

        TaskPoll poll = coordinator.getTrainingTask(1);
        assertEquals(TaskPoll.State.TASK, poll.state());
        TrainingTask task = poll.task();
        assertEquals(deposited, task);
        assertEquals(Status.IN_PROGRESS, task.getTaskStatus(), "remise au participant");
        assertEquals(TaskType.TRAIN, task.getTaskType());
        assertEquals(jobId, task.getJobId());
        assertEquals(1, task.getRound());
        assertArrayEquals(new float[]{0f}, task.getValues(), DELTA);
        assertEquals(1.0f, task.getLearningRate(), DELTA);

        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(1).state(), "the task has left the queue");
    }

    @Test
    @DisplayName("An ignored result returns \"not accepted\" with the reason, without an error")
    void ignoredResultsAreNotAccepted() {
        int jobId = startJobWithAandB(1, 1.0f);
        TrainingTask taskA = coordinator.getTrainingTask(1).task();
        coordinator.register(new Node(3, "C")); // registered after the start: not in the job

        SubmitOutcome wrongRound = coordinator.submitResult(1, jobId, 2, new float[]{10f});
        assertFalse(wrongRound.accepted());
        assertEquals("ignored: the current round is 1", wrongRound.message());

        assertEquals("ignored: unknown job", coordinator.submitResult(1, 42, 1, new float[]{10f}).message());
        assertEquals("ignored: this participant is not part of the job",
                coordinator.submitResult(3, jobId, 1, new float[]{10f}).message());
        assertEquals("ignored: 1 value(s) expected",
                coordinator.submitResult(1, jobId, 1, new float[]{10f, 11f}).message());

        assertTrue(coordinator.submitResult(1, jobId, 1, localUpdate(taskA, 10f)).accepted());
        SubmitOutcome duplicate = coordinator.submitResult(1, jobId, 1, new float[]{99f});
        assertFalse(duplicate.accepted());
        assertEquals("ignored: result already received for this round", duplicate.message());

        participantPlaysRound(2, 30f);
        SubmitOutcome late = coordinator.submitResult(2, jobId, 1, new float[]{30f});
        assertFalse(late.accepted());
        assertEquals("ignored: the job is FINISHED", late.message());

        // The ignored results changed nothing: (10 + 30) / 2 = 20.
        assertEquals(20f, w0(coordinator.getJob(jobId)), DELTA);
    }

    @Test
    @DisplayName("Several rounds, learningRate = 0.5: 10 after round 1, then 15 after round 2")
    void multiRoundWithHalfLearningRate() {
        int jobId = startJobWithAandB(2, 0.5f);

        // Round 1: w = 0; A sends back 0 + 0.5 × (10 − 0) = 5, B sends back 0 + 0.5 × (30 − 0) = 15.
        participantPlaysRound(1, 10f);
        participantPlaysRound(2, 30f);
        Job job = coordinator.getJob(jobId);
        assertEquals(Status.IN_PROGRESS, job.getStatus());
        assertEquals(2, job.getCurrentRound());
        assertEquals(10f, w0(job), DELTA);
        assertEquals(0, job.getResultCount(), "the round 2 results start again from zero");

        // Round 2: the new tasks contain the global model obtained in round 1.
        TaskPoll pollA = coordinator.getTrainingTask(1);
        assertEquals(2, pollA.task().getRound());
        assertArrayEquals(new float[]{10f}, pollA.task().getValues(), DELTA);
        coordinator.submitResult(1, jobId, 2, localUpdate(pollA.task(), 10f));   // 10
        participantPlaysRound(2, 30f);                                            // 20

        assertEquals(Status.FINISHED, job.getStatus());
        assertEquals(15f, w0(job), DELTA);
    }

    @Test
    @DisplayName("Round timeout exceeded: job FAILED with the reason, remaining task never handed over, late result ignored")
    void roundTimeoutFailsJob() {
        int jobId = startJobWithAandB(1, 1.0f);
        int pendingJob = coordinator.createJob(1, 1.0f); // never started: not affected by the timeout
        participantPlaysRound(1, 10f);                   // A answers, B never answers

        clock.advance(Duration.ofSeconds(29));
        coordinator.checkRoundTimeouts();
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId), "29 s: still within the delay");

        clock.advance(Duration.ofSeconds(2));
        coordinator.checkRoundTimeouts();
        Job job = coordinator.getJob(jobId);
        assertEquals(Status.FAILED, job.getStatus());
        assertEquals("round 1: timeout of 30 s exceeded, no answer from: [2]", job.getFailureReason());
        assertEquals(Status.PENDING, coordinator.getJobStatus(pendingJob));

        // B's task is still in its queue, but its job is no longer IN_PROGRESS: it is not handed over.
        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(2).state());
        SubmitOutcome late = coordinator.submitResult(2, jobId, 1, new float[]{30f});
        assertFalse(late.accepted());
        assertEquals("ignored: the job is FAILED", late.message());

        List<TrainingTask> tasks = job.getTasks();
        assertEquals(Status.FINISHED, tasks.get(0).getTaskStatus(), "A's task: result accepted before the failure");
        assertEquals(Status.FAILED, tasks.get(1).getTaskStatus(), "B's task: never finished");
    }

    @Test
    @DisplayName("The delay starts again from zero at each round")
    void roundTimerRestartsEachRound() {
        int jobId = startJobWithAandB(2, 1.0f);
        clock.advance(Duration.ofSeconds(20));
        participantPlaysRound(1, 10f);
        participantPlaysRound(2, 30f); // end of round 1 at t = 20 s, round 2 starts

        clock.advance(Duration.ofSeconds(25)); // t = 45 s: 25 s into round 2
        coordinator.checkRoundTimeouts();
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId));

        clock.advance(Duration.ofSeconds(6)); // 31 s into round 2
        coordinator.checkRoundTimeouts();
        assertEquals(Status.FAILED, coordinator.getJobStatus(jobId));
        assertEquals("round 2: timeout of 30 s exceeded, no answer from: [1, 2]",
                coordinator.getJob(jobId).getFailureReason());
    }

    @Test
    @DisplayName("Removing a participant during a job: the job becomes FAILED with a reason")
    void removeNodeFailsJob() {
        int jobId = startJobWithAandB(1, 1.0f);
        coordinator.removeNode(2);

        assertEquals(Status.FAILED, coordinator.getJobStatus(jobId));
        assertEquals("participant 2 (B) was removed", coordinator.getJob(jobId).getFailureReason());
        assertEquals(1, coordinator.getListOfNodes().size());
        assertEquals(TaskPoll.State.NOT_REGISTERED, coordinator.getTrainingTask(2).state());
    }

    @Test
    @DisplayName("Errors: unknown job, cannot start, invalid parameters, id already used")
    void errors() {
        assertThrows(JobNotFoundException.class, () -> coordinator.startJob(42));
        assertThrows(JobNotFoundException.class, () -> coordinator.getJob(42));
        assertThrows(JobNotFoundException.class, () -> coordinator.getJobStatus(42));

        int jobId = coordinator.createJob(1, 1.0f);
        IllegalStateException noParticipant = assertThrows(IllegalStateException.class, () -> coordinator.startJob(jobId));
        assertTrue(noParticipant.getMessage().contains("no participant"), noParticipant.getMessage());
        assertEquals(Status.PENDING, coordinator.getJobStatus(jobId));

        assertTrue(coordinator.register(new Node(1, "A")));
        assertFalse(coordinator.register(new Node(1, "A bis")), "id already used");
        coordinator.startJob(jobId);
        assertThrows(IllegalStateException.class, () -> coordinator.startJob(jobId), "already started");

        assertThrows(IllegalArgumentException.class, () -> coordinator.createJob(0, 1.0f));
        assertThrows(IllegalArgumentException.class, () -> coordinator.createJob(1, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new Coordinator(new MeanStrategy(), Duration.ZERO));
    }

    @Test
    @DisplayName("Registration refused for an id lower than 1 (0 is also the value of a proto3 field that was not set)")
    void registerRejectsIdBelowOne() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> coordinator.register(new Node(0, "Zero")));
        assertEquals("The participant identifier must be at least 1 (received: 0).", zero.getMessage());
        assertThrows(IllegalArgumentException.class, () -> coordinator.register(new Node(-1, "Minus one")));
        assertTrue(coordinator.getListOfNodes().isEmpty(), "neither of them is registered");

        assertTrue(coordinator.register(new Node(1, "A")), "id 1 is still accepted");
    }
}
