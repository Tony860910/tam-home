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

class TripRt(val canceled: Boolean, val updates: List<StopRt>)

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
)

object RealtimeParser {
    fun parseVehicles(bytes: ByteArray, fetchedAt: Long): VehicleSnapshot {
        val feed = GtfsRealtime.FeedMessage.parseFrom(bytes)
        val out = HashMap<String, VehicleRt>()
        for (e in feed.entityList) {
            if (!e.hasVehicle()) continue
            val v = e.vehicle
            if (!v.hasTrip() || !v.trip.hasTripId() || !v.hasPosition()) continue
            out[v.trip.tripId] = VehicleRt(
                v.position.latitude.toDouble(), v.position.longitude.toDouble(),
                if (v.hasStopId()) v.stopId else null,
                if (v.hasTimestamp()) v.timestamp else 0L,
            )
        }
        return VehicleSnapshot(fetchedAt, out)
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
            trips[td.tripId] = TripRt(canceled, updates)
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
