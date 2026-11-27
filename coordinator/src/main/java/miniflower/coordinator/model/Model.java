package miniflower.coordinator.model;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * Modèle (global ou local) : une liste d'au moins un paramètre (multiplicité 1..*).
 * Un modèle est immuable : chaque agrégation produit un nouveau modèle.
 */
public class Model {

    private final List<Param> listOfParam;

    public Model(List<Param> listOfParam) {
        if (listOfParam == null || listOfParam.isEmpty()) {
            throw new IllegalArgumentException("Un modèle doit contenir au moins un paramètre.");
        }
        this.listOfParam = List.copyOf(listOfParam);
    }

    /** Paramètres du modèle (liste non modifiable). */
    public List<Param> getParams() {
        return listOfParam;
    }

    /** Valeurs des paramètres, dans l'ordre (w0, w1, ...). Le tableau renvoyé est une copie. */
    public float[] toArray() {
        float[] values = new float[listOfParam.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = listOfParam.get(i).getValue();
        }
        return values;
    }

    /**
     * Crée un modèle à partir d'un tableau de valeurs.
     * Les paramètres sont nommés "w0", "w1", ... dans l'ordre du tableau.
     */
    public static Model fromArray(float[] values) {
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("Impossible de créer un modèle sans valeur.");
        }
        List<Param> params = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            params.add(new ModelParam("w" + i, values[i]));
        }
        return new Model(params);
    }

    /** Exemple : [w0 = 20.0]. */
    @Override
    public String toString() {
        StringJoiner joiner = new StringJoiner(", ", "[", "]");
        for (Param param : listOfParam) {
            joiner.add(param.getType() + " = " + param.getValue());
        }
        return joiner.toString();
    }
}
