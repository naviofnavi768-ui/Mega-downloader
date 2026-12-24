package app.megadownloader.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import app.megadownloader.core.queue.Connectivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 기기의 인터넷 연결 상태를 지켜본다. */
class NetworkMonitor(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val state = MutableStateFlow(classify(manager.getNetworkCapabilities(manager.activeNetwork)))
    val connectivity: StateFlow<Connectivity> = state.asStateFlow()

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var capabilities: NetworkCapabilities? = null
            private var blocked = false

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                capabilities = networkCapabilities
                update()
            }

            /** 데이터 절약 모드나 절전 때문에 이 앱만 막히기도 한다. */
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                this.blocked = blocked
                update()
            }

            override fun onLost(network: Network) {
                capabilities = null
                update()
            }

            private fun update() {
                state.value = if (blocked) Connectivity.OFFLINE else classify(capabilities)
            }
        })
    }

    private fun classify(capabilities: NetworkCapabilities?): Connectivity = when {
        capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Connectivity.OFFLINE
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> Connectivity.UNMETERED
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED) -> Connectivity.UNMETERED
        else -> Connectivity.METERED
    }
}
