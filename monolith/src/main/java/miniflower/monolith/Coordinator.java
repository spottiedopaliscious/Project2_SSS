package miniflower.monolith;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import miniflower.monolith.model.Model;
import miniflower.monolith.strategy.AggregationStrategy;
import miniflower.monolith.strategy.MeanStrategy;

/**
 * Central point of federated learning: it manages the participants and the jobs,
 * distributes the tasks, collects the results and triggers the aggregation.
 *
 * <p>Rounds move forward through events, without a blocking loop:
 * {@code startJob} distributes round 1; when {@code submitResult} receives the last
 * expected result, it calls {@code aggregate}, which distributes the next round or finishes the job.
 * All state changes are made under {@code lock} (a reentrant lock: a method
 * that holds it can call another method that takes it too).</p>
 *
 * <p>Principle of federated learning: the coordinator never reads, displays or uses
 * the participants' local data. It only knows their id, their name and their results.</p>
 */
public class Coordinator {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    /** jobId used by STOP tasks, which do not belong to any job. */
    private static final int NO_JOB = -1;

    private final List<Node> listOfNodes = new ArrayList<>();
    private final List<Job> jobs = new ArrayList<>();
    private final AggregationStrategy strategy;
    private final Lock lock = new ReentrantLock();

    /** Counters used to assign the job and task identifiers. */
    private int nextJobId = 1;
    private int nextTaskId = 1;

    /** Coordinator with the default strategy ({@link MeanStrategy}). */
    public Coordinator() {
        this(new MeanStrategy());
    }

