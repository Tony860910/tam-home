package fr.tony.tammaison.routing

import kotlin.math.ceil
import kotlin.math.max

/** Textes affichés dans l'appli et les notifications. */
object JourneyText {

    fun routeLabel(tt: Timetable, route: Int): String {
        val name = tt.data.routeShortNames[route]
        return when (tt.data.routeTypes[route]) {
            0 -> "Tram $name"
            3 -> "Bus $name"
            else -> "Ligne $name"
        }
    }

    fun hhmm(sec: Int): String {
        val s = ((sec % 86_400) + 86_400) % 86_400
        return "%02d:%02d".format(s / 3600, (s % 3600) / 60)
    }

    fun minutes(sec: Int): Int = max(0, ceil(sec / 60.0).toInt())

    private fun stopName(tt: Timetable, stop: Int, fallback: String) =
        if (stop < 0) fallback else tt.data.stopNames[stop]

    /** « Pars maintenant » / « Pars dans 4 min » / « Rentre à pied ». */
    fun headline(j: Journey, nowSec: Int): String {
        val dt = j.leaveSec - nowSec
        if (j.isWalkOnly) return "À pied : ${minutes(j.arriveSec - j.leaveSec)} min, arrivée ${hhmm(j.arriveSec)}"
        return when {
            dt <= 30 -> "Pars maintenant"
            else -> "Pars dans ${minutes(dt)} min (à ${hhmm(j.leaveSec)})"
        }
    }

    /** Phrase principale : « Tram 1 vers Mosson à Comédie à 11:07 (dans 9 min, temps réel) · 6 min à pied ». */
    fun summary(tt: Timetable, j: Journey, nowSec: Int): String {
        val ride = j.firstRide ?: return "Trajet à pied jusqu'à destination"
        val firstWalk = (j.legs.first() as? WalkLeg)?.durationSec ?: 0
        val source = if (ride.realtime) "temps réel" else "horaire théorique"
        val delay = (ride.startSec - ride.scheduledStartSec) / 60
        val delayText = when {
            !ride.realtime || delay == 0 -> ""
            delay > 0 -> ", +$delay min"
            else -> ", $delay min"
        }
        return "${routeLabel(tt, ride.route)} vers ${ride.headsign} à ${stopName(tt, ride.boardStop, "")} " +
            "à ${hhmm(ride.startSec)} (dans ${minutes(ride.startSec - nowSec)} min, $source$delayText) · " +
            "${minutes(firstWalk)} min à pied · arrivée ${hhmm(j.arriveSec)}"
    }

    /** Une ligne par option alternative : « Tram 3 13:05 → arrivée 13:31 » / « À pied 24 min → 13:20 ». */
    fun oneLine(tt: Timetable, j: Journey): String {
        if (j.isWalkOnly) return "Autre option : à pied ${minutes(j.durationSec)} min, arrivée ${hhmm(j.arriveSec)}"
        val lines = j.rides.joinToString(" + ") { routeLabel(tt, it.route) }
        return "Autre option : $lines, départ ${hhmm(j.leaveSec)}, arrivée ${hhmm(j.arriveSec)}"
    }

    fun steps(tt: Timetable, j: Journey, destination: String): List<String> = j.legs.mapNotNull { leg ->
        when (leg) {
            is WalkLeg -> if (leg.durationSec < 30) null else
                "🚶 ${hhmm(leg.startSec)} · ${minutes(leg.durationSec)} min à pied jusqu'à " +
                    stopName(tt, leg.toStop, destination)
            is RideLeg -> {
                val rt = if (leg.realtime) "temps réel" else "théorique"
                val icon = if (tt.data.routeTypes[leg.route] == 0) "🚊" else "🚌"
                "$icon ${hhmm(leg.startSec)} · ${routeLabel(tt, leg.route)} vers ${leg.headsign} " +
                    "de ${tt.data.stopNames[leg.boardStop]} à ${tt.data.stopNames[leg.alightStop]} " +
                    "(arrivée ${hhmm(leg.endSec)}, $rt)"
            }
        }
    }
}
