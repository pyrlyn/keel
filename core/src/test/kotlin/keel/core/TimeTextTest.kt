package keel.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeTextTest {
    private val now = Instant.parse("2026-03-01T12:00:00Z")

    private fun ago(duration: Duration) = TimeText.relative(now.minus(duration), now)

    @Test
    fun picksTheLargestWholeUnit() {
        assertEquals("just now", ago(Duration.ofSeconds(59)))
        assertEquals("1 minute ago", ago(Duration.ofSeconds(60)))
        assertEquals("59 minutes ago", ago(Duration.ofMinutes(59)))
        assertEquals("1 hour ago", ago(Duration.ofMinutes(60)))
        assertEquals("23 hours ago", ago(Duration.ofHours(23)))
        assertEquals("6 days ago", ago(Duration.ofDays(6)))
        assertEquals("1 week ago", ago(Duration.ofDays(7)))
        assertEquals("4 weeks ago", ago(Duration.ofDays(29)))
        assertEquals("1 month ago", ago(Duration.ofDays(30)))
        assertEquals("12 months ago", ago(Duration.ofDays(364)))
        assertEquals("2 years ago", ago(Duration.ofDays(730)))
    }

    @Test
    fun aFutureTimeIsNotNegative() {
        assertEquals("just now", TimeText.relative(now.plusSeconds(3_600), now))
    }

    @Test
    fun absoluteUsesTheGivenZone() {
        assertEquals("2026-03-01 12:00", TimeText.absolute(now, ZoneOffset.UTC))
        assertEquals("2026-03-01 14:00", TimeText.absolute(now, ZoneOffset.ofHours(2)))
    }
}
