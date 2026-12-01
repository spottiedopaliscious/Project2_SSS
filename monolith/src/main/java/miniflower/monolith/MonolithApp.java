package miniflower.monolith;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import miniflower.monolith.strategy.AggregationStrategy;
import miniflower.monolith.strategy.MaxStrategy;
import miniflower.monolith.strategy.MeanStrategy;
import miniflower.monolith.strategy.MedianStrategy;
import miniflower.monolith.strategy.MinStrategy;

/**
 * Entry point of the monolithic version.
 *
 * <ul>
 *   <li>{@code --demo}: plays the assignment's scenario (A, B, C send back 10, 20, 30; mean = 20);</li>
 *   <li>without an option: opens a console menu;</li>
 *   <li>{@code --strategy=mean|median|min|max}: aggregation strategy (mean by default).</li>
 * </ul>
 *
 * <p>Each participant is started in its own thread ({@code new Thread(node)})
 * right after its registration.</p>
 */
public final class MonolithApp {

    /** Maximum time to wait for the end of a job, in milliseconds. */
    private static final long JOB_TIMEOUT_MS = 10_000;
    private static final long POLL_INTERVAL_MS = 50;
    private static final long THREAD_JOIN_MS = 2_000;

    private final Coordinator coordinator;
    private final String strategyName;
    private final Map<Integer, Thread> nodeThreads = new LinkedHashMap<>();

    private MonolithApp(AggregationStrategy strategy) {
        this.coordinator = new Coordinator(strategy);
        this.strategyName = strategy.getClass().getSimpleName();
    }

    public static void main(String[] args) {
        boolean demo = false;
        String strategyOption = "mean";
        for (String arg : args) {
            if (arg.equals("--demo")) {
                demo = true;
            } else if (arg.startsWith("--strategy=")) {
                strategyOption = arg.substring("--strategy=".length());
            } else if (arg.equals("--help") || arg.equals("-h")) {
                printUsage();
                return;
            } else {
                System.err.println("Unknown option: " + arg);
                printUsage();
                System.exit(2);
            }
        }

        AggregationStrategy strategy;
        try {
            strategy = createStrategy(strategyOption);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            printUsage();
            System.exit(2);
            return;
        }

        MonolithApp app = new MonolithApp(strategy);
        boolean success = true;
        try {
            if (demo) {
                success = app.runDemo();
            } else {
                app.runMenu();
            }
        } catch (IOException e) {
            System.err.println("Error while reading the input: " + e.getMessage());
            success = false;
        } finally {
            app.stopAllNodes();
        }
        if (!success) {
            System.exit(1);
        }
    }

    // ===================== Demo mode =====================

    private boolean runDemo() {
        System.out.println("==================================================================");
        System.out.println(" Demo: federated learning, monolithic version");
        System.out.println(" Aggregation strategy: " + strategyName);
        System.out.println("==================================================================");

        title("Step 1: registering the participants");
        registerAndStart(new Node(1, "A", List.of(8f, 10f, 12f), coordinator));
        registerAndStart(new Node(2, "B", List.of(18f, 20f, 22f), coordinator));
        registerAndStart(new Node(3, "C", List.of(28f, 30f, 32f), coordinator));

        title("Step 2: creating the job (1 round, learningRate = 1.0)");
        int jobId = coordinator.createJob(1, 1.0f);

        title("Step 3: starting the job (tasks sent, local training, results, aggregation)");
        coordinator.startJob(jobId);
        Status status = waitForEnd(jobId);

        title("Step 4: final result");
        Job job = coordinator.getJob(jobId);
        System.out.println("Status of job " + jobId + "  : " + status);
        System.out.println("Rounds completed : " + job.getCurrentRound() + "/" + job.getNumRounds());
        System.out.println("Global model     : " + job.getGlobalModel());
        System.out.println("Expected computation with MeanStrategy: w_global = (10 + 20 + 30) / 3 = 20");

        title("Step 5: stopping the participants");
        return status == Status.FINISHED;
    }

    // ===================== Menu mode =====================

