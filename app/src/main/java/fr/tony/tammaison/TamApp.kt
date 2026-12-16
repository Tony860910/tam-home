package fr.tony.tammaison

import android.app.Application
import android.content.Context
import fr.tony.tammaison.data.NetworkMonitor
import fr.tony.tammaison.data.gtfs.GtfsRepository
import fr.tony.tammaison.data.gtfs.GtfsUpdateWorker
import fr.tony.tammaison.data.realtime.RealtimeRepository
import fr.tony.tammaison.geo.Geocoder
import fr.tony.tammaison.geo.LocationClient
import fr.tony.tammaison.geo.WalkParams
import fr.tony.tammaison.routing.Planner
import fr.tony.tammaison.routing.Timetable
import fr.tony.tammaison.session.Notifier
import fr.tony.tammaison.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class TamApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        Notifier.createChannels(this)
        GtfsUpdateWorker.schedule(this)
    }
}

val Context.graph: AppGraph get() = (applicationContext as TamApp).graph

/** Dépendances de l'appli (pas de framework d'injection : l'appli est petite). */
class AppGraph(context: Context) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    val network = NetworkMonitor(context)
    val settings = SettingsRepository(context)
    val gtfs = GtfsRepository(context, http)
    val realtime = RealtimeRepository(http, context)
    val geocoder = Geocoder(http) { gtfs.cachedData }
    val location = LocationClient(context)

    private val ttMutex = Mutex()
    private var ttCache: Timetable? = null
    private var ttKey: Triple<LocalDate, Long?, WalkParams>? = null

    /** Planificateur pour le jour de [atEpoch], avec le temps réel si c'est aujourd'hui. */
    suspend fun planner(atEpoch: Long): Planner {
        val data = gtfs.get()
        val s = settings.current()
        val date = Instant.ofEpochSecond(atEpoch).atZone(ZONE).toLocalDate()
        val rt = if (date == LocalDate.now(ZONE)) realtime.get() else null
        val walk = WalkParams(speedKmh = s.walkKmh)
        val tt = ttMutex.withLock {
            val key = Triple(date, rt?.fetchedAt, walk)
            ttCache?.takeIf { ttKey == key && it.data === data } ?: withContext(Dispatchers.Default) {
                Timetable.build(data, date, ZONE, rt, walk)
            }.also { ttCache = it; ttKey = key }
        }
        return Planner(tt, s.marginMin * 60)
    }

    companion object {
        val ZONE: ZoneId = ZoneId.of("Europe/Paris")
    }
}
