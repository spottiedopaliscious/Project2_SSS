package org.example.federatedlearning.coordinator;

import io.grpc.Status;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.example.federatedlearning.v1.JobState;
import org.example.federatedlearning.v1.JobStatus;
import org.example.federatedlearning.v1.SubmissionOutcome;
import org.example.federatedlearning.v1.TrainingConfig;
import org.example.federatedlearning.v1.TrainingResult;
import org.example.federatedlearning.v1.TrainingTask;

/** Owns membership, round transitions, and accepted contributions for one job. */
final class TrainingJob {
    record Submission(SubmissionOutcome outcome, JobStatus status, List<TrainingTask> nextTasks) {}

    private final String id;
    private final TrainingConfig config;
    private final Map<Integer, Map<String, Double>> acceptedByRound = new HashMap<>();
    private JobState state = JobState.JOB_STATE_CREATED;
    private List<String> selectedParticipants = List.of();
    private int currentRound;
    private Double globalParameter;

    TrainingJob(String id, TrainingConfig config) {
        this.id = id;
        this.config = config;
    }

    List<TrainingTask> start(List<String> participantIds) {
        if (state != JobState.JOB_STATE_CREATED || participantIds.size() < 2) {
            throw Status.FAILED_PRECONDITION.withDescription(
                    "Start requires a Created job and at least two registered participants.")
                    .asRuntimeException();
        }
        selectedParticipants = List.copyOf(participantIds);
        state = JobState.JOB_STATE_RUNNING;
        return openRound();
    }

    TrainingTask pendingTask(String participantId) {
        if (state == JobState.JOB_STATE_RUNNING && selectedParticipants.contains(participantId)
                && !acceptedByRound.get(currentRound).containsKey(participantId)) {
            return taskFor(participantId);
        }
        return null;
    }

    Submission accept(TrainingResult result) {
        String participantId = result.getParticipantId();
        Map<String, Double> roundResults = acceptedByRound.get(result.getRoundNumber());
        Double previous = roundResults == null ? null : roundResults.get(participantId);
        if (previous != null) {
            if (previous.doubleValue() == result.getLocalParameter()) {
                return new Submission(SubmissionOutcome.SUBMISSION_OUTCOME_ALREADY_ACCEPTED,
                        status(), List.of());
            }
            throw Status.ALREADY_EXISTS.withDescription(
                    "A different result was already accepted for this participant and round.")
                    .asRuntimeException();
        }

        if (state != JobState.JOB_STATE_RUNNING || result.getRoundNumber() != currentRound
                || !selectedParticipants.contains(participantId)) {
            throw Status.FAILED_PRECONDITION.withDescription(
                    "A new contribution requires a selected participant in the active round.")
                    .asRuntimeException();
        }

        roundResults.put(participantId, result.getLocalParameter());
        List<TrainingTask> nextTasks = List.of();
        if (roundResults.size() == selectedParticipants.size()) {
            List<Double> values = selectedParticipants.stream().map(roundResults::get).toList();
            globalParameter = aggregate(values);
            if (currentRound == config.getNumRounds()) {
                state = JobState.JOB_STATE_COMPLETED;
            } else {
                nextTasks = openRound();
            }
        }
        return new Submission(SubmissionOutcome.SUBMISSION_OUTCOME_ACCEPTED, status(), nextTasks);
    }

    JobStatus status() {
        JobStatus.Builder status = JobStatus.newBuilder()
                .setJobId(id)
                .setState(state)
                .setConfig(config)
                .addAllSelectedParticipantIds(selectedParticipants)
                .setCurrentRound(currentRound);
        if (currentRound > 0) {
            status.setReceivedContributions(acceptedByRound.get(currentRound).size());
        }
        if (globalParameter != null) {
            status.setGlobalParameter(globalParameter);
        }
        return status.build();
    }

    private List<TrainingTask> openRound() {
        currentRound++;
        acceptedByRound.put(currentRound, new HashMap<>());
        return selectedParticipants.stream().map(this::taskFor).toList();
    }

    private TrainingTask taskFor(String participantId) {
        double startingParameter = globalParameter == null
                ? config.getInitialParameter() : globalParameter;
        return TrainingTask.newBuilder()
                .setJobId(id)
                .setParticipantId(participantId)
                .setRoundNumber(currentRound)
                .setStartingParameter(startingParameter)
                .setStepSize(config.getStepSize())
                .build();
    }

    private double aggregate(List<Double> values) {
        return switch (config.getAggregationStrategy()) {
            case AGGREGATION_STRATEGY_MEAN -> mean(values);
            case AGGREGATION_STRATEGY_MEDIAN -> median(values);
            case AGGREGATION_STRATEGY_MIN -> Collections.min(values);
            case AGGREGATION_STRATEGY_MAX -> Collections.max(values);
            default -> throw new IllegalStateException("Unsupported aggregation strategy.");
        };
    }

    private static double mean(List<Double> values) {
        // summing decimal values avoids overflow when the average fits in a double
        BigDecimal sum = BigDecimal.ZERO;
        for (double value : values) {
            sum = sum.add(BigDecimal.valueOf(value));
        }
        return sum.divide(BigDecimal.valueOf(values.size()), MathContext.DECIMAL128).doubleValue();
    }

    private static double median(List<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        if (sorted.size() % 2 == 1) {
            return sorted.get(middle);
        }
        return mean(List.of(sorted.get(middle - 1), sorted.get(middle)));
    }
}
