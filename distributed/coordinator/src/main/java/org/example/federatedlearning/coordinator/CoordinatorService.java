package org.example.federatedlearning.coordinator;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import org.example.federatedlearning.v1.ConnectParticipantRequest;
import org.example.federatedlearning.v1.CoordinatorServiceGrpc;
import org.example.federatedlearning.v1.CreateJobRequest;
import org.example.federatedlearning.v1.GetTrainingStatusRequest;
import org.example.federatedlearning.v1.JobState;
import org.example.federatedlearning.v1.JobStatus;
import org.example.federatedlearning.v1.ListParticipantsRequest;
import org.example.federatedlearning.v1.ListParticipantsResponse;
import org.example.federatedlearning.v1.ParticipantInfo;
import org.example.federatedlearning.v1.RegisterParticipantRequest;
import org.example.federatedlearning.v1.StartTrainingRequest;
import org.example.federatedlearning.v1.SubmissionOutcome;
import org.example.federatedlearning.v1.SubmitTrainingResultResponse;
import org.example.federatedlearning.v1.TrainingResult;
import org.example.federatedlearning.v1.TrainingTask;

final class CoordinatorService extends CoordinatorServiceGrpc.CoordinatorServiceImplBase {
    private final Object stateLock = new Object();
    private final CoordinatorState state = new CoordinatorState();
    private final Map<String, ParticipantStream> streams = new HashMap<>();

    @Override
    public void registerParticipant(RegisterParticipantRequest request,
                                    StreamObserver<ParticipantInfo> response) {
        unary(response, () -> {
            String id = request.getParticipantId();
            synchronized (stateLock) {
                state.register(id);
            }
            System.out.printf("Registered participant %s%n", id);
            return ParticipantInfo.newBuilder().setParticipantId(id).build();
        });
    }

    @Override
    public void listParticipants(ListParticipantsRequest request,
                                 StreamObserver<ListParticipantsResponse> response) {
        unary(response, () -> {
            synchronized (stateLock) {
                return ListParticipantsResponse.newBuilder()
                        .addAllParticipants(state.participantIds().stream()
                                .map(id -> ParticipantInfo.newBuilder()
                                        .setParticipantId(id)
                                        .setConnected(streams.containsKey(id))
                                        .build())
                                .toList())
                        .build();
            }
        });
    }

    @Override
    public void createJob(CreateJobRequest request, StreamObserver<JobStatus> response) {
        unary(response, () -> {
            if (!request.hasConfig()) {
                throw Status.INVALID_ARGUMENT.withDescription("Training configuration is required.")
                        .asRuntimeException();
            }
            JobStatus created;
            synchronized (stateLock) {
                created = state.create(request.getConfig()).status();
            }
            System.out.printf("Created %s with %d round(s) and %s%n", created.getJobId(),
                    created.getConfig().getNumRounds(), created.getConfig().getAggregationStrategy());
            return created;
        });
    }

    @Override
    public void startTraining(StartTrainingRequest request, StreamObserver<JobStatus> response) {
        unary(response, () -> {
            JobStatus started;
            List<ParticipantStream> dispatch;
            synchronized (stateLock) {
                TrainingJob job = state.job(request.getJobId());
                dispatch = enqueue(job.start(state.participantIds()));
                started = job.status();
            }
            System.out.printf("Started %s for %s%n", started.getJobId(),
                    started.getSelectedParticipantIdsList());
            dispatch.forEach(ParticipantStream::drain);
            return started;
        });
    }

    @Override
    public void getTrainingStatus(GetTrainingStatusRequest request,
                                  StreamObserver<JobStatus> response) {
        unary(response, () -> {
            synchronized (stateLock) {
                return state.job(request.getJobId()).status();
            }
        });
    }

