package fr.tony.tammaison.routing

import fr.tony.tammaison.routing.JourneyText.hhmm
import fr.tony.tammaison.routing.JourneyText.minutes
import fr.tony.tammaison.routing.JourneyText.routeLabel

/** Une étape de la frise : marche, véhicule ou arrivée. */
data class TimelineItem(
    val time: String,
    val kind: Kind,
    val title: String,
    val subtitle: String? = null,
    val line: String? = null,
    val lineColor: String = "777777",
    val lineTextColor: String = "FFFFFF",
    val realtime: Boolean = false,
) {
    enum class Kind { WALK, WAIT, RIDE, END }
}

/** Tout ce qu'affichent l'écran et la notification pour un trajet. */
data class JourneyView(
    /** « Pars dans » / « Pars » / « À pied ». */
    val bigLabel: String,
    /** « 3 min » / « maintenant ». */
    val big: String,
    /** « Tu pars à 12:59, tu arrives chez toi pour 13:09. » */
    val sentence: String,
    val timeline: List<TimelineItem>,
    /** « Si tu le rates : tram 1 à 13:08 → tu seras chez toi pour 13:15 » */
    val fallback: String?,
    /** « Option à pied : 10 min, tu arrives chez toi pour 13:00 » quand la marche est plus rapide. */
    val walkOption: String? = null,
    val notifTitle: String,
    val notifText: String,
    /** Course du premier véhicule (identifie le départ choisi), -1 si à pied. */
    val trip: Int = -1,
    /** Arrêt de montée du premier tram/bus et heure de passage prévue (pour la carte d'approche). */
    val boardStop: Int = -1,
    val boardSec: Int = 0,
    /** « 15:07 » */
    val leaveAt: String = "",
    /** « dans 5 min » / « maintenant » */
    val leaveIn: String = "",
    /** « 15:58 » */
    val arriveAt: String = "",
    /** Pastilles des lignes, dans l'ordre (éléments RIDE de la frise). */
    val badges: List<TimelineItem> = emptyList(),
    /** Arrive après l'heure demandée (mode « arriver avant »). */
    val late: Boolean = false,
    /** Où marcher maintenant (pour l'itinéraire piéton Google Maps), ou null s'il n'y a pas de marche. */
    val walkTo: WalkTarget? = null,
    /** Départ choisi et déjà en route vers l'arrêt : plus de « Pars dans », on suit la marche. */
    val enRoute: Boolean = false,
)

/** Point à rejoindre à pied. lat/lon null = la destination du trajet. */
data class WalkTarget(val lat: Double?, val lon: Double?, val name: String)

/** [now] = alerte « pars maintenant » (réglages de son dédiés). */
data class Alert(val title: String, val text: String, val now: Boolean = false)

object JourneyViews {

    /** « chez toi », « à Travail » (nom court d'un favori) ou « à destination » (adresse longue). */
    private fun place(home: Boolean, destLabel: String = "") = when {
        home -> "chez toi"
        destLabel.isNotBlank() && destLabel.length <= 24 -> "à $destLabel"
        else -> "à destination"
    }

    private fun duration(sec: Int): String {
        val m = minutes(sec)
        return if (m < 60) "$m min" else "${m / 60} h %02d".format(m % 60)
    }

    /** « Tram 1 13:02 Gare Saint-Roch » */
    fun rideShort(tt: Timetable, r: RideLeg) =
        "${routeLabel(tt, r.route)} ${hhmm(r.startSec)} ${tt.data.stopNames[r.boardStop]}"

    private fun firstWalkSec(j: Journey) = (j.legs.first() as? WalkLeg)?.takeIf { it.fromStop == -1 }?.durationSec ?: 0

