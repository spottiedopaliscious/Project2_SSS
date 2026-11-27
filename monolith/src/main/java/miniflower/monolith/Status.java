package miniflower.monolith;

/**
 * États possibles d'un {@link Job} ou d'une {@link Task}.
 */
public enum Status {
    /** Créé, pas encore démarré (job) ou pas encore envoyé (tâche). */
    PENDING,
    /** En cours : job démarré, ou tâche envoyée au participant. */
    IN_PROGRESS,
    /** Terminé avec succès. */
    FINISHED,
    /** Arrêté volontairement (prévu par le diagramme, non utilisé par le monolithe). */
    STOPPED,
    /** Échec, par exemple quand un participant est retiré pendant le job. */
    FAILED
}
