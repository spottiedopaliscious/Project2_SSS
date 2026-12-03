package org.example.federatedlearning.participant;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.example.federatedlearning.v1.ConnectParticipantRequest;
import org.example.federatedlearning.v1.CoordinatorServiceGrpc;
import org.example.federatedlearning.v1.TrainingResult;
import org.example.federatedlearning.v1.TrainingTask;

public final class ParticipantMain {
    private static final String USAGE = "Usage: participant [--address HOST:PORT] --id ID --samples VALUE [VALUE ...]";
    private static final int RPC_TIMEOUT_SECONDS = 5;
    private static final int RETRY_DELAY_MILLIS = 500;
    private static final EnumSet<Status.Code> TRANSIENT_CODES = EnumSet.of(
            Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED);
    private static final EnumSet<Status.Code> RECONNECT_CODES = EnumSet.of(
            Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED, Status.Code.NOT_FOUND, Status.Code.CANCELLED);

    private ParticipantMain() {}

    public static void main(String[] args) throws InterruptedException {
        if (List.of(args).contains("--help") || List.of(args).contains("-h")) {
            System.out.println(USAGE);
            return;
        }
        Options options;
        try {
            options = parseOptions(args);
        } catch (IllegalArgumentException error) {
            System.err.println(error.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }

        System.out.printf("Participant %s (PID %d) connecting to %s.%n",
                options.participantId(), ProcessHandle.current().pid(), options.address());
        ManagedChannel channel = ManagedChannelBuilder.forTarget(options.address()).usePlaintext().build();
        int exitCode = 0;
        try {
            runWorker(CoordinatorServiceGrpc.newBlockingStub(channel), options);
        } catch (IllegalArgumentException | StatusRuntimeException error) {
            System.err.printf("Participant stopped: %s%n", error.getMessage());
            exitCode = 1;
        } finally {
            channel.shutdownNow();
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private static void runWorker(CoordinatorServiceGrpc.CoordinatorServiceBlockingStub stub, Options options)
            throws InterruptedException {
        var request = ConnectParticipantRequest.newBuilder().setParticipantId(options.participantId()).build();
        Status.Code lastError = null;
        while (true) {
            try {
                var tasks = stub.connectParticipant(request);
                while (tasks.hasNext()) {
                    lastError = null;
                    TrainingTask task = tasks.next();
                    TrainingResult result = resultFor(task, options.participantId(), options.localMean());
                    System.out.printf("Received %s round %d, starting parameter %s; trained local parameter %s.%n",
                            task.getJobId(), task.getRoundNumber(), task.getStartingParameter(),
                            result.getLocalParameter());
                    submit(stub, result);
                }
            } catch (StatusRuntimeException error) {
                Status.Code code = error.getStatus().getCode();
                if (!RECONNECT_CODES.contains(code)) {
                    throw error;
                }
                if (code != lastError) {
                    System.err.printf("Task stream waiting: %s %s%n", code, error.getStatus().getDescription());
                    lastError = code;
                }
            }
            Thread.sleep(RETRY_DELAY_MILLIS);
        }
    }

    private static TrainingResult resultFor(TrainingTask task, String participantId, double localMean) {
        if (!task.getParticipantId().equals(participantId) || task.getJobId().isEmpty() || task.getRoundNumber() < 1) {
            throw new IllegalArgumentException("The task must identify this participant, a job, and a positive round.");
        }
        if (!task.hasStartingParameter() || !Double.isFinite(task.getStartingParameter())) {
            throw new IllegalArgumentException("The task must carry a finite starting parameter.");
        }
        double stepSize = task.getStepSize();
        if (!(stepSize > 0 && stepSize <= 1)) {
            throw new IllegalArgumentException("The task step size must be in (0, 1].");
        }
        double parameter = (1 - stepSize) * task.getStartingParameter() + stepSize * localMean;
        if (!Double.isFinite(parameter)) {
            throw new IllegalArgumentException("The local model value must be finite.");
        }
        return TrainingResult.newBuilder()
                .setJobId(task.getJobId())
                .setParticipantId(participantId)
                .setRoundNumber(task.getRoundNumber())
                .setLocalParameter(parameter)
                .build();
    }

    private static void submit(CoordinatorServiceGrpc.CoordinatorServiceBlockingStub stub, TrainingResult result)
            throws InterruptedException {
        while (true) {
            try {
                var reply = stub.withDeadlineAfter(RPC_TIMEOUT_SECONDS, TimeUnit.SECONDS).submitTrainingResult(result);
                System.out.printf("%s round %d submission: %s%n", result.getJobId(), result.getRoundNumber(),
                        reply.getOutcome());
                return;
            } catch (StatusRuntimeException error) {
                Status.Code code = error.getStatus().getCode();
                if (!TRANSIENT_CODES.contains(code)) {
                    System.err.printf("Result rejected: %s %s%n", code, error.getStatus().getDescription());
                    return;
                }
                System.err.printf("Retrying the same result after %s.%n", code);
                Thread.sleep(RETRY_DELAY_MILLIS);
            }
        }
    }

    private static Options parseOptions(String[] args) {
        String address = "127.0.0.1:50051";
        String participantId = "";
        List<Double> samples = new ArrayList<>();
        int index = 0;
        while (index < args.length) {
            String option = args[index++];
            if (index == args.length || args[index].startsWith("--")) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            switch (option) {
                case "--address" -> address = args[index++];
                case "--id" -> participantId = args[index++];
                case "--samples" -> {
                    samples.clear();
                    while (index < args.length && !args[index].startsWith("--")) {
                        double sample = Double.parseDouble(args[index++]);
                        if (!Double.isFinite(sample)) {
                            throw new IllegalArgumentException("--samples must contain only finite numbers.");
                        }
                        samples.add(sample);
                    }
                }
                default -> throw new IllegalArgumentException("Unknown option " + option);
            }
        }
        if (participantId.isEmpty() || participantId.codePoints().anyMatch(
                character -> Character.isWhitespace(character) || Character.isSpaceChar(character))) {
            throw new IllegalArgumentException("--id must be a nonempty token.");
        }
        if (samples.isEmpty()) {
            throw new IllegalArgumentException("--samples requires at least one value.");
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (double sample : samples) {
            // Average the exact binary floats, as the Python worker does.
            sum = sum.add(new BigDecimal(sample));
        }
        double localMean = sum.divide(BigDecimal.valueOf(samples.size()), MathContext.DECIMAL128).doubleValue();
        return new Options(address, participantId, localMean);
    }

    private record Options(String address, String participantId, double localMean) {}
}
