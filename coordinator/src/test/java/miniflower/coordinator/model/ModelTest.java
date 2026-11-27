package miniflower.coordinator.model;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ModelTest {

    @Test
    @DisplayName("float[] -> Model -> float[] redonne les mêmes valeurs")
    void roundTrip() {
        float[] values = {1.5f, -2f, 30f};
        assertArrayEquals(values, Model.fromArray(values).toArray());
    }

    @Test
    @DisplayName("Les paramètres sont nommés w0, w1, ... dans l'ordre")
    void paramsAreNamed() {
        List<Param> params = Model.fromArray(new float[]{4f, 5f}).getParams();
        assertEquals(2, params.size());
        assertEquals("w0", params.get(0).getType());
        assertEquals(4f, params.get(0).getValue());
        assertEquals("w1", params.get(1).getType());
        assertEquals(5f, params.get(1).getValue());
    }

    @Test
    @DisplayName("Model(List<Param>) -> toArray()")
    void fromParamList() {
        Model model = new Model(List.of(new ModelParam("w0", 10f), new ModelParam("w1", 20f)));
        assertArrayEquals(new float[]{10f, 20f}, model.toArray());
    }

    @Test
    @DisplayName("Le modèle ne change pas si on modifie les tableaux utilisés")
    void modelIsImmutable() {
        float[] values = {1f};
        Model model = Model.fromArray(values);
        values[0] = 99f;
        model.toArray()[0] = 42f;
        assertArrayEquals(new float[]{1f}, model.toArray());
    }

    @Test
    @DisplayName("ModelParam : getValue() et getParamValue() renvoient la même valeur")
    void modelParamValues() {
        ModelParam param = new ModelParam("w0", 2.5f);
        assertEquals("w0", param.getType());
        assertEquals(2.5f, param.getValue());
        assertEquals(param.getValue(), param.getParamValue());
    }

    @Test
    @DisplayName("Un modèle sans paramètre est refusé (multiplicité 1..*)")
    void emptyModelIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> Model.fromArray(new float[0]));
        assertThrows(IllegalArgumentException.class, () -> new Model(List.of()));
    }
}
