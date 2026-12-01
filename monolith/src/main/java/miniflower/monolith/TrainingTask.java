package miniflower.monolith;

/**
 * Configuration of a training round sent to a participant:
 * job concerned, round number, parameters of the current global model and learningRate.
 *
 * <p>A STOP task also uses this class (jobId = -1, round = 0, no parameters),
 * because the queue of a {@link Node} contains {@code TrainingTask} objects.</p>
 */
public class TrainingTask extends Task {

    private final int jobId;
    private final int round;
    private final float[] value;
    private final float learningRate;

    public TrainingTask(int taskId, int nodeId, TaskType type,
                        int jobId, int round, float[] value, float learningRate) {
        super(taskId, nodeId, type);
        this.jobId = jobId;
        this.round = round;
        this.value = value == null ? new float[0] : value.clone();
        this.learningRate = learningRate;
    }

    public int getRound() {
        return round;
    }

    /** Parameters of the global model to train (copy: the task cannot be modified). */
    public float[] getValues() {
        return value.clone();
    }

    /** Job the task belongs to. */
    public int getJobId() {
        return jobId;
    }

    /** learningRate of the job, copied into each task. */
    public float getLearningRate() {
        return learningRate;
    }
}
