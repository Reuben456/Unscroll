package com.unscroll.app

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class Store(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("unscroll", Context.MODE_PRIVATE)

    var morningLockUntil: Long
        get() = p.getLong("morningLockUntil", 0L)
        set(v) = p.edit().putLong("morningLockUntil", v).apply()

    var lastMorningAt: Long
        get() = p.getLong("lastMorningAt", 0L)
        set(v) = p.edit().putLong("lastMorningAt", v).apply()

    /** Unscroll's own settings/uninstall screens are blocked until this time. */
    var guardUntil: Long
        get() = p.getLong("guardUntil", 0L)
        set(v) = p.edit().putLong("guardUntil", v).apply()

    var studyUntil: Long
        get() = p.getLong("studyUntil", 0L)
        set(v) = p.edit().putLong("studyUntil", v).apply()

    /** Do Not Disturb setting from before study mode, and whether we're the ones who turned DND on. */
    var dndPrevious: Int
        get() = p.getInt("dndPrevious", NotificationManager.INTERRUPTION_FILTER_ALL)
        set(v) = p.edit().putInt("dndPrevious", v).apply()

    var dndOwned: Boolean
        get() = p.getBoolean("dndOwned", false)
        set(v) = p.edit().putBoolean("dndOwned", v).apply()

    fun morning() = MorningState(morningLockUntil, lastMorningAt)

    /** On first run, don't count the sleep you had before installing. */
    fun ensureInit(now: Long) {
        if (!p.contains("lastMorningAt")) lastMorningAt = now
    }
}

object UsageSource {
    fun hasAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    /** Instagram/TikTok open/close events plus screen on/off, in time order. */
    fun events(ctx: Context, from: Long, to: Long): List<Event> {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val q = usm.queryEvents(from, to) ?: return emptyList()
        val out = ArrayList<Event>(2048)
        val e = UsageEvents.Event()
        while (q.hasNextEvent()) {
            q.getNextEvent(e)
            when (e.eventType) {
                Ev.RESUMED, Ev.PAUSED, Ev.STOPPED ->
                    if (e.packageName in Apps.allPackages) out += Event(e.timeStamp, e.eventType, e.packageName, e.className ?: "")
                Ev.SCREEN_ON, Ev.SCREEN_OFF, Ev.SHUTDOWN -> out += Event(e.timeStamp, e.eventType)
            }
        }
        return out
    }
}

/** Starts a study session: locks Instagram/TikTok until [until], optionally with Do Not Disturb. */
fun startStudy(ctx: Context, until: Long, dnd: Boolean) {
    val store = Store(ctx)
    store.studyUntil = until
    if (until > store.guardUntil) store.guardUntil = until
    if (dnd) Dnd.start(ctx, until)
}

object Dnd {
    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun hasAccess(ctx: Context) = nm(ctx).isNotificationPolicyAccessGranted

    /** Silences all notifications and calls. Alarms still ring so you don't oversleep. */
    fun start(ctx: Context, until: Long) {
        if (!hasAccess(ctx)) return
        val store = Store(ctx)
        val nm = nm(ctx)
        if (!store.dndOwned) store.dndPrevious = nm.currentInterruptionFilter
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        store.dndOwned = true
        scheduleEnd(ctx, until)
    }

    /** Turns Do Not Disturb back to how it was, once study time is over. */
    fun endIfDue(ctx: Context) {
        val store = Store(ctx)
        if (!store.dndOwned || System.currentTimeMillis() < store.studyUntil - 5_000) return
        store.dndOwned = false
        if (!hasAccess(ctx)) return
        val nm = nm(ctx)
        // If you changed DND yourself in the meantime, leave it alone.
        if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS) {
            val prev = store.dndPrevious
            nm.setInterruptionFilter(
                if (prev == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) NotificationManager.INTERRUPTION_FILTER_ALL else prev,
            )
        }
    }

    private fun scheduleEnd(ctx: Context, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, StudyEndReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}

class StudyEndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Dnd.endIfDue(context)
}

fun isGuardServiceOn(ctx: Context): Boolean {
    val me = ComponentName(ctx, GuardService::class.java)
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

private val clock = DateTimeFormatter.ofPattern("h:mm a")
fun formatClock(t: Long): String = clock.format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()))

fun formatDuration(ms: Long): String {
    val mins = ((ms + MIN_MS - 1) / MIN_MS).coerceAtLeast(0)
    return if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
}
