package miniflower.monolith;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import miniflower.monolith.strategy.MeanStrategy;

class CoordinatorTest {

    private static final float DELTA = 1e-6f;
    private static final long TIMEOUT_MS = 5_000;

    private final Coordinator coordinator = new Coordinator(new MeanStrategy());
    private final List<Thread> threads = new ArrayList<>();

    @AfterEach
    void stopNodes() throws InterruptedException {
        for (Node node : coordinator.getListOfNodes()) {
            coordinator.removeNode(node.getId());
        }
        for (Thread thread : threads) {
            thread.join(TIMEOUT_MS);
            assertFalse(thread.isAlive(), "thread " + thread.getName() + " should have stopped");
        }
    }

    // ----- Helpers -----

    /** Registers a participant; if requested, starts it in its own thread. */
    private void addNode(int id, String name, List<Float> data, boolean startThread) {
        Node node = new Node(id, name, data, coordinator);
        assertTrue(coordinator.register(node));
        if (startThread) {
            Thread thread = new Thread(node, "node-" + id);
            thread.setDaemon(true);
            thread.start();
            threads.add(thread);
        }
    }

    /** Participants of the assignment's scenario. */
    private void addScenarioNodes(boolean startThreads) {
        addNode(1, "A", List.of(8f, 10f, 12f), startThreads);
        addNode(2, "B", List.of(18f, 20f, 22f), startThreads);
        addNode(3, "C", List.of(28f, 30f, 32f), startThreads);
    }

    private Status waitForEnd(int jobId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (coordinator.getJobStatus(jobId) == Status.IN_PROGRESS && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        return coordinator.getJobStatus(jobId);
    }

    // ----- Full scenarios (with threads) -----

    @Test
    @DisplayName("Assignment scenario: the participants send back 10, 20, 30 and the global model is 20")
    void scenarioGives20() throws InterruptedException {
        addScenarioNodes(true);
        int jobId = coordinator.createJob(1); // learningRate = 1.0 by default
        coordinator.startJob(jobId);

        assertEquals(Status.FINISHED, waitForEnd(jobId));
        Job job = coordinator.getJob(jobId);
        Map<Integer, float[]> results = job.getResults();
        assertArrayEquals(new float[]{10f}, results.get(1), DELTA);
        assertArrayEquals(new float[]{20f}, results.get(2), DELTA);
        assertArrayEquals(new float[]{30f}, results.get(3), DELTA);
        assertArrayEquals(new float[]{20f}, job.getGlobalModel().toArray(), DELTA);
        assertEquals(3, job.getTasks().size());
        for (TrainingTask task : job.getTasks()) {
            assertEquals(Status.FINISHED, task.getTaskStatus());
        }
    }

    @Test
    @DisplayName("Several rounds (learningRate = 0.5): 10 after round 1, then 15 after round 2")
    void twoRoundsConvergeTowards20() throws InterruptedException {
        addScenarioNodes(true);
        int jobId = coordinator.createJob(2, 0.5f);
        coordinator.startJob(jobId);

        assertEquals(Status.FINISHED, waitForEnd(jobId));
        Job job = coordinator.getJob(jobId);

        // The round 2 tasks carry the global model obtained after round 1.
        List<TrainingTask> round2 = job.getTasks().stream().filter(t -> t.getRound() == 2).toList();
        assertEquals(3, round2.size());
        for (TrainingTask task : round2) {
            assertArrayEquals(new float[]{10f}, task.getValues(), DELTA);
        }
        // Global model after round 2.
        assertArrayEquals(new float[]{15f}, job.getGlobalModel().toArray(), DELTA);
        assertEquals(2, job.getCurrentRound());
    }

    // ----- Coordinator rules (without threads: the results are sent by hand) -----

    @Test
    @DisplayName("A result from another round is ignored")
    void resultFromOtherRoundIsIgnored() {
        addScenarioNodes(false);
        int jobId = coordinator.createJob(1);
        coordinator.startJob(jobId);

        coordinator.submitResult(1, jobId, 2, new float[]{99f});
        assertTrue(coordinator.getJob(jobId).getResults().isEmpty());

        coordinator.submitResult(1, jobId, 1, new float[]{10f});
        coordinator.submitResult(2, jobId, 1, new float[]{20f});
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId));
        coordinator.submitResult(3, jobId, 1, new float[]{30f});

        assertEquals(Status.FINISHED, coordinator.getJobStatus(jobId));
        assertArrayEquals(new float[]{20f}, coordinator.getJob(jobId).getGlobalModel().toArray(), DELTA);
    }

    @Test
    @DisplayName("register refuses an id that is already used")
    void registerRefusesDuplicateId() {
        assertTrue(coordinator.register(new Node(1, "A", List.of(1f), coordinator)));
        assertFalse(coordinator.register(new Node(1, "Other", List.of(2f), coordinator)));
        assertEquals(1, coordinator.getListOfNodes().size());
    }

    @Test
    @DisplayName("startJob without participant: clear error, the job stays PENDING")
    void startWithoutParticipantFails() {
        int jobId = coordinator.createJob(1);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> coordinator.startJob(jobId));
        assertTrue(error.getMessage().contains("no participant"));
        assertEquals(Status.PENDING, coordinator.getJobStatus(jobId));
    }

    @Test
    @DisplayName("The job takes the participants registered at start, not those registered later")
    void participantsAreFixedAtStart() {
        addNode(1, "A", List.of(10f), false);
        int jobId = coordinator.createJob(1);
        coordinator.startJob(jobId);
        addNode(2, "B", List.of(20f), false);

        assertEquals(List.of(1), coordinator.getJob(jobId).getParticipantIds());
        coordinator.submitResult(2, jobId, 1, new float[]{20f}); // ignored: B is not in the job
        coordinator.submitResult(1, jobId, 1, new float[]{10f});

        assertEquals(Status.FINISHED, coordinator.getJobStatus(jobId));
        assertArrayEquals(new float[]{10f}, coordinator.getJob(jobId).getGlobalModel().toArray(), DELTA);
    }

    @Test
    @DisplayName("Removing a participant during a job sets the job to FAILED")
    void removingParticipantFailsJob() {
        addScenarioNodes(false);
        int jobId = coordinator.createJob(1);
        coordinator.startJob(jobId);

        coordinator.removeNode(2);

        assertEquals(Status.FAILED, coordinator.getJobStatus(jobId));
        assertEquals(2, coordinator.getListOfNodes().size());
    }

    @Test
    @DisplayName("Invalid job parameters and unknown job: clear errors")
    void invalidJobs() {
        assertThrows(IllegalArgumentException.class, () -> coordinator.createJob(0));
        assertThrows(IllegalArgumentException.class, () -> coordinator.createJob(1, 0f));
        assertThrows(IllegalArgumentException.class, () -> coordinator.getJobStatus(42));
    }
}
