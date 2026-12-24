package app.megadownloader

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.StorageVolumeBuilder

/** Robolectric이 비워 둔 것을 채워, 저장소가 있고 Wi-Fi에 연결된 보통의 기기로 만든다. */
object Device {
    fun prepare(app: Application) {
        val volume = StorageVolumeBuilder(
            "primary",
            Environment.getExternalStorageDirectory(),
            "Internal storage",
            Process.myUserHandle(),
            Environment.MEDIA_MOUNTED,
        ).setIsPrimary(true).setIsEmulated(true).build()
        shadowOf(app.getSystemService(StorageManager::class.java)).addStorageVolume(volume)
        ShadowEnvironment.addExternalDir("primary")
        connect(app)
    }

    fun connect(app: Application, metered: Boolean = false) {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        with(shadowOf(capabilities)) {
            addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (!metered) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
        val network = manager.activeNetwork!!
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        shadowOf(manager).networkCallbacks.forEach { it.onCapabilitiesChanged(network, capabilities) }
    }
}
