package fr.tony.tammaison.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** [isStop] marque les résultats issus de la recherche par nom d'arrêt : transitoire, non persisté. */
data class Place(val label: String, val lat: Double, val lon: Double, val isStop: Boolean = false)

/** Lieu favori nommé, ex. « Travail » → 5 rue Sainte-Catherine. */
data class Favorite(val name: String, val place: Place) {
    /** Lieu utilisé comme destination : le nom du favori sert d'intitulé. */
    fun asDestination() = Place(name, place.lat, place.lon)
}

data class ScheduledTrip(
    val destination: Place,
    val arriveByEpoch: Long,
    val alarmAtEpoch: Long,
    val leaveAtEpoch: Long,
    /** Position de départ retenue au moment de la programmation (null : anciennes données). */
    val originLat: Double? = null,
    val originLon: Double? = null,
    /** Mode « partir à » : heure voulue ; null = mode « arriver avant ». */
    val departAtEpoch: Long? = null,
)

enum class AlertSound(val label: String) {
    SOUND("Sonnerie"), VIBRATE("Vibreur"), SILENT("Notification seule");
}

/** Comment prévenir avant le départ. */
data class AlertPrefs(
    /** Alertes « pars dans 10 min / 3 min » (et autres alertes du trajet : retard, descente…). */
    val before: Boolean = true,
    val beforeSound: AlertSound = AlertSound.SOUND,
    /** Allume l'écran (sortie de veille). */
    val beforeWake: Boolean = true,
    /** Alerte « pars maintenant ». */
    val atDeparture: Boolean = true,
    val nowSound: AlertSound = AlertSound.SOUND,
    val nowWake: Boolean = true,
) {
    fun sound(now: Boolean) = if (now) nowSound else beforeSound
    fun wake(now: Boolean) = if (now) nowWake else beforeWake
}

