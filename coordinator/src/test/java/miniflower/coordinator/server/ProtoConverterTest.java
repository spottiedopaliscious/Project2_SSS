package miniflower.coordinator.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import miniflower.coordinator.Node;
import miniflower.coordinator.Status;
import miniflower.coordinator.TaskPoll;
import miniflower.coordinator.TaskType;
import miniflower.coordinator.TrainingTask;
import miniflower.coordinator.model.Model;
import miniflower.grpc.FederatedProto;

class ProtoConverterTest {

    private static final float DELTA = 1e-6f;

    @Test
    @DisplayName("Model ↔ FederatedProto.Model : aller-retour sans perte, noms w0, w1 conservés")
    void modelRoundTrip() {
        Model model = Model.fromArray(new float[]{1.5f, -2f});
        FederatedProto.Model message = ProtoConverter.toProto(model);
        assertEquals(2, message.getParamsCount());
        assertEquals("w0", message.getParams(0).getType());
        assertEquals(1.5f, message.getParams(0).getValue(), DELTA);
        assertEquals("w1", message.getParams(1).getType());

        Model back = ProtoConverter.fromProto(message);
        assertArrayEquals(new float[]{1.5f, -2f}, back.toArray(), DELTA);
        assertEquals("[w0 = 1.5, w1 = -2.0]", back.toString());
    }

    @Test
    @DisplayName("Un message Model sans paramètre est refusé")
    void emptyModelRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> ProtoConverter.fromProto(FederatedProto.Model.getDefaultInstance()));
    }

    @Test
    @DisplayName("Status ↔ FederatedProto.Status : toutes les valeurs, et STATUS_UNSPECIFIED refusé")
    void statusBothWays() {
        for (Status status : Status.values()) {
            assertEquals(status, ProtoConverter.fromProto(ProtoConverter.toProto(status)));
        }
        assertEquals(FederatedProto.Status.STATUS_IN_PROGRESS, ProtoConverter.toProto(Status.IN_PROGRESS));
        assertThrows(IllegalArgumentException.class,
                () -> ProtoConverter.fromProto(FederatedProto.Status.STATUS_UNSPECIFIED));
    }

    @Test
    @DisplayName("TaskType ↔ FederatedProto.TaskType : toutes les valeurs, et TASK_TYPE_UNSPECIFIED refusé")
    void taskTypeBothWays() {
        for (TaskType type : TaskType.values()) {
            assertEquals(type, ProtoConverter.fromProto(ProtoConverter.toProto(type)));
        }
        assertEquals(FederatedProto.TaskType.TASK_TYPE_TRAIN, ProtoConverter.toProto(TaskType.TRAIN));
        assertThrows(IllegalArgumentException.class,
                () -> ProtoConverter.fromProto(FederatedProto.TaskType.TASK_TYPE_UNSPECIFIED));
    }

    @Test
    @DisplayName("TrainingTask, état de GetTrainingTask et participant : conversion vers les messages")
    void responsesToProto() {
        TrainingTask task = new TrainingTask(5, 2, TaskType.TRAIN, 1, 3, new float[]{12.5f}, 0.5f);
        FederatedProto.TrainingTask message = ProtoConverter.toProto(task);
        assertEquals(5, message.getTaskId());
        assertEquals(FederatedProto.TaskType.TASK_TYPE_TRAIN, message.getType());
        assertEquals(1, message.getJobId());
        assertEquals(3, message.getRound());
        assertEquals(12.5f, message.getGlobalModel().getParams(0).getValue(), DELTA);
        assertEquals(0.5f, message.getLearningRate(), DELTA);

        assertEquals(FederatedProto.TaskState.TASK_STATE_NOT_REGISTERED, ProtoConverter.toProto(TaskPoll.State.NOT_REGISTERED));
        assertEquals(FederatedProto.TaskState.TASK_STATE_NO_TASK, ProtoConverter.toProto(TaskPoll.State.NO_TASK));
        assertEquals(FederatedProto.TaskState.TASK_STATE_TASK, ProtoConverter.toProto(TaskPoll.State.TASK));

        FederatedProto.ParticipantInfo info = ProtoConverter.toProto(new Node(2, "B"));
        assertEquals(2, info.getParticipantId());
        assertEquals("B", info.getName());
    }
}
