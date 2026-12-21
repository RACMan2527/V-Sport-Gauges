package com.aatorque.stats

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Only the projected car activity reports visibility here; phone previews and PID
 * polling ownership are independent. All session transitions run on the main thread.
 */
internal object AutoLaunchDisplayHistory {
    private const val LAST_DISPLAYED = "last_displayed"
    private const val BACKGROUND_CONFIRM_MS = 2000L
    private val handler = Handler(Looper.getMainLooper())
    private val session = AutoLaunchDisplaySession()
    private var pendingBackground: Runnable? = null

    internal data class PreviousDisplay(val lastDisplayed: Boolean?)

    private fun prefs(context: Context) =
        context.getSharedPreferences(AndroidAutoDisplayController.LAUNCH_PREFS, Context.MODE_PRIVATE)

    fun lastDisplayed(context: Context): Boolean? =
        prefs(context).let { if (it.contains(LAST_DISPLAYED)) it.getBoolean(LAST_DISPLAYED, false) else null }

    @Synchronized fun restoreIfMissing(context: Context, displayed: Boolean) {
        val storage = prefs(context)
        if (!storage.contains(LAST_DISPLAYED)) {
            check(storage.edit().putBoolean(LAST_DISPLAYED, displayed).commit()) {
                "Cannot restore last Android Auto display"
            }
        }
    }

    // Unknown history permits the first launch; known background history suppresses it.
    fun shouldLaunch(respectLast: Boolean, previous: Boolean?): Boolean =
        !respectLast || previous != false

    fun isForeground(): Boolean = session.isForeground()

    fun projectionStarted(context: Context): PreviousDisplay? {
        if (session.active) return null
        val previous = lastDisplayed(context)
        cancelBackground()
        val alreadyVisible = session.start()
        HeaderStatus.projectionStarted()
        StartupReleaseMonitor.projectionStarted()
        if (alreadyVisible) remember(context, true, "projection_start_visible")
        DiagnosticLog.event("AA_LAST_DISPLAY", "projection_started previous=${previous ?: "unknown"}")
        return PreviousDisplay(previous)
    }

    fun projectionEnded(context: Context) {
        cancelBackground()
        session.end()?.let { remember(context, it, "projection_ended") }
        HeaderStatus.projectionEnded()
        StartupReleaseMonitor.projectionEnded()
    }

    fun activityResumed(context: Context, token: Any) {
        cancelBackground()
        session.resume(token)?.let { remember(context, it, "car_activity_resumed") }
    }

    fun activityPaused(context: Context, token: Any) {
        if (!session.pause(token)) return
        cancelBackground()
        // A disconnect can pause the car activity before CarConnection publishes
        // NOT_CONNECTED. Confirm a departure only if projection stays connected.
        val app = context.applicationContext
        val task = Runnable {
            pendingBackground = null
            session.confirmBackground(token)?.let { remember(app, it, "car_activity_background") }
        }
        pendingBackground = task
        handler.postDelayed(task, BACKGROUND_CONFIRM_MS)
    }

    private fun cancelBackground() {
        pendingBackground?.let { handler.removeCallbacks(it) }
        pendingBackground = null
    }

    @Synchronized private fun remember(context: Context, displayed: Boolean, reason: String) {
        val storage = prefs(context)
        if (storage.contains(LAST_DISPLAYED) && storage.getBoolean(LAST_DISPLAYED, false) == displayed) return
        storage.edit().putBoolean(LAST_DISPLAYED, displayed).apply()
        AppStateStore.changed(context)
        DiagnosticLog.event("AA_LAST_DISPLAY", "lastDisplayed=$displayed reason=$reason")
    }
}
