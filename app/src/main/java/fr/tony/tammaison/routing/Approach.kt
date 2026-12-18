package fr.tony.tammaison.routing

import fr.tony.tammaison.data.realtime.VehicleRt

/** Un point de la carte (latitude, longitude). */
data class GeoPt(val lat: Double, val lon: Double)

/**
 * Le tram (ou bus) choisi qui arrive à l'arrêt de montée : son parcours, sa position et combien d'arrêts il lui reste.
 */
data class ApproachView(
    val line: String,
    val color: String,
    val textColor: String,
    val isTram: Boolean,
    val headsign: String,
    /** Tous les arrêts de la course, dans l'ordre. */
    val path: List<GeoPt>,
    /** Index de l'arrêt de montée dans [path]. */
    val boardIndex: Int,
    val boardName: String,
    /** Position du véhicule : GPS du flux TaM si [live], sinon estimée d'après les horaires. */
    val vehicle: GeoPt,
    val live: Boolean,
    /** Horaires de la course mis à jour par le temps réel TaM (retards compris). */
    val realtimeTimes: Boolean = false,
    /** Index (dans [path]) du prochain arrêt que le véhicule va desservir. */
    val nextIndex: Int,
    /** Arrêts restants avant l'arrêt de montée (0 = il y arrive). */
    val stopsAway: Int,
    /** Heure de passage à l'arrêt de montée (secondes depuis minuit du service). */
    val boardSec: Int,
    /** La course n'a pas encore quitté son terminus. */
    val notStarted: Boolean,
    /** Le véhicule est déjà passé à l'arrêt de montée. */
    val passed: Boolean,
)

object Approach {
    /**
     * Où est la course [trip] par rapport à l'arrêt [boardStop] à [nowSec].
     * [nearSec] choisit l'occurrence de la course (heure de montée prévue). Null si la course est introuvable.
     */
    fun compute(tt: Timetable, trip: Int, boardStop: Int, nearSec: Int, nowSec: Int, vehicle: VehicleRt?): ApproachView? {
        if (trip < 0 || boardStop < 0) return null
        val t = OnBoard.tripTimes(tt, trip, nearSec) ?: return null
        val board = t.stops.indexOf(boardStop)
        if (board < 0) return null
        val d = tt.data
        val path = t.stops.map { GeoPt(d.stopLat[it], d.stopLon[it]) }
        val times = t.times
        // Prochain arrêt desservi (20 s de tolérance, comme le suivi à bord).
        val next = (0..board).firstOrNull { times[it] >= nowSec - 20 } ?: board
        val notStarted = nowSec < times[0]
        val passed = nowSec > times[board] + 30
        val estimated = when {
            notStarted || next == 0 -> path[0]
            passed -> path[board]
            else -> {
                val a = next - 1
                val span = (times[next] - times[a]).coerceAtLeast(1)
                val f = ((nowSec - times[a]).toDouble() / span).coerceIn(0.0, 1.0)
                GeoPt(path[a].lat + (path[next].lat - path[a].lat) * f, path[a].lon + (path[next].lon - path[a].lon) * f)
            }
        }
        val route = d.patternRoute[d.tripPattern[trip]]
        return ApproachView(
            line = d.routeShortNames[route],
            color = d.routeColors[route],
            textColor = d.routeTextColors[route],
            isTram = d.routeTypes[route] == 0,
            headsign = d.stopNames[t.stops.last()],
            path = path,
            boardIndex = board,
            boardName = d.stopNames[boardStop],
            vehicle = vehicle?.let { GeoPt(it.lat, it.lon) } ?: estimated,
            live = vehicle != null,
            realtimeTimes = t.realtime,
            nextIndex = next,
            stopsAway = if (passed) 0 else board - next,
            boardSec = times[board],
            notStarted = notStarted,
            passed = passed,
        )
    }

    /** « Le tram est à 3 arrêts de Comédie » / « Le tram arrive à Comédie » / « … pas encore parti du terminus ». */
    fun sentence(a: ApproachView): String {
        val v = if (a.isTram) "Le tram" else "Le bus"
        return when {
            a.passed -> "$v est déjà passé à ${a.boardName}"
            a.notStarted -> "$v n'est pas encore parti du terminus"
            a.stopsAway == 0 -> "$v arrive à ${a.boardName}"
            a.stopsAway == 1 -> "$v est à 1 arrêt de ${a.boardName}"
            else -> "$v est à ${a.stopsAway} arrêts de ${a.boardName}"
        }
    }
}
