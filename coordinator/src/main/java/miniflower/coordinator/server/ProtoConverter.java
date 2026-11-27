package miniflower.coordinator.server;

import java.util.ArrayList;
import java.util.List;

import miniflower.coordinator.Node;
import miniflower.coordinator.Status;
import miniflower.coordinator.TaskPoll;
import miniflower.coordinator.TaskType;
import miniflower.coordinator.TrainingTask;
import miniflower.coordinator.model.Model;
import miniflower.coordinator.model.ModelParam;
import miniflower.coordinator.model.Param;
import miniflower.grpc.FederatedProto;

/**
 * Conversions entre les objets métier du coordinateur et les messages réseau générés à partir de
 * {@code proto/federated.proto}. Par exemple, {@code FederatedProto.TrainingTask} est le message réseau
 * et {@link TrainingTask} l'objet métier (décision D8).
 *
 * <p>Les valeurs {@code *_UNSPECIFIED} des enums proto n'ont pas d'équivalent métier :
 * les recevoir est une erreur ({@link IllegalArgumentException}).</p>
 */
final class ProtoConverter {

    private ProtoConverter() {
    }

    // ----- Model <-> FederatedProto.Model -----

    static FederatedProto.Model toProto(Model model) {
        FederatedProto.Model.Builder builder = FederatedProto.Model.newBuilder();
        for (Param param : model.getParams()) {
            builder.addParams(FederatedProto.ModelParam.newBuilder()
                    .setType(param.getType())
                    .setValue(param.getValue()));
        }
        return builder.build();
    }

    /**
     * @throws IllegalArgumentException si le message ne contient aucun paramètre
     */
    static Model fromProto(FederatedProto.Model message) {
        List<Param> params = new ArrayList<>(message.getParamsCount());
        for (FederatedProto.ModelParam param : message.getParamsList()) {
            params.add(new ModelParam(param.getType(), param.getValue()));
        }
        return new Model(params);
    }

    // ----- Status <-> FederatedProto.Status -----

    static FederatedProto.Status toProto(Status status) {
        return switch (status) {
            case PENDING -> FederatedProto.Status.STATUS_PENDING;
            case IN_PROGRESS -> FederatedProto.Status.STATUS_IN_PROGRESS;
            case FINISHED -> FederatedProto.Status.STATUS_FINISHED;
            case STOPPED -> FederatedProto.Status.STATUS_STOPPED;
            case FAILED -> FederatedProto.Status.STATUS_FAILED;
        };
    }

    static Status fromProto(FederatedProto.Status status) {
        return switch (status) {
            case STATUS_PENDING -> Status.PENDING;
            case STATUS_IN_PROGRESS -> Status.IN_PROGRESS;
            case STATUS_FINISHED -> Status.FINISHED;
            case STATUS_STOPPED -> Status.STOPPED;
            case STATUS_FAILED -> Status.FAILED;
            default -> throw new IllegalArgumentException("Statut non précisé ou inconnu : " + status + ".");
        };
    }

    // ----- TaskType <-> FederatedProto.TaskType -----

    static FederatedProto.TaskType toProto(TaskType type) {
        return switch (type) {
            case TRAIN -> FederatedProto.TaskType.TASK_TYPE_TRAIN;
            case STOP -> FederatedProto.TaskType.TASK_TYPE_STOP;
        };
    }

    static TaskType fromProto(FederatedProto.TaskType type) {
        return switch (type) {
            case TASK_TYPE_TRAIN -> TaskType.TRAIN;
            case TASK_TYPE_STOP -> TaskType.STOP;
            default -> throw new IllegalArgumentException("Type de tâche non précisé ou inconnu : " + type + ".");
        };
    }

    // ----- Objets métier -> messages de réponse -----

    static FederatedProto.TaskState toProto(TaskPoll.State state) {
        return switch (state) {
            case NOT_REGISTERED -> FederatedProto.TaskState.TASK_STATE_NOT_REGISTERED;
            case NO_TASK -> FederatedProto.TaskState.TASK_STATE_NO_TASK;
            case TASK -> FederatedProto.TaskState.TASK_STATE_TASK;
        };
    }

    static FederatedProto.TrainingTask toProto(TrainingTask task) {
        FederatedProto.TrainingTask.Builder builder = FederatedProto.TrainingTask.newBuilder()
                .setTaskId(task.getTaskId())
                .setType(toProto(task.getTaskType()))
                .setJobId(task.getJobId())
                .setRound(task.getRound())
                .setLearningRate(task.getLearningRate());
        float[] values = task.getValues();
        if (values.length > 0) {
            builder.setGlobalModel(toProto(Model.fromArray(values)));
        }
        return builder.build();
    }

    /** Seulement l'id et le nom : le représentant ne contient aucune donnée locale. */
    static FederatedProto.ParticipantInfo toProto(Node node) {
        return FederatedProto.ParticipantInfo.newBuilder()
                .setParticipantId(node.getId())
                .setName(node.getName())
                .build();
    }
}
