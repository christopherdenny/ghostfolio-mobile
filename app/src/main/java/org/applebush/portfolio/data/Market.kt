package org.applebush.portfolio.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

enum class Session(val label: String, val live: Boolean) {
    OPEN("Market open", true),
    PRE("Pre-market", true),
    AFTER("After hours", true),
    CLOSED("Market closed", false),
    WEEKEND("Weekend", false),
    HOLIDAY("Market holiday", false),
}

/** NYSE clock, ported from applebush_portfolio.py. Update HOLIDAYS each December. */
object Market {
    private val NY: ZoneId = ZoneId.of("America/New_York")

    private val HOLIDAYS: Set<LocalDate> = listOf(
        "2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25",
        "2026-06-19", "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25",
        "2027-01-01", "2027-01-18", "2027-02-15", "2027-03-26", "2027-05-31",
        "2027-06-18", "2027-07-05", "2027-09-06", "2027-11-25", "2027-12-24",
    ).map { LocalDate.parse(it) }.toSet()

    fun now(): ZonedDateTime = ZonedDateTime.now(NY)

    fun session(at: ZonedDateTime = now()): Session {
        if (at.dayOfWeek == DayOfWeek.SATURDAY || at.dayOfWeek == DayOfWeek.SUNDAY) return Session.WEEKEND
        if (at.toLocalDate() in HOLIDAYS) return Session.HOLIDAY
        val m = at.hour * 60 + at.minute
        return when {
            m in (9 * 60 + 30) until (16 * 60) -> Session.OPEN
            m in (4 * 60) until (9 * 60 + 30) -> Session.PRE
            m in (16 * 60) until (20 * 60) -> Session.AFTER
            else -> Session.CLOSED
        }
    }

    /** Minutes since the 9:30 open on a regular session, else null. */
    fun minutesIntoSession(at: ZonedDateTime = now()): Int? =
        if (session(at) == Session.OPEN) at.hour * 60 + at.minute - (9 * 60 + 30) else null

    /** How often display mode polls Ghostfolio. A tablet can poll faster than the USB screen could. */
    fun displayPollSeconds(s: Session = session()): Long = when (s) {
        Session.OPEN -> 120
        Session.PRE, Session.AFTER -> 600
        else -> 1800
    }

    /** The widget worker wakes every 15 min; it only calls Ghostfolio if the cache is older than this. */
    fun widgetMaxAgeMillis(s: Session = session()): Long = when (s) {
        Session.OPEN -> 10 * 60_000L
        Session.PRE, Session.AFTER -> 25 * 60_000L
        else -> 120 * 60_000L
    }

    /** Header goes amber when data is older than this while the market is open. */
    fun staleAfterMillis(s: Session = session()): Long = displayPollSeconds(s) * 1000L * 5 / 2

    /** 8 pm – 6 am local: display mode dims if "Dim overnight" is on. */
    fun isNight(local: ZonedDateTime = ZonedDateTime.now()): Boolean = local.hour >= 20 || local.hour < 6
}
