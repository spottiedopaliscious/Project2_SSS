package miniflower.coordinator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import miniflower.coordinator.strategy.MeanStrategy;

/**
 * Tests du Coordinator sans réseau : les participants sont simulés par des appels directs
 * à getTrainingTask et submitResult (ce que font les RPC du même nom).
 */
class CoordinatorTest {

    private static final float DELTA = 1e-6f;

    private final ManualClock clock = new ManualClock();
    private final Coordinator coordinator = new Coordinator(new MeanStrategy(), Duration.ofSeconds(30), clock);

    // ----- Outils -----

    /** Inscrit A (id 1) et B (id 2), puis crée et démarre un job. */
    private int startJobWithAandB(int numRounds, float learningRate) {
        assertTrue(coordinator.register(new Node(1, "A")));
        assertTrue(coordinator.register(new Node(2, "B")));
        int jobId = coordinator.createJob(numRounds, learningRate);
        coordinator.startJob(jobId);
        return jobId;
    }

    /**
     * Entraînement local simulé (fait par le participant Python dans le vrai système) :
     * w_local = w + learningRate × (moyenne des données locales − w).
     */
    private static float[] localUpdate(TrainingTask task, float localMean) {
        float[] w = task.getValues();
        float[] local = new float[w.length];
        for (int i = 0; i < w.length; i++) {
            local[i] = w[i] + task.getLearningRate() * (localMean - w[i]);
        }
        return local;
    }

    /** Un participant relève sa file, entraîne et renvoie son résultat. */
    private SubmitOutcome participantPlaysRound(int nodeId, float localMean) {
        TaskPoll poll = coordinator.getTrainingTask(nodeId);
        assertEquals(TaskPoll.State.TASK, poll.state(), "le participant " + nodeId + " devrait recevoir une tâche");
        TrainingTask task = poll.task();
        return coordinator.submitResult(nodeId, task.getJobId(), task.getRound(), localUpdate(task, localMean));
    }

    private static float w0(Job job) {
        return job.getGlobalModel().toArray()[0];
    }

    // ----- Scénarios -----

