package miniflower.monolith;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NodeTest {

    private static final float DELTA = 1e-6f;

    private final Coordinator coordinator = new Coordinator();

    private static TrainingTask task(float w, float learningRate) {
        return new TrainingTask(1, 1, TaskType.TRAIN, 1, 1, new float[]{w}, learningRate);
    }

    @Test
    @DisplayName("learningRate = 1 : le participant renvoie la moyenne de ses données")
    void learningRateOneGivesLocalMean() {
        Node a = new Node(1, "A", List.of(8f, 10f, 12f), coordinator);
        Node b = new Node(2, "B", List.of(18f, 20f, 22f), coordinator);
        Node c = new Node(3, "C", List.of(28f, 30f, 32f), coordinator);
        assertArrayEquals(new float[]{10f}, a.train(task(0f, 1f)), DELTA);
        assertArrayEquals(new float[]{20f}, b.train(task(0f, 1f)), DELTA);
        assertArrayEquals(new float[]{30f}, c.train(task(0f, 1f)), DELTA);
    }

    @Test
    @DisplayName("learningRate = 0.5 : w_local = w + 0.5 × (moyenne − w)")
    void learningRateHalfMovesHalfway() {
        Node c = new Node(3, "C", List.of(28f, 30f, 32f), coordinator);
        assertArrayEquals(new float[]{15f}, c.train(task(0f, 0.5f)), DELTA);
        assertArrayEquals(new float[]{20f}, c.train(task(10f, 0.5f)), DELTA);
    }

    @Test
    @DisplayName("Un participant sans donnée locale ou sans nom est refusé")
    void invalidNode() {
        assertThrows(IllegalArgumentException.class, () -> new Node(1, "A", List.of(), coordinator));
        assertThrows(IllegalArgumentException.class, () -> new Node(1, " ", List.of(1f), coordinator));
    }
}
