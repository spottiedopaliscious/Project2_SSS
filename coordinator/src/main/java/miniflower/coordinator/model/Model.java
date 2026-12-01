package miniflower.coordinator.model;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * Model (global or local): a list of at least one parameter (multiplicity 1..*).
 * A model is immutable: each aggregation produces a new model.
 */
public class Model {

    private final List<Param> listOfParam;

    public Model(List<Param> listOfParam) {
        if (listOfParam == null || listOfParam.isEmpty()) {
            throw new IllegalArgumentException("A model must contain at least one parameter.");
        }
        this.listOfParam = List.copyOf(listOfParam);
    }

    /** Parameters of the model (unmodifiable list). */
    public List<Param> getParams() {
        return listOfParam;
    }

    /** Values of the parameters, in order (w0, w1, ...). The returned array is a copy. */
    public float[] toArray() {
        float[] values = new float[listOfParam.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = listOfParam.get(i).getValue();
        }
        return values;
    }

    /**
     * Creates a model from an array of values.
     * The parameters are named "w0", "w1", ... in the order of the array.
     */
    public static Model fromArray(float[] values) {
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("Cannot create a model without any value.");
        }
        List<Param> params = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            params.add(new ModelParam("w" + i, values[i]));
        }
        return new Model(params);
    }

    /** Example: [w0 = 20.0]. */
    @Override
    public String toString() {
        StringJoiner joiner = new StringJoiner(", ", "[", "]");
        for (Param param : listOfParam) {
            joiner.add(param.getType() + " = " + param.getValue());
        }
        return joiner.toString();
    }
}
