package com.unscroll.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class RulesTest {
    private val zone = ZoneId.of("America/New_York")
    private val rules = Rules(zone)
    private val ig = "com.instagram.android"
    private val tt = "com.zhiliaoapp.musically"

    private fun t(day: Int, h: Int, m: Int = 0) =
        LocalDateTime.of(2027, 1, day, h, m).atZone(zone).toInstant().toEpochMilli()

    private fun use(pkg: String, from: Long, to: Long) =
        listOf(Event(from, Ev.RESUMED, pkg, "Main"), Event(to, Ev.PAUSED, pkg, "Main"))

    private fun screen(from: Long, to: Long?) =
        listOfNotNull(Event(from, Ev.SCREEN_ON), to?.let { Event(it, Ev.SCREEN_OFF) })

    private fun events(vararg parts: List<Event>) = parts.flatMap { it }.sortedBy { it.time }
    private val fresh = MorningState(0, 0)

    @Test fun countsForegroundTime() {
        val e = events(use(ig, t(7, 10), t(7, 10, 30)))
        assertEquals(30 * MIN_MS, UsageMath.foregroundMs(e, setOf(ig), t(7, 0), t(7, 12)))
    }

    @Test fun appAlreadyOpenCountsFromWindowStart() {
        val e = events(use(ig, t(7, 22, 50), t(7, 23, 20)))
        assertEquals(20 * MIN_MS, UsageMath.foregroundMs(e, setOf(ig), t(7, 23), t(7, 23, 30)))
    }

    @Test fun nightBudgetLocksUntilMorning() {
        val v = rules.evaluate(Apps.INSTAGRAM, t(7, 23, 45), events(use(ig, t(7, 23, 5), t(7, 23, 40))), fresh)
        assertEquals(Verdict.Block(Reason.NIGHT, t(8, 6)), v)
    }

    @Test fun nightBudgetIsSharedAcrossBothApps() {
        val e = events(use(ig, t(7, 23, 0), t(7, 23, 20)), use(tt, t(7, 23, 25), t(7, 23, 36)))
        val v = rules.evaluate(Apps.TIKTOK, t(8, 0, 10), e, fresh)
        assertEquals(Verdict.Block(Reason.NIGHT, t(8, 6)), v)
    }

    @Test fun nightBudgetLeavesTimeIfUnused() {
        val v = rules.evaluate(Apps.TIKTOK, t(7, 23, 50), events(use(tt, t(7, 23, 30), t(7, 23, 40))), fresh)
        assertEquals(Verdict.Allow(20, nightIsTighter = true), v)
    }

    @Test fun oneHourPerAppPerDay() {
        val e = events(use(ig, t(7, 12), t(7, 13, 1)))
        assertEquals(Verdict.Block(Reason.DAILY, t(8, 0)), rules.evaluate(Apps.INSTAGRAM, t(7, 14), e, fresh))
        assertEquals(Verdict.Allow(60, nightIsTighter = false), rules.evaluate(Apps.TIKTOK, t(7, 14), e, fresh))
    }

    @Test fun wakeUpAfterSleepLocksForAnHour() {
        // Phone used until 1 AM, a 1-minute time check at 4 AM, picked up again at 9:30.
        val e = events(screen(t(6, 22), t(7, 1)), screen(t(7, 4), t(7, 4, 1)), screen(t(7, 9, 30), null))
        val v = rules.evaluate(Apps.TIKTOK, t(7, 9, 35), e, MorningState(0, t(6, 9)))
        assertEquals(Verdict.Block(Reason.MORNING, t(7, 10, 35), startsMorningLock = true), v)
    }

    @Test fun morningLockHoldsForTheHourThenLifts() {
        val e = events(screen(t(6, 22), t(7, 1)), screen(t(7, 9, 30), null))
        val state = MorningState(lockUntil = t(7, 10, 35), lastFiredAt = t(7, 9, 35))
        assertEquals(Verdict.Block(Reason.MORNING, t(7, 10, 35)), rules.evaluate(Apps.INSTAGRAM, t(7, 10), e, state))
        assertTrue(rules.evaluate(Apps.INSTAGRAM, t(7, 10, 40), e, state) is Verdict.Allow)
    }

    @Test fun noMorningLockIfYouNeverReallySlept() {
        val e = events(screen(t(6, 22), t(7, 2)), screen(t(7, 4), t(7, 5)), screen(t(7, 8), null))
        assertTrue(rules.evaluate(Apps.INSTAGRAM, t(7, 8, 5), e, MorningState(0, t(6, 9))) is Verdict.Allow)
    }

    @Test fun quietAfternoonIsNotSleep() {
        val e = events(screen(t(7, 8), t(7, 14)), screen(t(7, 20, 30), null))
        assertTrue(rules.evaluate(Apps.INSTAGRAM, t(7, 20, 35), e, MorningState(0, t(7, 8))) is Verdict.Allow)
    }

    @Test fun studyModeLocksUntilItEnds() {
        assertEquals(Verdict.Block(Reason.STUDY, t(7, 16)), rules.evaluate(Apps.INSTAGRAM, t(7, 14), emptyList(), fresh, t(7, 16)))
        assertTrue(rules.evaluate(Apps.INSTAGRAM, t(7, 16, 1), emptyList(), fresh, t(7, 16)) is Verdict.Allow)
    }

    @Test fun lateWakeUpStillCounts() {
        val e = events(screen(t(7, 3), t(7, 3, 30)), screen(t(7, 11, 45), null))
        val v = rules.evaluate(Apps.INSTAGRAM, t(7, 11, 50), e, MorningState(0, t(6, 10)))
        assertEquals(Verdict.Block(Reason.MORNING, t(7, 12, 50), startsMorningLock = true), v)
    }

    @Test fun vacationPauseUntilMonday() {
        fun at(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, d, h, m).atZone(zone).toInstant().toEpochMilli()
        // Saturday 11:50 PM after 2 hours of Instagram: still allowed.
        val e = events(use(ig, at(12, 21), at(12, 23, 40)))
        assertTrue(rules.evaluate(Apps.INSTAGRAM, at(12, 23, 50), e, fresh) is Verdict.Allow)
        // Monday 12:10 AM: night rules are back.
        val e2 = events(use(ig, at(13, 23, 20), at(14, 0, 5)))
        assertEquals(Verdict.Block(Reason.NIGHT, at(14, 6)), rules.evaluate(Apps.INSTAGRAM, at(14, 0, 10), e2, fresh))
    }

    @Test fun freeTonightFrom8pmTo6am() {
        fun at(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, d, h, m).atZone(zone).toInstant().toEpochMilli()
        val e = events(use(ig, at(14, 12), at(14, 13, 30)), use(ig, at(14, 23), at(15, 1)))
        // 7:59 PM: daily hour already used, still locked.
        assertEquals(Verdict.Block(Reason.DAILY, at(15, 0)), rules.evaluate(Apps.INSTAGRAM, at(14, 19, 59), e, fresh))
        // 1:30 AM after 2 hours tonight: free.
        assertTrue(rules.evaluate(Apps.INSTAGRAM, at(15, 1, 30), e, fresh) is Verdict.Allow)
    }
}
