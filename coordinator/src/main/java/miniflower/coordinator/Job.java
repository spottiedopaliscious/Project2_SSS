package miniflower.coordinator;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import miniflower.coordinator.model.Model;

/**
 * A federated training: its rounds, its status, the tasks sent,
 * the results of the current round and the global model.
 *
 * <p>Composition: a job is created only by the {@link Coordinator}
 * (constructor visible in the package only), and its tasks belong to it.
 * The update methods are package-private too:
 * only the coordinator calls them, always under its lock.</p>
 */
public class Job {

    /** Initial model: a single parameter, w0 = 0.0. */
    private static final float[] INITIAL_MODEL = {0.0f};

    private final int jobId;
    private volatile Status status;
    private final int numRounds;
    private volatile int currentRound;
    private volatile Model globalModel;
    private final List<TrainingTask> tasks = new CopyOnWriteArrayList<>();
    /** Results of the current round only, indexed by participant identifier. */
    private final Map<Integer, float[]> results = new ConcurrentHashMap<>();
    private final float learningRate;
    /** Participants registered when the job was started (unmodifiable list). */
    private volatile List<Integer> participantIds = List.of();
    /** Start time of the current round, in milliseconds (coordinator's clock). */
    private volatile long roundStartMillis;
    /** Failure reason when the job is FAILED; {@code null} otherwise. */
    private volatile String failureReason;

    Job(int jobId, int numRounds, float learningRate) {
        if (numRounds < 1) {
            throw new IllegalArgumentException("The number of rounds must be at least 1 (received: " + numRounds + ").");
        }
        if (!(learningRate > 0) || Float.isInfinite(learningRate)) {
            throw new IllegalArgumentException("The learningRate must be a strictly positive number (received: " + learningRate + ").");
        }
        this.jobId = jobId;
        this.numRounds = numRounds;
        this.learningRate = learningRate;
        this.status = Status.PENDING;
        this.currentRound = 0;
        this.globalModel = Model.fromArray(INITIAL_MODEL);
    }

    // ----- Methods from the diagram -----

    public Status getStatus() {
        return status;
    }

    public Model getGlobalModel() {
        return globalModel;
    }

    // ----- Read access (for Coordinator.getJob and the GetTrainingStatus answer) -----

    public int getJobId() {
        return jobId;
    }

    public int getNumRounds() {
        return numRounds;
    }

    /** Current round (0 as long as the job has not been started). */
    public int getCurrentRound() {
        return currentRound;
    }

    public float getLearningRate() {
        return learningRate;
    }

    /** Participants of the job (empty as long as the job has not been started). */
    public List<Integer> getParticipantIds() {
        return participantIds;
    }

    /** All the tasks sent for this job, all rounds included (unmodifiable list). */
    public List<TrainingTask> getTasks() {
        return List.copyOf(tasks);
    }

    /** Number of results received for the current round. */
    public int getResultCount() {
        return results.size();
    }

    /** Failure reason if the job is FAILED (e.g. round timeout exceeded); {@code null} otherwise. */
    public String getFailureReason() {
        return failureReason;
    }

    // ----- Updates (reserved for the Coordinator, called under its lock) -----

    void setStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    void setCurrentRound(int currentRound) {
        this.currentRound = currentRound;
    }

    void setParticipantIds(List<Integer> participantIds) {
        this.participantIds = List.copyOf(participantIds);
    }

    void addTask(TrainingTask task) {
        tasks.add(Objects.requireNonNull(task, "task"));
    }

    void addResult(int nodeId, float[] result) {
        results.put(nodeId, result.clone());
    }

    /** Copy of the results received for the current round. */
    Map<Integer, float[]> getResults() {
        return new HashMap<>(results);
    }

    void clearResults() {
        results.clear();
    }

    void setGlobalModel(Model globalModel) {
        this.globalModel = Objects.requireNonNull(globalModel, "globalModel");
    }

    long getRoundStartMillis() {
        return roundStartMillis;
    }

    void setRoundStartMillis(long roundStartMillis) {
        this.roundStartMillis = roundStartMillis;
    }

    void setFailureReason(String failureReason) {
        this.failureReason = failureReason;
    }
}
