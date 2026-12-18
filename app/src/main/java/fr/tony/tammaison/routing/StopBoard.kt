package fr.tony.tammaison.routing

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.geo.Walking

/** Un passage à l'arrêt : heure (secondes depuis le minuit du jour de service) et origine temps réel. */
data class Passage(val sec: Int, val realtime: Boolean)

/** Prochains passages d'une ligne dans une direction (terminus). */
data class BoardLine(
    val route: Int,
    val line: String,
    val color: String,
    val textColor: String,
    val isTram: Boolean,
    val headsign: String,
    val passages: List<Passage>,
)

/** Arrêt (tous ses quais homonymes) proche d'une position. */
data class NearbyStop(val name: String, val lat: Double, val lon: Double, val distM: Double, val stops: IntArray)

/** Tableau des départs d'un arrêt, calculé sur le [Timetable] du jour (temps réel déjà appliqué). Objet pur, testable JVM. */
object StopBoard {

    /** Tous les quais qui portent ce nom (un arrêt TaM a souvent un quai par direction). */
    fun stopsNamed(data: GtfsData, name: String): IntArray =
        data.stopNames.indices.filter { data.stopNames[it] == name }.toIntArray()

    /**
     * Prochains départs à [stops] après [nowSec] : [perLine] passages par ligne et direction, sur [horizonSec].
     * Les arrivées au terminus sont ignorées (on ne monte pas dans un tram qui s'arrête là).
     * Tri : trams d'abord, puis numéro de ligne, puis prochain passage.
     */
    fun departures(tt: Timetable, stops: IntArray, nowSec: Int, perLine: Int = 3, horizonSec: Int = 2 * 3600): List<BoardLine> {
        val data = tt.data
        val groups = HashMap<Pair<Int, String>, HashMap<Int, Passage>>() // (ligne, terminus) → course → passage
        val stopSet = stops.toHashSet()
        val seenPatterns = HashSet<Int>()
        for (s in stops) for (p in tt.stopPatterns[s]) {
            if (!seenPatterns.add(p)) continue
            val pStops = tt.patternStops(p)
            val len = pStops.size
            val times = tt.patTimes[p]
            val route = data.patternRoute[p]
            for (pos in 0 until len - 1) {
                if (pStops[pos] !in stopSet) continue
                for (slot in tt.patTrips[p].indices) {
                    val t = times[slot * len + pos]
                    if (t < nowSec - 30 || t > nowSec + horizonSec) continue
                    val trip = tt.patTrips[p][slot]
                    val key = route to data.tripHeadsigns[trip]
                    val byTrip = groups.getOrPut(key) { HashMap() }
                    // Boucle passant deux fois par l'arrêt : on garde le premier passage.
                    val prev = byTrip[trip]
                    if (prev == null || t < prev.sec) byTrip[trip] = Passage(t, tt.patRealtime[p][slot])
                }
            }
        }
        return groups.map { (key, byTrip) ->
            val (route, headsign) = key
            BoardLine(
                route = route,
                line = data.routeShortNames[route],
                color = data.routeColors[route],
                textColor = data.routeTextColors[route],
                isTram = data.routeTypes[route] == 0,
                headsign = headsign,
                passages = byTrip.values.sortedBy { it.sec }.take(perLine),
            )
        }.sortedWith(
            compareBy<BoardLine>({ !it.isTram }, { it.line.toIntOrNull() ?: Int.MAX_VALUE }, { it.line }, { it.passages.first().sec }),
        )
    }

    /** Arrêts (regroupés par nom) à moins de [radiusM] de la position, du plus proche au plus loin. */
    fun nearby(data: GtfsData, lat: Double, lon: Double, radiusM: Double = 500.0, limit: Int = 3): List<NearbyStop> {
        val dLat = radiusM / 111_000.0
        val byName = HashMap<String, MutableList<Pair<Int, Double>>>()
        for (i in 0 until data.stopCount) {
            if (kotlin.math.abs(data.stopLat[i] - lat) > dLat) continue
            val d = Walking.distanceM(lat, lon, data.stopLat[i], data.stopLon[i])
            if (d <= radiusM) byName.getOrPut(data.stopNames[i]) { ArrayList() } += i to d
        }
        return byName.map { (name, list) ->
            val closest = list.minBy { it.second }
            NearbyStop(name, data.stopLat[closest.first], data.stopLon[closest.first], closest.second, list.map { it.first }.toIntArray())
        }.sortedBy { it.distM }.take(limit)
    }

    /** « à quai », « 1 min », « 12 min », ou l'heure au-delà d'une heure. */
    fun waitLabel(sec: Int, nowSec: Int): String {
        val min = (sec - nowSec + 30) / 60
        return when {
            min <= 0 -> "à quai"
            min < 60 -> "$min min"
            else -> JourneyText.hhmm(sec)
        }
    }
}
