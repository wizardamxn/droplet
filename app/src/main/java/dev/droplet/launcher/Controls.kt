package dev.droplet.launcher

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The switches and sliders of the panel.
 *
 * Wi-Fi and Bluetooth switch directly because this app targets Android 9: newer Android versions still allow that
 * for apps made for it. Location and battery saver need WRITE_SECURE_SETTINGS, which only a computer can grant.
 * When the phone refuses Wi-Fi or Bluetooth anyway, [SwitchHelper] does it if a computer has started it.
 */
@Suppress("DEPRECATION")
class Controls(
    private val activity: Activity,
    private val ui: Handler,
    private val changed: () -> Unit,
    /** A switch was accepted, but nothing happened in time. */
    private val ignored: (id: String) -> Unit
) {

    /** What a press led to. */
    enum class Answer { DONE, ALLOW_WRITING, NEEDS_COMPUTER, REFUSED, NO_TORCH, CAMERA_BUSY, DO_NOT_DISTURB }

    /** Why the phone turned a switch down, as far as an app can tell. */
    enum class Block { AIRPLANE, HOTSPOT, PERMISSION, UNKNOWN }

    /** The phone's own words about the last refusal, if it gave any. */
    var refusal = ""
        private set

    private val camera = activity.getSystemService(CameraManager::class.java)
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val wifi = activity.applicationContext.getSystemService(WifiManager::class.java)
    private val bluetooth: BluetoothAdapter? = activity.getSystemService(BluetoothManager::class.java)?.adapter
    private val torchId: String? = try {
        camera.cameraIdList.firstOrNull {
            val about = camera.getCameraCharacteristics(it)
            about.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                about.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    } catch (e: Exception) {
        // Some phones report no camera while it is busy.
        null
    }
    private var torchOn = false

    /** A switch that was pressed and has not finished yet: what it will be, and until when to believe that. */
    private class Wish(val on: Boolean, val until: Long)

    private val wishes = HashMap<String, Wish>()

    /** How often each slow switch was pressed, so only the last press is checked. */
    private val asked = HashMap<String, Int>()
    private var listening = false

    private val torch = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id != torchId) return
            torchOn = enabled
            changed()
        }
    }

    private val news = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = changed()
    }

    private val written = object : ContentObserver(ui) {
        override fun onChange(self: Boolean) = changed()
    }

    fun start() {
        listening = true
        camera.registerTorchCallback(torch, ui)
        activity.registerReceiver(news, IntentFilter().apply {
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        })
        for (name in listOf(Settings.System.ACCELEROMETER_ROTATION, Settings.System.SCREEN_BRIGHTNESS)) {
            activity.contentResolver.registerContentObserver(Settings.System.getUriFor(name), false, written)
        }
    }

    fun stop() {
        listening = false
        camera.unregisterTorchCallback(torch)
        activity.unregisterReceiver(news)
        activity.contentResolver.unregisterContentObserver(written)
        wishes.clear()
    }

    // ---- what is on ----

    fun isOn(id: String): Boolean = when (id) {
        "wifi" -> wifi?.wifiState == WifiManager.WIFI_STATE_ENABLED
        "bluetooth" -> bluetooth?.isEnabled == true
        "torch" -> torchOn
        "sound" -> audio.ringerMode == AudioManager.RINGER_MODE_NORMAL
        "rotate" -> system(Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        "location" -> activity.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
        "saver" -> activity.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        else -> false
    }

    val vibrates: Boolean get() = audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE

    fun list(ids: List<String>): List<Control> = ids.map { id ->
        val real = isOn(id)
        val wish = wishes[id]
        val waiting = wish != null && wish.on != real && SystemClock.elapsedRealtime() < wish.until
        if (wish != null && !waiting) wishes.remove(id)
        val on = if (waiting) wish!!.on else real
        val glyph = if (id == "sound" && vibrates) "vibrate" else if (id in NAMES) id else "settings"
        val label = when {
            waiting -> if (on) "Turning on" else "Turning off"
            id == "sound" -> if (on) "Sound on" else if (vibrates) "Vibrate" else "Silent"
            else -> NAMES[id] ?: "Settings"
        }
        Control(id, glyph, label, on)
    }

    private fun system(name: String, other: Int) = Settings.System.getInt(activity.contentResolver, name, other)

    // ---- switching ----

    fun press(id: String): Answer {
        val on = !(wishes[id]?.takeIf { SystemClock.elapsedRealtime() < it.until }?.on ?: isOn(id))
        val answer = when (id) {
            "wifi" -> directly(id, on) { wifi != null && wifi.setWifiEnabled(on) }
            "bluetooth" -> directly(id, on) { bluetooth != null && if (on) bluetooth.enable() else bluetooth.disable() }
            "location" -> secretly {
                Settings.Secure.putInt(
                    activity.contentResolver, Settings.Secure.LOCATION_MODE,
                    if (on) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF
                )
            }
            "saver" -> secretly { Settings.Global.putInt(activity.contentResolver, "low_power", if (on) 1 else 0) }
            "torch" -> switchTorch()
            "sound" -> switchSound()
            "rotate" -> if (!canWrite()) Answer.ALLOW_WRITING else {
                Settings.System.putInt(activity.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
                Answer.DONE
            }
            else -> {
                openPage(id)
                Answer.DONE
            }
        }
        if (answer == Answer.DONE && id in SLOW) {
            val turn = (asked[id] ?: 0) + 1
            asked[id] = turn
            wishes[id] = Wish(on, SystemClock.elapsedRealtime() + PATIENCE)
            ui.postDelayed({
                // If the phone did not follow in time, show how it really is.
                changed()
                val last = asked[id]
                if (last == turn && listening && isOn(id) != on) {
                    SwitchHelper.lost()
                    ignored(id)
                }
            }, PATIENCE + 50)
        }
        changed()
        return answer
    }

    /** Switches as an app, or through the helper if the phone does not let apps do it. */
    private fun directly(id: String, on: Boolean, job: () -> Boolean): Answer {
        if (attempt(job)) return Answer.DONE
        if (!SwitchHelper.ready) return Answer.REFUSED
        SwitchHelper.ask("$id-${if (on) "on" else "off"}")
        return Answer.DONE
    }

    private fun attempt(job: () -> Boolean): Boolean = try {
        refusal = ""
        job()
    } catch (e: SecurityException) {
        refusal = e.message.orEmpty()
        false
    }

    /** These are the reasons in Android's own code. A phone maker can add more. */
    fun whyRefused(id: String): Block {
        val global = Settings.Global.getInt(activity.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
        return when {
            id == "wifi" && global != 0 -> Block.AIRPLANE
            id == "wifi" && hotspotOn() -> Block.HOTSPOT
            refusal.isNotEmpty() || id == "wifi" && !mayChangeWifi() -> Block.PERMISSION
            else -> Block.UNKNOWN
        }
    }

    private fun hotspotOn(): Boolean = try {
        WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wifi) == true
    } catch (e: ReflectiveOperationException) {
        // Not every phone tells apps.
        false
    }

    private fun mayChangeWifi(): Boolean = try {
        val mode = activity.getSystemService(AppOpsManager::class.java)
            .checkOpNoThrow("android:change_wifi_state", Process.myUid(), activity.packageName)
        mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
    } catch (e: RuntimeException) {
        true
    }

    private fun secretly(job: () -> Boolean): Answer {
        if (!hasComputerPermission()) return Answer.NEEDS_COMPUTER
        return if (attempt(job)) Answer.DONE else Answer.REFUSED
    }

    /** Given by the setup on a computer. */
    fun hasComputerPermission() =
        activity.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun switchTorch(): Answer {
        val id = torchId ?: return Answer.NO_TORCH
        return try {
            camera.setTorchMode(id, !torchOn)
            Answer.DONE
        } catch (e: CameraAccessException) {
            Answer.CAMERA_BUSY
        } catch (e: IllegalArgumentException) {
            Answer.NO_TORCH
        }
    }

    private fun switchSound(): Answer = try {
        // Full silence needs an extra permission, so this switches between sound and vibration.
        audio.ringerMode = if (isOn("sound")) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
        Answer.DONE
    } catch (e: SecurityException) {
        Answer.DO_NOT_DISTURB
    }

    /** The phone's own page for a switch, for example to choose another Wi-Fi network. */
    fun openPage(id: String) {
        val action = when (id) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "rotate" -> Settings.ACTION_DISPLAY_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "saver" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        try {
            activity.startActivity(Intent(action))
        } catch (e: RuntimeException) {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    // ---- sliders ----

    fun canWrite() = Settings.System.canWrite(activity)

    fun askToWrite() {
        val page = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${activity.packageName}"))
        try {
            activity.startActivity(page)
        } catch (e: RuntimeException) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS))
        }
    }

    /** Eyes notice changes more in the dark, so the slider is finer at the low end. */
    var brightness: Float
        get() = ((system(Settings.System.SCREEN_BRIGHTNESS, 128) - 1) / 254f).coerceIn(0f, 1f).pow(1 / 2.2f)
        set(value) {
            if (!canWrite()) return
            val r = activity.contentResolver
            val level = 1 + (254 * value.pow(2.2f)).roundToInt()
            if (level == system(Settings.System.SCREEN_BRIGHTNESS, -1)) return
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, level)
        }

    var volume: Float
        get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / most
        set(value) {
            val level = (value * most).roundToInt()
            try {
                if (level != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
                }
            } catch (e: SecurityException) {
                // Do Not Disturb can block this. The slider goes back by itself.
            }
        }

    private val most: Float get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1).toFloat()

    companion object {
        private const val PATIENCE = 6000L
        private val SLOW = setOf("wifi", "bluetooth", "location", "saver")
        private val NAMES = mapOf(
            "wifi" to "Wi-Fi", "bluetooth" to "Bluetooth", "torch" to "Torch", "sound" to "Sound",
            "rotate" to "Rotate", "location" to "Location", "saver" to "Saver", "settings" to "Settings"
        )
    }
}
