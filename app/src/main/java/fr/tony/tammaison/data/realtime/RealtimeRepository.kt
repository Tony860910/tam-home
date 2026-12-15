package fr.tony.tammaison.data.realtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Flux TripUpdate de la TaM, mis en cache [maxAgeSec] secondes. En cas d'erreur, renvoie le dernier connu. */
class RealtimeRepository(private val http: OkHttpClient) {

    @Volatile var last: RealtimeSnapshot? = null
        private set
    private val mutex = Mutex()

    suspend fun get(maxAgeSec: Long = 30): RealtimeSnapshot? = mutex.withLock {
        val now = System.currentTimeMillis() / 1000
        last?.takeIf { now - it.fetchedAt < maxAgeSec }?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(TRIP_UPDATES_URL).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use last
                    RealtimeParser.parse(resp.body!!.bytes(), now).also { last = it }
                }
            } catch (e: Exception) {
                // Données de plus de 5 min : on préfère l'horaire théorique.
                last?.takeIf { now - it.fetchedAt < 300 }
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
                    RealtimeParser.parseVehicles(resp.body!!.bytes(), now).also { lastVehicles = it }
                }
            } catch (e: Exception) {
                lastVehicles?.takeIf { now - it.fetchedAt < 60 }
            }
        }
    }

    companion object {
        const val VEHICLES_URL = "https://gtfsproxy.e-tam.fr/COMMON/VehiclePosition.pb"
        const val TRIP_UPDATES_URL = "https://gtfsproxy.e-tam.fr/COMMON/TripUpdate.pb"
    }
}
