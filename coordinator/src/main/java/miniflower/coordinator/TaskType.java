package miniflower.coordinator;

/**
 * Types de tâche qu'un participant peut recevoir.
 */
public enum TaskType {
    /** Entraîner le modèle localement et renvoyer le résultat. */
    TRAIN,
    /**
     * Arrêter le participant. Gardé pour rester fidèle au diagramme ; le coordinateur distribué
     * n'en envoie pas (un processus participant s'arrête avec Ctrl+C).
     */
    STOP
}
