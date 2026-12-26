package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager

/** How strong the mobile network is and of which kind, for the status bar. Needs no permission that has to be asked for. */
@Suppress("DEPRECATION")
class PhoneSignal(private val context: Context, private val changed: () -> Unit) {

    private val main: TelephonyManager? = context.getSystemService(TelephonyManager::class.java)

    /** The SIM card that carries the data. With two cards that is not always the first one. */
    private var phone: TelephonyManager? = main
    private var sim = NONE
    private var ears: Ears? = null
    private var strength = 0

    // See NetworkKind for these.
    private var before = 0
    private var shown = 0
    private var extra = 0

    /** 0 to 4, or -1 when there is no SIM card or airplane mode is on. */
    val level: Int
        get() {
            val off = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            return if (off || !hasSim) -1 else strength.coerceIn(0, 4)
        }

    val hasSim: Boolean get() = phone?.simState == TelephonyManager.SIM_STATE_READY

    /** "5G", "4G+", "4G", "3G", "2G", or nothing if the phone does not say. */
    val kind: String get() = NetworkKind.of(now(), shown, extra, before)

    /** All that the phone reports, for finding out why the status bar shows something else than the phone does. */
    fun report() = "$kind from ${now()}, $shown+$extra, $before, SIM $sim of ${simNow()}"

    /** Asks the phone. From Android 13 that needs no more than a permission that every app gets. */
    @SuppressLint("MissingPermission")
    private fun now(): Int = if (Build.VERSION.SDK_INT < 33) 0 else try {
        phone?.dataNetworkType ?: 0
    } catch (e: RuntimeException) {
        0
    }

    /** What is heard about one SIM card. Android ties a listener to its card, so another card needs a new one. */
    private inner class Ears : PhoneStateListener() {
        private val mine: Boolean get() = ears === this

        @Deprecated("Deprecated in Java")
        override fun onSignalStrengthsChanged(signal: SignalStrength) {
            if (!mine) return
            strength = signal.level
            // The kind of network may have changed too, and not every phone says so.
            changed()
        }

        @Deprecated("Deprecated in Java")
        override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
            if (!mine) return
            before = networkType
            changed()
        }
    }

    /** From Android 11 a phone says what it wants to be shown. Some refuse, so this one listens on its own. */
    private var display: PhoneStateListener? = null

    private fun displayEars(): PhoneStateListener? = if (Build.VERSION.SDK_INT >= 30) object : PhoneStateListener() {
        @SuppressLint("MissingPermission")
        @Deprecated("Deprecated in Java")
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
            if (display !== this) return
            shown = info.networkType
            extra = info.overrideNetworkType
            changed()
        }
    } else null

    private fun simNow(): Int = try {
        val active = if (Build.VERSION.SDK_INT >= 30) SubscriptionManager.getActiveDataSubscriptionId() else NONE
        if (active != NONE) active else SubscriptionManager.getDefaultDataSubscriptionId()
    } catch (e: RuntimeException) {
        NONE
    }

    fun start() {
        stop()
        sim = simNow()
        phone = if (sim == NONE) main else main?.createForSubscriptionId(sim) ?: main
        before = 0
        shown = 0
        extra = 0
        ears = Ears().also { listen(it, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_DATA_CONNECTION_STATE) }
        display = displayEars()?.also { listen(it, LISTEN_DISPLAY) }
    }

    fun stop() {
        ears?.let { listen(it, PhoneStateListener.LISTEN_NONE) }
        display?.let { listen(it, PhoneStateListener.LISTEN_NONE) }
        ears = null
        display = null
    }

    /** Call this now and then. If the data moved to the other SIM card, this follows. */
    fun check() {
        if (ears != null && simNow() != sim) start()
    }

    private fun listen(who: PhoneStateListener, what: Int) {
        try {
            phone?.listen(who, what)
        } catch (e: RuntimeException) {
            // Some phones keep this for themselves. That part of the status bar then stays empty.
        }
    }

    private companion object {
        const val NONE = SubscriptionManager.INVALID_SUBSCRIPTION_ID

        /** PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED, which older phones do not know. */
        const val LISTEN_DISPLAY = 0x00100000
    }
}
