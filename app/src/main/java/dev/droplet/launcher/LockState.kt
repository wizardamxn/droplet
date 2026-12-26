package dev.droplet.launcher

/**
 * Decides when the lock page has to go. Phones differ in what they tell an app after a fingerprint, so this looks at
 * the lock itself. It knows nothing about Android, so it can be tested alone.
 */
class LockState {

    enum class Answer {
        /** The phone is locked, or has no lock and waits for a swipe. */
        STAY,

        /** The phone is open, so nothing may lie over it any more. */
        LEAVE,

        /** You have shown who you are, but the phone's own lock screen is still below. It goes if asked. This comes only once. */
        ASK
    }

    /** You only look at the page from the settings, so it stays until you swipe. */
    var trying = false

    private var opened = false
    private var sawScreen = false
    private var sawClosed = false
    private var asked = false

    /** The screen went dark again. */
    fun restart() {
        opened = false
        sawScreen = false
        sawClosed = false
        asked = false
    }

    /** Android says that you are in. */
    fun present() {
        opened = true
    }

    /**
     * @param lit the screen is on. While it is dark, the lock may not have closed yet
     * @param secure the phone has a PIN, a pattern or a password
     * @param screen the phone's own lock screen is there, even if this page hides it
     * @param closed nobody has shown who they are yet
     */
    fun ask(lit: Boolean, secure: Boolean, screen: Boolean, closed: Boolean): Answer {
        if (screen) sawScreen = true
        if (secure && closed) sawClosed = true
        if (trying || !lit) return Answer.STAY
        // Some phones may say that their lock screen is gone when it is only hidden, so a PIN has to be answered too.
        if (!screen) return if (if (secure) !closed || opened else sawScreen) Answer.LEAVE else Answer.STAY
        if (secure && !closed && sawClosed && !asked) {
            asked = true
            return Answer.ASK
        }
        return Answer.STAY
    }
}