    fun build(
        tt: Timetable, j: Journey, nowSec: Int, home: Boolean, destLabel: String, fallback: Journey?,
        walkAlt: Journey? = null, arriveBy: Boolean = false, deadlineSec: Int? = null,
    ): JourneyView = buildBase(tt, j, nowSec, home, destLabel, fallback, walkAlt, arriveBy).let { v ->
        val dt = j.leaveSec - nowSec
        v.copy(
            trip = j.firstRide?.trip ?: -1,
            boardStop = j.firstRide?.boardStop ?: -1,
            boardSec = j.firstRide?.startSec ?: 0,
            leaveAt = hhmm(j.leaveSec),
            leaveIn = if (dt <= 30) "maintenant" else "dans ${duration(dt)}",
            arriveAt = hhmm(j.arriveSec),
            badges = v.timeline.filter { it.kind == TimelineItem.Kind.RIDE },
            late = deadlineSec != null && j.arriveSec > deadlineSec,
            walkTo = j.legs.firstOrNull { it is WalkLeg && (it.durationSec >= 30 || j.isWalkOnly) }?.let { leg ->
                val w = leg as WalkLeg
                if (w.toStop >= 0) WalkTarget(tt.data.stopLat[w.toStop], tt.data.stopLon[w.toStop], tt.data.stopNames[w.toStop])
                else WalkTarget(null, null, if (home) "chez toi" else destLabel)
            },
        )
    }

