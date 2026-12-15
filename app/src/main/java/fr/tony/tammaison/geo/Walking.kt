package fr.tony.tammaison.geo

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Paramètres de marche (vol d'oiseau × facteur de détour). */
data class WalkParams(
    val speedKmh: Double = 4.8,
    val detourFactor: Double = 1.3,
    /** Rayon de recherche des arrêts au départ / à l'arrivée. */
    val accessRadiusM: Double = 800.0,
    /** Correspondance à pied entre deux arrêts proches. */
    val transferRadiusM: Double = 300.0,
    /** Au-delà, on ne propose pas le trajet tout à pied. */
    val maxWalkOnlySec: Int = 40 * 60,
) {
    fun seconds(distanceM: Double): Int = (distanceM * detourFactor / (speedKmh / 3.6)).roundToInt()
}

object Walking {
    private const val R = 6_371_000.0

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
        return 2 * R * asin(sqrt(a))
    }
}
