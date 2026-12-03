
package org.example.federatedlearning.v1;

import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;

import java.util.Iterator;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public class Participant {

    public static void main(String[] args) throws InterruptedException {

        String id = args[0];

        // Receive multiple local samples
        double[] samples = Arrays.stream(args, 1, args.length)
                .mapToDouble(Double::parseDouble)
                .toArray();

        if (samples.length == 0) {
            throw new IllegalArgumentException("At least one sample is required.");
        }

        // Calculate local mean
        double localMean = Arrays.stream(samples).average().orElseThrow();

        System.out.println("Participant " + id);
        System.out.println("Local samples: " + Arrays.toString(samples));
        System.out.println("Local mean: " + localMean);

        var channel = ManagedChannelBuilder
                .forAddress("host.docker.internal", 50051)
                .usePlaintext()
                .build();

        var stub = CoordinatorServiceGrpc.newBlockingStub(channel);

        var request = ConnectParticipantRequest.newBuilder()
                .setParticipantId(id)
                .build();

        while (true) {
            try {
                Iterator<TrainingTask> tasks = stub.connectParticipant(request);

                while (tasks.hasNext()) {

                    TrainingTask task = tasks.next();

                    double start = task.getStartingParameter();
                    double stepSize = task.getStepSize();

                    // Same formula as the Python participant
                    double local = (1 - stepSize) * start
                                 + stepSize * localMean;

                    System.out.println(
                            "Job: " + task.getJobId()
                            + " | Round: " + task.getRoundNumber()
                            + " | Starting parameter: " + start
                            + " | Local mean: " + localMean
                            + " | Updated parameter: " + local
                    );

                    submit(stub, TrainingResult.newBuilder()
                            .setJobId(task.getJobId())
                            .setParticipantId(id)
                            .setRoundNumber(task.getRoundNumber())
                            .setLocalParameter(local)
                            .build());
                }

            } catch (StatusRuntimeException e) {

                var code = e.getStatus().getCode();

                if (!isTemporary(code)
                        && code != Status.Code.NOT_FOUND
                        && code != Status.Code.CANCELLED) {
                    throw e;
                }

                System.out.println("Waiting: " + code);
            }

            Thread.sleep(500);
        }
    }

    static void submit(
            CoordinatorServiceGrpc.CoordinatorServiceBlockingStub stub,
            TrainingResult result) throws InterruptedException {

        while (true) {
            try {
                var reply = stub.withDeadlineAfter(5, TimeUnit.SECONDS)
                        .submitTrainingResult(result);

                System.out.println(
                        "Round " + result.getRoundNumber()
                        + ": " + reply.getOutcome()
                );

                return;

            } catch (StatusRuntimeException e) {

                if (!isTemporary(e.getStatus().getCode())) {
                    System.out.println("Result rejected: " + e.getStatus());
                    return;
                }

                Thread.sleep(500);
            }
        }
    }

    static boolean isTemporary(Status.Code code) {
        return code == Status.Code.UNAVAILABLE
                || code == Status.Code.DEADLINE_EXCEEDED;
    }
}
