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
 * Point d'entrée de la version monolithique.
 *
 * <ul>
 *   <li>{@code --demo} : joue le scénario de l'énoncé (A, B, C renvoient 10, 20, 30 ; moyenne = 20) ;</li>
 *   <li>sans option : ouvre un menu console ;</li>
 *   <li>{@code --strategy=mean|median|min|max} : stratégie d'agrégation (mean par défaut).</li>
 * </ul>
 *
 * <p>Chaque participant est lancé dans son propre thread ({@code new Thread(node)})
 * juste après son inscription.</p>
 */
public final class MonolithApp {

    /** Temps maximal d'attente de la fin d'un job, en millisecondes. */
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
                System.err.println("Option inconnue : " + arg);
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
            System.err.println("Erreur de lecture de l'entrée : " + e.getMessage());
            success = false;
        } finally {
            app.stopAllNodes();
        }
        if (!success) {
            System.exit(1);
        }
    }

    // ===================== Mode démonstration =====================

    private boolean runDemo() {
        System.out.println("==================================================================");
        System.out.println(" Démonstration : apprentissage fédéré, version monolithique");
        System.out.println(" Stratégie d'agrégation : " + strategyName);
        System.out.println("==================================================================");

        title("Étape 1 : inscription des participants");
        registerAndStart(new Node(1, "A", List.of(8f, 10f, 12f), coordinator));
        registerAndStart(new Node(2, "B", List.of(18f, 20f, 22f), coordinator));
        registerAndStart(new Node(3, "C", List.of(28f, 30f, 32f), coordinator));

        title("Étape 2 : création du job (1 round, learningRate = 1.0)");
        int jobId = coordinator.createJob(1, 1.0f);

        title("Étape 3 : démarrage du job (tâches envoyées, entraînement local, résultats, agrégation)");
        coordinator.startJob(jobId);
        Status status = waitForEnd(jobId);

        title("Étape 4 : résultat final");
        Job job = coordinator.getJob(jobId);
        System.out.println("Statut du job " + jobId + "   : " + status);
        System.out.println("Rounds effectués : " + job.getCurrentRound() + "/" + job.getNumRounds());
        System.out.println("Modèle global    : " + job.getGlobalModel());
        System.out.println("Calcul attendu avec MeanStrategy : w_global = (10 + 20 + 30) / 3 = 20");

        title("Étape 5 : arrêt des participants");
        return status == Status.FINISHED;
    }

    // ===================== Mode menu =====================

    private void runMenu() throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        System.out.println("Mini Flower : version monolithique (stratégie : " + strategyName + ")");
        while (true) {
            System.out.println();
            System.out.println("1. Inscrire un participant");
            System.out.println("2. Lister les participants");
            System.out.println("3. Créer un job");
            System.out.println("4. Démarrer un job");
            System.out.println("5. Voir le statut d'un job");
            System.out.println("0. Quitter");
            try {
                String choice = read(in, "Votre choix : ");
                switch (choice) {
                    case "1" -> menuRegister(in);
                    case "2" -> menuListNodes();
                    case "3" -> menuCreateJob(in);
                    case "4" -> menuStartJob(in);
                    case "5" -> menuJobStatus(in);
                    case "0" -> {
                        return;
                    }
                    default -> System.out.println("Choix invalide.");
                }
            } catch (EOFException e) {
                System.out.println();
                return;
            } catch (IllegalArgumentException | IllegalStateException e) {
                System.out.println("Erreur : " + e.getMessage());
            }
        }
    }

    private void menuRegister(BufferedReader in) throws IOException {
        int id = parseInt(read(in, "Id du participant (entier) : "));
        String name = read(in, "Nom : ");
        List<Float> data = parseData(read(in, "Données locales (nombres séparés par des espaces, ex. : 8 10 12) : "));
        if (registerAndStart(new Node(id, name, data, coordinator))) {
            System.out.println("Participant " + id + " inscrit.");
        } else {
            System.out.println("Échec : l'id " + id + " est déjà utilisé.");
        }
    }

    private void menuListNodes() {
        List<Node> nodes = coordinator.getListOfNodes();
        if (nodes.isEmpty()) {
            System.out.println("Aucun participant inscrit.");
            return;
        }
        System.out.println(nodes.size() + " participant(s) :");
        for (Node node : nodes) {
            System.out.println("  - id " + node.getId() + " : " + node.getName() + ", données = " + node.getLocalData());
        }
    }

    private void menuCreateJob(BufferedReader in) throws IOException {
        String roundsText = read(in, "Nombre de rounds [1] : ");
        int rounds = roundsText.isEmpty() ? 1 : parseInt(roundsText);
        String rateText = read(in, "learningRate [1.0] : ");
        float learningRate = rateText.isEmpty() ? 1.0f : parseFloat(rateText);
        int jobId = coordinator.createJob(rounds, learningRate);
        System.out.println("Job créé avec l'id " + jobId + ".");
    }

    private void menuStartJob(BufferedReader in) throws IOException {
        int jobId = parseInt(read(in, "Id du job : "));
        coordinator.startJob(jobId);
        Status status = waitForEnd(jobId);
        if (status == Status.IN_PROGRESS) {
            System.out.println("Le job " + jobId + " est toujours en cours : consultez son statut (choix 5).");
        } else {
            System.out.println("Le job " + jobId + " est " + status + ".");
        }
    }

    private void menuJobStatus(BufferedReader in) throws IOException {
        int jobId = parseInt(read(in, "Id du job : "));
        Status status = coordinator.getJobStatus(jobId);
        Job job = coordinator.getJob(jobId);
        System.out.println("Job " + jobId + " :");
        System.out.println("  statut        : " + status);
        System.out.println("  round courant : " + job.getCurrentRound() + "/" + job.getNumRounds());
        System.out.println("  learningRate  : " + job.getLearningRate());
        System.out.println("  participants  : " + job.getParticipantIds());
        System.out.println("  tâches envoyées : " + job.getTasks().size());
        System.out.println("  modèle global : " + job.getGlobalModel());
    }

    // ===================== Outils =====================

    /** Inscrit le participant puis, si l'inscription réussit, le lance dans son propre thread. */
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

    /** Retire tous les participants (tâche STOP) et attend la fin de leurs threads. */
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

    /** Attend que le job ne soit plus IN_PROGRESS (ou que le délai soit dépassé) et renvoie son statut. */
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
                    "Stratégie inconnue : " + name + " (valeurs possibles : mean, median, min, max).");
        };
    }

    /** Lit une ligne ; lève EOFException si l'entrée est fermée (Ctrl+D). */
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
            throw new IllegalArgumentException("Nombre entier attendu (reçu : \"" + text + "\").");
        }
    }

    /** Accepte le point ou la virgule comme séparateur décimal (ex. : 0.5 ou 0,5). */
    private static float parseFloat(String text) {
        try {
            return Float.parseFloat(text.strip().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Nombre attendu (reçu : \"" + text + "\").");
        }
    }

    /** Valeurs séparées par des espaces ou des points-virgules. */
    private static List<Float> parseData(String text) {
        List<Float> data = new ArrayList<>();
        for (String part : text.strip().split("[\\s;]+")) {
            if (!part.isEmpty()) {
                data.add(parseFloat(part));
            }
        }
        if (data.isEmpty()) {
            throw new IllegalArgumentException("Il faut au moins une donnée locale.");
        }
        return data;
    }

    private static void title(String text) {
        System.out.println();
        System.out.println("--- " + text + " ---");
    }

    private static void printUsage() {
        System.out.println("Utilisation : java -jar target/monolith.jar [--demo] [--strategy=mean|median|min|max]");
        System.out.println("  --demo          joue le scénario de l'énoncé puis s'arrête");
        System.out.println("  (sans --demo)   ouvre le menu console");
        System.out.println("  --strategy=...  stratégie d'agrégation (mean par défaut)");
    }
}
