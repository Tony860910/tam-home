package fr.tony.tammaison.session

import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import fr.tony.tammaison.AppGraph
import fr.tony.tammaison.data.realtime.AlertMatch
import fr.tony.tammaison.data.realtime.Disruption
import fr.tony.tammaison.geo.Walking
import fr.tony.tammaison.graph
import android.util.Log
import fr.tony.tammaison.routing.Alert
import fr.tony.tammaison.routing.AlightState
import fr.tony.tammaison.routing.OnBoard
import fr.tony.tammaison.routing.OnBoardViews
import fr.tony.tammaison.routing.RideLeg
import fr.tony.tammaison.routing.Journey
import fr.tony.tammaison.routing.JourneyText
import fr.tony.tammaison.routing.JourneyView
import fr.tony.tammaison.routing.JourneyViews
import fr.tony.tammaison.routing.Planner
import fr.tony.tammaison.routing.Timetable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Service au premier plan lancé par « Rentrer » / « Aller à » (ou par l'alarme de départ).
 * Toutes les 15 s : position → itinéraire (temps réel) → notification ; vibration aux moments clés.
 */
class TripSessionService : LifecycleService() {

    private var job: Job? = null
    /** Dernier départ choisi déjà confirmé par une notification. */
    private var confirmedTrip: Int? = null

    // --- Suivi « à bord » ---------------------------------------------------------------------
    /** Reste du trajet quand on est dans un véhicule (commence par ce véhicule), sinon null. */
    private var onBoard: Journey? = null
    /** Nombre de relevés consécutifs où l'on semble être dans le véhicule choisi. */
    private var boardHits = 0
    /** Dernier trajet choisi : sert tant que son véhicule n'est pas encore passé. */
    private var lastChosen: Journey? = null
    private var choiceAsked = false
    /** Position au moment du choix : si on s'en éloigne, on est « en route » vers l'arrêt. */
    private var startPos: Pair<Double, Double>? = null
    private var enRoute = false
    private var hurryAlerted: Int? = null
    private var currentReq: SessionRequest? = null
    /** Après le dernier véhicule : il ne reste qu'à marcher. */
    private var finalWalk = false
    private var prepareAlerted: Int? = null
    /** Alerte à faire vibrer au prochain affichage (montée, correspondance, départ raté…). */
    private var pendingAlert: Alert? = null
    /** Perturbations TaM actives (rafraîchies à chaque calcul) et celles déjà notifiées pendant ce suivi. */
    private var dataDisruptions: List<Disruption> = emptyList()
    private val notifiedDisruptions = HashSet<String>()

    // --- Mode des données (rempli à chaque itération là où le Timetable est en portée) -------------
    /** Plan sans temps réel du tout (théorique seul). */
    private var dataTheoretical = false
    /** Dernier relevé temps réel récupéré (secondes epoch). */
    private var dataLastRealtimeAt: Long? = null
    /** Téléphone hors ligne (connectivité système). */
    private var dataOffline = false
    /** Dernier horodatage de fetch comptabilisé pour l'annonce « temps réel repris ». */
    private var announcedFetchAt: Long? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            finish(null); return START_NOT_STICKY
        }
        if (intent?.action == ACTION_USE_GPS) {
            // Session lancée par l'alarme (position fixe) : dès que l'appli est ouverte, on passe au GPS
            // pour suivre la marche et la montée, sans perdre le départ choisi.
            val cur = currentReq
            if (cur != null && cur.originLat != null && Build.VERSION.SDK_INT >= 29) {
                try {
                    ServiceCompat.startForeground(
                        this, Notifier.SESSION_ID, Notifier.session(this, "Suivi du trajet…", cur.destLabel),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                    )
                    val gpsReq = cur.copy(originLat = null, originLon = null)
                    currentReq = gpsReq
                    job?.cancel()
                    job = lifecycleScope.launch { run(gpsReq) }
                } catch (e: Exception) {
                    Log.d(TAG, "GPS indisponible : ${e.message}")
                }
            }
            return START_NOT_STICKY
        }
        val request = intent?.let { SessionRequest.fromIntent(it) } ?: run { stopSelf(); return START_NOT_STICKY }

        val type = when {
            Build.VERSION.SDK_INT < 29 -> 0
            request.originLat != null -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        try {
            ServiceCompat.startForeground(
                this, Notifier.SESSION_ID,
                Notifier.session(this, "Calcul de l'itinéraire…", request.destLabel), type,
            )
        } catch (e: Exception) {
            // Ex. : permission de localisation retirée, ou lancement depuis l'arrière-plan refusé.
            Notifier.alert(this, "Impossible de suivre le trajet", e.message ?: "Erreur de démarrage")
            stopSelf(); return START_NOT_STICKY
        }
        SessionState.select(null)
        confirmedTrip = null
        onBoard = null; boardHits = 0; lastChosen = null; finalWalk = false; prepareAlerted = null; pendingAlert = null
        choiceAsked = false; notifiedDisruptions.clear()
        startPos = null; enRoute = false; hurryAlerted = null
        dataTheoretical = false; dataLastRealtimeAt = null; announcedFetchAt = null
        currentReq = request
        SessionState.set(SessionUi(request, status = "Calcul de l'itinéraire…"))
        job?.cancel()
        job = lifecycleScope.launch { run(request) }
        return START_NOT_STICKY
    }

    private suspend fun run(req: SessionRequest) {
        val g = applicationContext.graph
        var location: Location? = null
        val locationJob = if (req.originLat == null) {
            lifecycleScope.launch { g.location.updates(5_000).collect { location = it } }
        } else null
        try {
            if (req.originLat == null) location = g.location.current()
            loop(req, g, nowEpoch(), AlertTracker(isScheduled = req.arriveByEpoch != null || req.departAtEpoch != null)) { location }
        } finally {
            locationJob?.cancel()
        }
    }

    private suspend fun loop(
        req: SessionRequest,
        g: AppGraph,
        startedAt: Long,
        alerts: AlertTracker,
        location: () -> Location?,
    ) {
        while (lifecycleScope.isActive) {
            val now = nowEpoch()
            runCatching { g.settings.current().alerts }.getOrNull()?.let {
                Notifier.prefs = it; alerts.before = it.before; alerts.atDeparture = it.atDeparture
            }
            val origin = if (req.originLat != null && req.originLon != null) req.originLat to req.originLon
            else location()?.let { it.latitude to it.longitude }
            if (origin == null) {
                publishStatus(req, "En attente du GPS…", "Active la localisation pour calculer le trajet.")
                delay(5_000); continue
            }

            if (req.originLat == null &&
                Walking.distanceM(origin.first, origin.second, req.destLat, req.destLon) < ARRIVED_M
            ) {
                Notifier.alert(this, if (req.isHome) "Tu es arrivé chez toi" else "Tu es arrivé", req.destLabel)
                finish(null); return
            }
            val limit = req.arriveByEpoch?.plus(15 * 60) ?: (maxOf(startedAt, req.departAtEpoch ?: 0L) + MAX_SESSION_SEC)
            if (now > limit) { finish("Suivi terminé"); return }

            try {
                // « Partir à » : on calcule à partir de cette heure (ou de maintenant si elle est passée).
                val baseEpoch = maxOf(now, req.departAtEpoch ?: now)
                val planner = g.planner(req.arriveByEpoch ?: baseEpoch)
                val tt = planner.tt
                val nowSec = (now - tt.midnightEpoch).toInt()
                val planSec = (baseEpoch - tt.midnightEpoch).toInt()
                dataTheoretical = tt.realtimeFetchedAt == null
                dataLastRealtimeAt = g.realtime.lastFetchAt.value
                dataOffline = !g.network.online.value
                dataDisruptions = AlertMatch.disruptions(tt.data, runCatching { g.realtime.alerts() }.getOrNull(), now)
                announceRealtimeResumed(g)
                val (oLat, oLon) = origin
                var warning: String? = null
                val gps = req.originLat == null

                // 1) Dans le tram ou le bus
                val ob = onBoard
                if (gps && ob != null) {
                    if (rideStep(req, g, tt, ob, oLat, oLon, nowSec)) { waitNext(FAST_REFRESH_MS); continue }
                }
                // 2) Après le dernier véhicule : marche jusqu'à destination
                if (gps && finalWalk) {
                    val w = planner.walkOnly(oLat, oLon, req.destLat, req.destLon, nowSec)
                    if (w != null) {
                        val v = JourneyViews.build(tt, w, nowSec, req.isHome, req.destLabel, null)
                        publish(req, listOf(v), 0, null, takeAlert(null))
                        waitNext(FAST_REFRESH_MS); continue
                    }
                    finalWalk = false // trop loin à pied (mauvaise descente ?) : on replanifie
                }

                val journey: Journey? = if (req.arriveByEpoch != null) {
                    val deadline = (req.arriveByEpoch - tt.midnightEpoch).toInt()
                    planner.arriveBy(oLat, oLon, req.destLat, req.destLon, deadline)
                        ?.takeIf { it.leaveSec >= nowSec - 60 }
                        ?: planner.departAt(oLat, oLon, req.destLat, req.destLon, nowSec).firstOrNull()
                            ?.also {
                                if (it.arriveSec > deadline) {
                                    warning = "Tu arriveras vers ${JourneyText.hhmm(it.arriveSec)}, " +
                                        "${JourneyText.minutes(it.arriveSec - deadline)} min après l'heure voulue"
                                }
                            }
                } else {
                    planner.departAt(oLat, oLon, req.destLat, req.destLon, planSec).firstOrNull()
                }

                if (journey == null) {
                    publishStatus(req, "Aucun trajet trouvé", "Pas de tram ni de bus utile pour l'instant.")
                } else {
                    val deadline = req.arriveByEpoch?.let { (it - tt.midnightEpoch).toInt() }
                    var options = if (deadline != null && journey.arriveSec <= deadline) {
                        departuresArriving(planner, journey, oLat, oLon, req, deadline, nowSec)
                    } else {
                        departures(planner, journey, oLat, oLon, req)
                    }
                    // Toujours l'option à pied en plus des trams/bus (quand elle est raisonnable).
                    if (options.none { it.isWalkOnly }) {
                        val w = if (deadline != null) planner.walkArrivingBy(oLat, oLon, req.destLat, req.destLon, deadline)
                            ?.takeIf { it.leaveSec >= nowSec - 60 }
                        else planner.walkOnly(oLat, oLon, req.destLat, req.destLon, planSec)
                        if (w != null) options = options + w
                    }
                    // Le départ choisi reste choisi tant qu'il est dans la liste…
                    val chosenTrip = SessionState.selectedTrip.value
                    var selected = chosenTrip?.let { t -> options.indexOfFirst { (it.firstRide?.trip ?: -1) == t }.takeIf { it >= 0 } }
                    // … ou, s'il n'y est plus (heure de départ passée), tant que son véhicule n'est pas parti depuis 5 min.
                    val lc = lastChosen
                    val lcRide = lc?.firstRide
                    if (chosenTrip != null && selected == null && lc != null && lcRide?.trip == chosenTrip &&
                        nowSec <= lcRide.startSec + MISSED_GRACE_SEC
                    ) {
                        options = listOf(lc) + options; selected = 0
                    }
                    if (chosenTrip != null && selected == null) {
                        SessionState.select(null)
                        if (lastChosen != null) pendingAlert = Alert("Départ raté", "Choisis un autre départ dans la liste")
                        lastChosen = null
                    }
                    // Pas de choix automatique : le suivi (alertes, montée…) ne démarre qu'une fois un départ choisi.
                    val chosen = options[selected ?: 0]
                    if (selected != null) lastChosen = chosen

                    // Montée dans le véhicule choisi ? (deux relevés de suite pour éviter les faux positifs)
                    val ride = chosen.firstRide
                    if (gps && selected != null && ride != null) {
                        val vehicle = if (nowSec >= ride.startSec - 120) {
                            OnBoard.vehicleFor(tt, g.realtime.vehicles(), ride.trip, runCatching { g.realtime.get() }.getOrNull())
                        } else null
                        boardHits = if (OnBoard.looksOnBoard(tt, ride, oLat, oLon, nowSec, vehicle)) boardHits + 1 else 0
                        if (boardHits >= 2) {
                            boardHits = 0
                            onBoard = Journey(chosen.legs.dropWhile { it !is RideLeg }, tt.midnightEpoch)
                            Log.d(
                                TAG,
                                "À bord de ${tt.data.tripIds[ride.trip]} descente=${tt.data.stopIds[ride.alightStop]} " +
                                    "${tt.data.stopLat[ride.alightStop]},${tt.data.stopLon[ride.alightStop]}",
                            )
                            pendingAlert = Alert(
                                "Tu es dans le ${JourneyText.routeLabel(tt, ride.route).replaceFirstChar { it.lowercase() }}",
                                "Descends à ${tt.data.stopNames[ride.alightStop]} vers ${JourneyText.hhmm(ride.endSec)}",
                            )
                            waitNext(500); continue
                        }
                    }
                    val walk = if (chosen.isWalkOnly) null else if (deadline != null) {
                        planner.walkArrivingBy(oLat, oLon, req.destLat, req.destLon, deadline)
                    } else {
                        planner.walkOnly(oLat, oLon, req.destLat, req.destLon, nowSec)
                    }
                    val views = options.map {
                        JourneyViews.build(
                            tt, it, nowSec, req.isHome, req.destLabel, null,
                            if (it === chosen) walk else null, deadline != null, deadline,
                        )
                    }.toMutableList()
                    // Nouveau choix : on repart de la position actuelle.
                    if (selected != null && chosenTrip != confirmedTrip) { startPos = null; enRoute = false; hurryAlerted = null }
                    // En route : on s'est éloigné de l'endroit où l'on a choisi le départ.
                    if (selected == null) { startPos = null; enRoute = false }
                    else if (gps) {
                        val sp = startPos ?: (oLat to oLon).also { startPos = it }
                        if (!enRoute && Walking.distanceM(sp.first, sp.second, oLat, oLon) > EN_ROUTE_M) enRoute = true
                    }
                    var hurry: Alert? = null
                    if (enRoute && selected != null && ride != null) {
                        val stopWalk = tt.walk.seconds(
                            Walking.distanceM(oLat, oLon, tt.data.stopLat[ride.boardStop], tt.data.stopLon[ride.boardStop]),
                        )
                        val v = JourneyViews.enRoute(tt, chosen, nowSec, stopWalk, req.isHome, req.destLabel, views[selected])
                        views[selected] = v
                        if (ride.startSec - nowSec - stopWalk < 0 && hurryAlerted != ride.trip && ride.startSec > nowSec) {
                            hurryAlerted = ride.trip
                            hurry = Alert("Presse le pas", v.sentence)
                        }
                    }
                    val view = views[selected ?: 0]
                    val tracked = if (selected != null && !enRoute) alerts.check(tt, chosen, view, nowSec) else hurry
                    // Trajet programmé lancé par l'alarme : on demande (une fois, avec vibration) de choisir.
                    val askChoice = if (selected == null && req.originLat != null && !choiceAsked) {
                        choiceAsked = true
                        Alert("Choisis ton départ", "Prochain : pars à ${view.leaveAt}")
                    } else null
                    // Nouveau départ choisi : on le confirme tout de suite (vibration), avec son trajet.
                    val confirm = if (selected != null && chosenTrip != null && chosenTrip != confirmedTrip) {
                        confirmedTrip = chosenTrip
                        Alert("Départ choisi : ${leaveTitle(view).replaceFirstChar { it.lowercase() }}", chosenText(view))
                    } else null
                    if (selected == null) confirmedTrip = null
                    if (confirm != null) Log.d(TAG, "Départ choisi : ${chosen.firstRide?.let { tt.data.tripIds[it.trip] }}")
                    val alert = takeAlert(tracked ?: confirm ?: askChoice)
                    publish(req, views, selected, warning, alert)
                    // Départ d'un lieu fixe (sans GPS) : une fois l'heure de départ bien passée, on arrête.
                    if (req.originLat != null && selected != null && nowSec > chosen.leaveSec + 5 * 60) { finish("Bon trajet !"); return }
                }
            } catch (e: Exception) {
                publishStatus(req, "Erreur", e.message ?: e.javaClass.simpleName)
            }
            // Rafraîchit plus souvent autour de l'heure de départ (détection de la montée).
            val near = lastChosen?.firstRide?.let { nowEpoch() - it.startSec - (lastChosen?.midnightEpoch ?: 0) in -180..MISSED_GRACE_SEC } == true
            waitNext(if (near) FAST_REFRESH_MS else REFRESH_MS)
        }
    }

    /** Attend [ms], ou moins si l'utilisateur choisit un autre départ. */
    private suspend fun waitNext(ms: Long) {
        withTimeoutOrNull(ms) { SessionState.selectedTrip.drop(1).first() }
    }

    private fun takeAlert(fallback: Alert?): Alert? = (pendingAlert ?: fallback).also { pendingAlert = null }

    /** Annonce une fois, en silencieux, que des données temps réel fraîches arrivent après ≥ 60 s d'écart. */
    private fun announceRealtimeResumed(g: AppGraph) {
        val fetch = g.realtime.lastFetchAt.value ?: return
        val prev = announcedFetchAt
        announcedFetchAt = fetch
        if (prev != null && fetch - prev >= 60) {
            Notifier.info(this, "Temps réel repris", "Les horaires sont de nouveau calculés avec le temps réel.")
        }
    }

    /**
     * Une étape « à bord ». Renvoie true si l'on est toujours dans le véhicule (écran publié),
     * false si l'on vient d'en descendre ou d'avoir dépassé son arrêt (la suite est replanifiée).
     */
    private suspend fun rideStep(
        req: SessionRequest, g: AppGraph, tt: Timetable, ob: Journey, lat: Double, lon: Double, nowSec: Int,
    ): Boolean {
        val ride = ob.firstRide ?: run { onBoard = null; return false }
        val vehicle = OnBoard.vehicleFor(tt, g.realtime.vehicles(), ride.trip, runCatching { g.realtime.get() }.getOrNull())
        val status = OnBoard.status(tt, ride, nowSec)
        val names = tt.data.stopNames
        when (OnBoard.alightState(tt, status, lat, lon, nowSec, vehicle)) {
            AlightState.RIDING -> {
                val view = OnBoardViews.build(tt, ob, status, nowSec, req.isHome, req.destLabel)
                val prepare = if (status.stopsLeft <= 1 && prepareAlerted != ride.trip) {
                    prepareAlerted = ride.trip
                    Alert("Prépare-toi à descendre", "Prochain arrêt : ${names[ride.alightStop]}")
                } else null
                val alert = takeAlert(prepare)
                val rideText = alert?.text ?: view.notifText
                Notifier.updateSession(
                    this, alert?.title ?: view.notifTitle,
                    if (dataTheoretical) "$rideText · horaires théoriques" else rideText,
                    alert != null, alert?.now == true,
                )
                SessionState.set(
                    SessionUi(
                        req, onBoard = view,
                        theoretical = dataTheoretical, lastRealtimeAt = dataLastRealtimeAt, offline = dataOffline,
                    ),
                )
                return true
            }
            AlightState.ALIGHTED -> {
                onBoard = null
                val rest = ob.legs.drop(ob.legs.indexOf(ride) + 1)
                val next = rest.firstOrNull { it is RideLeg } as RideLeg?
                Log.d(TAG, "Descendu à ${names[ride.alightStop]}, suite : ${next?.let { tt.data.tripIds[it.trip] } ?: "à pied"}")
                if (next == null) {
                    finalWalk = true
                    pendingAlert = Alert("Dernière étape", "Continue à pied jusqu'${if (req.isHome) "à chez toi" else "à destination"}")
                } else {
                    // Correspondance : on choisit d'office le véhicule suivant prévu.
                    lastChosen = Journey(rest, tt.midnightEpoch)
                    confirmedTrip = next.trip
                    enRoute = true; startPos = lat to lon
                    SessionState.select(next.trip)
                    pendingAlert = Alert(
                        "Correspondance : ${JourneyText.routeLabel(tt, next.route)} à ${JourneyText.hhmm(next.startSec)}",
                        "à ${names[next.boardStop]}",
                    )
                }
                return false
            }
            AlightState.MISSED_STOP -> {
                onBoard = null; lastChosen = null
                SessionState.select(null)
                pendingAlert = Alert("Tu as dépassé ton arrêt", "Je recalcule le trajet depuis ta position")
                return false
            }
        }
    }

    /**
     * Ce départ et les [EXTRA_DEPARTURES] suivants, chacun avec une heure d'arrivée différente :
     * si deux départs arrivent à la même heure (même correspondance), on garde celui qui part le plus tard.
     */
    private fun departures(planner: Planner, first: Journey, lat: Double, lon: Double, req: SessionRequest): List<Journey> {
        if (first.isWalkOnly) {
            // À pied d'abord, puis les trams/bus quand même (il peut faire froid).
            val transit = planner.departAt(lat, lon, req.destLat, req.destLon, first.leaveSec)
                .firstOrNull { !it.isWalkOnly } ?: return listOf(first)
            return listOf(first) + chain(planner, transit, lat, lon, req, EXTRA_DEPARTURES)
        }
        return chain(planner, first, lat, lon, req, EXTRA_DEPARTURES + 1)
    }

    /** Départs successifs à partir de [first] (au plus [max]), sans dépasser un départ à [untilLeaveSec]. */
    private fun chain(
        planner: Planner, first: Journey, lat: Double, lon: Double, req: SessionRequest,
        max: Int, untilLeaveSec: Int = Int.MAX_VALUE,
    ): List<Journey> {
        val out = arrayListOf(first)
        val seen = hashSetOf(first.firstRide!!.trip)
        var searchSec = first.leaveSec + 60
        var guard = 0
        while (out.size < max && guard++ < 16) {
            val next = planner.departAt(lat, lon, req.destLat, req.destLon, searchSec)
                .firstOrNull { !it.isWalkOnly } ?: break
            if (next.leaveSec > untilLeaveSec) break
            searchSec = maxOf(searchSec, next.leaveSec) + 60
            // Même tram attrapé plus loin (arrêt suivant à pied) : ce n'est pas un nouveau départ, on cherche après.
            if (next.firstRide!!.trip in seen) continue
            seen += next.firstRide!!.trip
            if (next.arriveSec <= out.last().arriveSec) out[out.size - 1] = next else out += next
        }
        return out
    }

    /**
     * « Arriver avant » : les derniers départs qui arrivent à l'heure, du plus tôt au plus tard.
     * [last] = le départ le plus tardif possible (calculé par Planner.arriveBy).
     */
    private fun departuresArriving(
        planner: Planner, last: Journey, lat: Double, lon: Double, req: SessionRequest, deadline: Int, nowSec: Int,
    ): List<Journey> {
        if (last.isWalkOnly) return listOf(last)
        val start = maxOf(nowSec, last.leaveSec - 45 * 60)
        val first = planner.departAt(lat, lon, req.destLat, req.destLon, start).firstOrNull { !it.isWalkOnly }
            ?: return listOf(last)
        val earlier = chain(planner, first, lat, lon, req, 12, untilLeaveSec = last.leaveSec)
            .filter { it.arriveSec <= deadline && it.firstRide!!.trip != last.firstRide!!.trip && it.leaveSec < last.leaveSec }
        return (earlier + last).takeLast(EXTRA_DEPARTURES + 1)
    }

    private fun publish(req: SessionRequest, views: List<JourneyView>, selected: Int?, warning: String?, alert: Alert?) {
        val view = views[selected ?: 0]
        val title = alert?.title ?: when {
            selected == null -> "Choisis ton départ"
            finalWalk || view.enRoute -> view.notifTitle
            else -> leaveTitle(view)
        }
        val text = warning ?: alert?.text ?: when {
            selected == null -> "Prochain : ${view.notifTitle.replaceFirstChar { it.lowercase() }}"
            finalWalk || view.enRoute -> view.notifText
            else -> chosenText(view)
        }
        val marked = if (dataTheoretical && view.badges.isNotEmpty()) "$text · horaires théoriques" else text
        Notifier.updateSession(this, title, marked, alert != null, alert?.now == true)
        val lines = view.badges.mapNotNull { it.line }.toSet()
        val disruptions = dataDisruptions.filter { d -> d.lines.any { it in lines } }
        // Une seule notification par perturbation, et seulement pour le départ choisi.
        if (selected != null) disruptions.filter { notifiedDisruptions.add(it.id) }.forEach { d ->
            Notifier.alert(this, "Perturbation ligne${if (d.lines.size > 1) "s" else ""} ${d.lines.joinToString(", ")}", d.title)
        }
        SessionState.set(
            SessionUi(
                req, options = views, selected = selected, warning = warning,
                theoretical = dataTheoretical, lastRealtimeAt = dataLastRealtimeAt, offline = dataOffline,
                disruptions = disruptions,
            ),
        )
    }

    /** « Tu pars dans 8 min » / « Tu pars maintenant ». */
    private fun leaveTitle(v: JourneyView) = if (v.leaveIn == "maintenant") "Tu pars maintenant" else "Tu pars ${v.leaveIn}"

    /** Heures de départ et d'arrivée, puis le trajet. */
    private fun chosenText(v: JourneyView) =
        "Heure de départ : ${v.leaveAt} · Heure d'arrivée : ${v.arriveAt}\n${v.notifText}"

    private fun publishStatus(req: SessionRequest, title: String, text: String) {
        Notifier.updateSession(this, title, text)
        SessionState.set(SessionUi(req, status = title, statusDetail = text))
    }

    private fun finish(message: String?) {
        message?.let { Notifier.alert(this, it, "") }
        job?.cancel()
        SessionState.set(null)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        SessionState.set(null)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "fr.tony.tammaison.STOP"
        const val ACTION_USE_GPS = "fr.tony.tammaison.USE_GPS"
        /** Distance depuis le point de départ à partir de laquelle on est « en route ». */
        private const val EN_ROUTE_M = 60.0
        private const val REFRESH_MS = 15_000L
        private const val FAST_REFRESH_MS = 8_000L
        /** On considère le départ raté 5 min après le passage prévu du véhicule. */
        private const val MISSED_GRACE_SEC = 5 * 60
        private const val TAG = "TamHome"
        private const val EXTRA_DEPARTURES = 3
        private const val ARRIVED_M = 150.0
        private const val MAX_SESSION_SEC = 2 * 3600L
        private fun nowEpoch() = System.currentTimeMillis() / 1000
    }
}

