package keel.core

import keel.git.BranchState
import keel.git.ChangeArea
import keel.git.ChangeKind
import keel.git.FileChange
import keel.git.OperationKind
import keel.git.OperationState
import keel.git.RepoStatus
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChromeTextTest {
    private fun branch(
        ahead: Int? = 0,
        behind: Int? = 0,
        upstream: String? = "origin/main",
        name: String? = "main",
        commit: String? = "0123456789abcdef",
    ) = BranchState(commit, name, upstream, ahead, behind)

    @Test
    fun namesTheBranchOrSaysWhyThereIsNone() {
        assertEquals("main", ChromeText.branch(branch()))
        assertEquals("Detached at 0123456", ChromeText.branch(branch(name = null)))
        assertEquals("main (no commits yet)", ChromeText.branch(branch(commit = null)))
    }

    @Test
    fun describesSyncInWords() {
        assertEquals(ChromeText.UP_TO_DATE, ChromeText.sync(branch()))
        assertEquals("2 ahead", ChromeText.sync(branch(ahead = 2)))
        assertEquals("3 behind", ChromeText.sync(branch(behind = 3)))
        assertEquals("2 ahead, 3 behind", ChromeText.sync(branch(ahead = 2, behind = 3)))
        assertEquals(ChromeText.NO_UPSTREAM, ChromeText.sync(branch(upstream = null, ahead = null, behind = null)))
        assertEquals(ChromeText.NO_UPSTREAM, ChromeText.sync(branch(ahead = null, behind = null)))
    }

    @Test
    fun saysWhenTheLastFetchWas() {
        val now = Instant.parse("2026-03-01T12:00:00Z")
        assertEquals(ChromeText.NEVER_FETCHED, ChromeText.fetched(null, now))
        assertEquals("Fetched 5 minutes ago", ChromeText.fetched(now.minusSeconds(300), now))
    }

    @Test
    fun describesTheOperationInProgress() {
        val conflict = FileChange("a.txt", ChangeArea.Conflicted, ChangeKind.Modified)
        val status = RepoStatus(branch(), listOf(conflict, conflict.copy(path = "b.txt")))
        val rebase = OperationState(OperationKind.Rebase, "topic", step = 2, totalSteps = 5)

        assertEquals("Rebase in progress", ChromeText.operationTitle(rebase))
        assertEquals("Of topic, step 2 of 5, 2 files with conflicts", ChromeText.operationMessage(rebase, status))
        assertEquals("", ChromeText.operationMessage(OperationState(OperationKind.Merge, null), null))
        assertNull(ChromeText.conflicts(RepoStatus(branch(), emptyList())))
        assertEquals("1 file with conflicts", ChromeText.conflicts(RepoStatus(branch(), listOf(conflict))))
    }
}
