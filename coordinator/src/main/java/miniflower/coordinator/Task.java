package miniflower.coordinator;

import java.util.Objects;

/**
 * Tâche générique adressée à un participant : identifiant, participant visé, type et statut.
 *
 * <p>Cycle de vie : {@code PENDING} (déposée dans la file du participant) → {@code IN_PROGRESS}
 * (remise via GetTrainingTask) → {@code FINISHED} (résultat accepté) ou {@code FAILED} (job en échec).</p>
 */
public class Task {

    private final int taskId;
    private final int nodeId;
    private final TaskType type;
    /** volatile : le statut peut être lu par un autre thread que celui qui l'a modifié. */
    private volatile Status status;

    public Task(int taskId, int nodeId, TaskType type) {
        this.taskId = taskId;
        this.nodeId = nodeId;
        this.type = Objects.requireNonNull(type, "type");
        this.status = Status.PENDING;
    }

    public TaskType getTaskType() {
        return type;
    }

    public Status getTaskStatus() {
        return status;
    }

    /** Identifiant de la tâche (utilisé dans les messages). */
    public int getTaskId() {
        return taskId;
    }

    /** Identifiant du participant destinataire (utilisé par {@code dispatchTaskToNode}). */
    public int getNodeId() {
        return nodeId;
    }

    /** Mise à jour du statut, réservée au coordinateur (même paquetage). */
    void setStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status");
    }
}
