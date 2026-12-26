package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager

/** How strong the mobile network is and of which kind, for the status bar. Needs no permission. */
@Suppress("DEPRECATION")
class PhoneSignal(private val context: Context, private val changed: () -> Unit) {

    private val phone: TelephonyManager? = context.getSystemService(TelephonyManager::class.java)
    private var strength = 0
    private var type = TelephonyManager.NETWORK_TYPE_UNKNOWN
    private var fiveG = false

    /** 0 to 4, or -1 when there is no SIM card or airplane mode is on. */
    val level: Int
        get() {
            val off = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            return if (off || phone?.simState != TelephonyManager.SIM_STATE_READY) -1 else strength.coerceIn(0, 4)
        }

    val hasSim: Boolean get() = phone?.simState == TelephonyManager.SIM_STATE_READY

    /** "5G", "4G", "3G", "2G", or nothing if the phone does not say. */
    val kind: String
        get() = when {
            fiveG || type == TelephonyManager.NETWORK_TYPE_NR -> "5G"
            type == TelephonyManager.NETWORK_TYPE_LTE -> "4G"
            type in THREE -> "3G"
            type in TWO -> "2G"
            else -> ""
        }

    private val listener = object : PhoneStateListener() {
        @Deprecated("Deprecated in Java")
        override fun onSignalStrengthsChanged(signal: SignalStrength) {
            if (signal.level == strength) return
            strength = signal.level
            changed()
        }

        @Deprecated("Deprecated in Java")
        override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
            type = networkType
            changed()
        }
    }

    /** Many 5G networks still report 4G. From Android 11 a phone can say which of the two it shows. */
    private val display: PhoneStateListener? = if (Build.VERSION.SDK_INT >= 30) object : PhoneStateListener() {
        @SuppressLint("MissingPermission")
        @Deprecated("Deprecated in Java")
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
            val over = info.overrideNetworkType
            fiveG = over == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                over == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE ||
                over == ADVANCED
            changed()
        }
    } else null

    @SuppressLint("InlinedApi")
    fun start() {
        listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_DATA_CONNECTION_STATE)
        display?.let { listen(it, PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED) }
    }

    fun stop() {
        listen(listener, PhoneStateListener.LISTEN_NONE)
        display?.let { listen(it, PhoneStateListener.LISTEN_NONE) }
    }

    private fun listen(who: PhoneStateListener, what: Int) {
        try {
            phone?.listen(who, what)
        } catch (e: RuntimeException) {
            // Some phones keep this for themselves. That part of the status bar then stays empty.
        }
    }

    private companion object {
        /** OVERRIDE_NETWORK_TYPE_NR_ADVANCED, which has a name only from Android 12. */
        const val ADVANCED = 5
        val THREE = setOf(
            TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_TD_SCDMA
        )
        val TWO = setOf(TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GSM)
    }
}
