package miniflower.coordinator;

/**
 * Configuration of a training round handed over to a participant:
 * job concerned, round number, parameters of the current global model and learningRate.
 *
 * <p>This is the business object. The matching network message is {@code FederatedProto.TrainingTask}:
 * the gRPC layer converts one into the other.</p>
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
