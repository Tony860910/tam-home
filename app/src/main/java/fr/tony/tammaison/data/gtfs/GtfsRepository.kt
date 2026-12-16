package fr.tony.tammaison.data.gtfs

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Télécharge GTFS.zip, le convertit une fois en index binaire et le garde en mémoire. */
class GtfsRepository(private val context: Context, private val http: OkHttpClient) {

    sealed interface Status {
        data object Idle : Status
        data object Downloading : Status
        data object Importing : Status
        data class Ready(val importedAt: Long, val stops: Int, val trips: Int) : Status
        data class Error(val message: String) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    private val mutex = Mutex()
    @Volatile private var cached: GtfsData? = null

    /** Données déjà en mémoire, sans téléchargement (recherche de lieux : jamais de latence réseau). */
    val cachedData: GtfsData? get() = cached
    private val binFile get() = File(context.filesDir, "gtfs.bin")

    suspend fun get(): GtfsData {
        cached?.let { return it }
        return mutex.withLock {
            cached ?: withContext(Dispatchers.IO) {
                try {
                    (loadFromDisk() ?: downloadAndImport()).also(::publish)
                } catch (e: Exception) {
                    _status.value = Status.Error(e.message ?: e.javaClass.simpleName)
                    throw e
                }
            }
        }
    }

    /** Re-télécharge le réseau (mise à jour hebdomadaire). */
    suspend fun refresh() = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                publish(downloadAndImport())
            } catch (e: Exception) {
                if (cached == null) _status.value = Status.Error(e.message ?: e.javaClass.simpleName)
                throw e
            }
        }
    }

    private fun publish(data: GtfsData) {
        cached = data
        _status.value = Status.Ready(data.importedAt, data.stopCount, data.tripIds.size)
    }

    private fun loadFromDisk(): GtfsData? {
        if (!binFile.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(GZIPInputStream(binFile.inputStream()), 1 shl 16)).use { GtfsData.read(it) }
        } catch (e: Exception) {
            binFile.delete(); null
        }
    }

    private fun downloadAndImport(): GtfsData {
        _status.value = Status.Downloading
        val zip = File(context.cacheDir, "GTFS.zip")
        http.newCall(Request.Builder().url(GTFS_URL).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Téléchargement du réseau impossible (HTTP ${resp.code})")
            zip.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
        }
        _status.value = Status.Importing
        val data = GtfsImporter.import(zip)
        val tmp = File(context.filesDir, "gtfs.bin.tmp")
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(tmp.outputStream()), 1 shl 16)).use { data.write(it) }
        if (!tmp.renameTo(binFile)) throw IOException("Écriture de l'index impossible")
        zip.delete()
        return data
    }

    companion object {
        const val GTFS_URL = "https://gtfsproxy.e-tam.fr/COMMON/GTFS.zip"
    }
}
