package fr.tony.tammaison.data.realtime

import com.google.transit.realtime.GtfsRealtime

/** Mise à jour d'un passage à un arrêt (GTFS-RT StopTimeUpdate). */
class StopRt(
    val stopSequence: Int,
    val stopId: String?,
    val delaySec: Int?,
    val timeEpoch: Long?,
    val skipped: Boolean,
)

/** [vehicleId] : numéro du véhicule qui assure la course, s'il est publié (sert à retrouver sa position). */
class TripRt(val canceled: Boolean, val updates: List<StopRt>, val vehicleId: String? = null)

class RealtimeSnapshot(
    val fetchedAt: Long,
    val headerTimestamp: Long,
    /** Clé : trip_id tel que publié dans le flux (« U_1583552911-14 », « S_2026… »). */
    val trips: Map<String, TripRt>,
    /**
     * Jusqu'ici le snapshot reste exploitable en fallback : l'heure récupérée la plus lointaine du flux
     * (max des heures absolues), ou [fetchedAt] + 1 h si le flux n'en contient aucune.
     */
    val validUntil: Long,
)

/** Position d'un véhicule (GTFS-RT VehiclePosition). */
class VehicleRt(val lat: Double, val lon: Double, val stopId: String?, val timestamp: Long)

class VehicleSnapshot(
    val fetchedAt: Long,
    /** Clé : trip_id tel que publié dans le flux. */
    val byTrip: Map<String, VehicleRt>,
    /** Clé : numéro du véhicule (même véhicule publié sous un autre trip_id, ou course ajoutée). */
    val byVehicle: Map<String, VehicleRt> = emptyMap(),
)

/** Perturbation publiée par la TaM (GTFS-RT Alert). */
class TransitAlert(
    val id: String,
    val header: String,
    val description: String,
    /** route_id tels que publiés dans le flux. */
    val routeIds: Set<String>,
    /** Périodes d'activité (secondes epoch, bornes 0 = ouvertes) ; vide = toujours active. */
    val periods: List<Pair<Long, Long>>,
) {
    fun activeAt(now: Long): Boolean =
        periods.isEmpty() || periods.any { (a, b) -> (a == 0L || now >= a) && (b == 0L || now <= b) }
}

class AlertSnapshot(val fetchedAt: Long, val alerts: List<TransitAlert>)

/** Perturbation prête à afficher : lignes concernées (numéros) et texte. */
data class Disruption(val id: String, val lines: List<String>, val title: String, val text: String)

object AlertMatch {
    private val PREFIX = Regex("^[A-Z]_")
    private val SUFFIX = Regex("-\\d+$")

    /** « U_4-14 » → « 4 » : même normalisation que pour les trip_id du temps réel. */
    fun normalizeRouteId(id: String): String = id.replace(PREFIX, "").replace(SUFFIX, "")

