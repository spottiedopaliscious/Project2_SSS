package miniflower.monolith;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * A participant in federated learning.
 *
 * <p>It keeps its data locally, receives tasks from the {@link Coordinator},
 * trains the model locally and sends back its result.</p>
 *
 * <p>«Thread» stereotype of the diagram: each participant runs in its own thread,
 * created with {@code new Thread(node)}. The class implements {@link Runnable} instead of extending
 * {@link Thread}, to keep {@code getId(): int} without a conflict with {@code Thread.getId(): long}.</p>
 */
public class Node implements Runnable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final int nodeId;
    private final String name;
    /** Local data: it never leaves the participant (no public accessor). */
    private final List<Float> localData;
    private final Coordinator coordinator;

    /** Queue of the received tasks, filled by {@link #receiveTask(TrainingTask)}. */
    private final BlockingQueue<TrainingTask> taskQueue = new LinkedBlockingQueue<>();
    /** Task being processed (used by {@link #sendResult(float[])}). Read by this thread only. */
    private TrainingTask currentTask;

    public Node(int nodeId, String name, List<Float> localData, Coordinator coordinator) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("The participant's name is required.");
        }
        if (localData == null || localData.isEmpty()) {
            throw new IllegalArgumentException("Participant " + name.strip() + " must have at least one local data value.");
        }
        this.nodeId = nodeId;
        this.name = name.strip();
        this.localData = List.copyOf(localData);
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    public int getId() {
        return nodeId;
    }

    /** Name of the participant (for display). */
    public String getName() {
        return name;
    }

    /** Puts a task in the participant's queue. Called by {@code dispatchTaskToNode}. */
    public void receiveTask(TrainingTask task) {
        taskQueue.add(Objects.requireNonNull(task, "task"));
    }

    /**
     * Thread loop: take a task from the queue;
     * if TRAIN, train then send the result; if STOP, end the thread.
     */
    @Override
    public void run() {
        log("Thread started (local data: " + localData + "), waiting for tasks.");
        try {
            while (true) {
                TrainingTask task = taskQueue.take();
                currentTask = task;
                if (task.getTaskType() == TaskType.STOP) {
                    task.setStatus(Status.FINISHED);
                    log("Task " + task.getTaskId() + " (STOP) received: stopping the thread.");
                    return;
                }
                log("Task " + task.getTaskId() + " (TRAIN) received: job " + task.getJobId()
                        + ", round " + task.getRound() + ".");
                try {
                    float[] result = train(task);
                    sendResult(result);
                } catch (RuntimeException e) {
                    log("Error during task " + task.getTaskId() + ": " + e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log("Thread interrupted: stopping.");
        }
    }

    /**
     * Simulated local training, applied to each parameter of the received model:
     * {@code w_local = w + learningRate × (mean(localData) − w)}.
     * With learningRate = 1, the participant sends back the mean of its data.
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
        log("Local training: mean(localData) = " + mean + ", w = " + Arrays.toString(w)
                + ", learningRate = " + learningRate + " -> w_local = " + Arrays.toString(local));
        return local;
    }

    /** Sends the result of the current task to the coordinator. */
    public void sendResult(float[] result) {
        TrainingTask task = currentTask;
        if (task == null) {
            throw new IllegalStateException("No current task: no result to send.");
        }
        log("Sending the result to the coordinator: " + Arrays.toString(result));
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
