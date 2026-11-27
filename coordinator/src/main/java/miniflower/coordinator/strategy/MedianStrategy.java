package miniflower.coordinator.strategy;

import java.util.Arrays;
import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * Agrégation par la médiane, plus robuste aux valeurs extrêmes.
 * Avec un nombre pair de résultats, on prend la moyenne des deux valeurs centrales.
 */
public class MedianStrategy implements AggregationStrategy {

    @Override
    public Model aggregate(List<float[]> results) {
        int size = AggregationUtils.checkResults(results);
        float[] global = new float[size];
        for (int i = 0; i < size; i++) {
            float[] values = AggregationUtils.column(results, i);
            Arrays.sort(values);
            int middle = values.length / 2;
            if (values.length % 2 == 1) {
                global[i] = values[middle];
            } else {
                global[i] = (values[middle - 1] + values[middle]) / 2f;
            }
        }
        return Model.fromArray(global);
    }
}
