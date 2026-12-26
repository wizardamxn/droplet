package dev.droplet.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Process
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** One installed app that can be opened. */
class AppEntry(val label: String, val info: LauncherActivityInfo) {
    val component: ComponentName get() = info.componentName
    val key: String get() = component.flattenToString()
}

/** Knows which apps are installed, and which one fits a role such as phone or camera. */
class Apps(private val context: Context) {

    private val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    private val icons = ConcurrentHashMap<String, Bitmap>()

    @Volatile var all: List<AppEntry> = emptyList()
        private set

    /** Reads the installed apps. Takes a moment, so call it away from the main thread. */
    @Synchronized fun load() {
        val order = Collator.getInstance(Locale.getDefault())
        all = launcher.getActivityList(null, Process.myUserHandle())
            .filter { it.componentName.packageName != context.packageName }
            .map { AppEntry(it.label.toString(), it) }
            .sortedWith { a, b -> order.compare(a.label, b.label) }
        icons.keys.retainAll(all.map { it.key }.toSet())
    }

    /** Counts up whenever icons may have changed. */
    @Volatile var edition = 0
        private set

    fun forgetIcons(packageName: String) {
        edition++
        for (key in icons.keys.toList()) if (key.startsWith("$packageName/")) icons.remove(key)
    }

    fun icon(app: AppEntry): Bitmap = icons.getOrPut(app.key) {
        val picture = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        val drawable = app.info.getIcon(0) ?: context.packageManager.defaultActivityIcon
        drawable.setBounds(0, 0, ICON, ICON)
        drawable.draw(Canvas(picture))
        picture
    }

    // ---- which app belongs where ----

    fun byKey(key: String): AppEntry? = all.firstOrNull { it.key == key }
    fun ofPackage(name: String): AppEntry? = all.firstOrNull { it.component.packageName == name }

    /** Finds the app for a role such as "phone", or for a package name such as "com.whatsapp". */
    fun find(role: String): AppEntry? = if ('.' in role) byPackage(role) else byRole(role)

    private fun byPackage(name: String): AppEntry? {
        val component = if ('/' in name) ComponentName.unflattenFromString(name) else null
        return all.firstOrNull { if (component != null) it.component == component else it.component.packageName == name }
    }

    private fun byRole(role: String): AppEntry? {
        val words = WORDS[role] ?: listOf(role)
        for (intent in intents(role)) {
            // First the app the user set as default, then any app that can do the job.
            val best = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            val others = context.packageManager.queryIntentActivities(intent, 0)
            for (found in listOfNotNull(best) + others) {
                val same = all.filter { it.component.packageName == found.activityInfo.packageName }
                // Phone and contacts often share one package, so prefer the entry whose name fits.
                val app = same.firstOrNull { it.matches(words) } ?: same.firstOrNull()
                if (app != null) return app
            }
        }
        return words.firstNotNullOfOrNull { word -> all.firstOrNull { it.matches(listOf(word)) } }
    }

    private fun AppEntry.matches(words: List<String>): Boolean {
        val text = "$label ${component.className}".lowercase(Locale.ROOT)
        return words.any { it in text }
    }

    private fun intents(role: String): List<Intent> = when (role) {
        "phone" -> listOf(Intent(Intent.ACTION_DIAL))
        "messages" -> listOf(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")), main(Intent.CATEGORY_APP_MESSAGING))
        "contacts" -> listOf(main(Intent.CATEGORY_APP_CONTACTS))
        "camera" -> listOf(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
        "gallery" -> listOf(main(Intent.CATEGORY_APP_GALLERY))
        "clock" -> listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS))
        "calendar" -> listOf(main(Intent.CATEGORY_APP_CALENDAR))
        "music" -> listOf(main(Intent.CATEGORY_APP_MUSIC))
        "maps" -> listOf(main(Intent.CATEGORY_APP_MAPS), Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")))
        "files" -> listOf(main("android.intent.category.APP_FILES"))
        "mail" -> listOf(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), main(Intent.CATEGORY_APP_EMAIL))
        "browser" -> listOf(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), main(Intent.CATEGORY_APP_BROWSER))
        "calculator" -> listOf(main(Intent.CATEGORY_APP_CALCULATOR))
        "settings" -> listOf(Intent(Settings.ACTION_SETTINGS))
        "weather" -> listOf(main("android.intent.category.APP_WEATHER"))
        else -> emptyList()
    }

    private fun main(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)

    companion object {
        /** The list of the launcher, for the lock page, so that it does not have to be read twice. */
        var last: Apps? = null

        private const val ICON = 144

        /** Everything [find] knows besides package names. */
        val ROLES = listOf(
            "phone", "messages", "contacts", "camera", "gallery", "clock", "calendar", "weather", "music", "maps", "notes",
            "files", "mail", "browser", "calculator", "settings"
        )

        /** Words that help to recognise an app when Android itself cannot say. Best guess first. */
        private val WORDS = mapOf(
            "phone" to listOf("dial", "phone"),
            "messages" to listOf("messag", "mms", "sms"),
            "contacts" to listOf("contact", "people"),
            "camera" to listOf("camera"),
            "gallery" to listOf("gallery", "album", "photo"),
            "clock" to listOf("clock", "alarm"),
            "files" to listOf("file manager", "filemanager", "files", "file"),
            "mail" to listOf("mail"),
            "browser" to listOf("browser", "chrome"),
            "calculator" to listOf("calculator", "calc"),
            "music" to listOf("music"),
            "maps" to listOf("maps"),
            "notes" to listOf("notes", "notepad", "note", "memo", "keep")
        )
    }
}
