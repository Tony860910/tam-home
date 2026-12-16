package fr.tony.tammaison.geo

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.settings.Place
import java.text.Normalizer

/**
 * Recherche locale par nom d'arrêt dans le GTFS (complète l'API Adresse pour les lieux :
 * « Mosson », « Comédie »… absents ou noyés dans BAN). Objet pur, testable JVM.
 */
object StopSearch {

    /** Centre de Montpellier : référence par défaut quand ni maison ni position ne sont connues. */
    const val CENTER_LAT = 43.6109
    const val CENTER_LON = 3.8772

    private val MARKS = Regex("\\p{M}+")

    /** Minuscules sans diacritiques, espaces trimmés. */
    fun normalize(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase().trim()

    private class Hit(val rank: Int, val name: String, val norm: String, val index: Int, val distM: Double)

    /**
     * Arrêts dont le nom correspond : égalité > préfixe > contient.
     * À qualité de nom égale, les plus proches de ([refLat], [refLon]) d'abord
     * (puis le nom le plus court, pour être déterministe) ; un seul résultat par nom
     * (les quais homonymes du GTFS déboordaient la liste).
     */
    fun matches(
        data: GtfsData,
        query: String,
        refLat: Double = CENTER_LAT,
        refLon: Double = CENTER_LON,
        limit: Int = 4,
    ): List<Place> {
        val q = normalize(query)
        if (q.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        for (i in 0 until data.stopCount) {
            val name = data.stopNames[i]
            val n = normalize(name)
            val rank = when {
                n == q -> 0
                n.startsWith(q) -> 1
                n.contains(q) -> 2
                else -> continue
            }
            val dist = Walking.distanceM(refLat, refLon, data.stopLat[i], data.stopLon[i])
            hits += Hit(rank, name, n, i, dist)
        }
        return hits
            .sortedWith(compareBy({ it.rank }, { it.distM }, { it.norm.length }, { it.index }))
            .distinctBy { it.norm }
            .take(limit)
            .map { Place(it.name, data.stopLat[it.index], data.stopLon[it.index], isStop = true) }
    }
}