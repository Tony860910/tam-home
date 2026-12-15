package fr.tony.tammaison.data.gtfs

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.time.LocalDate

/**
 * Réseau théorique complet sous forme compacte (tableaux), indépendant d'Android.
 *
 * - Un *pattern* est une suite d'arrêts desservie par une ligne : toutes les courses
 *   d'un même pattern passent aux mêmes arrêts dans le même ordre (base de RAPTOR).
 * - Les horaires sont en secondes depuis le « minuit » du jour de service (peuvent dépasser 24 h).
 */
class GtfsData(
    val stopIds: Array<String>,
    val stopNames: Array<String>,
    val stopLat: DoubleArray,
    val stopLon: DoubleArray,
    val routeIds: Array<String>,
    val routeShortNames: Array<String>,
    val routeLongNames: Array<String>,
    val routeTypes: IntArray,
    val routeColors: Array<String>,
    val routeTextColors: Array<String>,
    val patternRoute: IntArray,
    val patternStops: Array<IntArray>,
    val tripIds: Array<String>,
    val tripPattern: IntArray,
    val tripService: IntArray,
    val tripHeadsigns: Array<String>,
    val tripTimes: Array<IntArray>,
    val serviceIds: Array<String>,
    /** Dates (yyyymmdd) triées où chaque service circule. */
    val serviceDates: Array<IntArray>,
    val importedAt: Long,
) {
    val stopCount: Int get() = stopIds.size

    private val tripIndex: HashMap<String, Int> by lazy {
        HashMap<String, Int>(tripIds.size * 2).also { m -> tripIds.forEachIndexed { i, id -> m[id] = i } }
    }

    val stopIndex: HashMap<String, Int> by lazy {
        HashMap<String, Int>(stopIds.size * 2).also { m -> stopIds.forEachIndexed { i, id -> m[id] = i } }
    }

    /** Retrouve une course à partir d'un trip_id du temps réel (« U_1583552911-14 » ou « S_2026… »). */
    fun findTrip(rtTripId: String): Int {
        tripIndex[rtTripId]?.let { return it }
        return tripIndex[normalizeTripId(rtTripId)] ?: -1
    }

    fun activeServices(date: LocalDate): BooleanArray {
        val ymd = toYmd(date)
        return BooleanArray(serviceIds.size) { serviceDates[it].binarySearch(ymd) >= 0 }
    }

    fun write(out: DataOutputStream) {
        out.writeInt(FORMAT_VERSION)
        out.writeLong(importedAt)
        writeStrings(out, stopIds); writeStrings(out, stopNames)
        writeDoubles(out, stopLat); writeDoubles(out, stopLon)
        writeStrings(out, routeIds); writeStrings(out, routeShortNames); writeStrings(out, routeLongNames)
        writeInts(out, routeTypes); writeStrings(out, routeColors); writeStrings(out, routeTextColors)
        writeInts(out, patternRoute)
        out.writeInt(patternStops.size); patternStops.forEach { writeInts(out, it) }
        writeStrings(out, tripIds); writeInts(out, tripPattern); writeInts(out, tripService)
        writeStrings(out, tripHeadsigns)
        out.writeInt(tripTimes.size); tripTimes.forEach { writeInts(out, it) }
        writeStrings(out, serviceIds)
        out.writeInt(serviceDates.size); serviceDates.forEach { writeInts(out, it) }
    }

    companion object {
        const val FORMAT_VERSION = 1

        fun toYmd(d: LocalDate): Int = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth

        /** « U_1583552911-14 » → « 1583552911 ». */
        fun normalizeTripId(id: String): String {
            val afterPrefix = if (id.length > 2 && id[1] == '_' && id[0].isLetter()) id.substring(2) else id
            val dash = afterPrefix.lastIndexOf('-')
            return if (dash > 0) afterPrefix.substring(0, dash) else afterPrefix
        }

        fun read(inp: DataInputStream): GtfsData {
            val version = inp.readInt()
            if (version != FORMAT_VERSION) throw IOException("Format GTFS local obsolète ($version)")
            val importedAt = inp.readLong()
            val stopIds = readStrings(inp); val stopNames = readStrings(inp)
            val stopLat = readDoubles(inp); val stopLon = readDoubles(inp)
            val routeIds = readStrings(inp); val routeShort = readStrings(inp); val routeLong = readStrings(inp)
            val routeTypes = readInts(inp); val routeColors = readStrings(inp); val routeTextColors = readStrings(inp)
            val patternRoute = readInts(inp)
            val patternStops = Array(inp.readInt()) { readInts(inp) }
            val tripIds = readStrings(inp); val tripPattern = readInts(inp); val tripService = readInts(inp)
            val tripHeadsigns = readStrings(inp)
            val tripTimes = Array(inp.readInt()) { readInts(inp) }
            val serviceIds = readStrings(inp)
            val serviceDates = Array(inp.readInt()) { readInts(inp) }
            return GtfsData(
                stopIds, stopNames, stopLat, stopLon,
                routeIds, routeShort, routeLong, routeTypes, routeColors, routeTextColors,
                patternRoute, patternStops,
                tripIds, tripPattern, tripService, tripHeadsigns, tripTimes,
                serviceIds, serviceDates, importedAt,
            )
        }

        private fun writeStrings(out: DataOutputStream, a: Array<String>) {
            out.writeInt(a.size); a.forEach { out.writeUTF(it) }
        }
        private fun writeInts(out: DataOutputStream, a: IntArray) {
            out.writeInt(a.size); a.forEach { out.writeInt(it) }
        }
        private fun writeDoubles(out: DataOutputStream, a: DoubleArray) {
            out.writeInt(a.size); a.forEach { out.writeDouble(it) }
        }
        private fun readStrings(inp: DataInputStream) = Array(inp.readInt()) { inp.readUTF() }
        private fun readInts(inp: DataInputStream) = IntArray(inp.readInt()) { inp.readInt() }
        private fun readDoubles(inp: DataInputStream) = DoubleArray(inp.readInt()) { inp.readDouble() }
    }
}
