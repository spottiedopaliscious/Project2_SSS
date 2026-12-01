package miniflower.coordinator;

/**
 * Types of task a participant can receive.
 */
public enum TaskType {
    /** Train the model locally and send back the result. */
    TRAIN,
    /**
     * Stop the participant. Kept to stay faithful to the diagram; the distributed coordinator
     * never sends it (a participant process is stopped with Ctrl+C).
     */
    STOP
}