    private void runMenu() throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        System.out.println("Mini Flower: monolithic version (strategy: " + strategyName + ")");
        while (true) {
            System.out.println();
            System.out.println("1. Register a participant");
            System.out.println("2. List the participants");
            System.out.println("3. Create a job");
            System.out.println("4. Start a job");
            System.out.println("5. Show the status of a job");
            System.out.println("0. Quit");
            try {
                String choice = read(in, "Your choice: ");
                switch (choice) {
                    case "1" -> menuRegister(in);
                    case "2" -> menuListNodes();
                    case "3" -> menuCreateJob(in);
                    case "4" -> menuStartJob(in);
                    case "5" -> menuJobStatus(in);
                    case "0" -> {
                        return;
                    }
                    default -> System.out.println("Invalid choice.");
                }
            } catch (EOFException e) {
                System.out.println();
                return;
            } catch (IllegalArgumentException | IllegalStateException e) {
                System.out.println("Error: " + e.getMessage());
            }
        }
    }

    private void menuRegister(BufferedReader in) throws IOException {
        int id = parseInt(read(in, "Participant id (integer): "));
        String name = read(in, "Name: ");
        List<Float> data = parseData(read(in, "Local data (numbers separated by spaces, e.g. 8 10 12): "));
        if (registerAndStart(new Node(id, name, data, coordinator))) {
            System.out.println("Participant " + id + " registered (data entered: " + data + ").");
        } else {
            System.out.println("Failed: id " + id + " is already used.");
        }
    }

    private void menuListNodes() {
        List<Node> nodes = coordinator.getListOfNodes();
        if (nodes.isEmpty()) {
            System.out.println("No participant registered.");
            return;
        }
        System.out.println(nodes.size() + " participant(s):");
        for (Node node : nodes) {
            System.out.println("  - id " + node.getId() + ": " + node.getName());
        }
    }

    private void menuCreateJob(BufferedReader in) throws IOException {
        String roundsText = read(in, "Number of rounds [1]: ");
        int rounds = roundsText.isEmpty() ? 1 : parseInt(roundsText);
        String rateText = read(in, "learningRate [1.0]: ");
        float learningRate = rateText.isEmpty() ? 1.0f : parseFloat(rateText);
        int jobId = coordinator.createJob(rounds, learningRate);
        System.out.println("Job created with id " + jobId + ".");
    }

    private void menuStartJob(BufferedReader in) throws IOException {
        int jobId = parseInt(read(in, "Job id: "));
        coordinator.startJob(jobId);
        Status status = waitForEnd(jobId);
        if (status == Status.IN_PROGRESS) {
            System.out.println("Job " + jobId + " is still in progress: check its status (choice 5).");
        } else {
            System.out.println("Job " + jobId + " is " + status + ".");
        }
    }

    private void menuJobStatus(BufferedReader in) throws IOException {
        int jobId = parseInt(read(in, "Job id: "));
        Status status = coordinator.getJobStatus(jobId);
        Job job = coordinator.getJob(jobId);
        System.out.println("Job " + jobId + ":");
        System.out.println("  status        : " + status);
        System.out.println("  current round : " + job.getCurrentRound() + "/" + job.getNumRounds());
        System.out.println("  learningRate  : " + job.getLearningRate());
        System.out.println("  participants  : " + job.getParticipantIds());
        System.out.println("  tasks sent    : " + job.getTasks().size());
        System.out.println("  global model  : " + job.getGlobalModel());
    }

    // ===================== Helpers =====================

    /** Registers the participant then, if the registration succeeds, starts it in its own thread. */
    private boolean registerAndStart(Node node) {
        if (!coordinator.register(node)) {
            return false;
        }
        Thread thread = new Thread(node, "node-" + node.getId());
        thread.setDaemon(true);
        thread.start();
        nodeThreads.put(node.getId(), thread);
        return true;
    }

    /** Removes all the participants (STOP task) and waits for their threads to end. */
    private void stopAllNodes() {
        for (Node node : coordinator.getListOfNodes()) {
            coordinator.removeNode(node.getId());
        }
        for (Thread thread : nodeThreads.values()) {
            try {
                thread.join(THREAD_JOIN_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        nodeThreads.clear();
    }

    /** Waits until the job is no longer IN_PROGRESS (or the timeout is exceeded) and returns its status. */
    private Status waitForEnd(int jobId) {
        long deadline = System.currentTimeMillis() + JOB_TIMEOUT_MS;
        Status status = coordinator.getJobStatus(jobId);
        while (status == Status.IN_PROGRESS && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            status = coordinator.getJobStatus(jobId);
        }
        return status;
    }

    private static AggregationStrategy createStrategy(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "mean" -> new MeanStrategy();
            case "median" -> new MedianStrategy();
            case "min" -> new MinStrategy();
            case "max" -> new MaxStrategy();
            default -> throw new IllegalArgumentException(
                    "Unknown strategy: " + name + " (possible values: mean, median, min, max).");
        };
    }

    /** Reads a line; throws EOFException if the input is closed (Ctrl+D). */
    private static String read(BufferedReader in, String label) throws IOException {
        System.out.print(label);
        System.out.flush();
        String line = in.readLine();
        if (line == null) {
            throw new EOFException();
        }
        return line.strip();
    }

    private static int parseInt(String text) {
        try {
            return Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Integer expected (received: \"" + text + "\").");
        }
    }

    /** Accepts a dot or a comma as the decimal separator (e.g. 0.5 or 0,5). */
    private static float parseFloat(String text) {
        try {
            return Float.parseFloat(text.strip().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Number expected (received: \"" + text + "\").");
        }
    }

    /** Values separated by spaces or semicolons. */
    private static List<Float> parseData(String text) {
        List<Float> data = new ArrayList<>();
        for (String part : text.strip().split("[\\s;]+")) {
            if (!part.isEmpty()) {
                data.add(parseFloat(part));
            }
        }
        if (data.isEmpty()) {
            throw new IllegalArgumentException("At least one local data value is needed.");
        }
        return data;
    }

    private static void title(String text) {
        System.out.println();
        System.out.println("--- " + text + " ---");
    }

    private static void printUsage() {
        System.out.println("Usage: java -jar target/monolith.jar [--demo] [--strategy=mean|median|min|max]");
        System.out.println("  --demo          plays the assignment's scenario then stops");
        System.out.println("  (without --demo) opens the console menu");
        System.out.println("  --strategy=...  aggregation strategy (mean by default)");
    }
}