    @Override
    public void connectParticipant(ConnectParticipantRequest request,
                                   StreamObserver<TrainingTask> response) {
        String id = request.getParticipantId();
        var observer = (ServerCallStreamObserver<TrainingTask>) response;
        var stream = new ParticipantStream(observer);
        observer.setOnReadyHandler(stream::drain);
        observer.setOnCancelHandler(() -> disconnect(id, stream));

        ParticipantStream previous;
        try {
            synchronized (stateLock) {
                state.requireParticipant(id);
                if (observer.isCancelled()) {
                    return;
                }
                previous = streams.put(id, stream);
                state.pendingTasks(id).forEach(stream::enqueue);
            }
        } catch (StatusRuntimeException rejected) {
            response.onError(rejected);
            return;
        }

        if (previous != null) {
            previous.close(Status.ABORTED.withDescription("Task stream replaced by a newer connection."));
        }
        System.out.printf("Task stream open for %s%n", id);
        stream.drain();
    }

    @Override
    public void submitTrainingResult(TrainingResult request,
                                     StreamObserver<SubmitTrainingResultResponse> response) {
        unary(response, () -> {
            TrainingJob.Submission submission;
            List<ParticipantStream> dispatch;
            synchronized (stateLock) {
                submission = state.submit(request);
                dispatch = enqueue(submission.nextTasks());
            }

            JobStatus snapshot = submission.status();
            if (submission.outcome() == SubmissionOutcome.SUBMISSION_OUTCOME_ACCEPTED) {
                System.out.printf("Accepted %s round %d from %s: %s%n", request.getJobId(),
                        request.getRoundNumber(), request.getParticipantId(), request.getLocalParameter());
                if (snapshot.getCurrentRound() > request.getRoundNumber()
                        || snapshot.getState() == JobState.JOB_STATE_COMPLETED) {
                    System.out.printf("Aggregated %s round %d: %s (%s)%n", request.getJobId(),
                            request.getRoundNumber(), snapshot.getGlobalParameter(), snapshot.getState());
                }
            }
            dispatch.forEach(ParticipantStream::drain);
            return SubmitTrainingResultResponse.newBuilder().setOutcome(submission.outcome()).build();
        });
    }

    /** Called under the state lock. Stream writes occur after leaving that lock. */
    private List<ParticipantStream> enqueue(List<TrainingTask> tasks) {
        List<ParticipantStream> dispatch = new ArrayList<>();
        for (TrainingTask task : tasks) {
            ParticipantStream stream = streams.get(task.getParticipantId());
            if (stream != null) {
                stream.enqueue(task);
                dispatch.add(stream);
            }
        }
        return dispatch;
    }

    private void disconnect(String id, ParticipantStream stream) {
        boolean removed;
        synchronized (stateLock) {
            removed = streams.remove(id, stream);
        }
        stream.close(null);
        if (removed) {
            System.out.printf("Task stream closed for %s%n", id);
        }
    }

    private static <Reply> void unary(StreamObserver<Reply> response, Supplier<Reply> action) {
        Reply reply;
        try {
            reply = action.get();
        } catch (StatusRuntimeException rejected) {
            response.onError(rejected);
            return;
        }
        response.onNext(reply);
        response.onCompleted();
    }

    /** Serializes writes to one observer and resumes queued work when gRPC is ready. */
    private static final class ParticipantStream {
        private final ServerCallStreamObserver<TrainingTask> observer;
        private final Queue<TrainingTask> pending = new ConcurrentLinkedQueue<>();
        private boolean closed;

        private ParticipantStream(ServerCallStreamObserver<TrainingTask> observer) {
            this.observer = observer;
        }

        void enqueue(TrainingTask task) {
            pending.add(task);
        }

        synchronized void drain() {
            while (!closed && !observer.isCancelled() && observer.isReady()) {
                TrainingTask task = pending.poll();
                if (task == null) {
                    return;
                }
                observer.onNext(task);
                System.out.printf("Pushed %s round %d to %s%n", task.getJobId(), task.getRoundNumber(),
                        task.getParticipantId());
            }
        }

        synchronized void close(Status status) {
            if (closed) {
                return;
            }
            closed = true;
            pending.clear();
            if (status != null && !observer.isCancelled()) {
                observer.onError(status.asRuntimeException());
            }
        }
    }
}
