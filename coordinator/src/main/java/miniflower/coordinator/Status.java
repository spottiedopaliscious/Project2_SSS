package miniflower.coordinator;

/**
 * Possible states of a {@link Job} or of a {@link Task}.
 */
public enum Status {
    /** Created, not started yet (job), or put in the participant's queue, not handed over yet (task). */
    PENDING,
    /** In progress: job started, or task handed over to the participant via GetTrainingTask. */
    IN_PROGRESS,
    /** Finished successfully (job), or result accepted (task). */
    FINISHED,
    /** Stopped on purpose (planned in the diagram, not used). */
    STOPPED,
    /** Failed: round timeout exceeded, participant removed or aggregation error. */
    FAILED
}