    /** Perturbations actives à [now], avec les numéros de ligne GTFS concernés (celles sans ligne connue sont ignorées). */
    fun disruptions(data: fr.tony.tammaison.data.gtfs.GtfsData, snap: AlertSnapshot?, now: Long): List<Disruption> {
        if (snap == null) return emptyList()
        val byId = HashMap<String, Int>()
        data.routeIds.forEachIndexed { i, r -> byId[r] = i }
        return snap.alerts.filter { it.activeAt(now) }.mapNotNull { a ->
            val lines = a.routeIds.mapNotNull { r -> (byId[r] ?: byId[normalizeRouteId(r)])?.let { data.routeShortNames[it] } }
                .distinct().sortedWith(compareBy({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
            if (lines.isEmpty() || a.header.isBlank() && a.description.isBlank()) null
            else Disruption(a.id, lines, a.header.ifBlank { "Perturbation" }, a.description)
        }
    }
}

object RealtimeParser {
    private fun GtfsRealtime.TranslatedString.text(): String {
        if (translationCount == 0) return ""
        return (translationList.firstOrNull { it.language.startsWith("fr") } ?: translationList.first()).text.trim()
    }

    fun parseAlerts(bytes: ByteArray, fetchedAt: Long): AlertSnapshot {
        val feed = GtfsRealtime.FeedMessage.parseFrom(bytes)
        val out = ArrayList<TransitAlert>()
        for (e in feed.entityList) {
            if (!e.hasAlert() || e.isDeleted) continue
            val a = e.alert
            out += TransitAlert(
                id = e.id,
                header = if (a.hasHeaderText()) a.headerText.text() else "",
                description = if (a.hasDescriptionText()) a.descriptionText.text() else "",
                routeIds = a.informedEntityList.filter { it.hasRouteId() }.map { it.routeId }.toSet(),
                periods = a.activePeriodList.map { (if (it.hasStart()) it.start else 0L) to (if (it.hasEnd()) it.end else 0L) },
            )
        }
        return AlertSnapshot(fetchedAt, out)
    }

    fun parseVehicles(bytes: ByteArray, fetchedAt: Long): VehicleSnapshot {
        val feed = GtfsRealtime.FeedMessage.parseFrom(bytes)
        val out = HashMap<String, VehicleRt>()
        val byVehicle = HashMap<String, VehicleRt>()
        for (e in feed.entityList) {
            if (!e.hasVehicle()) continue
            val v = e.vehicle
            if (!v.hasPosition()) continue
            val rt = VehicleRt(
                v.position.latitude.toDouble(), v.position.longitude.toDouble(),
                if (v.hasStopId()) v.stopId else null,
                if (v.hasTimestamp()) v.timestamp else 0L,
            )
            if (v.hasTrip() && v.trip.hasTripId()) out[v.trip.tripId] = rt
            if (v.hasVehicle() && v.vehicle.hasId() && v.vehicle.id.isNotBlank()) byVehicle[v.vehicle.id] = rt
        }
        return VehicleSnapshot(fetchedAt, out, byVehicle)
    }

    fun parse(bytes: ByteArray, fetchedAt: Long): RealtimeSnapshot {
        val feed = GtfsRealtime.FeedMessage.parseFrom(bytes)
        val trips = HashMap<String, TripRt>()
        var furthest = 0L
        for (e in feed.entityList) {
            if (!e.hasTripUpdate()) continue
            val tu = e.tripUpdate
            val td = tu.trip
            if (!td.hasTripId()) continue
            val canceled = td.hasScheduleRelationship() &&
                td.scheduleRelationship == GtfsRealtime.TripDescriptor.ScheduleRelationship.CANCELED
            val updates = tu.stopTimeUpdateList.map { u ->
                val ev = when {
                    u.hasDeparture() && (u.departure.hasDelay() || u.departure.hasTime()) -> u.departure
                    u.hasArrival() -> u.arrival
                    else -> null
                }
                StopRt(
                    stopSequence = if (u.hasStopSequence()) u.stopSequence else -1,
                    stopId = if (u.hasStopId()) u.stopId else null,
                    delaySec = if (ev != null && ev.hasDelay()) ev.delay else null,
                    timeEpoch = if (ev != null && ev.hasTime()) ev.time else null,
                    skipped = u.hasScheduleRelationship() &&
                        u.scheduleRelationship == GtfsRealtime.TripUpdate.StopTimeUpdate.ScheduleRelationship.SKIPPED,
                )
            }
            updates.forEach { u -> u.timeEpoch?.let { if (it > furthest) furthest = it } }
            val vehicleId = if (tu.hasVehicle() && tu.vehicle.hasId()) tu.vehicle.id.takeIf { it.isNotBlank() } else null
            trips[td.tripId] = TripRt(canceled, updates, vehicleId)
        }
        val validUntil = if (furthest > 0) furthest else fetchedAt + 3600
        return RealtimeSnapshot(
            fetchedAt,
            if (feed.header.hasTimestamp()) feed.header.timestamp else 0L,
            trips,
            validUntil,
        )
    }
}
