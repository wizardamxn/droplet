package dev.droplet.launcher

/**
 * Finds the short name of the mobile network out of what a phone reports. The reports do not always agree, because
 * some of them are not renewed when the phone falls back from 5G. It knows nothing about Android, so it can be tested
 * alone. The numbers are those of TelephonyManager.NETWORK_TYPE and TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE.
 */
object NetworkKind {
    private const val LTE = 13
    private const val LTE_CA = 19
    private const val NR = 20

    /**
     * @param now the kind the phone names when asked, or 0
     * @param shown the kind the phone tells apps to show, or 0
     * @param extra what the phone adds to [shown]: more than one 4G band at once, or 5G on top of 4G
     * @param before the kind when the data connection began, or 0. It may be old by now
     */
    fun of(now: Int, shown: Int, extra: Int, before: Int): String = when (val type = listOf(now, shown, before).firstOrNull { it != 0 } ?: 0) {
        NR -> "5G"
        LTE, LTE_CA -> when {
            // What is added belongs to 4G, and says nothing if the two reports are not from the same moment.
            shown != LTE && shown != LTE_CA -> if (type == LTE_CA) "4G+" else "4G"
            extra in 3..5 -> "5G"
            extra in 1..2 || type == LTE_CA -> "4G+"
            else -> "4G"
        }
        3, 8, 9, 10, 15, 17 -> "3G"
        1, 2, 16 -> "2G"
        else -> ""
    }
}
