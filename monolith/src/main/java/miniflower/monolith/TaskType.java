package miniflower.monolith;

/**
 * Types of task a participant can receive.
 */
public enum TaskType {
    /** Train the model locally and send back the result. */
    TRAIN,
    /** Stop the participant's thread cleanly. */
    STOP
}
