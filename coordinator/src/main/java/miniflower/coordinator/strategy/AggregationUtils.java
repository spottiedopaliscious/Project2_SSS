package miniflower.coordinator.strategy;

import java.util.List;

/**
 * Functions shared by the aggregation strategies (package-private class).
 */
final class AggregationUtils {

    private AggregationUtils() {
    }

    /**
     * Checks the list of results and returns the common size of the vectors.
     *
     * @throws IllegalArgumentException if the list is empty, contains an empty vector
     *                                  or vectors of different sizes
     */
    static int checkResults(List<float[]> results) {
        if (results == null || results.isEmpty()) {
            throw new IllegalArgumentException("No result to aggregate.");
        }
        int size = -1;
        for (float[] result : results) {
            if (result == null || result.length == 0) {
                throw new IllegalArgumentException("A result is empty.");
            }
            if (size == -1) {
                size = result.length;
            } else if (result.length != size) {
                throw new IllegalArgumentException("The results do not all have the same size.");
            }
        }
        return size;
    }

    /** Returns component {@code index} of each result (one value per participant). */
    static float[] column(List<float[]> results, int index) {
        float[] column = new float[results.size()];
        for (int i = 0; i < column.length; i++) {
            column[i] = results.get(i)[index];
        }
        return column;
    }
}
