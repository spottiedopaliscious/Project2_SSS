package miniflower.coordinator.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import miniflower.coordinator.Coordinator;
import miniflower.coordinator.ManualClock;
import miniflower.coordinator.strategy.MeanStrategy;
import miniflower.grpc.CoordinatorServiceGrpc;
import miniflower.grpc.FederatedProto;

/**
 * Test gRPC « en mémoire » : un vrai serveur gRPC et un vrai stub client, reliés sans port réseau.
 * Les messages passent par toute la chaîne gRPC (sérialisation protobuf comprise).
 */
class CoordinatorGrpcServiceTest {

    private static final float DELTA = 1e-6f;

    private ManualClock clock;
    private Coordinator coordinator;
    private Server server;
    private ManagedChannel channel;
    private CoordinatorServiceGrpc.CoordinatorServiceBlockingStub stub;

    @BeforeEach
    void startServer() throws IOException {
        clock = new ManualClock();
        coordinator = new Coordinator(new MeanStrategy(), Duration.ofSeconds(30), clock);
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(new CoordinatorGrpcService(coordinator))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        stub = CoordinatorServiceGrpc.newBlockingStub(channel);
    }

    @AfterEach
    void stopServer() throws InterruptedException {
        channel.shutdownNow();
        server.shutdownNow();
        channel.awaitTermination(5, TimeUnit.SECONDS);
        server.awaitTermination(5, TimeUnit.SECONDS);
    }

    // ----- Outils : un appel RPC par méthode -----

    private FederatedProto.RegisterParticipantResponse register(int id, String name) {
        return stub.registerParticipant(FederatedProto.RegisterParticipantRequest.newBuilder()
                .setParticipantId(id).setName(name).build());
    }

    private int createJob(int numRounds, float learningRate) {
        return stub.createJob(FederatedProto.CreateJobRequest.newBuilder()
                .setNumRounds(numRounds).setLearningRate(learningRate).build()).getJobId();
    }

    private FederatedProto.StartTrainingResponse start(int jobId) {
        return stub.startTraining(FederatedProto.StartTrainingRequest.newBuilder().setJobId(jobId).build());
    }

    private FederatedProto.GetTrainingTaskResponse getTask(int participantId) {
        return stub.getTrainingTask(FederatedProto.GetTrainingTaskRequest.newBuilder()
                .setParticipantId(participantId).build());
    }

    private FederatedProto.SubmitTrainingResultResponse submit(int participantId, int jobId, int round, float... values) {
        FederatedProto.Model.Builder model = FederatedProto.Model.newBuilder();
        for (int i = 0; i < values.length; i++) {
            model.addParams(FederatedProto.ModelParam.newBuilder().setType("w" + i).setValue(values[i]));
        }
        return stub.submitTrainingResult(FederatedProto.SubmitTrainingResultRequest.newBuilder()
                .setParticipantId(participantId).setJobId(jobId).setRound(round).setLocalModel(model).build());
    }

    private FederatedProto.GetTrainingStatusResponse status(int jobId) {
        return stub.getTrainingStatus(FederatedProto.GetTrainingStatusRequest.newBuilder().setJobId(jobId).build());
    }

    /** Vérifie qu'un appel échoue avec le code gRPC attendu, et renvoie la description de l'erreur. */
    private static String assertGrpcError(Status.Code expected, Executable call) {
        StatusRuntimeException e = assertThrows(StatusRuntimeException.class, call);
        assertEquals(expected, e.getStatus().getCode(), e.getStatus().toString());
        return e.getStatus().getDescription();
    }

    // ----- Tests -----

