package miniflower.coordinator;

/**
 * Levée quand aucun job ne porte l'identifiant demandé.
 * La couche gRPC la traduit en code {@code NOT_FOUND}.
 */
public class JobNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JobNotFoundException(int jobId) {
        super("Aucun job avec l'id " + jobId + ".");
    }
}
