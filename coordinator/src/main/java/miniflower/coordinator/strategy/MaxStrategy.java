package miniflower.coordinator.strategy;

import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * Agrégation par le maximum : pour chaque paramètre, on garde la plus grande valeur reçue.
 */
public class MaxStrategy implements AggregationStrategy {

    @Override
    public Model aggregate(List<float[]> results) {
        int size = AggregationUtils.checkResults(results);
        float[] global = new float[size];
        for (int i = 0; i < size; i++) {
            float max = Float.NEGATIVE_INFINITY;
            for (float value : AggregationUtils.column(results, i)) {
                max = Math.max(max, value);
            }
            global[i] = max;
        }
        return Model.fromArray(global);
    }
}
