package miniflower.coordinator;

import java.util.Objects;

/**
 * Answer of {@link Coordinator#submitResult(int, int, int, float[])}: is the result accepted, and why.
 *
 * @param accepted {@code true} if the result counts for the round; {@code false} if it is ignored
 * @param message  explanation, for example "result 1/2 received for round 1"
 *                 or "ignored: the current round is 2"
 */
public record SubmitOutcome(boolean accepted, String message) {

    public SubmitOutcome {
        Objects.requireNonNull(message, "message");
    }
}
