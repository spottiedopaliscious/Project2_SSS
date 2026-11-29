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
 * Point central de l'apprentissage fédéré, côté serveur : il gère les participants et les jobs,
 * dépose les tâches dans la file de chaque participant, collecte les résultats et déclenche l'agrégation.
 *
 * <p>Copie adaptée du coordinateur du monolithe. Les participants sont maintenant des processus
 * séparés : chacun vient chercher ses tâches avec {@link #getTrainingTask(int)} (RPC GetTrainingTask)
 * et renvoie ses résultats avec {@link #submitResult(int, int, int, float[])} (RPC SubmitTrainingResult).
 * Cette classe ne connaît pas gRPC : c'est la couche {@code CoordinatorGrpcService} qui l'appelle.</p>
 *
 * <p>Les rounds avancent par événements : le dernier résultat attendu déclenche {@code aggregate}.
 * Si un round dure plus longtemps que le délai maximum, {@link #checkRoundTimeouts()} fait passer
 * le job en FAILED (un participant ne répond plus).</p>
 *
 * <p>Plusieurs RPC peuvent arriver en même temps (dans plusieurs threads) : toutes les lectures
 * et modifications d'état se font sous {@code lock} (verrou réentrant : une méthode qui le détient
 * peut appeler une autre méthode qui le prend aussi).</p>
 *
 * <p>Principe de l'apprentissage fédéré : le coordinateur ne reçoit jamais les données locales
 * des participants. Il ne connaît que leur id, leur nom et les paramètres qu'ils renvoient.</p>
 */
public class Coordinator {

    /** Délai maximum d'un round, par défaut (option --round-timeout du serveur). */
    public static final Duration DEFAULT_ROUND_TIMEOUT = Duration.ofSeconds(30);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final List<Node> listOfNodes = new ArrayList<>();
    private final List<Job> jobs = new ArrayList<>();
    private final AggregationStrategy strategy;
    private final Lock lock = new ReentrantLock();
    /** Durée maximale d'un round avant que le job passe en FAILED. */
    private final Duration roundTimeout;
    /** Horloge qui mesure la durée des rounds (les tests utilisent une horloge qu'ils avancent eux-mêmes). */
    private final Clock clock;

    /** Compteurs pour attribuer les identifiants des jobs et des tâches. */
    private int nextJobId = 1;
    private int nextTaskId = 1;

    /** Coordinateur avec la stratégie par défaut ({@link MeanStrategy}) et le délai par défaut (30 s). */
    public Coordinator() {
        this(new MeanStrategy());
    }

    /** Coordinateur avec une stratégie choisie au démarrage (une seule pour tout le coordinateur). */
    public Coordinator(AggregationStrategy strategy) {
        this(strategy, DEFAULT_ROUND_TIMEOUT);
    }

    /** Coordinateur avec une stratégie et un délai maximum par round, mesuré avec l'horloge du système. */
    public Coordinator(AggregationStrategy strategy, Duration roundTimeout) {
        this(strategy, roundTimeout, Clock.systemUTC());
    }

    /** Comme le constructeur précédent, avec une horloge choisie (utilisé par les tests). */
    public Coordinator(AggregationStrategy strategy, Duration roundTimeout, Clock clock) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(roundTimeout, "roundTimeout");
        if (roundTimeout.isZero() || roundTimeout.isNegative()) {
            throw new IllegalArgumentException("Le délai par round doit être strictement positif (reçu : " + roundTimeout + ").");
        }
        this.roundTimeout = roundTimeout;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    // ===================== Participants =====================

    /**
     * Inscrit un participant (son représentant : id et nom). L'identifiant est choisi par l'utilisateur.
     *
     * @return {@code false} si un participant avec le même identifiant existe déjà
     * @throws IllegalArgumentException si l'identifiant est inférieur à 1 (en proto3, 0 est aussi
     *                                  la valeur d'un champ non rempli)
     */
    public boolean register(Node node) {
        Objects.requireNonNull(node, "node");
        if (node.getId() < 1) {
            throw new IllegalArgumentException("L'identifiant du participant doit être au moins 1 (reçu : "
                    + node.getId() + ").");
        }
        lock.lock();
        try {
            if (findNode(node.getId()) != null) {
                log("Inscription refusée : l'id " + node.getId() + " est déjà utilisé.");
                return false;
            }
            listOfNodes.add(node);
            log("Participant " + describe(node) + " inscrit.");
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** Liste des participants inscrits (copie non modifiable). */
    public List<Node> getListOfNodes() {
        lock.lock();
        try {
            return List.copyOf(listOfNodes);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Retire un participant (sa file de tâches disparaît avec lui).
     * Chaque job en cours auquel il participe passe en FAILED, car il ne pourrait plus se terminer.
     * Cette méthode n'est pas exposée en RPC.
     */
    public void removeNode(int nodeId) {
        lock.lock();
        try {
            Node node = findNode(nodeId);
            if (node == null) {
                log("Retrait impossible : aucun participant avec l'id " + nodeId + ".");
                return;
            }
            for (Job job : jobs) {
                if (job.getStatus() == Status.IN_PROGRESS && job.getParticipantIds().contains(nodeId)) {
                    failJob(job, "le participant " + describe(node) + " a été retiré");
                }
            }
            listOfNodes.remove(node);
            log("Participant " + describe(node) + " retiré.");
        } finally {
            lock.unlock();
        }
    }

    // ===================== Jobs =====================

    /** Crée un job avec learningRate = 1.0. */
    public int createJob(int numRounds) {
        return createJob(numRounds, 1.0f);
    }

    /**
     * Crée un job (statut PENDING) avec le modèle initial [0.0].
     *
     * @return l'identifiant du job
     * @throws IllegalArgumentException si numRounds &lt; 1 ou si learningRate n'est pas strictement positif
     */
    public int createJob(int numRounds, float learningRate) {
        lock.lock();
        try {
            Job job = new Job(nextJobId, numRounds, learningRate);
            nextJobId++;
            jobs.add(job);
            log("Job " + job.getJobId() + " créé : " + numRounds + " round(s), learningRate = " + learningRate
                    + ", modèle initial = " + job.getGlobalModel() + ".");
            return job.getJobId();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Démarre un job : il prend tous les participants inscrits à ce moment-là,
     * passe en IN_PROGRESS et dépose les tâches du round 1.
     *
     * @throws JobNotFoundException  si le job n'existe pas
     * @throws IllegalStateException si le job n'est pas PENDING ou s'il n'y a aucun participant
     */
    public void startJob(int jobId) {
        lock.lock();
        try {
            Job job = requireJob(jobId);
            if (job.getStatus() != Status.PENDING) {
                throw new IllegalStateException("Le job " + jobId + " ne peut pas être démarré : son statut est "
                        + job.getStatus() + " (il doit être PENDING).");
            }
            if (listOfNodes.isEmpty()) {
                throw new IllegalStateException("Impossible de démarrer le job " + jobId
                        + " : aucun participant inscrit (il en faut au moins 1).");
            }
            List<Integer> ids = new ArrayList<>();
            for (Node node : listOfNodes) {
                ids.add(node.getId());
            }
            job.setParticipantIds(ids);
            job.setStatus(Status.IN_PROGRESS);
            job.setCurrentRound(1);
            log("Job " + jobId + " démarré avec " + ids.size() + " participant(s) : " + ids + ".");
            distributeRound(job);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Dépose une tâche dans la file du participant concerné ({@code task.getNodeId()}).
     * La tâche reste PENDING jusqu'à ce que le participant la demande avec {@link #getTrainingTask(int)}.
     *
     * @throws IllegalArgumentException si le participant n'existe pas
     */
    public void dispatchTaskToNode(TrainingTask task) {
        Objects.requireNonNull(task, "task");
        lock.lock();
        try {
            Node node = findNode(task.getNodeId());
            if (node == null) {
                throw new IllegalArgumentException("Aucun participant avec l'id " + task.getNodeId() + ".");
            }
            node.receiveTask(task);
            log("Tâche " + task.getTaskId() + " (" + task.getTaskType() + ") déposée dans la file du participant "
                    + describe(node) + " : job " + task.getJobId() + ", round " + task.getRound() + ".");
        } finally {
            lock.unlock();
        }
    }

    /**
     * Un participant demande une tâche (RPC GetTrainingTask, environ toutes les secondes).
     * La prochaine tâche de sa file lui est remise et passe IN_PROGRESS.
     * Une tâche dont le job n'est plus IN_PROGRESS (par exemple un job en échec) est abandonnée :
     * elle n'est jamais remise.
     * Les réponses sans tâche ne sont pas journalisées (il y en a une par seconde et par participant).
     *
     * @return NOT_REGISTERED si l'id est inconnu, NO_TASK si aucune tâche n'attend, sinon TASK avec la tâche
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
                    log("Tâche " + task.getTaskId() + " (" + task.getTaskType() + ") remise au participant "
                            + describe(node) + " via GetTrainingTask : job " + task.getJobId()
                            + ", round " + task.getRound() + ", w = " + Arrays.toString(task.getValues())
                            + ", learningRate = " + task.getLearningRate() + ".");
                    return new TaskPoll(TaskPoll.State.TASK, task);
                }
                task = node.pollTask(); // tâche d'un job terminé ou en échec : abandonnée
            }
            return new TaskPoll(TaskPoll.State.NO_TASK, null);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reçoit le résultat d'un participant pour un job et un round.
     * Un résultat inattendu (job inconnu ou pas en cours, participant hors du job, autre round,
     * doublon, taille incorrecte) est ignoré : ce n'est pas une erreur, la réponse donne la raison.
     * Quand le dernier résultat attendu arrive, l'agrégation est lancée.
     *
     * @return accepté ou non, avec une explication
     */
    public SubmitOutcome submitResult(int nodeId, int jobId, int round, float[] result) {
        lock.lock();
        try {
            String origin = "participant " + describe(nodeId) + ", job " + jobId + ", round " + round;
            Job job = findJob(jobId);
            if (job == null) {
                return ignore(origin, "job inconnu");
            }
            if (job.getStatus() != Status.IN_PROGRESS) {
                return ignore(origin, "le job est " + job.getStatus());
            }
            if (!job.getParticipantIds().contains(nodeId)) {
                return ignore(origin, "ce participant ne fait pas partie du job");
            }
            if (round != job.getCurrentRound()) {
                return ignore(origin, "le round courant est " + job.getCurrentRound());
            }
            if (job.getResults().containsKey(nodeId)) {
                return ignore(origin, "résultat déjà reçu pour ce round");
            }
            int expectedSize = job.getGlobalModel().getParams().size();
            if (result == null || result.length != expectedSize) {
                return ignore(origin, "il faut " + expectedSize + " valeur(s)");
            }

            job.addResult(nodeId, result);
            markTaskFinished(job, nodeId, round);
            int count = job.getResultCount();
            int expected = job.getParticipantIds().size();
            log("Résultat reçu (" + origin + ") : " + Arrays.toString(result) + " (" + count + "/" + expected + ").");
            SubmitOutcome outcome = new SubmitOutcome(true,
                    "résultat " + count + "/" + expected + " reçu pour le round " + round);

            if (count == expected) {
                aggregate(jobId);
            }
            return outcome;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Agrège les résultats du round courant avec la stratégie du coordinateur,
     * met à jour le modèle global, puis dépose les tâches du round suivant
     * ou passe le job en FINISHED après le dernier round.
     *
     * @throws JobNotFoundException  si le job n'existe pas
     * @throws IllegalStateException si le job n'est pas en cours ou si des résultats manquent
     */
    public void aggregate(int jobId) {
        lock.lock();
        try {
            Job job = requireJob(jobId);
            if (job.getStatus() != Status.IN_PROGRESS) {
                throw new IllegalStateException("Agrégation impossible : le job " + jobId + " est " + job.getStatus() + ".");
            }
            Map<Integer, float[]> received = job.getResults();
            List<Integer> participants = job.getParticipantIds();
            if (received.size() != participants.size()) {
                throw new IllegalStateException("Agrégation impossible : " + received.size() + "/"
                        + participants.size() + " résultats reçus pour le job " + jobId + ".");
            }

            // Résultats dans l'ordre des participants, pour un calcul reproductible.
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
                failJob(job, "erreur pendant l'agrégation (" + e.getMessage() + ")");
                return;
            }
            job.setGlobalModel(model);
            log("Agrégation (" + strategy.getClass().getSimpleName() + ") du round " + job.getCurrentRound()
                    + "/" + job.getNumRounds() + " du job " + jobId + " : " + details + " => modèle global = " + model + ".");

            if (job.getCurrentRound() < job.getNumRounds()) {
                job.setCurrentRound(job.getCurrentRound() + 1);
                job.clearResults();
                distributeRound(job);
            } else {
                job.setStatus(Status.FINISHED);
                log("Job " + jobId + " terminé (" + job.getNumRounds() + " round(s)). Modèle global final : " + model + ".");
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Fait passer en FAILED tout job IN_PROGRESS dont le round courant dure depuis plus longtemps que
     * le délai maximum, avec la liste des participants qui n'ont pas répondu.
     * Appelée toutes les secondes par le veilleur du serveur.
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
                    failJob(job, "round " + job.getCurrentRound() + " : délai de " + formatTimeout()
                            + " dépassé, pas de réponse de : " + missing);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Statut d'un job.
     *
     * @throws JobNotFoundException si le job n'existe pas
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
     * Le job lui-même, pour lire son statut, son round courant, son modèle global et son motif d'échec.
     *
     * @throws JobNotFoundException si le job n'existe pas
     */
    public Job getJob(int jobId) {
        lock.lock();
        try {
            return requireJob(jobId);
        } finally {
            lock.unlock();
        }
    }

    // ===================== Méthodes internes (appelées sous le verrou) =====================

    /** Crée une tâche TRAIN pour chaque participant du job (round courant) et la dépose dans sa file. */
    private void distributeRound(Job job) {
        float[] w = job.getGlobalModel().toArray();
        job.setRoundStartMillis(clock.millis());
        log("Round " + job.getCurrentRound() + "/" + job.getNumRounds() + " du job " + job.getJobId()
                + " : dépôt des tâches pour " + job.getParticipantIds().size() + " participant(s), délai maximum "
                + formatTimeout() + ".");
        for (int nodeId : job.getParticipantIds()) {
            TrainingTask task = new TrainingTask(nextTaskId++, nodeId, TaskType.TRAIN,
                    job.getJobId(), job.getCurrentRound(), w, job.getLearningRate());
            job.addTask(task);
            dispatchTaskToNode(task);
        }
    }

    /** Passe la tâche TRAIN du participant pour ce round en FINISHED. */
    private void markTaskFinished(Job job, int nodeId, int round) {
        for (TrainingTask task : job.getTasks()) {
            if (task.getNodeId() == nodeId && task.getRound() == round && task.getTaskType() == TaskType.TRAIN) {
                task.setStatus(Status.FINISHED);
            }
        }
    }

    /** Passe le job en FAILED avec son motif, et ses tâches non terminées en FAILED. */
    private void failJob(Job job, String reason) {
        job.setStatus(Status.FAILED);
        job.setFailureReason(reason);
        for (TrainingTask task : job.getTasks()) {
            if (task.getTaskStatus() != Status.FINISHED) {
                task.setStatus(Status.FAILED);
            }
        }
        log("Job " + job.getJobId() + " en échec (FAILED) : " + reason + ".");
    }

    /** Ignore un résultat : message dans les logs et réponse « non accepté » avec la raison. */
    private static SubmitOutcome ignore(String origin, String reason) {
        log("Résultat ignoré (" + origin + ") : " + reason + ".");
        return new SubmitOutcome(false, "ignoré : " + reason);
    }

    /** Délai par round lisible, par exemple « 30 s ». */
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

    /** « 1 (A) » si le participant est inscrit, sinon seulement « 1 ». */
    private String describe(int nodeId) {
        Node node = findNode(nodeId);
        return node == null ? String.valueOf(nodeId) : describe(node);
    }

    private static void log(String message) {
        System.out.println("[COORDINATOR] " + LocalTime.now().format(TIME) + " " + message);
    }
}
