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
 * Programme principal du Coordinator Service : lit les options, crée le {@link Coordinator},
 * démarre le serveur gRPC et le « veilleur » des délais par round.
 *
 * <pre>
 * java -jar target/coordinator.jar [--port 50051] [--strategy mean|median|min|max] [--round-timeout 30]
 * </pre>
 *
 * <p>Ctrl+C arrête proprement le veilleur puis le serveur.</p>
 */
public final class CoordinatorServer {

    public static final int DEFAULT_PORT = 50051;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    /** Temps laissé aux appels en cours pour se terminer à l'arrêt. */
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
                if (option.startsWith("--") && equals > 0) {        // forme --option=valeur
                    value = option.substring(equals + 1);
                    option = option.substring(0, equals);
                }
                if (option.equals("--help") || option.equals("-h")) {
                    printUsage();
                    return;
                }
                if (!option.equals("--port") && !option.equals("--strategy") && !option.equals("--round-timeout")) {
                    throw new IllegalArgumentException("Option inconnue : " + args[i]);
                }
                if (value == null) {                                 // forme --option valeur
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("L'option " + option + " attend une valeur.");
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
            System.err.println("Impossible de démarrer le serveur gRPC sur le port " + port
                    + " (port déjà utilisé ?) : " + e.getMessage());
            System.exit(1);
            return;
        }

        // Le veilleur : toutes les secondes, il fait passer en FAILED les rounds qui dépassent le délai.
        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "veilleur-rounds");
            thread.setDaemon(true);
            return thread;
        });
        watcher.scheduleAtFixedRate(() -> {
            try {
                coordinator.checkRoundTimeouts();
            } catch (RuntimeException e) {
                // Sans ce try/catch, une erreur arrêterait le veilleur pour de bon.
                log("Erreur du veilleur : " + e.getMessage());
            }
        }, 1, 1, TimeUnit.SECONDS);

        log("Coordinator Service démarré (PID " + ProcessHandle.current().pid() + ").");
        log("Serveur gRPC en écoute sur le port " + port + ", stratégie " + strategy.getClass().getSimpleName()
                + ", délai maximum par round : " + timeoutSeconds + " s.");
        log("Ctrl+C pour arrêter.");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(server, watcher), "arret-coordinateur"));
        try {
            server.awaitTermination();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Arrêt propre (Ctrl+C) : le veilleur, puis le serveur, en laissant finir les appels en cours. */
    private static void stop(Server server, ScheduledExecutorService watcher) {
        log("Arrêt demandé : arrêt du veilleur et du serveur gRPC...");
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
        log("Coordinator Service arrêté.");
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text.strip());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // message ci-dessous
        }
        throw new IllegalArgumentException("Port invalide : " + text + " (entier entre 1 et 65535 attendu).");
    }

    private static long parseTimeout(String text) {
        try {
            long seconds = Long.parseLong(text.strip());
            if (seconds >= 1) {
                return seconds;
            }
        } catch (NumberFormatException e) {
            // message ci-dessous
        }
        throw new IllegalArgumentException("Délai par round invalide : " + text + " (nombre entier de secondes, au moins 1).");
    }

    private static AggregationStrategy createStrategy(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "mean" -> new MeanStrategy();
            case "median" -> new MedianStrategy();
            case "min" -> new MinStrategy();
            case "max" -> new MaxStrategy();
            default -> throw new IllegalArgumentException(
                    "Stratégie inconnue : " + name + " (valeurs possibles : mean, median, min, max).");
        };
    }

    private static void log(String message) {
        System.out.println("[COORDINATOR] " + LocalTime.now().format(TIME) + " " + message);
    }

    private static void printUsage() {
        System.out.println("Utilisation : java -jar target/coordinator.jar [--port 50051] "
                + "[--strategy mean|median|min|max] [--round-timeout 30]");
        System.out.println("  --port           port d'écoute du serveur gRPC (50051 par défaut)");
        System.out.println("  --strategy       stratégie d'agrégation (mean par défaut)");
        System.out.println("  --round-timeout  délai maximum d'un round, en secondes (30 par défaut)");
        System.out.println("  (la forme --option=valeur est aussi acceptée)");
    }
}
