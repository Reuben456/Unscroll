package com.unscroll.app

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

// Pure logic, no Android code, so it can be unit tested.

const val MIN_MS = 60_000L
const val HOUR_MS = 3_600_000L
const val LOOKBACK_MS = 30 * HOUR_MS

/** The rules. Change a number here and rebuild if you ever want different limits. */
object Limits {
    const val DAILY_MIN_PER_APP = 60        // 1 hour of each app per day
    const val NIGHT_START_MIN = 23 * 60     // night mode starts at 11:00 PM...
    const val NIGHT_END_MIN = 6 * 60        // ...and ends at 6:00 AM
    const val NIGHT_BUDGET_MIN = 30         // 30 minutes total (both apps) after 11 PM
    const val SLEEP_HOURS = 6               // 6 hours without your phone = you were asleep
    const val MORNING_LOCK_MIN = 60         // locked for 1 hour after the wake-up screen
    const val WAKE_EARLIEST_HOUR = 4        // a wake-up only counts between 4 AM...
    const val WAKE_LATEST_HOUR = 16         // ...and 4 PM, so a quiet afternoon isn't "sleep"
    const val SLEEP_TOLERANCE_MIN = 5       // checking the time at 4 AM doesn't break your sleep

    /** Free time: all automatic limits are off inside these windows (phone's local time). Study mode still works. */
    val PAUSES: List<Pair<LocalDateTime, LocalDateTime>> = listOf(
        LocalDateTime.of(2026, 12, 10, 0, 0) to LocalDateTime.of(2026, 12, 14, 0, 0),  // vacation
        LocalDateTime.of(2026, 12, 14, 20, 0) to LocalDateTime.of(2026, 12, 15, 6, 0), // Mon night, 8 PM to 6 AM
    )
}

data class AppGroup(val label: String, val packages: Set<String>)

object Apps {
    val INSTAGRAM = AppGroup("Instagram", setOf("com.instagram.android", "com.instagram.lite"))
    val TIKTOK = AppGroup(
        "TikTok",
        setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go"),
    )
    val groups = listOf(INSTAGRAM, TIKTOK)
    val allPackages: Set<String> = groups.flatMap { it.packages }.toSet()
    fun groupFor(pkg: String?): AppGroup? = groups.firstOrNull { pkg != null && pkg in it.packages }
}

/** UsageEvents.Event type codes we care about. */
object Ev {
    const val RESUMED = 1
    const val PAUSED = 2
    const val SCREEN_ON = 15
    const val SCREEN_OFF = 16
    const val STOPPED = 23
    const val SHUTDOWN = 26
}

data class Event(val time: Long, val type: Int, val pkg: String = "", val cls: String = "")
data class Span(val start: Long, val end: Long)

object UsageMath {
    /** Milliseconds any of [pkgs] was on screen between [from] and [to]. [events] must be in time order. */
    fun foregroundMs(events: List<Event>, pkgs: Set<String>, from: Long, to: Long): Long {
        var total = 0L
        val open = HashMap<String, MutableSet<String>>()
        val since = HashMap<String, Long>()
        val seen = HashSet<String>()
        fun closeAll(t: Long) {
            for ((p, set) in open) if (set.isNotEmpty()) {
                total += t - since.getValue(p)
                set.clear()
            }
        }
        for (e in events) {
            if (e.time < from) continue
            if (e.time > to) break
            when (e.type) {
                Ev.RESUMED -> if (e.pkg in pkgs) {
                    seen += e.pkg
                    val set = open.getOrPut(e.pkg) { mutableSetOf() }
                    if (set.isEmpty()) since[e.pkg] = e.time
                    set += e.cls
                }
                Ev.PAUSED, Ev.STOPPED -> if (e.pkg in pkgs) {
                    if (seen.add(e.pkg)) {
                        // First thing we see is a pause: it was already open when the window started.
                        if (e.type == Ev.PAUSED) total += e.time - from
                    } else {
                        val set = open[e.pkg]
                        if (set != null && set.remove(e.cls) && set.isEmpty()) total += e.time - since.getValue(e.pkg)
                    }
                }
                Ev.SCREEN_OFF, Ev.SHUTDOWN -> closeAll(e.time)
            }
        }
        closeAll(to)
        return total
    }

    /** Stretches of time the screen was on. */
    fun screenSpans(events: List<Event>, from: Long, to: Long): List<Span> {
        val out = ArrayList<Span>()
        var start: Long? = null
        var first = true
        for (e in events) {
            if (e.time < from) continue
            if (e.time > to) break
            when (e.type) {
                Ev.SCREEN_ON -> {
                    if (start == null) start = e.time
                    first = false
                }
                Ev.SCREEN_OFF, Ev.SHUTDOWN -> {
                    val s = start ?: if (first && e.type == Ev.SCREEN_OFF) from else null
                    if (s != null) out += Span(s, e.time)
                    start = null
                    first = false
                }
            }
        }
        start?.let { out += Span(it, to) }
        return out
    }

