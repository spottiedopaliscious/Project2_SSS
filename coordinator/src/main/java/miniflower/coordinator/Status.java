package miniflower.coordinator;

/**
 * États possibles d'un {@link Job} ou d'une {@link Task}.
 */
public enum Status {
    /** Créé, pas encore démarré (job), ou déposée dans la file du participant, pas encore remise (tâche). */
    PENDING,
    /** En cours : job démarré, ou tâche remise au participant via GetTrainingTask. */
    IN_PROGRESS,
    /** Terminé avec succès (job), ou résultat accepté (tâche). */
    FINISHED,
    /** Arrêté volontairement (prévu par le diagramme, non utilisé). */
    STOPPED,
    /** Échec : délai du round dépassé, participant retiré ou erreur d'agrégation. */
    FAILED
}
