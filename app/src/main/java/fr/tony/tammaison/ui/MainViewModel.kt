package fr.tony.tammaison.ui

import android.app.Application
import android.content.Intent
import android.location.Location
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.tony.tammaison.AppGraph
import fr.tony.tammaison.data.realtime.AlertMatch
import fr.tony.tammaison.data.realtime.Disruption
import fr.tony.tammaison.geo.Walking
import fr.tony.tammaison.graph
import fr.tony.tammaison.routing.Approach
import fr.tony.tammaison.routing.ApproachView
import fr.tony.tammaison.routing.BoardLine
import fr.tony.tammaison.routing.OnBoard
import fr.tony.tammaison.routing.JourneyText
import fr.tony.tammaison.routing.StopBoard
import fr.tony.tammaison.session.DepartureAlarm
import fr.tony.tammaison.session.SessionRequest
import fr.tony.tammaison.session.SessionState
import fr.tony.tammaison.session.TripSessionService
import fr.tony.tammaison.settings.AlertPrefs
import fr.tony.tammaison.settings.AppSettings
import fr.tony.tammaison.session.Notifier
import fr.tony.tammaison.settings.Favorite
import fr.tony.tammaison.settings.Place
import fr.tony.tammaison.settings.ScheduledTrip
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val g = app.graph
    val settings: StateFlow<AppSettings?> = g.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val gtfsStatus = g.gtfs.status
    val session = SessionState.ui

    /** Connectivité système (false = mode avion / pas de réseau). */
    val online: StateFlow<Boolean> = g.network.online
    /** Dernière récupération temps réel réussie (secondes epoch), null = jamais. */
    val realtimeLastFetch: StateFlow<Long?> = g.realtime.lastFetchAt

    private val _here = MutableStateFlow<Location?>(null)
    val here: StateFlow<Location?> = _here

    val searchResults = MutableStateFlow<List<Place>>(emptyList())
    val searching = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val preview = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch { runCatching { g.gtfs.get() } }
        // Au retour en ligne, même sans session : rafraîchit « dernier relevé » et les indicateurs d'accueil.
        viewModelScope.launch {
            g.network.online.collect { isOnline ->
                if (isOnline) {
                    try {
                        // Borné : un fetch qui pend ne doit pas garder le mutex du repli trop longtemps,
                        // sinon la boucle de session attend jusqu'au read timeout d'OkHttp.
                        withTimeoutOrNull(8_000) { g.realtime.get() }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Proxy injoignable : le libellé garde la dernière lecture connue.
                    }
                }
            }
        }
    }

    fun distanceFromHomeM(): Double? {
        val home = settings.value?.home ?: return null
        val loc = _here.value ?: return null
        return Walking.distanceM(loc.latitude, loc.longitude, home.lat, home.lon)
    }

    fun refreshLocation() = viewModelScope.launch { _here.value = g.location.current() ?: _here.value }

    private var searchJob: kotlinx.coroutines.Job? = null

    /**
     * Recherche d'adresse ou de lieu (noms d'arrêts). Une nouvelle recherche annule la précédente
     * (pas de résultats périmés).
     * [auto] = lancée pendant la frappe : pas de message « aucun lieu » ni d'erreur en popup.
     */
    fun search(query: String, auto: Boolean = false) {
        if (query.isBlank()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            searching.value = true
            try {
                // Proximité des arrêts suggérés : depuis la maison, sinon la dernière position connue.
                val ref = settings.value?.home?.let { it.lat to it.lon }
                    ?: _here.value?.let { it.latitude to it.longitude }
                searchResults.value = g.geocoder.search(query, ref?.first, ref?.second)
                if (searchResults.value.isEmpty() && !auto) message.value = "Aucun lieu ni adresse trouvé"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!auto) message.value = e.message
            } finally {
                searching.value = false
            }
        }
    }

    fun clearSearch() { searchResults.value = emptyList(); preview.value = null }

    /** Sauvegarde automatique des réglages (sans message ni effacement de la recherche en cours). */
    fun saveSettings(home: Place?, marginMin: Int, walkKmh: Double, favorites: List<Favorite>) = viewModelScope.launch {
        home?.let { g.settings.setHome(it) }
        g.settings.setFavorites(favorites)
        g.settings.setMargin(marginMin)
        g.settings.setWalkSpeed(walkKmh)
    }

    fun saveAlerts(a: AlertPrefs) = viewModelScope.launch { g.settings.setAlerts(a); Notifier.prefs = a }

    /** Alerte d'essai avec les réglages choisis (écran rallumé seulement s'il est éteint). */
    fun testAlert(a: AlertPrefs, now: Boolean) = viewModelScope.launch {
        g.settings.setAlerts(a); Notifier.prefs = a
        delay(5_000)
        Notifier.alert(
            getApplication(), if (now) "Pars maintenant" else "Pars dans 3 min",
            "Exemple d'alerte : Tram 2 vers Jacou à Comédie.", now,
        )
    }

    // --------------------------------------------------------------------------------------------
    // Arrêts : prochains passages, arrêts proches et favoris
    // --------------------------------------------------------------------------------------------

    /** Arrêt affiché par l'écran Arrêt (nom GTFS). */
    val currentStop = MutableStateFlow<String?>(null)
    val stopBoard = MutableStateFlow<StopBoardUi?>(null)
    val homeStops = MutableStateFlow<List<StopBoardUi>>(emptyList())

    fun openStop(name: String) {
        if (currentStop.value != name) stopBoard.value = null
        currentStop.value = name
    }

    /** Recalcule le tableau des départs de [name] (temps réel compris). */
    /** Carte « ton tram arrive » : où est la course choisie par rapport à l'arrêt de montée. */
    suspend fun loadApproach(trip: Int, boardStop: Int, boardSec: Int): ApproachUi? = runCatching {
        val now = nowEpoch()
        val tt = g.planner(now).tt
        val nowSec = (now - tt.midnightEpoch).toInt()
        val vehicle = runCatching { OnBoard.vehicleFor(tt, g.realtime.vehicles(), trip, runCatching { g.realtime.get() }.getOrNull()) }.getOrNull()
        Approach.compute(tt, trip, boardStop, boardSec, nowSec, vehicle)?.let { ApproachUi(it, Approach.sentence(it)) }
    }.getOrNull()

    suspend fun loadBoard(name: String) {
        runCatching { board(name, perLine = 3) }.getOrNull()?.let { if (currentStop.value == name) stopBoard.value = it }
    }

    /** Accueil : arrêts favoris puis jusqu'à 3 arrêts à moins de 500 m (prochain passage par ligne). */
    suspend fun loadHomeStops() {
        val fav = settings.value?.favoriteStops.orEmpty()
        val loc = _here.value
        val list = runCatching {
            val data = g.gtfs.get()
            val near = loc?.let { StopBoard.nearby(data, it.latitude, it.longitude) }.orEmpty()
                .map { it.name }.filter { it !in fav }
            (fav + near).mapNotNull { name ->
                board(name, perLine = 1)?.copy(
                    favorite = name in fav,
                    distM = loc?.let { l -> stopDistance(data, name, l.latitude, l.longitude) },
                )
            }
        }.getOrNull() ?: return
        homeStops.value = list
    }

    private fun stopDistance(data: fr.tony.tammaison.data.gtfs.GtfsData, name: String, lat: Double, lon: Double): Double? =
        StopBoard.stopsNamed(data, name).minOfOrNull { Walking.distanceM(lat, lon, data.stopLat[it], data.stopLon[it]) }

    private suspend fun board(name: String, perLine: Int): StopBoardUi? {
        val now = nowEpoch()
        val tt = g.planner(now).tt
        val stops = StopBoard.stopsNamed(tt.data, name)
        if (stops.isEmpty()) return null
        val nowSec = (now - tt.midnightEpoch).toInt()
        val lines = StopBoard.departures(tt, stops, nowSec, perLine)
        val lineNames = lines.map { it.line }.toSet()
        val disruptions = AlertMatch.disruptions(tt.data, runCatching { g.realtime.alerts() }.getOrNull(), now)
            .filter { d -> d.lines.any { it in lineNames } }
        return StopBoardUi(
            name = name,
            lat = stops.map { tt.data.stopLat[it] }.average(),
            lon = stops.map { tt.data.stopLon[it] }.average(),
            nowSec = nowSec,
            lines = lines,
            realtimeAt = tt.realtimeFetchedAt,
            disruptions = disruptions,
        )
    }

    fun toggleFavoriteStop(name: String) = viewModelScope.launch {
        val cur = settings.value?.favoriteStops.orEmpty()
        g.settings.setFavoriteStops(if (name in cur) cur - name else cur + name)
        loadHomeStops()
    }

    fun startHome(departAtEpoch: Long? = null, arriveByEpoch: Long? = null) {
        val home = settings.value?.home ?: run { message.value = "Renseigne d'abord ton adresse ou ton lieu"; return }
        startTrip(home, isHome = true, departAtEpoch, arriveByEpoch)
    }

    /** Aperçu : quand partir pour [dest] (à [departAtEpoch] ou avant [arriveByEpoch] si donné). */
    fun previewTrip(dest: Place, departAtEpoch: Long?, arriveByEpoch: Long?) = viewModelScope.launch {
        preview.value = "Calcul…"
        preview.value = try {
            val origin = originPlace() ?: return@launch run { preview.value = "Position inconnue" }
            val start = maxOf(nowEpoch(), departAtEpoch ?: 0L)
            val planner = g.planner(arriveByEpoch ?: start)
            val tt = planner.tt
            val j = if (arriveByEpoch != null) {
                planner.arriveBy(origin.lat, origin.lon, dest.lat, dest.lon, (arriveByEpoch - tt.midnightEpoch).toInt())
            } else {
                planner.departAt(origin.lat, origin.lon, dest.lat, dest.lon, (start - tt.midnightEpoch).toInt()).firstOrNull()
            }
            if (j == null) "Aucun trajet trouvé"
            else "Départ conseillé ${JourneyText.hhmm(j.leaveSec)} → arrivée ${JourneyText.hhmm(j.arriveSec)}\n" +
                JourneyText.steps(tt, j, dest.label).joinToString("\n")
        } catch (e: Exception) {
            e.message ?: "Erreur"
        }
    }

    fun startGoto(dest: Place, departAtEpoch: Long? = null, arriveByEpoch: Long? = null) =
        startTrip(dest, isHome = false, departAtEpoch, arriveByEpoch)

    /**
     * Sans heure : suivi immédiat. Avec une heure (partir à / arriver avant) : les propositions s'affichent
     * tout de suite si le départ est dans moins de 3 h ; au-delà, alarme 30 min avant (depuis ta position actuelle).
     */
    private fun startTrip(dest: Place, isHome: Boolean, departAtEpoch: Long?, arriveByEpoch: Long?) = viewModelScope.launch {
        val base = SessionRequest(
            dest.label, dest.lat, dest.lon, arriveByEpoch = arriveByEpoch, isHome = isHome, departAtEpoch = departAtEpoch,
        )
        if (arriveByEpoch == null && departAtEpoch == null) { startSession(base); return@launch }
        try {
            val origin = originPlace() ?: run { startSession(base); return@launch }
            val planner = g.planner(arriveByEpoch ?: departAtEpoch!!)
            val mid = planner.tt.midnightEpoch
            val j = if (arriveByEpoch != null) {
                planner.arriveBy(origin.lat, origin.lon, dest.lat, dest.lon, (arriveByEpoch - mid).toInt())
            } else {
                planner.departAt(origin.lat, origin.lon, dest.lat, dest.lon, (maxOf(departAtEpoch!!, nowEpoch()) - mid).toInt())
                    .firstOrNull { !it.isWalkOnly } ?: planner.departAt(origin.lat, origin.lon, dest.lat, dest.lon, (departAtEpoch - mid).toInt()).firstOrNull()
            }
            val leave = j?.leaveEpoch ?: departAtEpoch
            if (leave == null || leave - nowEpoch() < SCHEDULE_AFTER_SEC) {
                startSession(base)
            } else {
                val alarmAt = leave - 30 * 60
                val req = base.copy(originLat = origin.lat, originLon = origin.lon)
                DepartureAlarm.schedule(getApplication(), req, alarmAt)
                g.settings.setScheduled(
                    ScheduledTrip(
                        dest, arriveByEpoch ?: j?.arriveEpoch ?: leave, alarmAt, leave,
                        origin.lat, origin.lon, departAtEpoch.takeIf { arriveByEpoch == null },
                    ),
                )
                message.value = "C'est noté : départ prévu vers ${JourneyText.hhmm((leave - mid).toInt())}. " +
                    "Je te préviens à partir de ${JourneyText.hhmm((alarmAt - mid).toInt())} pour choisir ton départ."
            }
        } catch (e: Exception) {
            message.value = e.message
        }
    }

    /** Détail du départ programmé (trajet prévu, horaires théoriques) ; null = fermé. */
    val scheduledDetail = MutableStateFlow<String?>(null)

    fun showScheduled(sch: ScheduledTrip) = viewModelScope.launch {
        scheduledDetail.value = "Calcul…"
        scheduledDetail.value = try {
            val oLat = sch.originLat; val oLon = sch.originLon
            val origin = if (oLat != null && oLon != null) Place("", oLat, oLon) else originPlace()
            if (origin == null) return@launch run { scheduledDetail.value = "Position de départ inconnue" }
            val dest = sch.destination
            val planner = g.planner(sch.departAtEpoch ?: sch.arriveByEpoch)
            val tt = planner.tt
            val mid = tt.midnightEpoch
            val j = if (sch.departAtEpoch == null) {
                planner.arriveBy(origin.lat, origin.lon, dest.lat, dest.lon, (sch.arriveByEpoch - mid).toInt())
            } else {
                val all = planner.departAt(origin.lat, origin.lon, dest.lat, dest.lon, (sch.departAtEpoch - mid).toInt())
                all.firstOrNull { !it.isWalkOnly } ?: all.firstOrNull()
            }
            if (j == null) "Aucun trajet trouvé pour cet horaire."
            else "Départ ${JourneyText.hhmm(j.leaveSec)} → arrivée ${JourneyText.hhmm(j.arriveSec)}\n\n" +
                JourneyText.steps(tt, j, dest.label).joinToString("\n\n") +
                "\n\nHoraires théoriques : 30 min avant, je te propose les départs avec le temps réel."
        } catch (e: Exception) {
            e.message ?: "Erreur"
        }
    }

    fun cancelScheduled() = viewModelScope.launch {
        DepartureAlarm.cancel(getApplication())
        g.settings.setScheduled(null)
    }

    /** Choisit un départ dans la liste (null = rouvrir la liste). */
    fun selectDeparture(trip: Int?) {
        SessionState.select(trip)
        // Session lancée par l'alarme (position fixe) : on passe au GPS pour suivre la marche et la montée.
        if (trip != null && SessionState.ui.value?.request?.originLat != null) {
            val ctx = getApplication<Application>()
            runCatching {
                ctx.startService(Intent(ctx, TripSessionService::class.java).setAction(TripSessionService.ACTION_USE_GPS))
            }
        }
    }

    fun stopSession() {
        val ctx = getApplication<Application>()
        ctx.startService(Intent(ctx, TripSessionService::class.java).setAction(TripSessionService.ACTION_STOP))
    }

    private fun startSession(req: SessionRequest) {
        val ctx = getApplication<Application>()
        ContextCompat.startForegroundService(ctx, req.writeTo(Intent(ctx, TripSessionService::class.java)))
    }

    private suspend fun originPlace(): Place? {
        val loc = g.location.current() ?: _here.value
        if (loc != null) { _here.value = loc; return Place("Ma position", loc.latitude, loc.longitude) }
        return settings.value?.home
    }

    private fun nowEpoch() = System.currentTimeMillis() / 1000

    companion object {
        const val NEAR_HOME_M = 400.0
        private const val SCHEDULE_AFTER_SEC = 3 * 3600L
        fun epochToLocal(epoch: Long) = Instant.ofEpochSecond(epoch).atZone(AppGraph.ZONE)
    }
}

/** Ce qu'affichent l'écran Arrêt et les cartes d'arrêts de l'accueil. */
data class StopBoardUi(
    val name: String,
    val lat: Double,
    val lon: Double,
    /** Secondes depuis le minuit du jour de service, au moment du calcul. */
    val nowSec: Int,
    val lines: List<BoardLine>,
    val realtimeAt: Long?,
    val favorite: Boolean = false,
    val distM: Double? = null,
    val disruptions: List<Disruption> = emptyList(),
)

data class ApproachUi(val view: ApproachView, val sentence: String)
