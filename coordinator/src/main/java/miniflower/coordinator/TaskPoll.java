package miniflower.coordinator;

import java.util.Objects;

/**
 * Answer of {@link Coordinator#getTrainingTask(int)}: one of the 3 states, plus the task if there is one.
 *
 * @param state state of the request
 * @param task  the task handed over; present only if {@code state == TASK}
 */
public record TaskPoll(State state, TrainingTask task) {

    /** The 3 possible answers to "do you have a task for me?". */
    public enum State {
        /** No participant registered with this id. */
        NOT_REGISTERED,
        /** Registered, but no task to hand over. */
        NO_TASK,
        /** A task is handed over. */
        TASK
    }

    public TaskPoll {
        Objects.requireNonNull(state, "state");
        if ((state == State.TASK) != (task != null)) {
            throw new IllegalArgumentException("A task is attached if and only if the state is TASK.");
        }
    }
}
