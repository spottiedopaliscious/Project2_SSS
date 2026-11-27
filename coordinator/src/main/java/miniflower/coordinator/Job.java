package miniflower.coordinator;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import miniflower.coordinator.model.Model;

/**
 * Un entraînement fédéré : ses rounds, son statut, les tâches envoyées,
 * les résultats du round courant et le modèle global.
 *
 * <p>Composition : un job est créé uniquement par le {@link Coordinator}
 * (constructeur visible dans le paquetage seulement), et ses tâches lui appartiennent.
 * Les méthodes de mise à jour sont elles aussi réservées au paquetage :
 * seul le coordinateur les appelle, toujours sous son verrou.</p>
 */
public class Job {

    /** Modèle initial : un seul paramètre, w0 = 0.0. */
    private static final float[] INITIAL_MODEL = {0.0f};

    private final int jobId;
    private volatile Status status;
    private final int numRounds;
    private volatile int currentRound;
    private volatile Model globalModel;
    private final List<TrainingTask> tasks = new CopyOnWriteArrayList<>();
    /** Résultats du round courant uniquement, indexés par identifiant de participant. */
    private final Map<Integer, float[]> results = new ConcurrentHashMap<>();
    private final float learningRate;
    /** Participants inscrits au moment du démarrage du job (liste non modifiable). */
    private volatile List<Integer> participantIds = List.of();
    /** Heure de début du round courant, en millisecondes (horloge du coordinateur). */
    private volatile long roundStartMillis;
    /** Motif de l'échec quand le job est FAILED ; {@code null} sinon. */
    private volatile String failureReason;

    Job(int jobId, int numRounds, float learningRate) {
        if (numRounds < 1) {
            throw new IllegalArgumentException("Le nombre de rounds doit être au moins 1 (reçu : " + numRounds + ").");
        }
        if (!(learningRate > 0) || Float.isInfinite(learningRate)) {
            throw new IllegalArgumentException("Le learningRate doit être un nombre strictement positif (reçu : " + learningRate + ").");
        }
        this.jobId = jobId;
        this.numRounds = numRounds;
        this.learningRate = learningRate;
        this.status = Status.PENDING;
        this.currentRound = 0;
        this.globalModel = Model.fromArray(INITIAL_MODEL);
    }

    // ----- Méthodes du diagramme -----

    public Status getStatus() {
        return status;
    }

    public Model getGlobalModel() {
        return globalModel;
    }

    // ----- Lecture (pour Coordinator.getJob et la réponse de GetTrainingStatus) -----

    public int getJobId() {
        return jobId;
    }

    public int getNumRounds() {
        return numRounds;
    }

    /** Round en cours (0 tant que le job n'est pas démarré). */
    public int getCurrentRound() {
        return currentRound;
    }

    public float getLearningRate() {
        return learningRate;
    }

    /** Participants du job (vide tant que le job n'est pas démarré). */
    public List<Integer> getParticipantIds() {
        return participantIds;
    }

    /** Toutes les tâches envoyées pour ce job, tous rounds confondus (liste non modifiable). */
    public List<TrainingTask> getTasks() {
        return List.copyOf(tasks);
    }

    /** Nombre de résultats reçus pour le round courant. */
    public int getResultCount() {
        return results.size();
    }

    /** Motif de l'échec si le job est FAILED (ex. délai du round dépassé) ; {@code null} sinon. */
    public String getFailureReason() {
        return failureReason;
    }

    // ----- Mises à jour (réservées au Coordinator, appelées sous son verrou) -----

    void setStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    void setCurrentRound(int currentRound) {
        this.currentRound = currentRound;
    }

    void setParticipantIds(List<Integer> participantIds) {
        this.participantIds = List.copyOf(participantIds);
    }

    void addTask(TrainingTask task) {
        tasks.add(Objects.requireNonNull(task, "task"));
    }

    void addResult(int nodeId, float[] result) {
        results.put(nodeId, result.clone());
    }

    /** Copie des résultats reçus pour le round courant. */
    Map<Integer, float[]> getResults() {
        return new HashMap<>(results);
    }

    void clearResults() {
        results.clear();
    }

    void setGlobalModel(Model globalModel) {
        this.globalModel = Objects.requireNonNull(globalModel, "globalModel");
    }

    long getRoundStartMillis() {
        return roundStartMillis;
    }

    void setRoundStartMillis(long roundStartMillis) {
        this.roundStartMillis = roundStartMillis;
    }

    void setFailureReason(String failureReason) {
        this.failureReason = failureReason;
    }
}
