package dev.droplet.launcher

import android.content.Context
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyManager

/** How strong the mobile network is, for the status line. Needs no permission. */
@Suppress("DEPRECATION")
class PhoneSignal(private val context: Context, private val changed: () -> Unit) {

    private val phone: TelephonyManager? = context.getSystemService(TelephonyManager::class.java)
    private var strength = 0

    /** 0 to 4, or -1 when there is no SIM card or airplane mode is on. */
    val level: Int
        get() {
            val off = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            return if (off || phone?.simState != TelephonyManager.SIM_STATE_READY) -1 else strength.coerceIn(0, 4)
        }

    private val listener = object : PhoneStateListener() {
        @Deprecated("Deprecated in Java")
        override fun onSignalStrengthsChanged(signal: SignalStrength) {
            strength = signal.level
            changed()
        }
    }

    fun start() = listen(PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
    fun stop() = listen(PhoneStateListener.LISTEN_NONE)

    private fun listen(what: Int) {
        try {
            phone?.listen(listener, what)
        } catch (e: RuntimeException) {
            // Some phones keep this for themselves. The bars then stay empty.
        }
    }
}
