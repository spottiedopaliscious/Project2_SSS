package org.example.federatedlearning.v1;

import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;

import java.util.Iterator;
import java.util.concurrent.TimeUnit;

public class Participant {
    public static void main(String[] args) throws InterruptedException {
        String id = args[0];
        double value = Double.parseDouble(args[1]); // fixed "local data"

        var channel = ManagedChannelBuilder.forAddress("localhost", 50051).usePlaintext().build();//which port to listen to
        var stub = CoordinatorServiceGrpc.newBlockingStub(channel);//create client stub
        var request = ConnectParticipantRequest.newBuilder().setParticipantId(id).build();

        while (true) {
            try {
                Iterator<TrainingTask> tasks = stub.connectParticipant(request);
                while (tasks.hasNext()) {
                    TrainingTask task = tasks.next();
                    double start = task.getStartingParameter();
                    double local = start + task.getStepSize() * (value - start);

                    submit(stub, TrainingResult.newBuilder()
                            .setJobId(task.getJobId())
                            .setParticipantId(id)
                            .setRoundNumber(task.getRoundNumber())
                            .setLocalParameter(local)
                            .build());
                }
            } catch (StatusRuntimeException e) {
                var code = e.getStatus().getCode();
                // NOT_FOUND: not registered yet. The others: connection problems.
                if (!isTemporary(code) && code != Status.Code.NOT_FOUND && code != Status.Code.CANCELLED) {
                    throw e;
                }
                System.out.println("Waiting: " + code);
            }
            Thread.sleep(500);
        }
    }

    /** Sends one result, retrying the same one if the failure is temporary. */
    static void submit(CoordinatorServiceGrpc.CoordinatorServiceBlockingStub stub,
                       TrainingResult result) throws InterruptedException {
        while (true) {
            try {
                var reply = stub.withDeadlineAfter(5, TimeUnit.SECONDS).submitTrainingResult(result);
                System.out.println("Round " + result.getRoundNumber() + ": " + reply.getOutcome());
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
        return code == Status.Code.UNAVAILABLE || code == Status.Code.DEADLINE_EXCEEDED;
    }
}