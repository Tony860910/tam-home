package fr.tony.tammaison.session

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Une demande de trajet suivie par [TripSessionService].
 * [originLat]/[originLon] fixés = départ d'un lieu connu (la maison) sans GPS ; sinon on suit la position.
 */
data class SessionRequest(
    val destLabel: String,
    val destLat: Double,
    val destLon: Double,
    val arriveByEpoch: Long? = null,
    val originLat: Double? = null,
    val originLon: Double? = null,
    val isHome: Boolean = false,
    /** Partir à cette heure (au lieu de maintenant). Exclusif avec [arriveByEpoch]. */
    val departAtEpoch: Long? = null,
) {
    fun writeTo(intent: Intent): Intent = intent.apply {
        putExtra(X_LABEL, destLabel); putExtra(X_LAT, destLat); putExtra(X_LON, destLon)
        putExtra(X_HOME, isHome)
        arriveByEpoch?.let { putExtra(X_ARRIVE, it) }
        departAtEpoch?.let { putExtra(X_DEPART, it) }
        if (originLat != null && originLon != null) { putExtra(X_OLAT, originLat); putExtra(X_OLON, originLon) }
    }

    companion object {
        private const val X_LABEL = "dest_label"
        private const val X_LAT = "dest_lat"
        private const val X_LON = "dest_lon"
        private const val X_ARRIVE = "arrive_by"
        private const val X_OLAT = "origin_lat"
        private const val X_OLON = "origin_lon"
        private const val X_HOME = "is_home"
        private const val X_DEPART = "depart_at"

        fun fromIntent(intent: Intent): SessionRequest? {
            val label = intent.getStringExtra(X_LABEL) ?: return null
            return SessionRequest(
                destLabel = label,
                destLat = intent.getDoubleExtra(X_LAT, 0.0),
                destLon = intent.getDoubleExtra(X_LON, 0.0),
                arriveByEpoch = if (intent.hasExtra(X_ARRIVE)) intent.getLongExtra(X_ARRIVE, 0L) else null,
                originLat = if (intent.hasExtra(X_OLAT)) intent.getDoubleExtra(X_OLAT, 0.0) else null,
                originLon = if (intent.hasExtra(X_OLON)) intent.getDoubleExtra(X_OLON, 0.0) else null,
                isHome = intent.getBooleanExtra(X_HOME, false),
                departAtEpoch = if (intent.hasExtra(X_DEPART)) intent.getLongExtra(X_DEPART, 0L) else null,
            )
        }
    }
}

/** Ce que l'écran d'accueil affiche pendant une session. */
data class SessionUi(
    val request: SessionRequest,
    /** Le prochain départ et les 3 suivants. */
    val options: List<fr.tony.tammaison.routing.JourneyView> = emptyList(),
    /** Index du départ choisi dans [options], ou null tant que rien n'est choisi (on affiche la liste). */
    val selected: Int? = null,
    val warning: String? = null,
    /** Renseigné quand on est dans le tram ou le bus : l'écran passe en mode « à bord ». */
    val onBoard: fr.tony.tammaison.routing.OnBoardView? = null,
    /** Message quand il n'y a pas (encore) de trajet : « Calcul… », « En attente du GPS… », erreur. */
    val status: String? = null,
    val statusDetail: String? = null,
    /** Plan sans aucune donnée temps réel (horaire théorique seul) : à afficher « théorique ». */
    val theoretical: Boolean = false,
    /** Dernier relevé temps réel récupéré (secondes epoch) ; null = jamais. */
    val lastRealtimeAt: Long? = null,
    /** Téléphone hors ligne (connectivité système). */
    val offline: Boolean = false,
    /** Perturbations TaM sur les lignes du départ affiché. */
    val disruptions: List<fr.tony.tammaison.data.realtime.Disruption> = emptyList(),
)

object SessionState {
    private val _ui = MutableStateFlow<SessionUi?>(null)
    val ui: StateFlow<SessionUi?> = _ui
    internal fun set(value: SessionUi?) { _ui.value = value }

    /** Course choisie par l'utilisateur (null = pas de choix, on montre la liste). */
    private val _selectedTrip = MutableStateFlow<Int?>(null)
    val selectedTrip: StateFlow<Int?> = _selectedTrip
    fun select(trip: Int?) {
        _selectedTrip.value = trip
        // Mise à jour immédiate de l'écran, sans attendre le prochain calcul.
        _ui.value?.let { ui ->
            val idx = trip?.let { t -> ui.options.indexOfFirst { it.trip == t }.takeIf { it >= 0 } }
            _ui.value = ui.copy(selected = idx)
        }
    }
}