    private fun buildBase(
        tt: Timetable, j: Journey, nowSec: Int, home: Boolean, destLabel: String, fallback: Journey?,
        walkAlt: Journey?, arriveBy: Boolean,
    ): JourneyView {
        val dt = j.leaveSec - nowSec
        val where = place(home, destLabel)

        if (j.isWalkOnly) {
            return JourneyView(
                bigLabel = "À pied",
                big = duration(j.durationSec),
                sentence = if (dt <= 30) "Tu pars maintenant, tu arrives $where pour ${hhmm(j.arriveSec)}."
                else "Tu pars à ${hhmm(j.leaveSec)}, tu arrives $where pour ${hhmm(j.arriveSec)}.",
                timeline = listOf(
                    TimelineItem(hhmm(j.leaveSec), TimelineItem.Kind.WALK, "${duration(j.durationSec)} à pied"),
                    TimelineItem(hhmm(j.arriveSec), TimelineItem.Kind.END, if (home) "Chez toi" else destLabel),
                ),
                fallback = null,
                notifTitle = "À pied · ${if (home) "chez toi" else "arrivée"} à ${hhmm(j.arriveSec)}",
                notifText = "${duration(j.durationSec)} à pied, pas besoin du tram",
            )
        }

        val now = dt <= 30
        val timeline = ArrayList<TimelineItem>()
        var previousEnd: Int? = null
        var seenRide = false
        for (leg in j.legs) when (leg) {
            is WalkLeg -> {
                val names = tt.data.stopNames
                // Deux quais d'un même arrêt (même nom) : « Change de quai » plutôt que « à pied jusqu'à Pinville ».
                val sameStop = leg.fromStop >= 0 && leg.toStop >= 0 && names[leg.fromStop] == names[leg.toStop]
                if (leg.durationSec >= 30 || sameStop) timeline += if (sameStop) TimelineItem(
                    hhmm(leg.startSec), TimelineItem.Kind.WALK,
                    "Change de quai (${duration(leg.durationSec)})",
                    "à ${names[leg.toStop]}",
                ) else TimelineItem(
                    hhmm(leg.startSec), TimelineItem.Kind.WALK,
                    "${duration(leg.durationSec)} à pied",
                    if (leg.toStop >= 0) "jusqu'à ${names[leg.toStop]}" else null,
                )
                previousEnd = leg.endSec
            }
            is RideLeg -> {
                // Correspondance : temps d'attente entre l'arrivée à l'arrêt et le départ du véhicule suivant.
                val arrivedAt = previousEnd
                if (seenRide && arrivedAt != null) {
                    val wait = leg.startSec - arrivedAt
                    timeline += TimelineItem(
                        hhmm(arrivedAt), TimelineItem.Kind.WAIT,
                        if (wait < 60) "Correspondance immédiate" else "${duration(wait)} d'attente",
                        "correspondance à ${tt.data.stopNames[leg.boardStop]}",
                    )
                }
                seenRide = true
                previousEnd = leg.endSec
                val n = leg.stopCount
                timeline += TimelineItem(
                    hhmm(leg.startSec), TimelineItem.Kind.RIDE,
                    "Vers ${leg.headsign}",
                    "Monte à ${tt.data.stopNames[leg.boardStop]} · ${if (n <= 1) "1 arrêt" else "$n arrêts"}\n" +
                        "Descends à ${tt.data.stopNames[leg.alightStop]}",
                    line = tt.data.routeShortNames[leg.route],
                    lineColor = tt.data.routeColors[leg.route],
                    lineTextColor = tt.data.routeTextColors[leg.route],
                    realtime = leg.realtime,
                )
            }
        }
        timeline += TimelineItem(hhmm(j.arriveSec), TimelineItem.Kind.END, if (home) "Chez toi" else destLabel)

        val walk = firstWalkSec(j)
        val rides = j.rides.joinToString(" → ") { "${routeLabel(tt, it.route)} ${hhmm(it.startSec)} ${tt.data.stopNames[it.boardStop]}" }
        val notifText = buildString {
            if (walk >= 30) append("${duration(walk)} à pied → ")
            append(rides)
            append(if (home) " → chez toi ${hhmm(j.arriveSec)}" else " → arrivée ${hhmm(j.arriveSec)}")
        }

        return JourneyView(
            bigLabel = if (now) "Pars" else "Pars dans",
            big = if (now) "maintenant" else duration(dt),
            sentence = if (now) "Tu pars maintenant, tu arrives $where pour ${hhmm(j.arriveSec)}."
            else "Tu pars à ${hhmm(j.leaveSec)}, tu arrives $where pour ${hhmm(j.arriveSec)}.",
            timeline = timeline,
            fallback = fallback?.firstRide?.let { r ->
                "Si tu le rates : ${routeLabel(tt, r.route).replaceFirstChar { it.lowercase() }} à ${hhmm(r.startSec)} " +
                    "→ tu seras $where pour ${hhmm(fallback.arriveSec)}"
            },
            walkOption = walkAlt?.let { w ->
                when {
                    arriveBy && w.leaveSec > j.leaveSec + 60 ->
                        "Option à pied : ${duration(w.durationSec)}, tu peux partir à ${hhmm(w.leaveSec)}"
                    !arriveBy && w.arriveSec < j.arriveSec ->
                        "Option à pied : ${duration(w.durationSec)}, tu arrives $where pour ${hhmm(w.arriveSec)}"
                    else -> null
                }
            },
            notifTitle = if (now) "Pars maintenant" else "Pars dans ${duration(dt)} · ${hhmm(j.leaveSec)}",
            notifText = notifText,
        )
    }

    /**
     * En route vers l'arrêt du départ choisi : temps avant le passage du véhicule et marge restante.
     * [walkSec] = marche restante depuis la position actuelle jusqu'à l'arrêt.
     */
    fun enRoute(tt: Timetable, j: Journey, nowSec: Int, walkSec: Int, home: Boolean, destLabel: String, base: JourneyView): JourneyView {
        val r = j.firstRide ?: return base
        val stop = tt.data.stopNames[r.boardStop]
        val line = routeLabel(tt, r.route)
        val lineLow = line.replaceFirstChar { it.lowercase() }
        val until = r.startSec - nowSec
        val slack = until - walkSec
        val atStop = walkSec < 45
        val sentence = when {
            atStop -> "Tu es à l'arrêt $stop. Le $lineLow passe à ${hhmm(r.startSec)}."
            slack >= 60 -> "En route vers $stop : encore ${duration(walkSec)} à pied, tu auras ${duration(slack)} d'avance."
            slack >= 0 -> "En route vers $stop : encore ${duration(walkSec)} à pied, tu arrives juste à temps."
            else -> "Presse le pas : encore ${duration(walkSec)} à pied jusqu'à $stop, le $lineLow passe ${if (until <= 30) "maintenant" else "dans ${duration(until)}"}."
        }
        val soon = until <= 30
        return base.copy(
            bigLabel = if (soon) line else "$line dans",
            big = if (soon) "maintenant" else duration(until),
            sentence = sentence,
            notifTitle = if (soon) "En route · $line maintenant" else "En route · $line dans ${duration(until)}",
            notifText = (if (atStop) "À l'arrêt $stop" else "Encore ${duration(walkSec)} à pied jusqu'à $stop") +
                " · ${if (home) "chez toi" else "arrivée"} ${hhmm(j.arriveSec)}",
            enRoute = true,
        )
    }