/**
 * Décide quand faire vibrer : « pars dans 10 min » (trajets programmés), « dans 3 min », « maintenant »,
 * et quand le véhicule prévu prend ≥ 2 min de retard ou d'avance.
 */
internal class AlertTracker(private val isScheduled: Boolean) {
    /** Réglages : alertes « pars dans… » et « pars maintenant ». */
    var before = true
    var atDeparture = true
    private val sent = HashSet<String>()
    private var lastTrip = -1
    private var lastLeave = Int.MIN_VALUE

    fun check(tt: Timetable, j: Journey, view: JourneyView, nowSec: Int): Alert? {
        val ride = j.firstRide ?: return null
        val dt = j.leaveSec - nowSec

        var change: Alert? = null
        if (ride.trip == lastTrip && lastLeave != Int.MIN_VALUE && abs(j.leaveSec - lastLeave) >= 120 && dt > 0) {
            change = JourneyViews.changed(tt, j, lastLeave)
        }
        lastTrip = ride.trip
        lastLeave = j.leaveSec

        val thresholds = if (isScheduled) intArrayOf(0, 180, 600) else intArrayOf(0, 180)
        if (dt < -180) return change // départ manqué : le prochain calcul proposera autre chose
        val th = thresholds.firstOrNull { dt <= it + 30 } ?: return change
        if (!sent.add("${ride.trip}:$th")) return change
        thresholds.filter { it > th }.forEach { sent.add("${ride.trip}:$it") }
        if (th == 0 && !atDeparture || th > 0 && !before) return change
        return if (th == 0) JourneyViews.leaveNow(tt, j) else JourneyViews.leaveSoon(view)
    }
}
