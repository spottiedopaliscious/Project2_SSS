package miniflower.coordinator.server;

import java.util.Objects;
import java.util.function.Supplier;

import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import miniflower.coordinator.Coordinator;
import miniflower.coordinator.Job;
import miniflower.coordinator.JobNotFoundException;
import miniflower.coordinator.Node;
import miniflower.coordinator.SubmitOutcome;
import miniflower.coordinator.TaskPoll;
import miniflower.grpc.CoordinatorServiceGrpc;
import miniflower.grpc.FederatedProto;

/**
 * Couche gRPC du coordinateur : la boîte « gRPC API (CoordinatorService) » de l'architecture.
 *
 * <p>Pour chaque RPC : convertir la requête en objets Java, appeler la méthode du {@link Coordinator},
 * convertir le résultat en message de réponse. Aucune logique métier ici.</p>
 *
 * <p>Les erreurs du coordinateur deviennent des codes de statut gRPC :</p>
 * <ul>
 *   <li>id déjà inscrit ({@code register} renvoie {@code false}) → {@code ALREADY_EXISTS} ;</li>
 *   <li>{@link JobNotFoundException} → {@code NOT_FOUND} ;</li>
 *   <li>{@link IllegalStateException} (démarrage impossible) → {@code FAILED_PRECONDITION} ;</li>
 *   <li>{@link IllegalArgumentException} (paramètre invalide) → {@code INVALID_ARGUMENT}.</li>
 * </ul>
 * <p>Un résultat ignoré n'est pas une erreur : la réponse contient {@code accepted = false} et la raison.</p>
 */
public class CoordinatorGrpcService extends CoordinatorServiceGrpc.CoordinatorServiceImplBase {

    private final Coordinator coordinator;

    public CoordinatorGrpcService(Coordinator coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    @Override
    public void registerParticipant(FederatedProto.RegisterParticipantRequest request,
                                    StreamObserver<FederatedProto.RegisterParticipantResponse> responseObserver) {
        reply(responseObserver, () -> {
            Node node = new Node(request.getParticipantId(), request.getName());
            if (!coordinator.register(node)) {
                throw io.grpc.Status.ALREADY_EXISTS
                        .withDescription("L'id " + node.getId() + " est déjà utilisé.")
                        .asRuntimeException();
            }
            return FederatedProto.RegisterParticipantResponse.newBuilder()
                    .setParticipant(ProtoConverter.toProto(node))
                    .build();
        });
    }

    @Override
    public void listParticipants(FederatedProto.ListParticipantsRequest request,
                                 StreamObserver<FederatedProto.ListParticipantsResponse> responseObserver) {
        reply(responseObserver, () -> {
            FederatedProto.ListParticipantsResponse.Builder builder = FederatedProto.ListParticipantsResponse.newBuilder();
            for (Node node : coordinator.getListOfNodes()) {
                builder.addParticipants(ProtoConverter.toProto(node));
            }
            return builder.build();
        });
    }

    @Override
    public void createJob(FederatedProto.CreateJobRequest request,
                          StreamObserver<FederatedProto.CreateJobResponse> responseObserver) {
        reply(responseObserver, () -> {
            int jobId = coordinator.createJob(request.getNumRounds(), request.getLearningRate());
            return FederatedProto.CreateJobResponse.newBuilder().setJobId(jobId).build();
        });
    }

    @Override
    public void startTraining(FederatedProto.StartTrainingRequest request,
                              StreamObserver<FederatedProto.StartTrainingResponse> responseObserver) {
        reply(responseObserver, () -> {
            coordinator.startJob(request.getJobId());
            Job job = coordinator.getJob(request.getJobId());
            return FederatedProto.StartTrainingResponse.newBuilder()
                    .setJobId(job.getJobId())
                    .setStatus(ProtoConverter.toProto(job.getStatus()))
                    .addAllParticipantIds(job.getParticipantIds())
                    .build();
        });
    }

    @Override
    public void getTrainingTask(FederatedProto.GetTrainingTaskRequest request,
                                StreamObserver<FederatedProto.GetTrainingTaskResponse> responseObserver) {
        reply(responseObserver, () -> {
            TaskPoll poll = coordinator.getTrainingTask(request.getParticipantId());
            FederatedProto.GetTrainingTaskResponse.Builder builder = FederatedProto.GetTrainingTaskResponse.newBuilder()
                    .setState(ProtoConverter.toProto(poll.state()));
            if (poll.task() != null) {
                builder.setTask(ProtoConverter.toProto(poll.task()));
            }
            return builder.build();
        });
    }

    @Override
    public void submitTrainingResult(FederatedProto.SubmitTrainingResultRequest request,
                                     StreamObserver<FederatedProto.SubmitTrainingResultResponse> responseObserver) {
        reply(responseObserver, () -> {
            float[] result = ProtoConverter.fromProto(request.getLocalModel()).toArray();
            SubmitOutcome outcome = coordinator.submitResult(
                    request.getParticipantId(), request.getJobId(), request.getRound(), result);
            return FederatedProto.SubmitTrainingResultResponse.newBuilder()
                    .setAccepted(outcome.accepted())
                    .setMessage(outcome.message())
                    .build();
        });
    }

    @Override
    public void getTrainingStatus(FederatedProto.GetTrainingStatusRequest request,
                                  StreamObserver<FederatedProto.GetTrainingStatusResponse> responseObserver) {
        reply(responseObserver, () -> {
            miniflower.coordinator.Status status = coordinator.getJobStatus(request.getJobId());
            Job job = coordinator.getJob(request.getJobId());
            FederatedProto.GetTrainingStatusResponse.Builder builder = FederatedProto.GetTrainingStatusResponse.newBuilder()
                    .setJobId(job.getJobId())
                    .setStatus(ProtoConverter.toProto(status))
                    .setCurrentRound(job.getCurrentRound())
                    .setNumRounds(job.getNumRounds())
                    .setLearningRate(job.getLearningRate())
                    .addAllParticipantIds(job.getParticipantIds())
                    .setResultsReceived(job.getResultCount())
                    .setGlobalModel(ProtoConverter.toProto(job.getGlobalModel()));
            if (job.getFailureReason() != null) {
                builder.setFailureReason(job.getFailureReason());
            }
            return builder.build();
        });
    }

    /**
     * Exécute l'appel au coordinateur et envoie la réponse ; en cas d'erreur, envoie le code gRPC
     * correspondant, avec le message de l'exception comme description.
     */
    private static <T> void reply(StreamObserver<T> responseObserver, Supplier<T> call) {
        T response;
        try {
            response = call.get();
        } catch (StatusRuntimeException e) {
            responseObserver.onError(e);
            return;
        } catch (JobNotFoundException e) {
            responseObserver.onError(error(io.grpc.Status.NOT_FOUND, e));
            return;
        } catch (IllegalStateException e) {
            responseObserver.onError(error(io.grpc.Status.FAILED_PRECONDITION, e));
            return;
        } catch (IllegalArgumentException e) {
            responseObserver.onError(error(io.grpc.Status.INVALID_ARGUMENT, e));
            return;
        }
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    private static StatusRuntimeException error(io.grpc.Status status, RuntimeException cause) {
        return status.withDescription(cause.getMessage()).asRuntimeException();
    }
}
