package dev.droplet.launcher

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.TelephonyManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The switches and sliders of the panel.
 *
 * Wi-Fi and Bluetooth switch directly because this app targets Android 9: newer Android versions still allow that
 * for apps made for it. Location and battery saver need WRITE_SECURE_SETTINGS, which only a computer can grant.
 * Mobile data, airplane mode, dark mode, NFC and the hotspot belong to Android alone, so only [SwitchHelper] can switch them.
 * It also takes over Wi-Fi and Bluetooth on phones that refuse those.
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
    enum class Answer {
        DONE, ALLOW_WRITING, ALLOW_QUIET, NEEDS_COMPUTER, NEEDS_HELPER, REFUSED, NO_TORCH, CAMERA_BUSY, DO_NOT_DISTURB, OPEN_APP, CHARGING
    }

    /** Why the phone turned a switch down, as far as an app can tell. */
    enum class Block { AIRPLANE, HOTSPOT, PERMISSION, UNKNOWN }

    /** The phone's own words about the last refusal, if it gave any. */
    var refusal = ""
        private set

    private val camera = activity.getSystemService(CameraManager::class.java)
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val notes = activity.getSystemService(NotificationManager::class.java)
    private val power = activity.getSystemService(PowerManager::class.java)
    private val places = activity.getSystemService(LocationManager::class.java)
    private val alarms = activity.getSystemService(AlarmManager::class.java)
    private val phone: TelephonyManager? = activity.getSystemService(TelephonyManager::class.java)
    private val wifi = activity.applicationContext.getSystemService(WifiManager::class.java)
    private val bluetooth: BluetoothAdapter? = activity.getSystemService(BluetoothManager::class.java)?.adapter
    private val nfc: NfcAdapter? = try { NfcAdapter.getDefaultAdapter(activity) } catch (e: RuntimeException) { null }
    private val memory = activity.getSharedPreferences("controls", Context.MODE_PRIVATE)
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

    /** The switches that make sense on this phone, in the usual order. */
    val available: List<String> = Theme.CONTROLS.filter {
        when (it) {
            "data" -> activity.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
            "nfc" -> nfc != null
            "torch" -> torchId != null
            "bluetooth" -> bluetooth != null
            else -> true
        }
    }

    /** A switch that was pressed and has not finished yet: what it will be, and until when to believe that. */
    private class Wish(val on: Boolean, val until: Long)

    private val wishes = HashMap<String, Wish>()

    /** How often each slow switch was pressed, so only the last press is checked. */
    private val asked = HashMap<String, Int>()
    private var listening = false

    /** When the helper was asked for a switch, for those it was asked for. */
    private val handed = HashMap<String, Long>()

    /** True if the last switch that did not follow had been given to a helper that is not there any more. */
    var helperGone = false
        private set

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
            addAction(WifiManager.RSSI_CHANGED_ACTION)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        })
        val watched = listOf(
            Settings.System.ACCELEROMETER_ROTATION, Settings.System.SCREEN_BRIGHTNESS,
            Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_OFF_TIMEOUT
        ).map { Settings.System.getUriFor(it) } + Settings.Global.getUriFor("mobile_data")
        for (place in watched) activity.contentResolver.registerContentObserver(place, false, written)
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
        "data" -> dataOn()
        "bluetooth" -> bluetooth?.isEnabled == true
        "airplane" -> global(Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        "torch" -> torchOn
        "sound" -> audio.ringerMode == AudioManager.RINGER_MODE_NORMAL
        "dnd" -> notes.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        "rotate" -> system(Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        "dark" -> activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        "location" -> places?.isLocationEnabled == true
        "saver" -> power?.isPowerSaveMode == true
        "hotspot" -> hotspotOn()
        "auto" -> system(Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        "sync" -> ContentResolver.getMasterSyncAutomatically()
        "awake" -> system(Settings.System.SCREEN_OFF_TIMEOUT, 0) >= LONG
        "nfc" -> try { nfc?.isEnabled == true } catch (e: RuntimeException) { false }
        "alarm" -> alarms?.nextAlarmClock != null
        else -> false
    }

    val vibrates: Boolean get() = audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE
    val silent: Boolean get() = audio.ringerMode == AudioManager.RINGER_MODE_SILENT

    private fun dataOn(): Boolean = try {
        phone?.isDataEnabled == true
    } catch (e: RuntimeException) {
        global("mobile_data", 1) == 1
    }

    /** Lists the switches with these names, in this order. */
    fun list(ids: List<String>): List<Control> = ids.filter { it in available }.map { id ->
        val real = isOn(id)
        val wish = wishes[id]
        val waiting = wish != null && wish.on != real && SystemClock.elapsedRealtime() < wish.until
        if (wish != null && !waiting) wishes.remove(id)
        val on = if (waiting) wish!!.on else real
        val glyph = when {
            id == "sound" && vibrates -> "vibrate"
            id == "sound" && silent -> "silent"
            else -> id
        }
        val label = when {
            waiting -> if (on) "Turning on" else "Turning off"
            id == "sound" -> if (on) "Sound on" else if (vibrates) "Vibrate" else "Silent"
            id == "alarm" -> nextAlarm() ?: "Alarm"
            else -> NAMES[id] ?: id
        }
        Control(id, glyph, label, on)
    }

    private fun nextAlarm(): String? {
        val at = alarms?.nextAlarmClock?.triggerTime ?: return null
        val day = android.text.format.DateFormat.is24HourFormat(activity)
        return SimpleDateFormat(if (day) "H:mm" else "h:mm a", Locale.getDefault()).format(Date(at))
    }

    private fun system(name: String, other: Int) = Settings.System.getInt(activity.contentResolver, name, other)
    private fun global(name: String, other: Int) = Settings.Global.getInt(activity.contentResolver, name, other)

    // ---- switching ----

    fun press(id: String): Answer {
        handed.remove(id)
        val on = !(wishes[id]?.takeIf { SystemClock.elapsedRealtime() < it.until }?.on ?: isOn(id))
        val answer = when (id) {
            "wifi" -> directly(id, on) { wifi != null && wifi.setWifiEnabled(on) }
            "bluetooth" -> directly(id, on) { bluetooth != null && if (on) bluetooth.enable() else bluetooth.disable() }
            in HELPED -> throughHelper(id, on)
            "location" -> secretly {
                Settings.Secure.putInt(
                    activity.contentResolver, Settings.Secure.LOCATION_MODE,
                    if (on) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF
                )
            }
            // Android refuses this while charging, but would remember the wish.
            "saver" -> if (on && charging()) Answer.CHARGING else secretly { Settings.Global.putInt(activity.contentResolver, "low_power", if (on) 1 else 0) }
            "torch" -> switchTorch()
            "sound" -> switchSound()
            "dnd" -> switchQuiet(on)
            "rotate" -> write { put(Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0) }
            "auto" -> write {
                put(
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (on) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
            }
            "awake" -> write { stayAwake(on) }
            "sync" -> {
                ContentResolver.setMasterSyncAutomatically(on)
                Answer.DONE
            }
            "camera", "calculator" -> Answer.OPEN_APP
            else -> {
                openPage(id)
                Answer.DONE
            }
        }
        if (answer == Answer.DONE && id in SLOW) {
            // Airplane mode switches the radios itself, so an earlier wish for one of them no longer counts.
            if (id == "airplane") for (radio in RADIOS) {
                wishes.remove(radio)
                asked[radio] = (asked[radio] ?: 0) + 1
            }
            val turn = (asked[id] ?: 0) + 1
            asked[id] = turn
            wishes[id] = Wish(on, SystemClock.elapsedRealtime() + patience(id))
            ui.postDelayed({
                // If the phone did not follow in time, show how it really is.
                changed()
                val last = asked[id]
                if (last == turn && listening && isOn(id) != on) {
                    helperGone = handed[id]?.let { SwitchHelper.missing(it) } ?: false
                    ignored(id)
                }
            }, patience(id) + 50)
        }
        changed()
        return answer
    }

    /** A hotspot takes longer to start than the others. */
    private fun patience(id: String) = if (id == "hotspot") 2 * PATIENCE else PATIENCE

    private fun charging() = (activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    /** Switches as an app, or through the helper if the phone does not let apps do it. */
    private fun directly(id: String, on: Boolean, job: () -> Boolean): Answer {
        if (attempt(job)) return Answer.DONE
        return if (throughHelper(id, on) == Answer.DONE) Answer.DONE else Answer.REFUSED
    }

    private fun throughHelper(id: String, on: Boolean): Answer {
        if (!SwitchHelper.canDo(id)) return Answer.NEEDS_HELPER
        handed[id] = SwitchHelper.ask("$id-${if (on) "on" else "off"}")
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
    fun whyRefused(id: String): Block = when {
        id == "wifi" && isOn("airplane") -> Block.AIRPLANE
        id == "wifi" && hotspotOn() -> Block.HOTSPOT
        refusal.isNotEmpty() || id == "wifi" && !mayChangeWifi() -> Block.PERMISSION
        else -> Block.UNKNOWN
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

    private fun write(job: () -> Unit): Answer {
        if (!canWrite()) return Answer.ALLOW_WRITING
        job()
        return Answer.DONE
    }

    private fun put(name: String, value: Int) = Settings.System.putInt(activity.contentResolver, name, value)

    /** Keeps the screen on for half an hour at a time, and remembers how long it was before. */
    private fun stayAwake(on: Boolean) {
        val name = Settings.System.SCREEN_OFF_TIMEOUT
        if (on) {
            memory.edit().putInt("timeout", system(name, 60_000)).apply()
            put(name, LONG)
        } else {
            put(name, memory.getInt("timeout", 60_000).takeIf { it < LONG } ?: 60_000)
        }
    }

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
        // Full silence is what Do Not Disturb is for, so this switches between sound and vibration.
        audio.ringerMode = if (isOn("sound")) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
        Answer.DONE
    } catch (e: SecurityException) {
        Answer.DO_NOT_DISTURB
    }

    private fun switchQuiet(on: Boolean): Answer {
        // Android gives this together with the permission to read notifications.
        if (!notes.isNotificationPolicyAccessGranted) return Answer.ALLOW_QUIET
        return if (attempt {
                notes.setInterruptionFilter(
                    if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
                )
                true
            }) Answer.DONE else Answer.ALLOW_QUIET
    }

    /** The phone's own page for a switch, for example to choose another Wi-Fi network. */
    fun openPage(id: String) {
        val action = when (id) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "data" -> if (Build.VERSION.SDK_INT >= 28) Settings.ACTION_DATA_USAGE_SETTINGS else Settings.ACTION_WIRELESS_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "dnd" -> "android.settings.ZEN_MODE_SETTINGS"
            "rotate", "auto", "dark", "awake" -> Settings.ACTION_DISPLAY_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "saver" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "hotspot" -> "android.settings.TETHER_SETTINGS"
            "sync" -> Settings.ACTION_SYNC_SETTINGS
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "cast" -> Settings.ACTION_CAST_SETTINGS
            "alarm" -> AlarmClock.ACTION_SHOW_ALARMS
            "timer" -> AlarmClock.ACTION_SHOW_TIMERS
            "camera" -> MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
            else -> Settings.ACTION_SETTINGS
        }
        for (page in listOf(action, if (id == "hotspot") Settings.ACTION_WIRELESS_SETTINGS else Settings.ACTION_SETTINGS)) {
            try {
                activity.startActivity(Intent(page))
                return
            } catch (e: RuntimeException) {
                // This phone has no such page, so try the next one.
            }
        }
    }

    fun askForQuiet() {
        try {
            activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        } catch (e: RuntimeException) {
            openPage("dnd")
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
            val level = 1 + (254 * value.pow(2.2f)).roundToInt()
            if (level == system(Settings.System.SCREEN_BRIGHTNESS, -1)) return
            put(Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            put(Settings.System.SCREEN_BRIGHTNESS, level)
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
        private const val LONG = 30 * 60_000
        private val SLOW = setOf("wifi", "data", "bluetooth", "airplane", "dark", "nfc", "location", "saver", "hotspot")

        /** Only the helper can switch these. */
        val HELPED = setOf("data", "airplane", "dark", "nfc", "hotspot")

        private val RADIOS = setOf("wifi", "bluetooth", "data", "nfc", "hotspot")
        val NAMES = mapOf(
            "wifi" to "Wi-Fi", "data" to "Mobile data", "bluetooth" to "Bluetooth", "airplane" to "Airplane", "torch" to "Torch",
            "sound" to "Sound", "dnd" to "Quiet", "rotate" to "Rotate", "dark" to "Dark", "saver" to "Saver",
            "location" to "Location", "hotspot" to "Hotspot", "auto" to "Auto light", "sync" to "Sync", "awake" to "Stay awake",
            "nfc" to "NFC", "alarm" to "Alarm", "timer" to "Timer", "camera" to "Camera", "calculator" to "Calculator",
            "cast" to "Cast", "settings" to "Settings"
        )
    }
}
