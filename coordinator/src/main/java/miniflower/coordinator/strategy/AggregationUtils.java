package miniflower.coordinator.strategy;

import java.util.List;

/**
 * Fonctions communes aux stratégies d'agrégation (classe interne au paquetage).
 */
final class AggregationUtils {

    private AggregationUtils() {
    }

    /**
     * Vérifie la liste des résultats et renvoie la taille commune des vecteurs.
     *
     * @throws IllegalArgumentException si la liste est vide, contient un vecteur vide
     *                                  ou des vecteurs de tailles différentes
     */
    static int checkResults(List<float[]> results) {
        if (results == null || results.isEmpty()) {
            throw new IllegalArgumentException("Aucun résultat à agréger.");
        }
        int size = -1;
        for (float[] result : results) {
            if (result == null || result.length == 0) {
                throw new IllegalArgumentException("Un résultat est vide.");
            }
            if (size == -1) {
                size = result.length;
            } else if (result.length != size) {
                throw new IllegalArgumentException("Les résultats n'ont pas tous la même taille.");
            }
        }
        return size;
    }

    /** Renvoie la composante {@code index} de chaque résultat (une valeur par participant). */
    static float[] column(List<float[]> results, int index) {
        float[] column = new float[results.size()];
        for (int i = 0; i < column.length; i++) {
            column[i] = results.get(i)[index];
        }
        return column;
    }
}
