package miniflower.coordinator;

import java.util.Objects;

/**
 * Réponse de {@link Coordinator#getTrainingTask(int)} : l'un des 3 états, plus la tâche s'il y en a une.
 *
 * @param state état de la demande
 * @param task  la tâche remise ; présente seulement si {@code state == TASK}
 */
public record TaskPoll(State state, TrainingTask task) {

    /** Les 3 réponses possibles à « as-tu une tâche pour moi ? ». */
    public enum State {
        /** Aucun participant inscrit avec cet id. */
        NOT_REGISTERED,
        /** Inscrit, mais aucune tâche à remettre. */
        NO_TASK,
        /** Une tâche est remise. */
        TASK
    }

    public TaskPoll {
        Objects.requireNonNull(state, "state");
        if ((state == State.TASK) != (task != null)) {
            throw new IllegalArgumentException("Une tâche est jointe si et seulement si l'état est TASK.");
        }
    }
}
