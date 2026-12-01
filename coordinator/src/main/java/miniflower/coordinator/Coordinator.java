package miniflower.coordinator;

import java.time.Clock;
import java.time.Duration;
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

import miniflower.coordinator.model.Model;
import miniflower.coordinator.strategy.AggregationStrategy;
import miniflower.coordinator.strategy.MeanStrategy;

/**
 * Central point of federated learning, on the server side: it manages the participants and the jobs,
 * puts the tasks in each participant's queue, collects the results and triggers the aggregation.
 *
 * <p>Adapted copy of the monolith's coordinator. The participants are now separate
 * processes: each one fetches its tasks with {@link #getTrainingTask(int)} (GetTrainingTask RPC)
 * and sends back its results with {@link #submitResult(int, int, int, float[])} (SubmitTrainingResult RPC).
 * This class does not know gRPC: the {@code CoordinatorGrpcService} layer calls it.</p>
 *
 * <p>Rounds move forward through events: the last expected result triggers {@code aggregate}.
 * If a round lasts longer than the maximum delay, {@link #checkRoundTimeouts()} sets
 * the job to FAILED (a participant no longer answers).</p>
 *
 * <p>Several RPCs can arrive at the same time (in several threads): all state reads
 * and changes are made under {@code lock} (a reentrant lock: a method that holds it
 * can call another method that takes it too).</p>
 *
 * <p>Principle of federated learning: the coordinator never receives the participants'
 * local data. It only knows their id, their name and the parameters they send back.</p>
 */
public class Coordinator {

    /** Default maximum delay of a round (--round-timeout option of the server). */
    public static final Duration DEFAULT_ROUND_TIMEOUT = Duration.ofSeconds(30);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final List<Node> listOfNodes = new ArrayList<>();
    private final List<Job> jobs = new ArrayList<>();
    private final AggregationStrategy strategy;
    private final Lock lock = new ReentrantLock();
    /** Maximum duration of a round before the job becomes FAILED. */
    private final Duration roundTimeout;
    /** Clock that measures the duration of the rounds (the tests use a clock they move forward themselves). */
    private final Clock clock;

    /** Counters used to assign the job and task identifiers. */
    private int nextJobId = 1;
    private int nextTaskId = 1;

    /** Coordinator with the default strategy ({@link MeanStrategy}) and the default delay (30 s). */
    public Coordinator() {
        this(new MeanStrategy());
    }

    /** Coordinator with a strategy chosen at startup (a single one for the whole coordinator). */
    public Coordinator(AggregationStrategy strategy) {
        this(strategy, DEFAULT_ROUND_TIMEOUT);
    }

    /** Coordinator with a strategy and a maximum delay per round, measured with the system clock. */
    public Coordinator(AggregationStrategy strategy, Duration roundTimeout) {
        this(strategy, roundTimeout, Clock.systemUTC());
    }

    /** Like the previous constructor, with a chosen clock (used by the tests). */
    public Coordinator(AggregationStrategy strategy, Duration roundTimeout, Clock clock) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(roundTimeout, "roundTimeout");
        if (roundTimeout.isZero() || roundTimeout.isNegative()) {
            throw new IllegalArgumentException("The delay per round must be strictly positive (received: " + roundTimeout + ").");
        }
        this.roundTimeout = roundTimeout;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    // ===================== Participants =====================

    /**
     * Registers a participant (its representative: id and name). The identifier is chosen by the user.
     *
     * @return {@code false} if a participant with the same identifier already exists
     * @throws IllegalArgumentException if the identifier is lower than 1 (in proto3, 0 is also
     *                                  the value of a field that was not set)
     */
    public boolean register(Node node) {
        Objects.requireNonNull(node, "node");
        if (node.getId() < 1) {
            throw new IllegalArgumentException("The participant identifier must be at least 1 (received: "
                    + node.getId() + ").");
        }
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
     * Removes a participant (its task queue disappears with it).
     * Each running job it takes part in becomes FAILED, because it could never finish.
     * This method is not exposed as an RPC.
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
     * @throws IllegalArgumentException if numRounds &lt; 1 or if learningRate is not strictly positive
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
     * becomes IN_PROGRESS and puts the round 1 tasks in the queues.
     *
     * @throws JobNotFoundException  if the job does not exist
     * @throws IllegalStateException if the job is not PENDING or if there is no participant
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
     * Puts a task in the queue of the target participant ({@code task.getNodeId()}).
     * The task stays PENDING until the participant asks for it with {@link #getTrainingTask(int)}.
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
            node.receiveTask(task);
            log("Task " + task.getTaskId() + " (" + task.getTaskType() + ") put in the queue of participant "
                    + describe(node) + ": job " + task.getJobId() + ", round " + task.getRound() + ".");
        } finally {
            lock.unlock();
        }
    }

