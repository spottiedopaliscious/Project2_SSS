package miniflower.coordinator.strategy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AggregationStrategyTest {

    private static final float DELTA = 1e-6f;

    /** Résultats du scénario de l'énoncé : A = 10, B = 20, C = 30. */
    private static final List<float[]> SCENARIO = List.of(new float[]{10f}, new float[]{20f}, new float[]{30f});

    /** Vecteurs à deux paramètres, dans le désordre. */
    private static final List<float[]> VECTORS = List.of(
            new float[]{3f, 10f},
            new float[]{1f, 30f},
            new float[]{2f, 20f});

    private static final List<AggregationStrategy> ALL = List.of(
            new MeanStrategy(), new MedianStrategy(), new MinStrategy(), new MaxStrategy());

    @Test
    @DisplayName("MeanStrategy : (10 + 20 + 30) / 3 = 20")
    void meanOfScenario() {
        assertArrayEquals(new float[]{20f}, new MeanStrategy().aggregate(SCENARIO).toArray(), DELTA);
    }

    @Test
    @DisplayName("MeanStrategy : moyenne composante par composante")
    void meanOfVectors() {
        assertArrayEquals(new float[]{2f, 20f}, new MeanStrategy().aggregate(VECTORS).toArray(), DELTA);
    }

    @Test
    @DisplayName("MedianStrategy : valeur centrale (nombre impair de résultats, dans le désordre)")
    void medianOdd() {
        List<float[]> unordered = List.of(new float[]{30f}, new float[]{10f}, new float[]{20f});
        assertArrayEquals(new float[]{20f}, new MedianStrategy().aggregate(unordered).toArray(), DELTA);
        assertArrayEquals(new float[]{2f, 20f}, new MedianStrategy().aggregate(VECTORS).toArray(), DELTA);
    }

    @Test
    @DisplayName("MedianStrategy : moyenne des deux valeurs centrales (nombre pair de résultats)")
    void medianEven() {
        List<float[]> even = List.of(new float[]{40f}, new float[]{10f}, new float[]{30f}, new float[]{20f});
        assertArrayEquals(new float[]{25f}, new MedianStrategy().aggregate(even).toArray(), DELTA);
    }

    @Test
    @DisplayName("MinStrategy : plus petite valeur de chaque composante")
    void min() {
        assertArrayEquals(new float[]{10f}, new MinStrategy().aggregate(SCENARIO).toArray(), DELTA);
        assertArrayEquals(new float[]{1f, 10f}, new MinStrategy().aggregate(VECTORS).toArray(), DELTA);
    }

    @Test
    @DisplayName("MaxStrategy : plus grande valeur de chaque composante")
    void max() {
        assertArrayEquals(new float[]{30f}, new MaxStrategy().aggregate(SCENARIO).toArray(), DELTA);
        assertArrayEquals(new float[]{3f, 30f}, new MaxStrategy().aggregate(VECTORS).toArray(), DELTA);
    }

    @Test
    @DisplayName("Un seul résultat : toutes les stratégies le renvoient tel quel")
    void singleResult() {
        for (AggregationStrategy strategy : ALL) {
            assertArrayEquals(new float[]{7f}, strategy.aggregate(List.of(new float[]{7f})).toArray(), DELTA);
        }
    }

    @Test
    @DisplayName("Liste vide ou tailles différentes : erreur claire")
    void invalidResults() {
        List<float[]> differentSizes = List.of(new float[]{1f}, new float[]{1f, 2f});
        for (AggregationStrategy strategy : ALL) {
            assertThrows(IllegalArgumentException.class, () -> strategy.aggregate(List.of()));
            assertThrows(IllegalArgumentException.class, () -> strategy.aggregate(differentSizes));
        }
    }
}
