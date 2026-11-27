package miniflower.coordinator;

import java.util.Objects;

/**
 * Réponse de {@link Coordinator#submitResult(int, int, int, float[])} : le résultat est-il accepté, et pourquoi.
 *
 * @param accepted {@code true} si le résultat compte pour le round ; {@code false} s'il est ignoré
 * @param message  explication, par exemple « résultat 1/2 reçu pour le round 1 »
 *                 ou « ignoré : le round courant est 2 »
 */
public record SubmitOutcome(boolean accepted, String message) {

    public SubmitOutcome {
        Objects.requireNonNull(message, "message");
    }
}
