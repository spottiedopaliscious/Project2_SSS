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
 * Point central de l'apprentissage fédéré : il gère les participants et les jobs,
 * distribue les tâches, collecte les résultats et déclenche l'agrégation.
 *
 * <p>Les rounds avancent par événements, sans boucle bloquante :
 * {@code startJob} distribue le round 1 ; quand {@code submitResult} reçoit le dernier
 * résultat attendu, il appelle {@code aggregate}, qui distribue le round suivant ou termine le job.
 * Toutes les modifications d'état se font sous {@code lock} (verrou réentrant : une méthode
 * qui le détient peut appeler une autre méthode qui le prend aussi).</p>
 *
 * <p>Principe de l'apprentissage fédéré : le coordinateur ne lit, n'affiche et n'utilise jamais
 * les données locales des participants. Il ne connaît que leur id, leur nom et leurs résultats.</p>
 */
public class Coordinator {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    /** jobId utilisé par les tâches STOP, qui ne concernent aucun job. */
    private static final int NO_JOB = -1;

    private final List<Node> listOfNodes = new ArrayList<>();
    private final List<Job> jobs = new ArrayList<>();
    private final AggregationStrategy strategy;
    private final Lock lock = new ReentrantLock();

    /** Compteurs pour attribuer les identifiants des jobs et des tâches. */
    private int nextJobId = 1;
    private int nextTaskId = 1;

    /** Coordinateur avec la stratégie par défaut ({@link MeanStrategy}). */
    public Coordinator() {
        this(new MeanStrategy());
    }

    /** Coordinateur avec une stratégie choisie au démarrage (une seule pour tout le coordinateur). */
    public Coordinator(AggregationStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    // ===================== Participants =====================

    /**
     * Inscrit un participant. L'identifiant est choisi par l'utilisateur.
     *
     * @return {@code false} si un participant avec le même identifiant existe déjà
     */
    public boolean register(Node node) {
        Objects.requireNonNull(node, "node");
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
     * Retire un participant et arrête son thread (tâche STOP).
     * Chaque job en cours auquel il participe passe en FAILED, car il ne pourrait plus se terminer.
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
            dispatchTaskToNode(new TrainingTask(nextTaskId++, nodeId, TaskType.STOP, NO_JOB, 0, new float[0], 0f));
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
     * passe en IN_PROGRESS et distribue le round 1.
     *
     * @throws IllegalArgumentException si le job n'existe pas
     * @throws IllegalStateException    si le job n'est pas PENDING ou s'il n'y a aucun participant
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
     * Remet une tâche au participant concerné ({@code task.getNodeId()}), qui la dépose dans sa file.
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
            if (task.getTaskType() == TaskType.TRAIN) {
                log("Tâche " + task.getTaskId() + " (TRAIN) envoyée au participant " + describe(node)
                        + " : job " + task.getJobId() + ", round " + task.getRound()
                        + ", w = " + Arrays.toString(task.getValues()) + ", learningRate = " + task.getLearningRate() + ".");
            } else {
                log("Tâche " + task.getTaskId() + " (STOP) envoyée au participant " + describe(node) + ".");
            }
            task.setStatus(Status.IN_PROGRESS);
            node.receiveTask(task);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reçoit le résultat d'un participant pour un job et un round.
     * Un résultat inattendu (job inconnu ou terminé, autre round, participant hors du job,
     * doublon, taille incorrecte) est ignoré avec un message.
     * Quand le dernier résultat attendu arrive, l'agrégation est lancée.
     */
    public void submitResult(int nodeId, int jobId, int round, float[] result) {
        lock.lock();
        try {
            String origin = "participant " + nodeId + ", job " + jobId + ", round " + round;
            Job job = findJob(jobId);
            if (job == null) {
                log("Résultat ignoré (" + origin + ") : job inconnu.");
                return;
            }
            if (job.getStatus() != Status.IN_PROGRESS) {
                log("Résultat ignoré (" + origin + ") : le job est " + job.getStatus() + ".");
                return;
            }
            if (!job.getParticipantIds().contains(nodeId)) {
                log("Résultat ignoré (" + origin + ") : ce participant ne fait pas partie du job.");
                return;
            }
            if (round != job.getCurrentRound()) {
                log("Résultat ignoré (" + origin + ") : le round courant est " + job.getCurrentRound() + ".");
                return;
            }
            Map<Integer, float[]> received = job.getResults();
            if (received.containsKey(nodeId)) {
                log("Résultat ignoré (" + origin + ") : résultat déjà reçu pour ce round.");
                return;
            }
            int expectedSize = job.getGlobalModel().getParams().size();
            if (result == null || result.length != expectedSize) {
                log("Résultat ignoré (" + origin + ") : il faut " + expectedSize + " valeur(s).");
                return;
            }

            job.addResult(nodeId, result);
            markTaskFinished(job, nodeId, round);
            int count = received.size() + 1;
            int expected = job.getParticipantIds().size();
            log("Résultat reçu (" + origin + ") : " + Arrays.toString(result) + " (" + count + "/" + expected + ").");

            if (count == expected) {
                aggregate(jobId);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Agrège les résultats du round courant avec la stratégie du coordinateur,
     * met à jour le modèle global, puis distribue le round suivant
     * ou passe le job en FINISHED après le dernier round.
     *
     * @throws IllegalArgumentException si le job n'existe pas
     * @throws IllegalStateException    si le job n'est pas en cours ou si des résultats manquent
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
     * Statut d'un job.
     *
     * @throws IllegalArgumentException si le job n'existe pas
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
     * Le job lui-même, pour lire son statut, son round courant et son modèle global.
     *
     * @throws IllegalArgumentException si le job n'existe pas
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

    /** Crée et envoie une tâche TRAIN à chaque participant du job, pour le round courant. */
    private void distributeRound(Job job) {
        float[] w = job.getGlobalModel().toArray();
        log("Round " + job.getCurrentRound() + "/" + job.getNumRounds() + " du job " + job.getJobId()
                + " : envoi des tâches à " + job.getParticipantIds().size() + " participant(s).");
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

    /** Passe le job et ses tâches non terminées en FAILED. */
    private void failJob(Job job, String reason) {
        job.setStatus(Status.FAILED);
        for (TrainingTask task : job.getTasks()) {
            if (task.getTaskStatus() != Status.FINISHED) {
                task.setStatus(Status.FAILED);
            }
        }
        log("Job " + job.getJobId() + " en échec (FAILED) : " + reason + ".");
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
            throw new IllegalArgumentException("Aucun job avec l'id " + jobId + ".");
        }
        return job;
    }

    private static String describe(Node node) {
        return node.getId() + " (" + node.getName() + ")";
    }

    private static void log(String message) {
        System.out.println(LocalTime.now().format(TIME) + " [Coordinateur] " + message);
    }
}
