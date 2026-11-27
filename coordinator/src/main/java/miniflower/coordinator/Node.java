package miniflower.coordinator;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Représentant, dans le coordinateur, d'un participant distant (un processus séparé).
 *
 * <p>Il garde seulement l'identifiant, le nom et la file des tâches qui attendent ce participant :
 * sa « boîte aux lettres » (décision D2). Le vrai participant, avec ses données locales,
 * son entraînement ({@code train}) et l'envoi de ses résultats ({@code sendResult}), tourne dans
 * son propre processus : le coordinateur ne connaît jamais ses données.</p>
 *
 * <p>Pas de thread : le participant vient lui-même chercher ses tâches avec le RPC
 * {@code GetTrainingTask}, qui appelle {@link #pollTask()}.</p>
 */
public class Node {

    private final int nodeId;
    private final String name;
    /** Tâches déposées par {@code dispatchTaskToNode}, retirées par {@code GetTrainingTask}. */
    private final BlockingQueue<TrainingTask> taskQueue = new LinkedBlockingQueue<>();

    public Node(int nodeId, String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Le nom du participant est obligatoire.");
        }
        this.nodeId = nodeId;
        this.name = name.strip();
    }

    public int getId() {
        return nodeId;
    }

    /** Nom du participant (affichage). */
    public String getName() {
        return name;
    }

    /** Dépose une tâche dans la file du participant. Réservée au coordinateur ({@code dispatchTaskToNode}). */
    void receiveTask(TrainingTask task) {
        taskQueue.add(Objects.requireNonNull(task, "task"));
    }

    /**
     * Retire la prochaine tâche de la file, sans attendre. Réservée au coordinateur ({@code getTrainingTask}).
     *
     * @return la tâche, ou {@code null} si la file est vide
     */
    TrainingTask pollTask() {
        return taskQueue.poll();
    }
}
