package fr.tony.tammaison.routing

import fr.tony.tammaison.geo.Walking

/** Calcule « quoi prendre et quand partir » à partir d'un [Timetable]. */
class Planner(val tt: Timetable, private val marginSec: Int) {

    private val walk = tt.walk
    private val raptor = Raptor(tt)

    fun nearbyStops(lat: Double, lon: Double): List<Raptor.StopAccess> {
        val d = tt.data
        val all = (0 until d.stopCount).map { it to Walking.distanceM(lat, lon, d.stopLat[it], d.stopLon[it]) }
        val inRadius = all.filter { it.second <= walk.accessRadiusM }
        val chosen = inRadius.ifEmpty { all.filter { it.second <= 2000.0 }.sortedBy { it.second }.take(5) }
        return chosen.map { Raptor.StopAccess(it.first, walk.seconds(it.second)) }
    }

    /** Trajets possibles en partant au plus tôt à [departSec], triés : arrivée puis correspondances. */
    fun departAt(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, departSec: Int): List<Journey> {
        val journeys = ArrayList<Journey>()
        walkOnly(fromLat, fromLon, toLat, toLon, departSec)?.let { journeys += it }
        val access = nearbyStops(fromLat, fromLon)
        val egress = nearbyStops(toLat, toLon)
        if (access.isNotEmpty() && egress.isNotEmpty()) {
            journeys += raptor.search(access, egress, departSec, marginSec)
        }
        return rank(journeys)
    }

    /** Trajet tout à pied en partant à [departSec], ou null si c'est trop loin. */
    fun walkOnly(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, departSec: Int): Journey? {
        val sec = walk.seconds(Walking.distanceM(fromLat, fromLon, toLat, toLon))
        if (sec > walk.maxWalkOnlySec) return null
        return Journey(listOf(WalkLeg(-1, -1, departSec, departSec + sec)), tt.midnightEpoch)
    }

    /**
     * Le tram/bus passe toujours en premier (même si la marche est plus rapide : il peut faire froid).
     * La marche n'est en tête que s'il n'y a aucun tram/bus ; sinon elle reste une option, à la fin.
     */
    internal fun rank(journeys: List<Journey>): List<Journey> {
        val byArrival = compareBy<Journey> { it.arriveSec }.thenBy { it.transfers }.thenByDescending { it.leaveSec }
        val transit = journeys.filter { !it.isWalkOnly }.sortedWith(byArrival)
        // Moins de correspondances si on n'arrive pas plus de TRANSFER_TOLERANCE_SEC plus tard.
        val fastest = transit.firstOrNull()
        val preferred = fastest?.let { f ->
            transit.filter { it.arriveSec - f.arriveSec <= TRANSFER_TOLERANCE_SEC }
                .minWithOrNull(compareBy<Journey> { it.transfers }.thenBy { it.arriveSec })
        }
        val ordered = if (preferred == null) transit else listOf(preferred) + (transit - preferred)
        val walk = journeys.filter { it.isWalkOnly }
        // Le tram/bus ne passe devant que s'il fait marcher moins que le trajet tout à pied.
        val w = walk.firstOrNull()
        val best = ordered.firstOrNull()
        return if (w != null && best != null && walkingSec(best) >= w.durationSec) walk + ordered else ordered + walk
    }

    /**
     * Tram/bus qui arrive avant [deadlineSec] en partant le plus tard possible ; à pied seulement si aucun.
     * Recherche dichotomique sur l'heure de départ (l'arrivée au plus tôt est croissante avec le départ).
     */
    fun arriveBy(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, deadlineSec: Int): Journey? {
        fun transit(t: Int) = departAt(fromLat, fromLon, toLat, toLon, t).filter { !it.isWalkOnly }
        fun earliest(t: Int) = transit(t).minOfOrNull { it.arriveSec } ?: Int.MAX_VALUE
        var lo = deadlineSec - 3 * 3600
        var hi = deadlineSec
        if (earliest(lo) > deadlineSec) return walkArrivingBy(fromLat, fromLon, toLat, toLon, deadlineSec)
        while (hi - lo > 60) {
            val mid = (lo + hi) / 2
            if (earliest(mid) <= deadlineSec) lo = mid else hi = mid
        }
        val best = transit(lo)
            .filter { it.arriveSec <= deadlineSec }
            .maxWithOrNull(compareBy<Journey> { it.leaveSec }.thenByDescending { it.transfers })
        val walk = walkArrivingBy(fromLat, fromLon, toLat, toLon, deadlineSec)
        return if (best != null && walk != null && walkingSec(best) >= walk.durationSec) walk else best
    }

    /** Temps passé à marcher dans un trajet. */
    internal fun walkingSec(j: Journey): Int = j.legs.filterIsInstance<WalkLeg>().sumOf { it.durationSec }

    /** À pied, en arrivant pile à [deadlineSec]. */
    fun walkArrivingBy(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, deadlineSec: Int): Journey? {
        val w = walkOnly(fromLat, fromLon, toLat, toLon, 0) ?: return null
        return Journey(listOf(WalkLeg(-1, -1, deadlineSec - w.durationSec, deadlineSec)), tt.midnightEpoch)
    }

    companion object {
        /** Une correspondance en moins vaut bien jusqu'à 5 min de plus. */
        const val TRANSFER_TOLERANCE_SEC = 5 * 60
    }
}
