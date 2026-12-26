package org.siloserver.silo.iptv

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure date, XMLTV timestamp, and EPG timeline math shared by TV and Phone.
 *
 * Uses [ThreadLocal] formatters and calendars so EPG cell composition allocates
 * zero [SimpleDateFormat] / [Calendar] instances per frame.
 */
object IptvGuideTimeline {
    const val HALF_HOUR_MS = 30L * 60L * 1000L
    const val DAY_MS = 24L * 60L * 60L * 1000L

    private val utcZone: TimeZone = TimeZone.getTimeZone("UTC")

    private val hmFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    private val hmsFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    private val shortDateFormat = ThreadLocal.withInitial { SimpleDateFormat("EEE, MMM d", Locale.getDefault()) }
    private val utcCalendar = ThreadLocal.withInitial { Calendar.getInstance(utcZone) }
    private val localCalendar = ThreadLocal.withInitial { Calendar.getInstance() }

    /**
     * Parses XMLTV timestamp strings such as:
     * - `20261226073000 +0000`
     * - `20261226073000 -0500`
     * - `20261226073000` (defaults to UTC)
     * - `202612260730 +0100` (12-digit without seconds)
     */
    fun parseXmltvTimestamp(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        var digitEnd = 0
        while (digitEnd < s.length && s[digitEnd].isDigit()) digitEnd++
        if (digitEnd < 12) return null

        val year = parseDigits(s, 0, 4) ?: return null
        val month = parseDigits(s, 4, 6) ?: return null
        val day = parseDigits(s, 6, 8) ?: return null
        val hour = parseDigits(s, 8, 10) ?: return null
        val minute = parseDigits(s, 10, 12) ?: return null
        val second = if (digitEnd >= 14) parseDigits(s, 12, 14) ?: 0 else 0

        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
            return null
        }

        val rest = s.substring(digitEnd).trim()
        var offsetMs = 0L
        if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-')) {
            val sign = if (rest[0] == '+') 1L else -1L
            val tzHours = parseDigits(rest, 1, 3)
            val tzMins = parseDigits(rest, 3, 5)
            if (tzHours != null && tzMins != null && tzHours <= 14 && tzMins < 60) {
                offsetMs = sign * (tzHours * 3600L + tzMins * 60L) * 1000L
            }
        }

        val cal = utcCalendar.get()!!
        cal.clear()
        cal.set(year, month - 1, day, hour, minute, second)
        return cal.timeInMillis - offsetMs
    }

    private fun parseDigits(s: String, start: Int, end: Int): Int? {
        var acc = 0
        for (i in start until end) {
            val d = s[i] - '0'
            if (d !in 0..9) return null
            acc = acc * 10 + d
        }
        return acc
    }

    /** Rounds [nowMs] down to the nearest 30-minute boundary (for the EPG time ruler). */
    fun floorToHalfHour(nowMs: Long): Long =
        (nowMs / HALF_HOUR_MS) * HALF_HOUR_MS

    /** Computes the EPG window `[startMs, endMs)` for a given [dayOffset] from [nowMs]. */
    fun windowForDay(nowMs: Long, dayOffset: Int, windowHours: Int = 6): Pair<Long, Long> {
        val startMs = if (dayOffset == 0) {
            floorToHalfHour(nowMs) - HALF_HOUR_MS
        } else {
            val cal = localCalendar.get()!!
            cal.timeZone = TimeZone.getDefault()
            cal.timeInMillis = nowMs
            cal.add(Calendar.DAY_OF_YEAR, dayOffset)
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.timeInMillis
        }
        val hours = if (dayOffset == 0) windowHours else 18
        return startMs to (startMs + hours * 60L * 60L * 1000L)
    }

    fun formatClockHm(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val fmt = hmFormat.get()!!
        if (fmt.timeZone != timeZone) fmt.timeZone = timeZone
        return fmt.format(Date(epochMs))
    }

    fun formatClockHms(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val fmt = hmsFormat.get()!!
        if (fmt.timeZone != timeZone) fmt.timeZone = timeZone
        return fmt.format(Date(epochMs))
    }

    fun formatDayLabel(nowMs: Long, dayOffset: Int, timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = localCalendar.get()!!
        cal.timeZone = timeZone
        cal.timeInMillis = nowMs
        cal.add(Calendar.DAY_OF_YEAR, dayOffset)
        val fmt = shortDateFormat.get()!!
        if (fmt.timeZone != timeZone) fmt.timeZone = timeZone
        val shortDate = fmt.format(cal.time)
        return when (dayOffset) {
            0 -> "Today · $shortDate"
            -1 -> "Yesterday · $shortDate"
            1 -> "Tomorrow · $shortDate"
            else -> shortDate
        }
    }

    fun formatDurationHuman(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "${mins}m"
        }
    }

    fun formatBehindLive(behindMs: Long): String {
        val totalSec = (behindMs / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "-%d:%02d behind live", mins, secs)
    }

    fun formatUptime(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val rem = s % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, rem)
    }
}