    /**
     * A participant asks for a task (GetTrainingTask RPC, about every second).
     * The next task in its queue is handed over to it and becomes IN_PROGRESS.
     * A task whose job is no longer IN_PROGRESS (for example a failed job) is dropped:
     * it is never handed over.
     * Answers without a task are not logged (there is one per second and per participant).
     *
     * @return NOT_REGISTERED if the id is unknown, NO_TASK if no task is waiting, otherwise TASK with the task
     */
    public TaskPoll getTrainingTask(int nodeId) {
        lock.lock();
        try {
            Node node = findNode(nodeId);
            if (node == null) {
                return new TaskPoll(TaskPoll.State.NOT_REGISTERED, null);
            }
            TrainingTask task = node.pollTask();
            while (task != null) {
                Job job = findJob(task.getJobId());
                if (job != null && job.getStatus() == Status.IN_PROGRESS) {
                    task.setStatus(Status.IN_PROGRESS);
                    log("Task " + task.getTaskId() + " (" + task.getTaskType() + ") handed over to participant "
                            + describe(node) + " via GetTrainingTask: job " + task.getJobId()
                            + ", round " + task.getRound() + ", w = " + Arrays.toString(task.getValues())
                            + ", learningRate = " + task.getLearningRate() + ".");
                    return new TaskPoll(TaskPoll.State.TASK, task);
                }
                task = node.pollTask(); // task of a finished or failed job: dropped
            }
            return new TaskPoll(TaskPoll.State.NO_TASK, null);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Receives a participant's result for a job and a round.
     * An unexpected result (unknown job or job not in progress, participant not in the job, other round,
     * duplicate, wrong size) is ignored: it is not an error, the answer gives the reason.
     * When the last expected result arrives, the aggregation is started.
     *
     * @return accepted or not, with an explanation
     */
    public SubmitOutcome submitResult(int nodeId, int jobId, int round, float[] result) {
        lock.lock();
        try {
            String origin = "participant " + describe(nodeId) + ", job " + jobId + ", round " + round;
            Job job = findJob(jobId);
            if (job == null) {
                return ignore(origin, "unknown job");
            }
            if (job.getStatus() != Status.IN_PROGRESS) {
                return ignore(origin, "the job is " + job.getStatus());
            }
            if (!job.getParticipantIds().contains(nodeId)) {
                return ignore(origin, "this participant is not part of the job");
            }
            if (round != job.getCurrentRound()) {
                return ignore(origin, "the current round is " + job.getCurrentRound());
            }
            if (job.getResults().containsKey(nodeId)) {
                return ignore(origin, "result already received for this round");
            }
            int expectedSize = job.getGlobalModel().getParams().size();
            if (result == null || result.length != expectedSize) {
                return ignore(origin, expectedSize + " value(s) expected");
            }

            job.addResult(nodeId, result);
            markTaskFinished(job, nodeId, round);
            int count = job.getResultCount();
            int expected = job.getParticipantIds().size();
            log("Result received (" + origin + "): " + Arrays.toString(result) + " (" + count + "/" + expected + ").");
            SubmitOutcome outcome = new SubmitOutcome(true,
                    "result " + count + "/" + expected + " received for round " + round);

            if (count == expected) {
                aggregate(jobId);
            }
            return outcome;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Aggregates the results of the current round with the coordinator's strategy,
     * updates the global model, then puts the next round's tasks in the queues
     * or sets the job to FINISHED after the last round.
     *
     * @throws JobNotFoundException  if the job does not exist
     * @throws IllegalStateException if the job is not in progress or if results are missing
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
     * Sets to FAILED every IN_PROGRESS job whose current round has lasted longer than
     * the maximum delay, with the list of the participants that did not answer.
     * Called every second by the server's watcher.
     */
    public void checkRoundTimeouts() {
        lock.lock();
        try {
            long now = clock.millis();
            for (Job job : jobs) {
                if (job.getStatus() == Status.IN_PROGRESS
                        && now - job.getRoundStartMillis() > roundTimeout.toMillis()) {
                    Map<Integer, float[]> received = job.getResults();
                    List<Integer> missing = new ArrayList<>();
                    for (int id : job.getParticipantIds()) {
                        if (!received.containsKey(id)) {
                            missing.add(id);
                        }
                    }
                    failJob(job, "round " + job.getCurrentRound() + ": timeout of " + formatTimeout()
                            + " exceeded, no answer from: " + missing);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Status of a job.
     *
     * @throws JobNotFoundException if the job does not exist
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
     * The job itself, to read its status, its current round, its global model and its failure reason.
     *
     * @throws JobNotFoundException if the job does not exist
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

    /** Creates a TRAIN task for each participant of the job (current round) and puts it in its queue. */
    private void distributeRound(Job job) {
        float[] w = job.getGlobalModel().toArray();
        job.setRoundStartMillis(clock.millis());
        log("Round " + job.getCurrentRound() + "/" + job.getNumRounds() + " of job " + job.getJobId()
                + ": putting the tasks in the queues of " + job.getParticipantIds().size() + " participant(s), maximum delay "
                + formatTimeout() + ".");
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

    /** Sets the job to FAILED with its reason, and its unfinished tasks to FAILED. */
    private void failJob(Job job, String reason) {
        job.setStatus(Status.FAILED);
        job.setFailureReason(reason);
        for (TrainingTask task : job.getTasks()) {
            if (task.getTaskStatus() != Status.FINISHED) {
                task.setStatus(Status.FAILED);
            }
        }
        log("Job " + job.getJobId() + " failed (FAILED): " + reason + ".");
    }

    /** Ignores a result: message in the logs and a "not accepted" answer with the reason. */
    private static SubmitOutcome ignore(String origin, String reason) {
        log("Result ignored (" + origin + "): " + reason + ".");
        return new SubmitOutcome(false, "ignored: " + reason);
    }

    /** Readable delay per round, for example "30 s". */
    private String formatTimeout() {
        long millis = roundTimeout.toMillis();
        return millis % 1000 == 0 ? (millis / 1000) + " s" : millis + " ms";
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
            throw new JobNotFoundException(jobId);
        }
        return job;
    }

    private static String describe(Node node) {
        return node.getId() + " (" + node.getName() + ")";
    }

    /** "1 (A)" if the participant is registered, otherwise just "1". */
    private String describe(int nodeId) {
        Node node = findNode(nodeId);
        return node == null ? String.valueOf(nodeId) : describe(node);
    }

    private static void log(String message) {
        System.out.println("[COORDINATOR] " + LocalTime.now().format(TIME) + " " + message);
    }
}
