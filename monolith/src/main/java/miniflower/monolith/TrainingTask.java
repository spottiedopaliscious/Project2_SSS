package miniflower.monolith;

/**
 * Configuration d'un round d'entraînement envoyée à un participant :
 * job concerné, numéro du round, paramètres du modèle global courant et learningRate.
 *
 * <p>Une tâche STOP utilise aussi cette classe (jobId = -1, round = 0, sans paramètres),
 * car la file d'attente d'un {@link Node} contient des {@code TrainingTask}.</p>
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

    /** Paramètres du modèle global à entraîner (copie : la tâche ne peut pas être modifiée). */
    public float[] getValues() {
        return value.clone();
    }

    /** Job auquel appartient la tâche. */
    public int getJobId() {
        return jobId;
    }

    /** learningRate du job, copié dans chaque tâche. */
    public float getLearningRate() {
        return learningRate;
    }
}
