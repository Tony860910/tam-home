package fr.tony.tammaison.data.realtime

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Flux TripUpdate de la TaM, mis en cache [maxAgeSec] secondes. En cas d'erreur, renvoie le dernier
 * snapshot connu tant qu'il couvre le futur ([RealtimeSnapshot.validUntil]) ; au-delà, l'horaire
 * théorique prend le relais.
 *
 * L'horodatage de la dernière récupération réussie est conservé entre les lancements (prefs) :
 * la ligne d'état de l'accueil connaît toujours la dernière actualisation quand elle existe.
 */
class RealtimeRepository(private val http: OkHttpClient, context: Context) {

    @Volatile var last: RealtimeSnapshot? = null
        private set
    private val mutex = Mutex()

    /** Dernière récupération temps réel réussie (TripUpdate ou VehiclePosition), en secondes epoch ; null = jamais. */
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _lastFetchAt = MutableStateFlow(prefs.getLong(KEY_LAST_FETCH, 0L).takeIf { it > 0 })
    val lastFetchAt: StateFlow<Long?> = _lastFetchAt

    private fun noteFetch(now: Long) {
        _lastFetchAt.value = now
        prefs.edit().putLong(KEY_LAST_FETCH, now).apply()
    }

    suspend fun get(maxAgeSec: Long = 30): RealtimeSnapshot? = mutex.withLock {
        val now = System.currentTimeMillis() / 1000
        last?.takeIf { now - it.fetchedAt < maxAgeSec && now < it.validUntil }?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(TRIP_UPDATES_URL).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use last?.takeIf { now < it.validUntil }
                    RealtimeParser.parse(resp.body!!.bytes(), now).also {
                        last = it
                        noteFetch(now)
                    }
                }
            } catch (e: Exception) {
                // Le dernier snapshot est conservé tant qu'il couvre le futur ; au-delà, l'horaire théorique.
                last?.takeIf { now < it.validUntil }
            }
        }
    }

    @Volatile private var lastVehicles: VehicleSnapshot? = null
    private val vehiclesMutex = Mutex()

    /** Positions des trams et bus (VehiclePosition.pb), cache de [maxAgeSec] secondes. */
    suspend fun vehicles(maxAgeSec: Long = 15): VehicleSnapshot? = vehiclesMutex.withLock {
        val now = System.currentTimeMillis() / 1000
        lastVehicles?.takeIf { now - it.fetchedAt < maxAgeSec }?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(VEHICLES_URL).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use lastVehicles
                    RealtimeParser.parseVehicles(resp.body!!.bytes(), now).also {
                        lastVehicles = it
                        noteFetch(now)
                    }
                }
            } catch (e: Exception) {
                lastVehicles?.takeIf { now - it.fetchedAt < 60 }
            }
        }
    }

    @Volatile private var lastAlerts: AlertSnapshot? = null
    private val alertsMutex = Mutex()

    /** Perturbations TaM (Alert.pb), cache de [maxAgeSec] secondes ; en cas d'erreur, la dernière liste de moins d'1 h. */
    suspend fun alerts(maxAgeSec: Long = 120): AlertSnapshot? = alertsMutex.withLock {
        val now = System.currentTimeMillis() / 1000
        lastAlerts?.takeIf { now - it.fetchedAt < maxAgeSec }?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(ALERTS_URL).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use lastAlerts
                    RealtimeParser.parseAlerts(resp.body!!.bytes(), now).also { lastAlerts = it }
                }
            } catch (e: Exception) {
                lastAlerts?.takeIf { now - it.fetchedAt < 3600 }
            }
        }
    }

    companion object {
        const val ALERTS_URL = "https://gtfsproxy.e-tam.fr/COMMON/Alert.pb"
        const val VEHICLES_URL = "https://gtfsproxy.e-tam.fr/COMMON/VehiclePosition.pb"
        const val TRIP_UPDATES_URL = "https://gtfsproxy.e-tam.fr/COMMON/TripUpdate.pb"
        private const val PREFS = "realtime"
        private const val KEY_LAST_FETCH = "last_fetch_at"
    }
}