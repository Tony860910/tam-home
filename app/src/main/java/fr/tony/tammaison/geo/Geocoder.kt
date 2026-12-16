package fr.tony.tammaison.geo

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.settings.Place
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Recherche de lieux en trois jambes : noms d'arrêts GTFS (local), API Adresse de l'État
 * (Base Adresse Nationale, gratuite et sans clé), puis Nominatim/OpenStreetMap en repli
 * pour les POI (« Belaroïa Hôtel »…) que ni BAN ni le GTFS ne connaissent.
 * Seul le texte saisi est envoyé ; la position GPS reste sur le téléphone.
 */
class Geocoder(
    private val http: OkHttpClient,
    private val stops: () -> GtfsData?,
) {

    /** [refLat]/[refLon] : point de référence pour la proximité des arrêts (null : centre de Montpellier). */
    suspend fun search(query: String, refLat: Double? = null, refLon: Double? = null): List<Place> =
        withContext(Dispatchers.IO) {
            // Arrêts en premier ; le GTFS n'est jamais téléchargé ici (cache-seul).
            val local = try {
                stops()?.let {
                    StopSearch.matches(it, query, refLat ?: StopSearch.CENTER_LAT, refLon ?: StopSearch.CENTER_LON)
                } ?: emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            val ban = try {
                banSearch(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (local.isEmpty()) throw e else emptyList()
            }
            // Troisième jambe : les POI (hôtels, monuments…) n'existent ni dans BAN ni dans le GTFS.
            // Elle ne tourne que si les deux premières sont vides : pas de coût sur les recherches classiques.
            val pois = if (local.isEmpty() && ban.isEmpty()) {
                nominatimSearch(query, refLat ?: StopSearch.CENTER_LAT, refLon ?: StopSearch.CENTER_LON)
            } else {
                emptyList()
            }
            (local + ban + pois).distinctBy { StopSearch.normalize(it.label) }.take(MAX_RESULTS)
        }

    private fun nominatimSearch(query: String, refLat: Double, refLon: Double): List<Place> {
        val span = 0.2
        val url = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("limit", "4")
            .addQueryParameter("countrycodes", "fr")
            // Biais autour du point de référence, sans bornage (un POI juste hors zone reste trouvable).
            .addQueryParameter("viewbox", "${refLon - span},${refLat - span},${refLon + span},${refLat + span}")
            .addQueryParameter("bounded", "0")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "TaM-Home appli perso").build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Recherche de lieu impossible (HTTP ${resp.code})")
            val features = JSONArray(resp.body!!.string())
            (0 until features.length()).map { i ->
                val f = features.getJSONObject(i)
                val name = f.optString("name").ifBlank { f.getString("display_name").substringBefore(',') }
                Place(name, f.getString("lat").toDouble(), f.getString("lon").toDouble())
            }
        }
    }

    private fun banSearch(query: String): List<Place> {
        val url = "https://api-adresse.data.gouv.fr/search/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "6")
            // Priorité aux résultats autour de Montpellier (centre-ville, pas ta position).
            .addQueryParameter("lat", "${StopSearch.CENTER_LAT}")
            .addQueryParameter("lon", "${StopSearch.CENTER_LON}")
            .build()
        return http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Recherche d'adresse impossible (HTTP ${resp.code})")
            val features = JSONObject(resp.body!!.string()).getJSONArray("features")
            (0 until features.length()).map { i ->
                val f = features.getJSONObject(i)
                val coords = f.getJSONObject("geometry").getJSONArray("coordinates")
                Place(f.getJSONObject("properties").getString("label"), coords.getDouble(1), coords.getDouble(0))
            }
        }
    }

    private companion object {
        const val MAX_RESULTS = 8
    }
}