    @Test
    @DisplayName("Démo : A renvoie 10, B renvoie 30, le modèle global vaut (10 + 30) / 2 = 20")
    void twoParticipantsGive20() {
        int jobId = startJobWithAandB(1, 1.0f);

        SubmitOutcome a = participantPlaysRound(1, 10f);
        assertTrue(a.accepted());
        assertTrue(a.message().contains("1/2"), a.message());
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId));

        SubmitOutcome b = participantPlaysRound(2, 30f);
        assertTrue(b.accepted());
        assertTrue(b.message().contains("2/2"), b.message());

        Job job = coordinator.getJob(jobId);
        assertEquals(Status.FINISHED, job.getStatus());
        assertEquals(20f, w0(job), DELTA);
        assertEquals(2, job.getResultCount());
        assertNull(job.getFailureReason());
        for (TrainingTask task : job.getTasks()) {
            assertEquals(Status.FINISHED, task.getTaskStatus());
        }
    }

    @Test
    @DisplayName("getTrainingTask : non inscrit, puis pas de tâche, puis tâche (qui passe IN_PROGRESS et sort de la file)")
    void getTrainingTaskThreeStates() {
        TaskPoll unknown = coordinator.getTrainingTask(1);
        assertEquals(TaskPoll.State.NOT_REGISTERED, unknown.state());
        assertNull(unknown.task());

        coordinator.register(new Node(1, "A"));
        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(1).state());

        int jobId = coordinator.createJob(1, 1.0f);
        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(1).state(), "job créé mais pas démarré");
        coordinator.startJob(jobId);
        TrainingTask deposited = coordinator.getJob(jobId).getTasks().get(0);
        assertEquals(Status.PENDING, deposited.getTaskStatus(), "dans la file, la tâche attend");

        TaskPoll poll = coordinator.getTrainingTask(1);
        assertEquals(TaskPoll.State.TASK, poll.state());
        TrainingTask task = poll.task();
        assertEquals(deposited, task);
        assertEquals(Status.IN_PROGRESS, task.getTaskStatus(), "remise au participant");
        assertEquals(TaskType.TRAIN, task.getTaskType());
        assertEquals(jobId, task.getJobId());
        assertEquals(1, task.getRound());
        assertArrayEquals(new float[]{0f}, task.getValues(), DELTA);
        assertEquals(1.0f, task.getLearningRate(), DELTA);

        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(1).state(), "la tâche a quitté la file");
    }

    @Test
    @DisplayName("Un résultat ignoré renvoie « non accepté » avec la raison, sans erreur")
    void ignoredResultsAreNotAccepted() {
        int jobId = startJobWithAandB(1, 1.0f);
        TrainingTask taskA = coordinator.getTrainingTask(1).task();
        coordinator.register(new Node(3, "C")); // inscrit après le démarrage : hors du job

        SubmitOutcome wrongRound = coordinator.submitResult(1, jobId, 2, new float[]{10f});
        assertFalse(wrongRound.accepted());
        assertEquals("ignoré : le round courant est 1", wrongRound.message());

        assertEquals("ignoré : job inconnu", coordinator.submitResult(1, 42, 1, new float[]{10f}).message());
        assertEquals("ignoré : ce participant ne fait pas partie du job",
                coordinator.submitResult(3, jobId, 1, new float[]{10f}).message());
        assertEquals("ignoré : il faut 1 valeur(s)",
                coordinator.submitResult(1, jobId, 1, new float[]{10f, 11f}).message());

        assertTrue(coordinator.submitResult(1, jobId, 1, localUpdate(taskA, 10f)).accepted());
        SubmitOutcome duplicate = coordinator.submitResult(1, jobId, 1, new float[]{99f});
        assertFalse(duplicate.accepted());
        assertEquals("ignoré : résultat déjà reçu pour ce round", duplicate.message());

        participantPlaysRound(2, 30f);
        SubmitOutcome late = coordinator.submitResult(2, jobId, 1, new float[]{30f});
        assertFalse(late.accepted());
        assertEquals("ignoré : le job est FINISHED", late.message());

        // Les résultats ignorés n'ont rien changé : (10 + 30) / 2 = 20.
        assertEquals(20f, w0(coordinator.getJob(jobId)), DELTA);
    }

    @Test
    @DisplayName("Plusieurs rounds, learningRate = 0.5 : 10 après le round 1, puis 15 après le round 2")
    void multiRoundWithHalfLearningRate() {
        int jobId = startJobWithAandB(2, 0.5f);

        // Round 1 : w = 0 ; A renvoie 0 + 0.5 × (10 − 0) = 5, B renvoie 0 + 0.5 × (30 − 0) = 15.
        participantPlaysRound(1, 10f);
        participantPlaysRound(2, 30f);
        Job job = coordinator.getJob(jobId);
        assertEquals(Status.IN_PROGRESS, job.getStatus());
        assertEquals(2, job.getCurrentRound());
        assertEquals(10f, w0(job), DELTA);
        assertEquals(0, job.getResultCount(), "les résultats du round 2 repartent de zéro");

        // Round 2 : les nouvelles tâches contiennent le modèle global obtenu au round 1.
        TaskPoll pollA = coordinator.getTrainingTask(1);
        assertEquals(2, pollA.task().getRound());
        assertArrayEquals(new float[]{10f}, pollA.task().getValues(), DELTA);
        coordinator.submitResult(1, jobId, 2, localUpdate(pollA.task(), 10f));   // 10
        participantPlaysRound(2, 30f);                                            // 20

        assertEquals(Status.FINISHED, job.getStatus());
        assertEquals(15f, w0(job), DELTA);
    }

    @Test
    @DisplayName("Délai par round dépassé : job FAILED avec le motif, tâche restante jamais remise, résultat tardif ignoré")
    void roundTimeoutFailsJob() {
        int jobId = startJobWithAandB(1, 1.0f);
        int pendingJob = coordinator.createJob(1, 1.0f); // jamais démarré : pas concerné par le délai
        participantPlaysRound(1, 10f);                   // A répond, B ne répond jamais

        clock.advance(Duration.ofSeconds(29));
        coordinator.checkRoundTimeouts();
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId), "29 s : encore dans le délai");

        clock.advance(Duration.ofSeconds(2));
        coordinator.checkRoundTimeouts();
        Job job = coordinator.getJob(jobId);
        assertEquals(Status.FAILED, job.getStatus());
        assertEquals("round 1 : délai de 30 s dépassé, pas de réponse de : [2]", job.getFailureReason());
        assertEquals(Status.PENDING, coordinator.getJobStatus(pendingJob));

        // La tâche de B est encore dans sa file, mais son job n'est plus IN_PROGRESS : elle n'est pas remise.
        assertEquals(TaskPoll.State.NO_TASK, coordinator.getTrainingTask(2).state());
        SubmitOutcome late = coordinator.submitResult(2, jobId, 1, new float[]{30f});
        assertFalse(late.accepted());
        assertEquals("ignoré : le job est FAILED", late.message());

        List<TrainingTask> tasks = job.getTasks();
        assertEquals(Status.FINISHED, tasks.get(0).getTaskStatus(), "tâche de A : résultat accepté avant l'échec");
        assertEquals(Status.FAILED, tasks.get(1).getTaskStatus(), "tâche de B : jamais terminée");
    }

    @Test
    @DisplayName("Le délai repart à zéro à chaque round")
    void roundTimerRestartsEachRound() {
        int jobId = startJobWithAandB(2, 1.0f);
        clock.advance(Duration.ofSeconds(20));
        participantPlaysRound(1, 10f);
        participantPlaysRound(2, 30f); // fin du round 1 à t = 20 s, le round 2 commence

        clock.advance(Duration.ofSeconds(25)); // t = 45 s : 25 s dans le round 2
        coordinator.checkRoundTimeouts();
        assertEquals(Status.IN_PROGRESS, coordinator.getJobStatus(jobId));

        clock.advance(Duration.ofSeconds(6)); // 31 s dans le round 2
        coordinator.checkRoundTimeouts();
        assertEquals(Status.FAILED, coordinator.getJobStatus(jobId));
        assertEquals("round 2 : délai de 30 s dépassé, pas de réponse de : [1, 2]",
                coordinator.getJob(jobId).getFailureReason());
    }

    @Test
    @DisplayName("Retirer un participant pendant un job : le job passe en FAILED avec un motif")
    void removeNodeFailsJob() {
        int jobId = startJobWithAandB(1, 1.0f);
        coordinator.removeNode(2);

        assertEquals(Status.FAILED, coordinator.getJobStatus(jobId));
        assertEquals("le participant 2 (B) a été retiré", coordinator.getJob(jobId).getFailureReason());
        assertEquals(1, coordinator.getListOfNodes().size());
        assertEquals(TaskPoll.State.NOT_REGISTERED, coordinator.getTrainingTask(2).state());
    }

    @Test
    @DisplayName("Erreurs : job inconnu, démarrage impossible, paramètres invalides, id déjà utilisé")
    void errors() {
        assertThrows(JobNotFoundException.class, () -> coordinator.startJob(42));
        assertThrows(JobNotFoundException.class, () -> coordinator.getJob(42));
        assertThrows(JobNotFoundException.class, () -> coordinator.getJobStatus(42));

        int jobId = coordinator.createJob(1, 1.0f);
        IllegalStateException noParticipant = assertThrows(IllegalStateException.class, () -> coordinator.startJob(jobId));
        assertTrue(noParticipant.getMessage().contains("aucun participant"), noParticipant.getMessage());
        assertEquals(Status.PENDING, coordinator.getJobStatus(jobId));

        assertTrue(coordinator.register(new Node(1, "A")));
        assertFalse(coordinator.register(new Node(1, "A bis")), "id déjà utilisé");
        coordinator.startJob(jobId);
        assertThrows(IllegalStateException.class, () -> coordinator.startJob(jobId), "déjà démarré");

        assertThrows(IllegalArgumentException.class, () -> coordinator.createJob(0, 1.0f));
        assertThrows(IllegalArgumentException.class, () -> coordinator.createJob(1, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new Coordinator(new MeanStrategy(), Duration.ZERO));
    }

    @Test
    @DisplayName("Inscription refusée pour un id inférieur à 1 (0 est aussi la valeur d'un champ proto3 non rempli)")
    void registerRejectsIdBelowOne() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> coordinator.register(new Node(0, "Zéro")));
        assertEquals("L'identifiant du participant doit être au moins 1 (reçu : 0).", zero.getMessage());
        assertThrows(IllegalArgumentException.class, () -> coordinator.register(new Node(-1, "Moins un")));
        assertTrue(coordinator.getListOfNodes().isEmpty(), "aucun des deux n'est inscrit");

        assertTrue(coordinator.register(new Node(1, "A")), "l'id 1 reste accepté");
    }
}
