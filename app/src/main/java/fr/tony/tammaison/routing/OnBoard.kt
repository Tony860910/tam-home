package fr.tony.tammaison.routing

import fr.tony.tammaison.data.realtime.VehicleRt
import fr.tony.tammaison.data.realtime.VehicleSnapshot
import fr.tony.tammaison.geo.Walking
import kotlin.math.abs

/** Où en est-on dans le véhicule : prochain arrêt, arrêts restants, heure de descente (temps réel). */
data class OnBoardStatus(
    val ride: RideLeg,
    val nextStop: Int,
    val stopsLeft: Int,
    val alightEtaSec: Int,
    val realtime: Boolean,
)

enum class AlightState { RIDING, ALIGHTED, MISSED_STOP }

/**
 * Suivi « à bord » : détecte la montée dans le véhicule choisi, la descente, l'arrêt dépassé.
 * Sources : position GPS du téléphone, positions des véhicules (VehiclePosition) et horaires temps réel.
 */
object OnBoard {
    const val NEAR_VEHICLE_M = 150.0
    const val NEAR_STOP_M = 120.0

    internal class TripTimes(val stops: IntArray, val times: IntArray, val realtime: Boolean)

    /** Horaires à jour de la course (temps réel appliqué), pour l'occurrence la plus proche de [nearSec]. */
    internal fun tripTimes(tt: Timetable, trip: Int, nearSec: Int): TripTimes? {
        val p = tt.data.tripPattern[trip]
        val stops = tt.patternStops(p)
        val len = stops.size
        val slots = tt.patTrips[p].indices.filter { tt.patTrips[p][it] == trip }
        val slot = slots.minByOrNull { abs(tt.patTimes[p][it * len] - nearSec) } ?: return null
        return TripTimes(stops, tt.patTimes[p].copyOfRange(slot * len, slot * len + len), tt.patRealtime[p][slot])
    }

    private fun positions(t: TripTimes, ride: RideLeg): Pair<Int, Int>? {
        val board = t.stops.indexOf(ride.boardStop)
        if (board < 0) return null
        val alight = (board + 1 until t.stops.size).firstOrNull { t.stops[it] == ride.alightStop } ?: return null
        return board to alight
    }

    /**
     * Véhicule de la course [trip] dans le flux temps réel, s'il y est : par son trip_id, sinon par le
     * numéro de véhicule que [rt] (TripUpdate) associe à la course.
     */
    fun vehicleFor(
        tt: Timetable, vehicles: VehicleSnapshot?, trip: Int,
        rt: fr.tony.tammaison.data.realtime.RealtimeSnapshot? = null,
    ): VehicleRt? {
        if (vehicles == null) return null
        vehicles.byTrip.entries.firstOrNull { tt.data.findTrip(it.key) == trip }?.let { return it.value }
        val vehicleId = rt?.trips?.entries?.firstOrNull { tt.data.findTrip(it.key) == trip }?.value?.vehicleId ?: return null
        return vehicles.byVehicle[vehicleId]
    }

    fun status(tt: Timetable, ride: RideLeg, nowSec: Int): OnBoardStatus {
        val t = tripTimes(tt, ride.trip, ride.startSec)
        val pos = t?.let { positions(it, ride) }
        if (t == null || pos == null) {
            return OnBoardStatus(ride, ride.alightStop, 1, ride.endSec, false)
        }
        val (board, alight) = pos
        // Prochain arrêt = premier arrêt après la montée pas encore desservi (20 s de tolérance).
        val next = (board + 1..alight).firstOrNull { t.times[it] >= nowSec - 20 } ?: alight
        return OnBoardStatus(ride, t.stops[next], alight - next + 1, t.times[alight], t.realtime)
    }

    /**
     * Le voyageur semble-t-il à bord du véhicule de [ride] ?
     * Oui s'il est à moins de [NEAR_VEHICLE_M] du véhicule, ou (sans position du véhicule) s'il se trouve
     * à un arrêt situé après la montée, au moment où la course y passe.
     */
    fun looksOnBoard(tt: Timetable, ride: RideLeg, lat: Double, lon: Double, nowSec: Int, vehicle: VehicleRt?): Boolean {
        if (nowSec < ride.startSec - 90) return false
        if (vehicle != null) return Walking.distanceM(lat, lon, vehicle.lat, vehicle.lon) <= NEAR_VEHICLE_M
        val t = tripTimes(tt, ride.trip, ride.startSec) ?: return false
        val (board, alight) = positions(t, ride) ?: return false
        val d = tt.data
        return (board + 1..alight).any { i ->
            val s = t.stops[i]
            Walking.distanceM(lat, lon, d.stopLat[s], d.stopLon[s]) <= NEAR_STOP_M && abs(t.times[i] - nowSec) <= 120
        }
    }

    /** Descendu ? Arrêt dépassé ? Toujours dans le véhicule ? */
    fun alightState(tt: Timetable, status: OnBoardStatus, lat: Double, lon: Double, nowSec: Int, vehicle: VehicleRt?): AlightState {
        val s = status.ride.alightStop
        val dStop = Walking.distanceM(lat, lon, tt.data.stopLat[s], tt.data.stopLon[s])
        val dVehicle = vehicle?.let { Walking.distanceM(lat, lon, it.lat, it.lon) }
        val eta = status.alightEtaSec
        if (dStop <= 200 && nowSec >= eta - 60) {
            // À l'arrêt de descente : descendu si le véhicule s'éloigne (ou, sans position, un peu après l'heure).
            if (dVehicle != null && dVehicle > 200) return AlightState.ALIGHTED
            if (dVehicle == null && nowSec >= eta + 30) return AlightState.ALIGHTED
        }
        if (nowSec > eta + 180) {
            return if (dStop <= 400) AlightState.ALIGHTED else AlightState.MISSED_STOP
        }
        return AlightState.RIDING
    }
}
