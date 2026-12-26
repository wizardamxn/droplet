package dev.droplet.launcher

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler

/** What the phone is connected to, for the status bar. Reads no names and no addresses. */
@Suppress("DEPRECATION")
class PhoneLink(context: Context, private val ui: Handler, private val changed: () -> Unit) {

    private val net = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private var listening = false

    private val watcher = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
    }

    fun start() {
        if (listening) return
        listening = try {
            net.registerDefaultNetworkCallback(watcher, ui)
            true
        } catch (e: RuntimeException) {
            // Too many apps are listening. The line is then only refreshed by other news.
            false
        }
    }

    fun stop() {
        if (!listening) return
        listening = false
        net.unregisterNetworkCallback(watcher)
    }

    private fun has(transport: Int): Boolean = try {
        net.allNetworks.any { net.getNetworkCapabilities(it)?.hasTransport(transport) == true }
    } catch (e: RuntimeException) {
        false
    }

    /** 0 to 3 while connected to Wi-Fi, otherwise -1. */
    val wifiLevel: Int
        get() {
            if (!has(NetworkCapabilities.TRANSPORT_WIFI)) return -1
            val strength = try { wifi?.connectionInfo?.rssi } catch (e: RuntimeException) { null } ?: return 3
            return if (strength <= -120) 3 else WifiManager.calculateSignalLevel(strength, 4)
        }

    val vpn: Boolean get() = has(NetworkCapabilities.TRANSPORT_VPN)

    /** Mobile data is what carries the connection right now. */
    val onMobile: Boolean
        get() = try {
            net.getNetworkCapabilities(net.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        } catch (e: RuntimeException) {
            false
        }

    val headset: Boolean
        get() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EARS }

    private companion object {
        val EARS = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET
        )
    }
}
