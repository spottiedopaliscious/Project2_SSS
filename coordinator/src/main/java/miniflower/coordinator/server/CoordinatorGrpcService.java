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
 * gRPC layer of the coordinator: the "gRPC API (CoordinatorService)" box of the architecture.
 *
 * <p>For each RPC: convert the request into Java objects, call the {@link Coordinator} method,
 * convert the result into a response message. No business logic here.</p>
 *
 * <p>The coordinator's errors become gRPC status codes:</p>
 * <ul>
 *   <li>id already registered ({@code register} returns {@code false}) → {@code ALREADY_EXISTS};</li>
 *   <li>{@link JobNotFoundException} → {@code NOT_FOUND};</li>
 *   <li>{@link IllegalStateException} (cannot start) → {@code FAILED_PRECONDITION};</li>
 *   <li>{@link IllegalArgumentException} (invalid parameter) → {@code INVALID_ARGUMENT}.</li>
 * </ul>
 * <p>An ignored result is not an error: the response contains {@code accepted = false} and the reason.</p>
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
                        .withDescription("Id " + node.getId() + " is already used.")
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
     * Runs the call to the coordinator and sends the response; in case of an error, sends the matching
     * gRPC code, with the exception's message as the description.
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