    fun leaveNow(tt: Timetable, j: Journey): Alert {
        val r = j.firstRide!!
        val walk = firstWalkSec(j)
        return Alert("Pars maintenant", rideShort(tt, r) + if (walk >= 30) ", ${duration(walk)} à pied" else "", now = true)
    }

    fun leaveSoon(view: JourneyView) = Alert(view.notifTitle, view.notifText)

    fun changed(tt: Timetable, j: Journey, previousLeaveSec: Int): Alert {
        val r = j.firstRide!!
        val diff = minutes(kotlin.math.abs(j.leaveSec - previousLeaveSec))
        val late = j.leaveSec > previousLeaveSec
        return Alert(
            "${routeLabel(tt, r.route)} en ${if (late) "retard" else "avance"} : pars à ${hhmm(j.leaveSec)}",
            "$diff min de ${if (late) "plus" else "moins"} · ${rideShort(tt, r)}",
        )
    }
}

/** Écran et notification quand on est dans le tram ou le bus. */
data class OnBoardView(
    /** « 6 min » */
    val big: String,
    /** « Tu es dans le tram 1 vers Mosson. » */
    val sentence: String,
    /** « Prochain arrêt : Antigone » */
    val nextStop: String,
    /** « Descends à Comédie (3 arrêts) » */
    val alight: String,
    /** « Arrivée chez toi vers 15:52 » */
    val arrival: String,
    val badge: TimelineItem,
    /** Reste du trajet, à partir de ce véhicule. */
    val timeline: List<TimelineItem>,
    val notifTitle: String,
    val notifText: String,
)

object OnBoardViews {
    fun build(tt: Timetable, remaining: Journey, status: OnBoardStatus, nowSec: Int, home: Boolean, destLabel: String): OnBoardView {
        val r = status.ride
        val names = tt.data.stopNames
        val label = JourneyText.routeLabel(tt, r.route)
        val delay = status.alightEtaSec - r.endSec
        val arriveSec = remaining.arriveSec + delay
        val where = if (home) "chez toi" else if (destLabel.length <= 24) "à $destLabel" else "à destination"
        val stops = if (status.stopsLeft <= 1) "prochain arrêt" else "${status.stopsLeft} arrêts"
        val base = JourneyViews.build(tt, remaining, nowSec, home, destLabel, null)
        val left = JourneyText.minutes(status.alightEtaSec - nowSec)
        return OnBoardView(
            big = "$left min",
            sentence = "Tu es dans le ${label.replaceFirstChar { it.lowercase() }} vers ${r.headsign}.",
            nextStop = "Prochain arrêt : ${names[status.nextStop]}",
            alight = "Descends à ${names[r.alightStop]} ($stops)",
            arrival = "Arrivée $where vers ${JourneyText.hhmm(arriveSec)}",
            badge = base.badges.firstOrNull() ?: TimelineItem("", TimelineItem.Kind.RIDE, "", line = tt.data.routeShortNames[r.route]),
            timeline = base.timeline,
            notifTitle = "Descends à ${names[r.alightStop]} dans $left min",
            notifText = "$label · prochain arrêt ${names[status.nextStop]} · arrivée $where ${JourneyText.hhmm(arriveSec)}",
        )
    }
}
