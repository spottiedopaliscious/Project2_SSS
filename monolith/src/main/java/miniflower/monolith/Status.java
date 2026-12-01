package miniflower.monolith;

/**
 * Possible states of a {@link Job} or of a {@link Task}.
 */
public enum Status {
    /** Created, not started yet (job) or not sent yet (task). */
    PENDING,
    /** In progress: job started, or task sent to the participant. */
    IN_PROGRESS,
    /** Finished successfully. */
    FINISHED,
    /** Stopped on purpose (planned in the diagram, not used by the monolith). */
    STOPPED,
    /** Failed, for example when a participant is removed during the job. */
    FAILED
}