    fun overlapMs(spans: List<Span>, from: Long, to: Long): Long =
        spans.sumOf { maxOf(0L, minOf(it.end, to) - maxOf(it.start, from)) }
}

enum class Reason { MORNING, NIGHT, DAILY, STUDY }

sealed interface Verdict {
    data class Allow(val minutesLeft: Int, val nightIsTighter: Boolean) : Verdict
    data class Block(val reason: Reason, val until: Long, val startsMorningLock: Boolean = false) : Verdict
}

/** [lockUntil]: end of the current morning lock. [lastFiredAt]: when the wake-up screen last appeared. */
data class MorningState(val lockUntil: Long, val lastFiredAt: Long)

class Rules(private val zone: ZoneId = ZoneId.systemDefault()) {

    private fun at(day: LocalDate, minuteOfDay: Int): Long =
        day.atTime(LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)).atZone(zone).toInstant().toEpochMilli()

    private fun local(t: Long) = Instant.ofEpochMilli(t).atZone(zone)

    /** End of the free window [now] is in, or null if limits apply. */
    fun pauseEnd(now: Long): Long? = Limits.PAUSES
        .map { (a, b) -> a.atZone(zone).toInstant().toEpochMilli() to b.atZone(zone).toInstant().toEpochMilli() }
        .firstOrNull { (a, b) -> now in a until b }?.second

    fun startOfDay(now: Long): Long = local(now).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    fun nextMidnight(now: Long): Long =
        local(now).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /** The night window that [now] falls in, or null during the day. */
    fun nightWindow(now: Long): Span? {
        val t = local(now)
        val m = t.hour * 60 + t.minute
        val today = t.toLocalDate()
        val s = Limits.NIGHT_START_MIN
        val e = Limits.NIGHT_END_MIN
        return when {
            s > e && m >= s -> Span(at(today, s), at(today.plusDays(1), e))
            s > e && m < e -> Span(at(today.minusDays(1), s), at(today, e))
            s < e && m >= s && m < e -> Span(at(today, s), at(today, e))
            else -> null
        }
    }

    /**
     * The most recent time you woke up: the screen came on after 6+ hours of (almost) no phone use,
     * between 4 AM and 4 PM. Null if that hasn't happened in the last 20 hours.
     */
    fun lastWake(screen: List<Span>, now: Long): Long? {
        val sleep = Limits.SLEEP_HOURS * HOUR_MS
        val tolerance = Limits.SLEEP_TOLERANCE_MIN * MIN_MS
        return screen.asReversed().asSequence()
            .map { it.start }
            .filter { it <= now && now - it < 20 * HOUR_MS }
            .filter { local(it).hour in Limits.WAKE_EARLIEST_HOUR until Limits.WAKE_LATEST_HOUR }
            .firstOrNull { UsageMath.overlapMs(screen, it - sleep, it) <= tolerance }
    }

    /** True in the morning before the wake-up screen has fired today. */
    fun morningPending(now: Long, lastFiredAt: Long): Boolean =
        local(now).hour < Limits.WAKE_LATEST_HOUR && lastFiredAt < startOfDay(now)

    fun evaluate(group: AppGroup, now: Long, events: List<Event>, morning: MorningState, studyUntil: Long = 0L): Verdict {
        // 0. Study mode you started yourself.
        if (now < studyUntil) return Verdict.Block(Reason.STUDY, studyUntil)
        if (pauseEnd(now) != null) return Verdict.Allow(Int.MAX_VALUE, nightIsTighter = false)

        // 1. Morning: first open after sleeping shows the wake-up screen, then 1 hour locked.
        if (now < morning.lockUntil) return Verdict.Block(Reason.MORNING, morning.lockUntil)
        val wake = lastWake(UsageMath.screenSpans(events, now - LOOKBACK_MS, now), now)
        if (wake != null && wake > morning.lastFiredAt) {
            return Verdict.Block(Reason.MORNING, now + Limits.MORNING_LOCK_MIN * MIN_MS, startsMorningLock = true)
        }

        // 2. Night: 30 minutes total after 11 PM, then locked until morning.
        var nightLeft = Long.MAX_VALUE
        val night = nightWindow(now)
        if (night != null) {
            val used = UsageMath.foregroundMs(events, Apps.allPackages, night.start, now)
            val budget = Limits.NIGHT_BUDGET_MIN * MIN_MS
            if (used >= budget) return Verdict.Block(Reason.NIGHT, night.end)
            nightLeft = budget - used
        }

        // 3. Daily: 1 hour per app.
        val daily = Limits.DAILY_MIN_PER_APP * MIN_MS
        val usedToday = UsageMath.foregroundMs(events, group.packages, startOfDay(now), now)
        if (usedToday >= daily) return Verdict.Block(Reason.DAILY, nextMidnight(now))

        val dailyLeft = daily - usedToday
        val left = minOf(nightLeft, dailyLeft)
        return Verdict.Allow(((left + MIN_MS - 1) / MIN_MS).toInt(), nightIsTighter = nightLeft < dailyLeft)
    }
}