    @Test
    @DisplayName("Démo complète avec les 7 RPC : A renvoie 10, B renvoie 30, modèle global 20")
    void fullScenarioWithTheSevenRpcs() {
        // GetTrainingTask avant l'inscription : NOT_REGISTERED
        assertEquals(FederatedProto.TaskState.TASK_STATE_NOT_REGISTERED, getTask(1).getState());

        // RegisterParticipant et ListParticipants
        FederatedProto.RegisterParticipantResponse registered = register(1, "A");
        assertEquals(1, registered.getParticipant().getParticipantId());
        assertEquals("A", registered.getParticipant().getName());
        register(2, "B");
        List<FederatedProto.ParticipantInfo> participants =
                stub.listParticipants(FederatedProto.ListParticipantsRequest.getDefaultInstance()).getParticipantsList();
        assertEquals(2, participants.size());
        assertEquals("B", participants.get(1).getName());
        assertEquals(FederatedProto.TaskState.TASK_STATE_NO_TASK, getTask(1).getState());

        // CreateJob, puis GetTrainingStatus d'un job PENDING
        int jobId = createJob(1, 1.0f);
        assertEquals(1, jobId);
        FederatedProto.GetTrainingStatusResponse pending = status(jobId);
        assertEquals(FederatedProto.Status.STATUS_PENDING, pending.getStatus());
        assertEquals(0, pending.getCurrentRound());
        assertEquals(0.0f, pending.getGlobalModel().getParams(0).getValue(), DELTA);

        // StartTraining
        FederatedProto.StartTrainingResponse started = start(jobId);
        assertEquals(FederatedProto.Status.STATUS_IN_PROGRESS, started.getStatus());
        assertEquals(List.of(1, 2), started.getParticipantIdsList());

        // GetTrainingTask : la tâche part du coordinateur dans la réponse
        FederatedProto.GetTrainingTaskResponse taskA = getTask(1);
        assertEquals(FederatedProto.TaskState.TASK_STATE_TASK, taskA.getState());
        assertTrue(taskA.hasTask());
        assertEquals(FederatedProto.TaskType.TASK_TYPE_TRAIN, taskA.getTask().getType());
        assertEquals(jobId, taskA.getTask().getJobId());
        assertEquals(1, taskA.getTask().getRound());
        assertEquals("w0", taskA.getTask().getGlobalModel().getParams(0).getType());
        assertEquals(0.0f, taskA.getTask().getGlobalModel().getParams(0).getValue(), DELTA);
        assertEquals(1.0f, taskA.getTask().getLearningRate(), DELTA);
        assertEquals(FederatedProto.TaskState.TASK_STATE_TASK, getTask(2).getState());

        // SubmitTrainingResult
        FederatedProto.SubmitTrainingResultResponse resultA = submit(1, jobId, 1, 10f);
        assertTrue(resultA.getAccepted());
        assertEquals("résultat 1/2 reçu pour le round 1", resultA.getMessage());
        FederatedProto.GetTrainingStatusResponse halfway = status(jobId);
        assertEquals(FederatedProto.Status.STATUS_IN_PROGRESS, halfway.getStatus());
        assertEquals(1, halfway.getResultsReceived());
        assertTrue(submit(2, jobId, 1, 30f).getAccepted());

        // GetTrainingStatus : résultat final
        FederatedProto.GetTrainingStatusResponse finished = status(jobId);
        assertEquals(FederatedProto.Status.STATUS_FINISHED, finished.getStatus());
        assertEquals(1, finished.getCurrentRound());
        assertEquals(1, finished.getNumRounds());
        assertEquals(1.0f, finished.getLearningRate(), DELTA);
        assertEquals(List.of(1, 2), finished.getParticipantIdsList());
        assertEquals(2, finished.getResultsReceived());
        assertEquals(20f, finished.getGlobalModel().getParams(0).getValue(), DELTA);
        assertEquals("", finished.getFailureReason());
    }

    @Test
    @DisplayName("Un résultat ignoré n'est pas une erreur gRPC : accepted = false avec la raison")
    void ignoredResultIsNotAnError() {
        register(1, "A");
        int jobId = createJob(1, 1.0f);
        start(jobId);
        FederatedProto.SubmitTrainingResultResponse response = submit(1, jobId, 2, 10f);
        assertFalse(response.getAccepted());
        assertEquals("ignoré : le round courant est 1", response.getMessage());
    }

    @Test
    @DisplayName("Codes d'erreur gRPC : ALREADY_EXISTS, NOT_FOUND, FAILED_PRECONDITION, INVALID_ARGUMENT")
    void errorCodes() {
        int jobId = createJob(1, 1.0f);
        String noParticipant = assertGrpcError(Status.Code.FAILED_PRECONDITION, () -> start(jobId));
        assertTrue(noParticipant.contains("aucun participant"), noParticipant);

        register(1, "A");
        assertEquals("L'id 1 est déjà utilisé.", assertGrpcError(Status.Code.ALREADY_EXISTS, () -> register(1, "A bis")));
        assertGrpcError(Status.Code.INVALID_ARGUMENT, () -> register(2, " "));

        assertEquals("Aucun job avec l'id 42.", assertGrpcError(Status.Code.NOT_FOUND, () -> start(42)));
        assertGrpcError(Status.Code.NOT_FOUND, () -> status(42));

        assertGrpcError(Status.Code.INVALID_ARGUMENT, () -> createJob(0, 1.0f));
        // learning_rate non rempli : valeur par défaut 0 de proto3, refusée
        assertGrpcError(Status.Code.INVALID_ARGUMENT, () -> stub.createJob(
                FederatedProto.CreateJobRequest.newBuilder().setNumRounds(1).build()));

        start(jobId);
        assertGrpcError(Status.Code.FAILED_PRECONDITION, () -> start(jobId));
        // modèle local sans aucun paramètre
        assertGrpcError(Status.Code.INVALID_ARGUMENT, () -> submit(1, jobId, 1));
    }

    @Test
    @DisplayName("Délai par round dépassé : GetTrainingStatus renvoie FAILED et le motif")
    void roundTimeoutVisibleInStatus() {
        register(1, "A");
        register(2, "B");
        int jobId = createJob(1, 1.0f);
        start(jobId);
        getTask(1);
        submit(1, jobId, 1, 10f);

        clock.advance(Duration.ofSeconds(31));
        coordinator.checkRoundTimeouts(); // ce que fait le veilleur du serveur toutes les secondes

        FederatedProto.GetTrainingStatusResponse failed = status(jobId);
        assertEquals(FederatedProto.Status.STATUS_FAILED, failed.getStatus());
        assertEquals("round 1 : délai de 30 s dépassé, pas de réponse de : [2]", failed.getFailureReason());
        assertEquals(FederatedProto.TaskState.TASK_STATE_NO_TASK, getTask(2).getState());
    }
}
