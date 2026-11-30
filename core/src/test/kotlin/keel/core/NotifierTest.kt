package keel.core

import keel.git.GitErrorKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class NotifierTest {
    private val now = Instant.parse("2026-03-01T12:00:00Z")

    @Test
    fun successGoesAwayByItselfButStaysInTheHistory() =
        runTest {
            val notifier = Notifier(backgroundScope, { now })
            notifier.success("Committed")
            notifier.info("Fetched")
            assertEquals(2, notifier.toasts.value.size)

            delay(Notifier.AUTO_DISMISS + 1.milliseconds)

            assertTrue(notifier.toasts.value.isEmpty())
            assertEquals(listOf("Fetched", "Committed"), notifier.history.value.map { it.title })
            assertEquals(
                now,
                notifier.history.value
                    .first()
                    .time,
            )
        }

    @Test
    fun errorsAndWarningsStayUntilDismissed() =
        runTest {
            val notifier = Notifier(backgroundScope)
            val error = notifier.error(UserError(GitErrorKind.Network, "No network", "Retry later", "fatal: boom"))
            notifier.warning("Careful")

            delay(Notifier.AUTO_DISMISS * 2)

            assertEquals(listOf("No network", "Careful"), notifier.toasts.value.map { it.title })
            notifier.dismiss(error)
            assertEquals(listOf("Careful"), notifier.toasts.value.map { it.title })
            assertEquals(2, notifier.history.value.size)
        }

    @Test
    fun secretsAreRedactedBeforeANoticeExists() =
        runTest {
            val notifier = Notifier(backgroundScope)

            notifier.post(
                Severity.Error,
                "Push to https://someone:hunter2@example.com/repo.git failed",
                "remote https://someone:hunter2@example.com/repo.git rejected it",
                detail = "fatal: unable to access 'https://someone:hunter2@example.com/repo.git/'",
            )

            val notice = notifier.toasts.value.single()
            assertFalse(notice.copyText.contains("hunter2"))
            assertTrue(notice.copyText.startsWith("Error: Push to "))
            assertTrue(notice.detail.orEmpty().contains("example.com"))
        }

    @Test
    fun progressUpdatesOneToastInPlace() =
        runTest {
            val notifier = Notifier(backgroundScope)
            var cancelled = false
            val id = notifier.begin("Fetching origin") { cancelled = true }

            notifier.progress(id, "Receiving objects: 10%")
            notifier.progress(id, "Receiving objects: 90%")

            val running = notifier.toasts.value.single()
            assertEquals("Receiving objects: 90%", running.progress?.text)
            assertTrue(notifier.history.value.isEmpty())
            running.progress?.cancel?.invoke()
            assertTrue(cancelled)

            notifier.finish(id, Notice(id, Severity.Success, "Fetched origin"))

            val done = notifier.toasts.value.single()
            assertEquals(id, done.id)
            assertNull(done.progress)
            assertEquals(listOf("Fetched origin"), notifier.history.value.map { it.title })
        }

    @Test
    fun escapeDismissesTheNewestToastThatIsNotStillRunning() =
        runTest {
            val notifier = Notifier(backgroundScope)
            notifier.warning("First")
            notifier.warning("Second")
            notifier.begin("Cloning")

            assertTrue(notifier.dismissTop())
            assertEquals(listOf("First", "Cloning"), notifier.toasts.value.map { it.title })
            assertTrue(notifier.dismissTop())
            assertFalse(notifier.dismissTop())
            assertEquals(listOf("Cloning"), notifier.toasts.value.map { it.title })
        }

    @Test
    fun theHistoryIsCapped() =
        runTest {
            val notifier = Notifier(backgroundScope)

            repeat(Notifier.MAX_HISTORY + 5) { notifier.warning("Notice $it") }

            assertEquals(Notifier.MAX_HISTORY, notifier.history.value.size)
            assertEquals(
                "Notice ${Notifier.MAX_HISTORY + 4}",
                notifier.history.value
                    .first()
                    .title,
            )
        }

    @Test
    fun severityIsAlwaysSpelledOut() {
        assertEquals(listOf("Info", "Success", "Warning", "Error"), Severity.entries.map { it.label })
        assertEquals(listOf(Severity.Warning, Severity.Error), Severity.entries.filter { it.sticky })
    }
}
