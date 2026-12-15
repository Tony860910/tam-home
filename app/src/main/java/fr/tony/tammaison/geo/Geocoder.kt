package fr.tony.tammaison.geo

import fr.tony.tammaison.settings.Place
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/**
 * Géocodage via l'API Adresse de l'État (Base Adresse Nationale), gratuite et sans clé.
 * Seul le texte saisi est envoyé ; la position GPS reste sur le téléphone.
 */
class Geocoder(private val http: OkHttpClient) {

    suspend fun search(query: String): List<Place> = withContext(Dispatchers.IO) {
        val url = "https://api-adresse.data.gouv.fr/search/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "6")
            // Priorité aux résultats autour de Montpellier (centre-ville, pas ta position).
            .addQueryParameter("lat", "43.6109")
            .addQueryParameter("lon", "3.8772")
            .build()
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Recherche d'adresse impossible (HTTP ${resp.code})")
            val features = JSONObject(resp.body!!.string()).getJSONArray("features")
            (0 until features.length()).map { i ->
                val f = features.getJSONObject(i)
                val coords = f.getJSONObject("geometry").getJSONArray("coordinates")
                Place(f.getJSONObject("properties").getString("label"), coords.getDouble(1), coords.getDouble(0))
            }
        }
    }
}