    /** Coordinator with a strategy chosen at startup (a single one for the whole coordinator). */
    public Coordinator(AggregationStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    // ===================== Participants =====================

    /**
     * Registers a participant. The identifier is chosen by the user.
     *
     * @return {@code false} if a participant with the same identifier already exists
     */
    public boolean register(Node node) {
        Objects.requireNonNull(node, "node");
        lock.lock();
        try {
            if (findNode(node.getId()) != null) {
                log("Registration refused: id " + node.getId() + " is already used.");
                return false;
            }
            listOfNodes.add(node);
            log("Participant " + describe(node) + " registered.");
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** List of the registered participants (unmodifiable copy). */
    public List<Node> getListOfNodes() {
        lock.lock();
        try {
            return List.copyOf(listOfNodes);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Removes a participant and stops its thread (STOP task).
     * Each running job it takes part in becomes FAILED, because it could never finish.
     */
    public void removeNode(int nodeId) {
        lock.lock();
        try {
            Node node = findNode(nodeId);
            if (node == null) {
                log("Cannot remove: no participant with id " + nodeId + ".");
                return;
            }
            for (Job job : jobs) {
                if (job.getStatus() == Status.IN_PROGRESS && job.getParticipantIds().contains(nodeId)) {
                    failJob(job, "participant " + describe(node) + " was removed");
                }
            }
            dispatchTaskToNode(new TrainingTask(nextTaskId++, nodeId, TaskType.STOP, NO_JOB, 0, new float[0], 0f));
            listOfNodes.remove(node);
            log("Participant " + describe(node) + " removed.");
        } finally {
            lock.unlock();
        }
    }

    // ===================== Jobs =====================

    /** Creates a job with learningRate = 1.0. */
    public int createJob(int numRounds) {
        return createJob(numRounds, 1.0f);
    }

    /**
     * Creates a job (status PENDING) with the initial model [0.0].
     *
     * @return the identifier of the job
     */
    public int createJob(int numRounds, float learningRate) {
        lock.lock();
        try {
            Job job = new Job(nextJobId, numRounds, learningRate);
            nextJobId++;
            jobs.add(job);
            log("Job " + job.getJobId() + " created: " + numRounds + " round(s), learningRate = " + learningRate
                    + ", initial model = " + job.getGlobalModel() + ".");
            return job.getJobId();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Starts a job: it takes all the participants registered at that moment,
     * becomes IN_PROGRESS and distributes round 1.
     *
     * @throws IllegalArgumentException if the job does not exist
     * @throws IllegalStateException    if the job is not PENDING or if there is no participant
     */
    public void startJob(int jobId) {
        lock.lock();
        try {
            Job job = requireJob(jobId);
            if (job.getStatus() != Status.PENDING) {
                throw new IllegalStateException("Job " + jobId + " cannot be started: its status is "
                        + job.getStatus() + " (it must be PENDING).");
            }
            if (listOfNodes.isEmpty()) {
                throw new IllegalStateException("Cannot start job " + jobId
                        + ": no participant registered (at least 1 is needed).");
            }
            List<Integer> ids = new ArrayList<>();
            for (Node node : listOfNodes) {
                ids.add(node.getId());
            }
            job.setParticipantIds(ids);
            job.setStatus(Status.IN_PROGRESS);
            job.setCurrentRound(1);
            log("Job " + jobId + " started with " + ids.size() + " participant(s): " + ids + ".");
            distributeRound(job);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Hands a task over to the target participant ({@code task.getNodeId()}), which puts it in its queue.
     *
     * @throws IllegalArgumentException if the participant does not exist
     */
    public void dispatchTaskToNode(TrainingTask task) {
        Objects.requireNonNull(task, "task");
        lock.lock();
        try {
            Node node = findNode(task.getNodeId());
            if (node == null) {
                throw new IllegalArgumentException("No participant with id " + task.getNodeId() + ".");
            }
            if (task.getTaskType() == TaskType.TRAIN) {
                log("Task " + task.getTaskId() + " (TRAIN) sent to participant " + describe(node)
                        + ": job " + task.getJobId() + ", round " + task.getRound()
                        + ", w = " + Arrays.toString(task.getValues()) + ", learningRate = " + task.getLearningRate() + ".");
            } else {
                log("Task " + task.getTaskId() + " (STOP) sent to participant " + describe(node) + ".");
            }
            task.setStatus(Status.IN_PROGRESS);
            node.receiveTask(task);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Receives a participant's result for a job and a round.
     * An unexpected result (unknown or finished job, other round, participant not in the job,
     * duplicate, wrong size) is ignored with a message.
     * When the last expected result arrives, the aggregation is started.
     */
    public void submitResult(int nodeId, int jobId, int round, float[] result) {
        lock.lock();
        try {
            String origin = "participant " + nodeId + ", job " + jobId + ", round " + round;
            Job job = findJob(jobId);
            if (job == null) {
                log("Result ignored (" + origin + "): unknown job.");
                return;
            }
            if (job.getStatus() != Status.IN_PROGRESS) {
                log("Result ignored (" + origin + "): the job is " + job.getStatus() + ".");
                return;
            }
            if (!job.getParticipantIds().contains(nodeId)) {
                log("Result ignored (" + origin + "): this participant is not part of the job.");
                return;
            }
            if (round != job.getCurrentRound()) {
                log("Result ignored (" + origin + "): the current round is " + job.getCurrentRound() + ".");
                return;
            }
            Map<Integer, float[]> received = job.getResults();
            if (received.containsKey(nodeId)) {
                log("Result ignored (" + origin + "): result already received for this round.");
                return;
            }
            int expectedSize = job.getGlobalModel().getParams().size();
            if (result == null || result.length != expectedSize) {
                log("Result ignored (" + origin + "): " + expectedSize + " value(s) expected.");
                return;
            }

            job.addResult(nodeId, result);
            markTaskFinished(job, nodeId, round);
            int count = received.size() + 1;
            int expected = job.getParticipantIds().size();
            log("Result received (" + origin + "): " + Arrays.toString(result) + " (" + count + "/" + expected + ").");

            if (count == expected) {
                aggregate(jobId);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Aggregates the results of the current round with the coordinator's strategy,
     * updates the global model, then distributes the next round
     * or sets the job to FINISHED after the last round.
     *
     * @throws IllegalArgumentException if the job does not exist
     * @throws IllegalStateException    if the job is not in progress or if results are missing
     */
    public void aggregate(int jobId) {
        lock.lock();
        try {
            Job job = requireJob(jobId);
            if (job.getStatus() != Status.IN_PROGRESS) {
                throw new IllegalStateException("Cannot aggregate: job " + jobId + " is " + job.getStatus() + ".");
            }
            Map<Integer, float[]> received = job.getResults();
            List<Integer> participants = job.getParticipantIds();
            if (received.size() != participants.size()) {
                throw new IllegalStateException("Cannot aggregate: " + received.size() + "/"
                        + participants.size() + " results received for job " + jobId + ".");
            }

            // Results in the order of the participants, for a reproducible computation.
            List<float[]> ordered = new ArrayList<>();
            StringJoiner details = new StringJoiner(", ");
            for (int id : participants) {
                float[] result = received.get(id);
                ordered.add(result);
                details.add(id + " -> " + Arrays.toString(result));
            }

            Model model;
            try {
                model = strategy.aggregate(ordered);
            } catch (RuntimeException e) {
                failJob(job, "error during the aggregation (" + e.getMessage() + ")");
                return;
            }
            job.setGlobalModel(model);
            log("Aggregation (" + strategy.getClass().getSimpleName() + ") of round " + job.getCurrentRound()
                    + "/" + job.getNumRounds() + " of job " + jobId + ": " + details + " => global model = " + model + ".");

            if (job.getCurrentRound() < job.getNumRounds()) {
                job.setCurrentRound(job.getCurrentRound() + 1);
                job.clearResults();
                distributeRound(job);
            } else {
                job.setStatus(Status.FINISHED);
                log("Job " + jobId + " finished (" + job.getNumRounds() + " round(s)). Final global model: " + model + ".");
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Status of a job.
     *
     * @throws IllegalArgumentException if the job does not exist
     */
    public Status getJobStatus(int jobId) {
        lock.lock();
        try {
            return requireJob(jobId).getStatus();
        } finally {
            lock.unlock();
        }
    }

    /**
     * The job itself, to read its status, its current round and its global model.
     *
     * @throws IllegalArgumentException if the job does not exist
     */
    public Job getJob(int jobId) {
        lock.lock();
        try {
            return requireJob(jobId);
        } finally {
            lock.unlock();
        }
    }

    // ===================== Internal methods (called under the lock) =====================

    /** Creates and sends a TRAIN task to each participant of the job, for the current round. */
    private void distributeRound(Job job) {
        float[] w = job.getGlobalModel().toArray();
        log("Round " + job.getCurrentRound() + "/" + job.getNumRounds() + " of job " + job.getJobId()
                + ": sending the tasks to " + job.getParticipantIds().size() + " participant(s).");
        for (int nodeId : job.getParticipantIds()) {
            TrainingTask task = new TrainingTask(nextTaskId++, nodeId, TaskType.TRAIN,
                    job.getJobId(), job.getCurrentRound(), w, job.getLearningRate());
            job.addTask(task);
            dispatchTaskToNode(task);
        }
    }

    /** Sets the participant's TRAIN task for this round to FINISHED. */
    private void markTaskFinished(Job job, int nodeId, int round) {
        for (TrainingTask task : job.getTasks()) {
            if (task.getNodeId() == nodeId && task.getRound() == round && task.getTaskType() == TaskType.TRAIN) {
                task.setStatus(Status.FINISHED);
            }
        }
    }

    /** Sets the job and its unfinished tasks to FAILED. */
    private void failJob(Job job, String reason) {
        job.setStatus(Status.FAILED);
        for (TrainingTask task : job.getTasks()) {
            if (task.getTaskStatus() != Status.FINISHED) {
                task.setStatus(Status.FAILED);
            }
        }
        log("Job " + job.getJobId() + " failed (FAILED): " + reason + ".");
    }

    private Node findNode(int nodeId) {
        for (Node node : listOfNodes) {
            if (node.getId() == nodeId) {
                return node;
            }
        }
        return null;
    }

    private Job findJob(int jobId) {
        for (Job job : jobs) {
            if (job.getJobId() == jobId) {
                return job;
            }
        }
        return null;
    }

    private Job requireJob(int jobId) {
        Job job = findJob(jobId);
        if (job == null) {
            throw new IllegalArgumentException("No job with id " + jobId + ".");
        }
        return job;
    }

    private static String describe(Node node) {
        return node.getId() + " (" + node.getName() + ")";
    }

    private static void log(String message) {
        System.out.println(LocalTime.now().format(TIME) + " [Coordinator] " + message);
    }
}
