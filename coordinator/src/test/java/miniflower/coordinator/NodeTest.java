package miniflower.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NodeTest {

    private static TrainingTask task(int taskId) {
        return new TrainingTask(taskId, 1, TaskType.TRAIN, 1, 1, new float[]{0f}, 1f);
    }

    @Test
    @DisplayName("pollTask rend les tâches dans l'ordre de dépôt, puis null quand la file est vide (sans attendre)")
    void pollTaskIsFifoAndDoesNotWait() {
        Node node = new Node(1, "A");
        assertNull(node.pollTask());
        TrainingTask first = task(1);
        TrainingTask second = task(2);
        node.receiveTask(first);
        node.receiveTask(second);
        assertSame(first, node.pollTask());
        assertSame(second, node.pollTask());
        assertNull(node.pollTask());
    }

    @Test
    @DisplayName("Le représentant garde seulement l'id et le nom ; le nom est obligatoire")
    void idAndName() {
        Node node = new Node(7, "  B ");
        assertEquals(7, node.getId());
        assertEquals("B", node.getName());
        assertThrows(IllegalArgumentException.class, () -> new Node(1, " "));
        assertThrows(IllegalArgumentException.class, () -> new Node(1, null));
    }
}
