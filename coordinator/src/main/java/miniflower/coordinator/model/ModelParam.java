package miniflower.coordinator.model;

import java.util.Objects;

/**
 * Implémentation concrète d'un paramètre : un couple (type, valeur). Objet immuable.
 */
public class ModelParam implements Param {

    private final String type;
    private final float value;

    public ModelParam(String type, float value) {
        this.type = Objects.requireNonNull(type, "type");
        this.value = value;
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public float getValue() {
        return value;
    }

    /** Méthode du diagramme, conservée : renvoie la même valeur que {@link #getValue()}. */
    public float getParamValue() {
        return value;
    }

    @Override
    public String toString() {
        return type + " = " + value;
    }
}
