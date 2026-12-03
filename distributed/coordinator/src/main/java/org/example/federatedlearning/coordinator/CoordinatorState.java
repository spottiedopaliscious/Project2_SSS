package org.example.federatedlearning.coordinator;

import io.grpc.Status;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.example.federatedlearning.v1.AggregationStrategy;
import org.example.federatedlearning.v1.TrainingConfig;
import org.example.federatedlearning.v1.TrainingResult;
import org.example.federatedlearning.v1.TrainingTask;

/** In-memory registry and jobs. The service serializes access with its state lock. */
final class CoordinatorState {
    private final Set<String> participants = new LinkedHashSet<>();
    private final Map<String, TrainingJob> jobs = new LinkedHashMap<>();

    void register(String participantId) {
        requireId(participantId, "Participant ID");
        if (!participants.add(participantId)) {
            throw Status.ALREADY_EXISTS.withDescription("Participant is already registered.")
                    .asRuntimeException();
        }
    }

    List<String> participantIds() {
        return List.copyOf(participants);
    }

    void requireParticipant(String participantId) {
        requireId(participantId, "Participant ID");
        if (!participants.contains(participantId)) {
            throw Status.NOT_FOUND.withDescription("Unknown participant " + participantId)
                    .asRuntimeException();
        }
    }

    TrainingJob create(TrainingConfig config) {
        validateConfig(config);
        String jobId = "job-" + UUID.randomUUID();
        TrainingJob job = new TrainingJob(jobId, config);
        jobs.put(jobId, job);
        return job;
    }

    TrainingJob job(String jobId) {
        requireId(jobId, "Job ID");
        TrainingJob job = jobs.get(jobId);
        if (job == null) {
            throw Status.NOT_FOUND.withDescription("Unknown job " + jobId).asRuntimeException();
        }
        return job;
    }

    TrainingJob.Submission submit(TrainingResult result) {
        requireId(result.getJobId(), "Job ID");
        requireId(result.getParticipantId(), "Participant ID");
        if (result.getRoundNumber() < 1 || !result.hasLocalParameter()
                || !Double.isFinite(result.getLocalParameter())) {
            throw Status.INVALID_ARGUMENT
                    .withDescription("A positive round and a finite model value are required.")
                    .asRuntimeException();
        }
        requireParticipant(result.getParticipantId());
        return job(result.getJobId()).accept(result);
    }

    List<TrainingTask> pendingTasks(String participantId) {
        List<TrainingTask> pending = new ArrayList<>();
        for (TrainingJob job : jobs.values()) {
            TrainingTask task = job.pendingTask(participantId);
            if (task != null) {
                pending.add(task);
            }
        }
        return pending;
    }

    private static void validateConfig(TrainingConfig config) {
        double stepSize = config.getStepSize();
        AggregationStrategy strategy = config.getAggregationStrategy();
        if (config.getNumRounds() < 1 || !config.hasInitialParameter()
                || !Double.isFinite(config.getInitialParameter())
                || !(stepSize > 0 && stepSize <= 1)
                || strategy == AggregationStrategy.AGGREGATION_STRATEGY_UNSPECIFIED
                || strategy == AggregationStrategy.UNRECOGNIZED) {
            throw Status.INVALID_ARGUMENT
                    .withDescription("Provide a positive round count, a finite initial parameter, "
                            + "a step size in (0, 1], and a supported aggregation strategy.")
                    .asRuntimeException();
        }
    }

    private static void requireId(String id, String label) {
        if (id.isEmpty() || id.codePoints().anyMatch(Character::isWhitespace)) {
            throw Status.INVALID_ARGUMENT.withDescription(label + " must be a nonempty token.")
                    .asRuntimeException();
        }
    }
}
