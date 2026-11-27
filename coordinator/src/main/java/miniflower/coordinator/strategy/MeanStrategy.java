package miniflower.coordinator.strategy;

import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * Agrégation par la moyenne (FedAvg avec des participants qui ont le même nombre d'échantillons).
 * Exemple de l'énoncé : (10 + 20 + 30) / 3 = 20.
 */
public class MeanStrategy implements AggregationStrategy {

    @Override
    public Model aggregate(List<float[]> results) {
        int size = AggregationUtils.checkResults(results);
        float[] global = new float[size];
        for (int i = 0; i < size; i++) {
            double sum = 0;
            for (float value : AggregationUtils.column(results, i)) {
                sum += value;
            }
            global[i] = (float) (sum / results.size());
        }
        return Model.fromArray(global);
    }
}
