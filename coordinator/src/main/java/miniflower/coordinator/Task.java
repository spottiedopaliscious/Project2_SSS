package miniflower.coordinator;

import java.util.Objects;

/**
 * Generic task addressed to a participant: identifier, target participant, type and status.
 *
 * <p>Life cycle: {@code PENDING} (put in the participant's queue) → {@code IN_PROGRESS}
 * (handed over via GetTrainingTask) → {@code FINISHED} (result accepted) or {@code FAILED} (job failed).</p>
 */
public class Task {

    private final int taskId;
    private final int nodeId;
    private final TaskType type;
    /** volatile: the status can be read by a thread other than the one that changed it. */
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

    /** Identifier of the task (used in the messages). */
    public int getTaskId() {
        return taskId;
    }

    /** Identifier of the target participant (used by {@code dispatchTaskToNode}). */
    public int getNodeId() {
        return nodeId;
    }

    /** Status update, reserved for the coordinator (same package). */
    void setStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status");
    }
}
