package miniflower.coordinator.strategy;

import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * How the participants' local results are combined into a global model.
 * Each result is a vector of parameters; the aggregation is done component by component.
 */
public interface AggregationStrategy {

    /**
     * Aggregates the local results.
     *
     * @param results one vector per participant, all of the same size (at least one vector)
     * @return the new global model
     * @throws IllegalArgumentException if the list is empty or if the sizes differ
     */
    Model aggregate(List<float[]> results);
}
