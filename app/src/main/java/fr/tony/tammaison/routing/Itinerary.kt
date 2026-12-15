package fr.tony.tammaison.routing

/** Heures en secondes depuis le minuit du jour de service du [Timetable]. */
sealed class Leg {
    abstract val startSec: Int
    abstract val endSec: Int
    val durationSec: Int get() = endSec - startSec
}

/** Marche. -1 pour [fromStop] = point de départ, -1 pour [toStop] = destination. */
data class WalkLeg(
    val fromStop: Int,
    val toStop: Int,
    override val startSec: Int,
    override val endSec: Int,
) : Leg()

data class RideLeg(
    val route: Int,
    val trip: Int,
    val headsign: String,
    val boardStop: Int,
    val alightStop: Int,
    override val startSec: Int,
    override val endSec: Int,
    val realtime: Boolean,
    val scheduledStartSec: Int,
    /** Nombre d'arrêts parcourus (hors arrêt de montée). */
    val stopCount: Int = 0,
) : Leg()

data class Journey(
    val legs: List<Leg>,
    val midnightEpoch: Long,
) {
    /** Heure à laquelle partir (début de la première marche, marge d'attente incluse). */
    val leaveSec: Int get() = legs.first().startSec
    val arriveSec: Int get() = legs.last().endSec
    val durationSec: Int get() = arriveSec - leaveSec
    val rides: List<RideLeg> get() = legs.filterIsInstance<RideLeg>()
    val firstRide: RideLeg? get() = legs.firstOrNull { it is RideLeg } as RideLeg?
    val transfers: Int get() = (rides.size - 1).coerceAtLeast(0)
    val isWalkOnly: Boolean get() = rides.isEmpty()
    val leaveEpoch: Long get() = midnightEpoch + leaveSec
    val arriveEpoch: Long get() = midnightEpoch + arriveSec
}
