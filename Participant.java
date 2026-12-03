
package org.example.federatedlearning.v1;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;

import java.util.Iterator;
import java.util.concurrent.TimeUnit;

public class Participant {

    public static void main(String[] args) throws InterruptedException {

        String id = args[0];
        double value = Double.parseDouble(args[1]); // Local data

        // Connect to the Coordinator's gRPC server
        ManagedChannel channel = ManagedChannelBuilder
                .forAddress("localhost", 50051)
                .usePlaintext()
                .build();

        // Create client stub
        var stub = CoordinatorServiceGrpc.newBlockingStub(channel);

        // Identify the participant
        var request = ConnectParticipantRequest.newBuilder()
                .setParticipantId(id)
                .build();

        while (true) {
            try {
                // Receive training tasks from the Coordinator
                Iterator<TrainingTask> tasks =
                        stub.connectParticipant(request);

                while (tasks.hasNext()) {

                    TrainingTask task = tasks.next();

                    // Perform local training
                    double local = trainTask(task, value);

                    // Send training result back to Coordinator
                    TrainingResult result = TrainingResult.newBuilder()
                            .setJobId(task.getJobId())
                            .setParticipantId(id)
                            .setRoundNumber(task.getRoundNumber())
                            .setLocalParameter(local)
                            .build();

                    submit(stub, result);
                }

            } catch (StatusRuntimeException e) {

                Status.Code code = e.getStatus().getCode();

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

    /**
     * Performs local training using the participant's local data.
     */
    static double trainTask(TrainingTask task, double value) {

        // Global parameter received from Coordinator
        double start = task.getStartingParameter();

        // Learning rate
        double learningRate = task.getStepSize();

        // Local parameter update
        double localParameter =
                start + learningRate * (value - start);

        return localParameter;
    }

    /**
     * Sends the training result to the Coordinator.
     * Retries if the connection temporarily fails.
     */
    static void submit(
            CoordinatorServiceGrpc.CoordinatorServiceBlockingStub stub,
            TrainingResult result) throws InterruptedException {

        while (true) {
            try {

                var reply = stub
                        .withDeadlineAfter(5, TimeUnit.SECONDS)
                        .submitTrainingResult(result);

                System.out.println(
                        "Round " + result.getRoundNumber()
                                + ": " + reply.getOutcome());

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

    /**
     * Checks whether a gRPC error is temporary.
     */
    static boolean isTemporary(Status.Code code) {

        return code == Status.Code.UNAVAILABLE
                || code == Status.Code.DEADLINE_EXCEEDED;
    }
}
