package miniflower.coordinator.strategy;

import java.util.List;

import miniflower.coordinator.model.Model;

/**
 * Façon de combiner les résultats locaux des participants en un modèle global.
 * Chaque résultat est un vecteur de paramètres ; l'agrégation se fait composante par composante.
 */
public interface AggregationStrategy {

    /**
     * Agrège les résultats locaux.
     *
     * @param results un vecteur par participant, tous de la même taille (au moins un vecteur)
     * @return le nouveau modèle global
     * @throws IllegalArgumentException si la liste est vide ou si les tailles diffèrent
     */
    Model aggregate(List<float[]> results);
}
