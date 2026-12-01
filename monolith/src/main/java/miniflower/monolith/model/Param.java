package miniflower.monolith.model;

/**
 * A model parameter: a type (its name, for example "w0") and a numeric value.
 */
public interface Param {

    /** Name of the parameter, for example "w0". */
    String getType();

    /** Numeric value of the parameter. */
    float getValue();
}
