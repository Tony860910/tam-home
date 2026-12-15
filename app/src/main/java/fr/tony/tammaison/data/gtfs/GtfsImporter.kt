package fr.tony.tammaison.data.gtfs

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile

/** Convertit un GTFS.zip en [GtfsData]. Lit stop_times.txt (≈45 Mo) en flux, sans objets par ligne. */
object GtfsImporter {

    fun import(zipFile: File, importedAt: Long = System.currentTimeMillis()): GtfsData = ZipFile(zipFile).use { zip ->
        // --- Arrêts -------------------------------------------------------------------------
        val stopIds = ArrayList<String>(); val stopNames = ArrayList<String>()
        val stopLat = ArrayList<Double>(); val stopLon = ArrayList<Double>()
        val stopIndex = HashMap<String, Int>()
        forEachRow(zip, "stops.txt") { r ->
            val lt = r["location_type"]
            if (lt.isNotEmpty() && lt != "0") return@forEachRow
            val lat = r["stop_lat"].toDoubleOrNull() ?: return@forEachRow
            val lon = r["stop_lon"].toDoubleOrNull() ?: return@forEachRow
            stopIndex[r["stop_id"]] = stopIds.size
            stopIds += r["stop_id"]; stopNames += r["stop_name"]; stopLat += lat; stopLon += lon
        }

        // --- Lignes -------------------------------------------------------------------------
        val routeIds = ArrayList<String>(); val routeShort = ArrayList<String>(); val routeLong = ArrayList<String>()
        val routeTypes = IntList(); val routeColors = ArrayList<String>(); val routeTextColors = ArrayList<String>()
        val routeIndex = HashMap<String, Int>()
        forEachRow(zip, "routes.txt") { r ->
            routeIndex[r["route_id"]] = routeIds.size
            routeIds += r["route_id"]; routeShort += r["route_short_name"]; routeLong += r["route_long_name"]
            routeTypes.add(r["route_type"].toIntOrNull() ?: 3)
            routeColors += r["route_color"].ifEmpty { "777777" }
            routeTextColors += r["route_text_color"].ifEmpty { "FFFFFF" }
        }

        // --- Courses ------------------------------------------------------------------------
        val tripIds = ArrayList<String>(); val tripRoute = IntList(); val tripServiceRaw = IntList()
        val tripHeadsigns = ArrayList<String>()
        val tripIndex = HashMap<String, Int>()
        val serviceIndex = LinkedHashMap<String, Int>()
        forEachRow(zip, "trips.txt") { r ->
            val route = routeIndex[r["route_id"]] ?: return@forEachRow
            val service = serviceIndex.getOrPut(r["service_id"]) { serviceIndex.size }
            tripIndex[r["trip_id"]] = tripIds.size
            tripIds += r["trip_id"]; tripRoute.add(route); tripServiceRaw.add(service)
            tripHeadsigns += r["trip_headsign"]
        }

        // --- Calendrier ---------------------------------------------------------------------
        val dates = Array(serviceIndex.size) { HashSet<Int>() }
        val ymd = DateTimeFormatter.BASIC_ISO_DATE
        forEachRow(zip, "calendar.txt", required = false) { r ->
            val s = serviceIndex[r["service_id"]] ?: return@forEachRow
            val days = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday").map { r[it] == "1" }
            var d = LocalDate.parse(r["start_date"], ymd)
            val end = LocalDate.parse(r["end_date"], ymd)
            while (!d.isAfter(end)) {
                if (days[d.dayOfWeek.value - 1]) dates[s].add(GtfsData.toYmd(d))
                d = d.plusDays(1)
            }
        }
        forEachRow(zip, "calendar_dates.txt", required = false) { r ->
            val s = serviceIndex[r["service_id"]] ?: return@forEachRow
            val date = r["date"].toIntOrNull() ?: return@forEachRow
            when (r["exception_type"]) {
                "1" -> dates[s].add(date)
                "2" -> dates[s].remove(date)
            }
        }

        // --- Horaires (flux) ----------------------------------------------------------------
        // Clé triable : trip (21 bits) | stop_sequence (12 bits) | n° de ligne (30 bits)
        val keys = LongList(1 shl 20); val rowStop = IntList(1 shl 20); val rowTime = IntList(1 shl 20)
        forEachRow(zip, "stop_times.txt") { r ->
            val trip = tripIndex[r["trip_id"]] ?: return@forEachRow
            val stop = stopIndex[r["stop_id"]] ?: return@forEachRow
            val seq = r["stop_sequence"].toIntOrNull() ?: return@forEachRow
            var t = parseTime(r["departure_time"])
            if (t < 0) t = parseTime(r["arrival_time"])
            if (t < 0) return@forEachRow
            require(trip < (1 shl 21) && seq < (1 shl 12)) { "GTFS trop gros pour l'index compact" }
            val row = rowStop.size
            keys.add((trip.toLong() shl 42) or (seq.toLong() shl 30) or row.toLong())
            rowStop.add(stop); rowTime.add(t)
        }
        val sorted = keys.toArray().also { it.sort() }

        // --- Patterns -----------------------------------------------------------------------
        val patternIndex = HashMap<String, Int>()
        val patternRoute = IntList(); val patternStops = ArrayList<IntArray>()
        val outTripIds = ArrayList<String>(); val outPattern = IntList(); val outService = IntList()
        val outHeadsigns = ArrayList<String>(); val outTimes = ArrayList<IntArray>()
        var i = 0
        while (i < sorted.size) {
            val trip = (sorted[i] ushr 42).toInt()
            var j = i
            while (j < sorted.size && (sorted[j] ushr 42).toInt() == trip) j++
            val len = j - i
            if (len >= 2) {
                val stops = IntArray(len); val times = IntArray(len)
                for (q in 0 until len) {
                    val row = (sorted[i + q] and 0x3FFFFFFFL).toInt()
                    stops[q] = rowStop[row]; times[q] = rowTime[row]
                }
                for (q in 1 until len) if (times[q] < times[q - 1]) times[q] = times[q - 1]
                val route = tripRoute[trip]
                val key = buildString { append(route); append('|'); stops.forEach { append(it); append(',') } }
                val pattern = patternIndex.getOrPut(key) {
                    patternRoute.add(route); patternStops += stops; patternStops.size - 1
                }
                outTripIds += tripIds[trip]; outPattern.add(pattern); outService.add(tripServiceRaw[trip])
                outHeadsigns += tripHeadsigns[trip]; outTimes += times
            }
            i = j
        }

        GtfsData(
            stopIds = stopIds.toTypedArray(), stopNames = stopNames.toTypedArray(),
            stopLat = stopLat.toDoubleArray(), stopLon = stopLon.toDoubleArray(),
            routeIds = routeIds.toTypedArray(), routeShortNames = routeShort.toTypedArray(),
            routeLongNames = routeLong.toTypedArray(), routeTypes = routeTypes.toArray(),
            routeColors = routeColors.toTypedArray(), routeTextColors = routeTextColors.toTypedArray(),
            patternRoute = patternRoute.toArray(), patternStops = patternStops.toTypedArray(),
            tripIds = outTripIds.toTypedArray(), tripPattern = outPattern.toArray(),
            tripService = outService.toArray(), tripHeadsigns = outHeadsigns.toTypedArray(),
            tripTimes = outTimes.toTypedArray(),
            serviceIds = serviceIndex.keys.toTypedArray(),
            serviceDates = Array(dates.size) { dates[it].toIntArray().also { a -> a.sort() } },
            importedAt = importedAt,
        )
    }

