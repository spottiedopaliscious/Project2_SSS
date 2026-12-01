package miniflower.coordinator.strategy;

import java.util.Arrays;
import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * Aggregation by the median, more robust to extreme values.
 * With an even number of results, the mean of the two middle values is used.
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
