package miniflower.monolith;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Un participant de l'apprentissage fédéré.
 *
 * <p>Il garde ses données localement, reçoit des tâches du {@link Coordinator},
 * entraîne localement le modèle et renvoie son résultat.</p>
 *
 * <p>Stéréotype «Thread» du diagramme : chaque participant s'exécute dans son propre thread,
 * créé avec {@code new Thread(node)}. La classe implémente {@link Runnable} au lieu d'étendre
 * {@link Thread}, pour garder {@code getId(): int} sans conflit avec {@code Thread.getId(): long}.</p>
 */
public class Node implements Runnable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final int nodeId;
    private final String name;
    private final List<Float> localData;
    private final Coordinator coordinator;

    /** File d'attente des tâches reçues, remplie par {@link #receiveTask(TrainingTask)}. */
    private final BlockingQueue<TrainingTask> taskQueue = new LinkedBlockingQueue<>();
    /** Tâche en cours de traitement (utilisée par {@link #sendResult(float[])}). Lue par ce seul thread. */
    private TrainingTask currentTask;

    public Node(int nodeId, String name, List<Float> localData, Coordinator coordinator) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Le nom du participant est obligatoire.");
        }
        if (localData == null || localData.isEmpty()) {
            throw new IllegalArgumentException("Le participant " + name.strip() + " doit avoir au moins une donnée locale.");
        }
        this.nodeId = nodeId;
        this.name = name.strip();
        this.localData = List.copyOf(localData);
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    public int getId() {
        return nodeId;
    }

    /** Nom du participant (affichage). */
    public String getName() {
        return name;
    }

    /** Données locales du participant (liste non modifiable). Elles ne quittent jamais le participant. */
    public List<Float> getLocalData() {
        return localData;
    }

    /** Dépose une tâche dans la file d'attente du participant. Appelée par {@code dispatchTaskToNode}. */
    public void receiveTask(TrainingTask task) {
        taskQueue.add(Objects.requireNonNull(task, "task"));
    }

    /**
     * Boucle du thread : prendre une tâche dans la file ;
     * si TRAIN, entraîner puis envoyer le résultat ; si STOP, terminer le thread.
     */
    @Override
    public void run() {
        log("Thread démarré, en attente de tâches.");
        try {
            while (true) {
                TrainingTask task = taskQueue.take();
                currentTask = task;
                if (task.getTaskType() == TaskType.STOP) {
                    task.setStatus(Status.FINISHED);
                    log("Tâche " + task.getTaskId() + " (STOP) reçue : arrêt du thread.");
                    return;
                }
                log("Tâche " + task.getTaskId() + " (TRAIN) reçue : job " + task.getJobId()
                        + ", round " + task.getRound() + ".");
                try {
                    float[] result = train(task);
                    sendResult(result);
                } catch (RuntimeException e) {
                    log("Erreur pendant la tâche " + task.getTaskId() + " : " + e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log("Thread interrompu : arrêt.");
        }
    }

    /**
     * Entraînement local simulé, appliqué à chaque paramètre du modèle reçu :
     * {@code w_local = w + learningRate × (moyenne(localData) − w)}.
     * Avec learningRate = 1, le participant renvoie la moyenne de ses données.
     */
    public float[] train(TrainingTask task) {
        Objects.requireNonNull(task, "task");
        float[] w = task.getValues();
        float learningRate = task.getLearningRate();
        float mean = localMean();
        float[] local = new float[w.length];
        for (int i = 0; i < w.length; i++) {
            local[i] = w[i] + learningRate * (mean - w[i]);
        }
        log("Entraînement local : moyenne(localData) = " + mean + ", w = " + Arrays.toString(w)
                + ", learningRate = " + learningRate + " -> w_local = " + Arrays.toString(local));
        return local;
    }

    /** Envoie au coordinateur le résultat de la tâche en cours. */
    public void sendResult(float[] result) {
        TrainingTask task = currentTask;
        if (task == null) {
            throw new IllegalStateException("Aucune tâche en cours : aucun résultat à envoyer.");
        }
        log("Envoi du résultat au coordinateur : " + Arrays.toString(result));
        coordinator.submitResult(nodeId, task.getJobId(), task.getRound(), result);
    }

    private float localMean() {
        double sum = 0;
        for (float value : localData) {
            sum += value;
        }
        return (float) (sum / localData.size());
    }

    private void log(String message) {
        System.out.println(LocalTime.now().format(TIME) + " [Participant " + nodeId + " - " + name + "] " + message);
    }
}
