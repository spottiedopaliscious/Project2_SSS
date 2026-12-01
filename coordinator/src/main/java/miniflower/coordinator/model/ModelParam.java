package miniflower.coordinator.model;

import java.util.Objects;

/**
 * Concrete implementation of a parameter: a (type, value) pair. Immutable object.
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

    /** Method from the diagram, kept: returns the same value as {@link #getValue()}. */
    public float getParamValue() {
        return value;
    }

    @Override
    public String toString() {
        return type + " = " + value;
    }
}
