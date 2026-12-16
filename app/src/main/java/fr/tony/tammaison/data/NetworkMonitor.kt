package fr.tony.tammaison.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * État « en ligne / hors ligne » vu depuis la connectivité système (pas d'inférence d'erreurs réseau).
 * Le callback vit toute la durée du process : [NetworkMonitor] est instancié une fois dans
 * [fr.tony.tammaison.AppGraph], sans déregistrement.
 *
 * La capacité [NetworkCapabilities.NET_CAPABILITY_INTERNET] est requise, sans exiger VALIDATED :
 * un portail captif doit rester « en ligne » — ses échecs de fetch sont couverts par le repli
 * `validUntil` du dépôt temps réel.
 */
class NetworkMonitor(context: Context) {

    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private val _online = MutableStateFlow(hasInternet())
    val online: StateFlow<Boolean> = _online

    init {
        cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _online.value = true
            }

            override fun onLost(network: Network) {
                _online.value = hasInternet()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                _online.value = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        })
    }

    private fun hasInternet(): Boolean {
        val network = cm?.activeNetwork ?: return false
        return cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
}