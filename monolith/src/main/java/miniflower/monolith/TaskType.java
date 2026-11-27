package miniflower.monolith;

/**
 * Types de tâche qu'un participant peut recevoir.
 */
public enum TaskType {
    /** Entraîner le modèle localement et renvoyer le résultat. */
    TRAIN,
    /** Arrêter proprement le thread du participant. */
    STOP
}
