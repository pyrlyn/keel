package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import keel.core.NoticeAction
import keel.core.Notifier
import keel.core.Severity
import keel.core.UserError
import keel.git.GitErrorKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NoticesTest {
    private fun noticesTest(block: ComposeUiTest.(notifier: Notifier) -> Unit) =
        runComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                block(Notifier(scope))
            } finally {
                scope.cancel()
            }
        }

    private val failure =
        UserError(GitErrorKind.Network, "No network", "Check the connection and retry.", "fatal: unable to access")

    @Test
    fun anErrorSaysItsSeverityInWordsAndHidesTheDetailUntilAsked() =
        noticesTest { notifier ->
            val copied = mutableListOf<String>()
            setKeelContent(copied = copied) { ToastHost(notifier, onShowActivity = {}) }
            notifier.error(failure)

            awaitText("Error: No network")
            onNodeWithText("Check the connection and retry.").assertExists()
            onAllNodesWithText("fatal: unable to access").assertCountEquals(0)

            onNodeWithText("Show details").performClick()
            awaitText("fatal: unable to access")

            onNodeWithText("Copy details").performClick()
            assertTrue(copied.single().contains("fatal: unable to access"))
            assertTrue(copied.single().contains("No network"))
        }

    @Test
    fun anErrorStaysUntilItIsDismissed() =
        noticesTest { notifier ->
            setKeelContent { ToastHost(notifier, onShowActivity = {}) }
            notifier.error(failure)
            awaitText("Error: No network")

            onNodeWithText("Dismiss").performClick()

            await { notifier.toasts.value.isEmpty() }
            assertEquals(1, notifier.history.value.size)
        }

    @Test
    fun anActionRunsAndTakesTheToastAway() =
        noticesTest { notifier ->
            var retried = 0
            setKeelContent { ToastHost(notifier, onShowActivity = {}) }
            notifier.post(Severity.Error, "Push failed", actions = listOf(NoticeAction("Retry") { retried++ }))
            awaitText("Retry")

            onNodeWithText("Retry").performClick()

            await { notifier.toasts.value.isEmpty() }
            assertEquals(1, retried)
        }

    @Test
    fun toastsBeyondTheLimitAreCountedAndLeadToTheActivityList() =
        noticesTest { notifier ->
            var opened = 0
            val extra = 2
            setKeelContent { ToastHost(notifier, onShowActivity = { opened++ }) }
            repeat(MAX_VISIBLE_TOASTS + extra) { notifier.warning("Warning number $it") }

            awaitText("+$extra more")
            onAllNodesWithText("Warning: Warning number 0").assertCountEquals(0)
            onNodeWithText("Warning: Warning number ${MAX_VISIBLE_TOASTS + extra - 1}").assertExists()

            onNodeWithText("+$extra more").performClick()
            assertEquals(1, opened)
        }

    @Test
    fun aRunningOperationOffersCancelInsteadOfDismiss() =
        noticesTest { notifier ->
            var cancelled = 0
            setKeelContent { ToastHost(notifier, onShowActivity = {}) }
            val id = notifier.begin("Fetching origin") { cancelled++ }
            notifier.progress(id, "Receiving objects: 40%")

            awaitText("Receiving objects: 40%")
            onAllNodesWithText("Dismiss").assertCountEquals(0)
            onNodeWithText("Cancel").performClick()

            assertEquals(1, cancelled)
            assertEquals(1, notifier.toasts.value.size)
        }

    @Test
    fun theActivityListStartsEmptyAndKeepsWhatWasDismissed() =
        noticesTest { notifier ->
            var closed = 0
            setKeelContent { ActivityDrawer(notifier, onClose = { closed++ }) }
            awaitText(NO_ACTIVITY)

            notifier.dismiss(notifier.error(failure))

            awaitText("Error: No network")
            onAllNodesWithText("Dismiss").assertCountEquals(0)
            onNodeWithText("Close").performClick()
            assertEquals(1, closed)
        }
}
