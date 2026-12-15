package fr.tony.tammaison.routing

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.data.realtime.RealtimeSnapshot
import fr.tony.tammaison.data.realtime.TripRt
import fr.tony.tammaison.geo.WalkParams
import fr.tony.tammaison.geo.Walking
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * Horaires d'une journée de service, prêts pour RAPTOR, avec le temps réel appliqué.
 * Les heures sont en secondes depuis le minuit de [serviceDate]. Les courses de la veille
 * qui passent après minuit sont incluses (décalées de −24 h).
 */
class Timetable private constructor(
    val data: GtfsData,
    val serviceDate: LocalDate,
    val midnightEpoch: Long,
    val walk: WalkParams,
    /** Par pattern : indices des courses (dans [GtfsData]) circulant ce jour. */
    val patTrips: Array<IntArray>,
    val patOffsets: Array<IntArray>,
    /** Par pattern : horaires à plat, [slot * nbArrêts + position], temps réel appliqué. */
    val patTimes: Array<IntArray>,
    val patRealtime: Array<BooleanArray>,
    val stopPatterns: Array<IntArray>,
    val footTo: Array<IntArray>,
    val footSec: Array<IntArray>,
    val realtimeFetchedAt: Long?,
) {
    val stopCount: Int get() = data.stopCount
    val patternCount: Int get() = data.patternStops.size

    fun patternStops(p: Int): IntArray = data.patternStops[p]

    fun positionOf(p: Int, stop: Int): Int = data.patternStops[p].indexOf(stop)

    fun scheduledTime(p: Int, slot: Int, pos: Int): Int = data.tripTimes[patTrips[p][slot]][pos] + patOffsets[p][slot]

    companion object {
        private const val DAY = 86_400
        private const val MAX_DELAY = 3 * 3600

        fun midnightEpoch(date: LocalDate, zone: ZoneId): Long =
            date.atTime(12, 0).atZone(zone).minusHours(12).toEpochSecond()

        fun build(
            data: GtfsData,
            date: LocalDate,
            zone: ZoneId,
            realtime: RealtimeSnapshot?,
            walk: WalkParams = WalkParams(),
        ): Timetable {
            val midnight = midnightEpoch(date, zone)
            val today = data.activeServices(date)
            val yesterday = data.activeServices(date.minusDays(1))

            val rtByTrip = HashMap<Int, TripRt>()
            realtime?.trips?.forEach { (id, rt) ->
                val t = data.findTrip(id)
                if (t >= 0) rtByTrip[t] = rt
            }

            class Inst(val trip: Int, val offset: Int, val times: IntArray, val rt: Boolean)
            val perPattern = Array(data.patternStops.size) { ArrayList<Inst>() }
            for (t in data.tripIds.indices) {
                val service = data.tripService[t]
                val sched = data.tripTimes[t]
                val rt = rtByTrip[t]
                if (rt?.canceled == true) continue
                val offsets = ArrayList<Int>(2)
                if (today[service]) offsets += 0
                if (yesterday[service] && sched.last() >= DAY) offsets += -DAY
                for (off in offsets) {
                    val withRt = rt?.let { applyRealtime(data, t, off, midnight, it) }
                    val times = withRt ?: IntArray(sched.size) { sched[it] + off }
                    perPattern[data.tripPattern[t]] += Inst(t, off, times, withRt != null)
                }
            }

            val nP = perPattern.size
            val patTrips = arrayOfNulls<IntArray>(nP)
            val patOffsets = arrayOfNulls<IntArray>(nP)
            val patTimes = arrayOfNulls<IntArray>(nP)
            val patRt = arrayOfNulls<BooleanArray>(nP)
            val stopPatternLists = Array(data.stopCount) { ArrayList<Int>(4) }
            for (p in 0 until nP) {
                val list = perPattern[p].sortedBy { it.times[0] }
                val len = data.patternStops[p].size
                patTrips[p] = IntArray(list.size) { list[it].trip }
                patOffsets[p] = IntArray(list.size) { list[it].offset }
                patRt[p] = BooleanArray(list.size) { list[it].rt }
                patTimes[p] = IntArray(list.size * len).also { flat ->
                    list.forEachIndexed { slot, inst -> System.arraycopy(inst.times, 0, flat, slot * len, len) }
                }
                if (list.isNotEmpty()) {
                    data.patternStops[p].distinct().forEach { s -> stopPatternLists[s] += p }
                }
            }

            val (footTo, footSec) = footpaths(data, walk)

            @Suppress("UNCHECKED_CAST")
            return Timetable(
                data, date, midnight, walk,
                patTrips as Array<IntArray>, patOffsets as Array<IntArray>,
                patTimes as Array<IntArray>, patRt as Array<BooleanArray>,
                Array(data.stopCount) { stopPatternLists[it].toIntArray() },
                footTo, footSec,
                realtime?.fetchedAt,
            )
        }

        /** Horaires temps réel d'une course ; null si aucune mise à jour exploitable. */
        internal fun applyRealtime(data: GtfsData, trip: Int, offset: Int, midnight: Long, rt: TripRt): IntArray? {
            val sched = data.tripTimes[trip]
            val stops = data.patternStops[data.tripPattern[trip]]
            val len = sched.size
            val known = IntArray(len) { Int.MIN_VALUE }
            var any = false
            for (u in rt.updates) {
                val stopIdx = u.stopId?.let { data.stopIndex[it] } ?: continue
                val pos = stops.indexOf(stopIdx)
                if (pos < 0) continue
                val delay = u.delaySec
                    ?: u.timeEpoch?.let { (it - (midnight + sched[pos] + offset)).toInt() }
                    ?: continue
                if (abs(delay) > MAX_DELAY) continue
                known[pos] = delay
                any = true
            }
            if (!any) return null
            var current = known.first { it != Int.MIN_VALUE }
            val out = IntArray(len)
            for (p in 0 until len) {
                if (known[p] != Int.MIN_VALUE) current = known[p]
                out[p] = sched[p] + offset + current
                if (p > 0 && out[p] < out[p - 1]) out[p] = out[p - 1]
            }
            return out
        }

        private fun footpaths(data: GtfsData, walk: WalkParams): Pair<Array<IntArray>, Array<IntArray>> {
            val n = data.stopCount
            val to = Array(n) { ArrayList<Int>() }
            val sec = Array(n) { ArrayList<Int>() }
            val order = (0 until n).sortedBy { data.stopLat[it] }
            val maxDeg = walk.transferRadiusM / 111_000.0
            for (a in order.indices) {
                val i = order[a]
                var b = a + 1
                while (b < order.size && data.stopLat[order[b]] - data.stopLat[i] <= maxDeg) {
                    val j = order[b]
                    val d = Walking.distanceM(data.stopLat[i], data.stopLon[i], data.stopLat[j], data.stopLon[j])
                    if (d <= walk.transferRadiusM) {
                        val s = walk.seconds(d)
                        to[i] += j; sec[i] += s
                        to[j] += i; sec[j] += s
                    }
                    b++
                }
            }
            return Array(n) { to[it].toIntArray() } to Array(n) { sec[it].toIntArray() }
        }
    }
}
