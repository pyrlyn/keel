package keel.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How Keel writes times: relative in lists, absolute where the exact moment matters. */
object TimeText {
    private const val MINUTES_PER_HOUR = 60L
    private const val HOURS_PER_DAY = 24L
    private const val DAYS_PER_WEEK = 7L
    private const val DAYS_PER_MONTH = 30L
    private const val DAYS_PER_YEAR = 365L
    private val ABSOLUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** "5 minutes ago", "3 weeks ago". A time in the future, from a skewed clock, reads as "just now". */
    fun relative(
        then: Instant,
        now: Instant = Instant.now(),
    ): String {
        val minutes = Duration.between(then, now).toMinutes()
        val hours = minutes / MINUTES_PER_HOUR
        val days = hours / HOURS_PER_DAY
        return when {
            minutes < 1 -> "just now"
            hours < 1 -> ago(minutes, "minute")
            days < 1 -> ago(hours, "hour")
            days < DAYS_PER_WEEK -> ago(days, "day")
            days < DAYS_PER_MONTH -> ago(days / DAYS_PER_WEEK, "week")
            days < DAYS_PER_YEAR -> ago(days / DAYS_PER_MONTH, "month")
            else -> ago(days / DAYS_PER_YEAR, "year")
        }
    }

    /** "2026-03-01 14:05" in [zone]. */
    fun absolute(
        instant: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = ABSOLUTE.format(instant.atZone(zone))

    private fun ago(
        count: Long,
        unit: String,
    ): String = if (count == 1L) "1 $unit ago" else "$count ${unit}s ago"
}
