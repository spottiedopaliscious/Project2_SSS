package miniflower.coordinator;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Representative, inside the coordinator, of a remote participant (a separate process).
 *
 * <p>It only keeps the identifier, the name and the queue of the tasks waiting for this participant:
 * its "mailbox" (decision D2). The real participant, with its local data,
 * its training ({@code train}) and the sending of its results ({@code sendResult}), runs in
 * its own process: the coordinator never knows its data.</p>
 *
 * <p>No thread: the participant fetches its tasks itself with the
 * {@code GetTrainingTask} RPC, which calls {@link #pollTask()}.</p>
 */
public class Node {

    private final int nodeId;
    private final String name;
    /** Tasks put by {@code dispatchTaskToNode}, taken out by {@code GetTrainingTask}. */
    private final BlockingQueue<TrainingTask> taskQueue = new LinkedBlockingQueue<>();

    public Node(int nodeId, String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("The participant's name is required.");
        }
        this.nodeId = nodeId;
        this.name = name.strip();
    }

    public int getId() {
        return nodeId;
    }

    /** Name of the participant (for display). */
    public String getName() {
        return name;
    }

    /** Puts a task in the participant's queue. Reserved for the coordinator ({@code dispatchTaskToNode}). */
    void receiveTask(TrainingTask task) {
        taskQueue.add(Objects.requireNonNull(task, "task"));
    }

    /**
     * Takes the next task out of the queue, without waiting. Reserved for the coordinator ({@code getTrainingTask}).
     *
     * @return the task, or {@code null} if the queue is empty
     */
    TrainingTask pollTask() {
        return taskQueue.poll();
    }
}