data class AppSettings(
    val home: Place?,
    val marginMin: Int,
    val walkKmh: Double,
    val scheduled: ScheduledTrip?,
    val favorites: List<Favorite> = emptyList(),
    val alerts: AlertPrefs = AlertPrefs(),
    /** Arrêts favoris (noms GTFS), affichés sur l'accueil avec leurs prochains passages. */
    val favoriteStops: List<String> = emptyList(),
)

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {

    private object K {
        val homeLabel = stringPreferencesKey("home_label")
        val homeLat = doublePreferencesKey("home_lat")
        val homeLon = doublePreferencesKey("home_lon")
        val margin = intPreferencesKey("margin_min")
        val walk = doublePreferencesKey("walk_kmh")
        val schedLabel = stringPreferencesKey("sched_label")
        val schedLat = doublePreferencesKey("sched_lat")
        val schedLon = doublePreferencesKey("sched_lon")
        val schedArrive = longPreferencesKey("sched_arrive")
        val schedAlarm = longPreferencesKey("sched_alarm")
        val schedLeave = longPreferencesKey("sched_leave")
        val schedOLat = doublePreferencesKey("sched_olat")
        val schedOLon = doublePreferencesKey("sched_olon")
        val schedDepart = longPreferencesKey("sched_depart")
        val favorites = stringPreferencesKey("favorites")
        val favoriteStops = stringPreferencesKey("favorite_stops")
        val alertSound = stringPreferencesKey("alert_sound")
        val alertWake = booleanPreferencesKey("alert_wake")
        val alertBefore = booleanPreferencesKey("alert_before")
        val alertNow = booleanPreferencesKey("alert_now")
        val alertNowSound = stringPreferencesKey("alert_now_sound")
        val alertNowWake = booleanPreferencesKey("alert_now_wake")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map { p -> p.toSettings() }

    suspend fun current(): AppSettings = flow.first()

    suspend fun setHome(place: Place) = context.dataStore.edit {
        it[K.homeLabel] = place.label; it[K.homeLat] = place.lat; it[K.homeLon] = place.lon
    }

    suspend fun setMargin(min: Int) = context.dataStore.edit { it[K.margin] = min }

    suspend fun setWalkSpeed(kmh: Double) = context.dataStore.edit { it[K.walk] = kmh }

    suspend fun setFavorites(list: List<Favorite>) = context.dataStore.edit {
        it[K.favorites] = JSONArray().apply {
            list.forEach { f ->
                put(JSONObject().put("name", f.name).put("label", f.place.label).put("lat", f.place.lat).put("lon", f.place.lon))
            }
        }.toString()
    }

    suspend fun setAlerts(a: AlertPrefs) = context.dataStore.edit {
        it[K.alertBefore] = a.before; it[K.alertSound] = a.beforeSound.name; it[K.alertWake] = a.beforeWake
        it[K.alertNow] = a.atDeparture; it[K.alertNowSound] = a.nowSound.name; it[K.alertNowWake] = a.nowWake
    }

    suspend fun setFavoriteStops(names: List<String>) = context.dataStore.edit {
        it[K.favoriteStops] = JSONArray(names).toString()
    }

    suspend fun setScheduled(trip: ScheduledTrip?) = context.dataStore.edit {
        if (trip == null) {
            it.remove(K.schedLabel); it.remove(K.schedLat); it.remove(K.schedLon)
            it.remove(K.schedArrive); it.remove(K.schedAlarm); it.remove(K.schedLeave)
            it.remove(K.schedOLat); it.remove(K.schedOLon); it.remove(K.schedDepart)
        } else {
            it[K.schedLabel] = trip.destination.label
            it[K.schedLat] = trip.destination.lat
            it[K.schedLon] = trip.destination.lon
            it[K.schedArrive] = trip.arriveByEpoch
            it[K.schedAlarm] = trip.alarmAtEpoch
            it[K.schedLeave] = trip.leaveAtEpoch
            if (trip.originLat != null && trip.originLon != null) { it[K.schedOLat] = trip.originLat; it[K.schedOLon] = trip.originLon }
            else { it.remove(K.schedOLat); it.remove(K.schedOLon) }
            if (trip.departAtEpoch != null) it[K.schedDepart] = trip.departAtEpoch else it.remove(K.schedDepart)
        }
    }

    private fun Preferences.toSettings(): AppSettings {
        val home = this[K.homeLabel]?.let { Place(it, this[K.homeLat] ?: 0.0, this[K.homeLon] ?: 0.0) }
        val sched = this[K.schedLabel]?.let {
            ScheduledTrip(
                Place(it, this[K.schedLat] ?: 0.0, this[K.schedLon] ?: 0.0),
                this[K.schedArrive] ?: 0L, this[K.schedAlarm] ?: 0L, this[K.schedLeave] ?: 0L,
                this[K.schedOLat], this[K.schedOLon], this[K.schedDepart],
            )
        }
        val favorites = this[K.favorites]?.let { json ->
            runCatching {
                val a = JSONArray(json)
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    Favorite(o.getString("name"), Place(o.getString("label"), o.getDouble("lat"), o.getDouble("lon")))
                }
            }.getOrNull()
        } ?: emptyList()
        fun sound(n: String?) = AlertSound.entries.firstOrNull { it.name == n } ?: AlertSound.SOUND
        val alerts = AlertPrefs(
            before = this[K.alertBefore] ?: true,
            beforeSound = sound(this[K.alertSound]),
            beforeWake = this[K.alertWake] ?: true,
            atDeparture = this[K.alertNow] ?: true,
            nowSound = sound(this[K.alertNowSound] ?: this[K.alertSound]),
            nowWake = this[K.alertNowWake] ?: this[K.alertWake] ?: true,
        )
        val favoriteStops = this[K.favoriteStops]?.let { json ->
            runCatching { JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull()
        } ?: emptyList()
        return AppSettings(home, this[K.margin] ?: 1, this[K.walk] ?: 4.8, sched, favorites, alerts, favoriteStops)
    }
}
