package miniflower.coordinator.server;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import miniflower.coordinator.Coordinator;
import miniflower.coordinator.strategy.AggregationStrategy;
import miniflower.coordinator.strategy.MaxStrategy;
import miniflower.coordinator.strategy.MeanStrategy;
import miniflower.coordinator.strategy.MedianStrategy;
import miniflower.coordinator.strategy.MinStrategy;

/**
 * Main program of the Coordinator Service: reads the options, creates the {@link Coordinator},
 * starts the gRPC server and the "watcher" of the round timeouts.
 *
 * <pre>
 * java -jar target/coordinator.jar [--port 50051] [--strategy mean|median|min|max] [--round-timeout 30]
 * </pre>
 *
 * <p>Ctrl+C cleanly stops the watcher, then the server.</p>
 */
public final class CoordinatorServer {

    public static final int DEFAULT_PORT = 50051;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    /** Time left to the running calls to finish when stopping. */
    private static final long SHUTDOWN_GRACE_SECONDS = 5;

    private CoordinatorServer() {
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        String strategyName = "mean";
        long timeoutSeconds = Coordinator.DEFAULT_ROUND_TIMEOUT.toSeconds();
        AggregationStrategy strategy;
        try {
            for (int i = 0; i < args.length; i++) {
                String option = args[i];
                String value = null;
                int equals = option.indexOf('=');
                if (option.startsWith("--") && equals > 0) {        // --option=value form
                    value = option.substring(equals + 1);
                    option = option.substring(0, equals);
                }
                if (option.equals("--help") || option.equals("-h")) {
                    printUsage();
                    return;
                }
                if (!option.equals("--port") && !option.equals("--strategy") && !option.equals("--round-timeout")) {
                    throw new IllegalArgumentException("Unknown option: " + args[i]);
                }
                if (value == null) {                                 // --option value form
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("Option " + option + " expects a value.");
                    }
                    value = args[++i];
                }
                switch (option) {
                    case "--port" -> port = parsePort(value);
                    case "--strategy" -> strategyName = value;
                    default -> timeoutSeconds = parseTimeout(value);
                }
            }
            strategy = createStrategy(strategyName);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            printUsage();
            System.exit(2);
            return;
        }

        Coordinator coordinator = new Coordinator(strategy, Duration.ofSeconds(timeoutSeconds));
        Server server;
        try {
            server = Grpc.newServerBuilderForPort(port, InsecureServerCredentials.create())
                    .addService(new CoordinatorGrpcService(coordinator))
                    .build()
                    .start();
        } catch (IOException e) {
            System.err.println("Cannot start the gRPC server on port " + port
                    + " (port already in use?): " + e.getMessage());
            System.exit(1);
            return;
        }

        // The watcher: every second, it sets to FAILED the rounds that exceed the timeout.
        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "round-watcher");
            thread.setDaemon(true);
            return thread;
        });
        watcher.scheduleAtFixedRate(() -> {
            try {
                coordinator.checkRoundTimeouts();
            } catch (RuntimeException e) {
                // Without this try/catch, an error would stop the watcher for good.
                log("Watcher error: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.SECONDS);

        log("Coordinator Service started (PID " + ProcessHandle.current().pid() + ").");
        log("gRPC server listening on port " + port + ", strategy " + strategy.getClass().getSimpleName()
                + ", maximum delay per round: " + timeoutSeconds + " s.");
        log("Ctrl+C to stop.");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(server, watcher), "coordinator-shutdown"));
        try {
            server.awaitTermination();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Clean shutdown (Ctrl+C): the watcher, then the server, letting the running calls finish. */
    private static void stop(Server server, ScheduledExecutorService watcher) {
        log("Shutdown requested: stopping the watcher and the gRPC server...");
        watcher.shutdownNow();
        server.shutdown();
        try {
            if (!server.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException e) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
        log("Coordinator Service stopped.");
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text.strip());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // message below
        }
        throw new IllegalArgumentException("Invalid port: " + text + " (integer between 1 and 65535 expected).");
    }

    private static long parseTimeout(String text) {
        try {
            long seconds = Long.parseLong(text.strip());
            if (seconds >= 1) {
                return seconds;
            }
        } catch (NumberFormatException e) {
            // message below
        }
        throw new IllegalArgumentException("Invalid delay per round: " + text + " (whole number of seconds, at least 1).");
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

    private static void log(String message) {
        System.out.println("[COORDINATOR] " + LocalTime.now().format(TIME) + " " + message);
    }

    private static void printUsage() {
        System.out.println("Usage: java -jar target/coordinator.jar [--port 50051] "
                + "[--strategy mean|median|min|max] [--round-timeout 30]");
        System.out.println("  --port           listening port of the gRPC server (50051 by default)");
        System.out.println("  --strategy       aggregation strategy (mean by default)");
        System.out.println("  --round-timeout  maximum delay of a round, in seconds (30 by default)");
        System.out.println("  (the --option=value form is also accepted)");
    }
}
