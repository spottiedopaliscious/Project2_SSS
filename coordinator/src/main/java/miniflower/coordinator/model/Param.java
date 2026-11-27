package miniflower.coordinator.model;

/**
 * Un paramètre de modèle : un type (son nom, par exemple "w0") et une valeur numérique.
 */
public interface Param {

    /** Nom du paramètre, par exemple "w0". */
    String getType();

    /** Valeur numérique du paramètre. */
    float getValue();
}
