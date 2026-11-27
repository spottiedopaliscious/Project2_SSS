package miniflower.coordinator.strategy;

import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * Agrégation par le minimum : pour chaque paramètre, on garde la plus petite valeur reçue.
 */
public class MinStrategy implements AggregationStrategy {

    @Override
    public Model aggregate(List<float[]> results) {
        int size = AggregationUtils.checkResults(results);
        float[] global = new float[size];
        for (int i = 0; i < size; i++) {
            float min = Float.POSITIVE_INFINITY;
            for (float value : AggregationUtils.column(results, i)) {
                min = Math.min(min, value);
            }
            global[i] = min;
        }
        return Model.fromArray(global);
    }
}