    /** « 25:03:00 » → 90180 ; -1 si vide ou invalide. */
    internal fun parseTime(s: String): Int {
        if (s.isEmpty()) return -1
        val p1 = s.indexOf(':'); val p2 = s.indexOf(':', p1 + 1)
        if (p1 < 0 || p2 < 0) return -1
        return try {
            s.substring(0, p1).trim().toInt() * 3600 + s.substring(p1 + 1, p2).toInt() * 60 + s.substring(p2 + 1).trim().toInt()
        } catch (e: NumberFormatException) {
            -1
        }
    }

    internal class Row(private val header: Map<String, Int>, private val cols: List<String>) {
        operator fun get(name: String): String = header[name]?.let { cols.getOrNull(it) } ?: ""
    }

    private inline fun forEachRow(zip: ZipFile, name: String, required: Boolean = true, block: (Row) -> Unit) {
        val entry = zip.getEntry(name) ?: if (required) error("$name absent du GTFS") else return
        BufferedReader(InputStreamReader(zip.getInputStream(entry), Charsets.UTF_8), 1 shl 16).use { br ->
            val headerLine = br.readLine()?.removePrefix("﻿") ?: return
            val headerCols = ArrayList<String>(); parseCsvLine(headerLine, headerCols)
            val header = headerCols.withIndex().associate { it.value.trim() to it.index }
            val cols = ArrayList<String>(16)
            val row = Row(header, cols)
            while (true) {
                val line = br.readLine() ?: break
                if (line.isBlank()) continue
                parseCsvLine(line, cols)
                block(row)
            }
        }
    }

    internal fun parseCsvLine(line: String, out: ArrayList<String>) {
        out.clear()
        if (line.indexOf('"') < 0) { // chemin rapide
            var start = 0
            while (true) {
                val comma = line.indexOf(',', start)
                if (comma < 0) { out.add(line.substring(start)); return }
                out.add(line.substring(start, comma)); start = comma + 1
            }
        }
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') { sb.append('"'); i++ } else inQuotes = false
                } else sb.append(c)
            } else when (c) {
                '"' -> inQuotes = true
                ',' -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString())
    }
}

internal class IntList(capacity: Int = 16) {
    private var a = IntArray(capacity)
    var size = 0; private set
    fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    operator fun get(i: Int) = a[i]
    fun toArray(): IntArray = a.copyOf(size)
}

internal class LongList(capacity: Int = 16) {
    private var a = LongArray(capacity)
    var size = 0; private set
    fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    fun toArray(): LongArray = a.copyOf(size)
}
