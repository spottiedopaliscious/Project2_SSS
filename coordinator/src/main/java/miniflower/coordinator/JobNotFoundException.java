package miniflower.coordinator;

/**
 * Thrown when no job has the requested identifier.
 * The gRPC layer translates it into the {@code NOT_FOUND} code.
 */
public class JobNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JobNotFoundException(int jobId) {
        super("No job with id " + jobId + ".");
    }
}
