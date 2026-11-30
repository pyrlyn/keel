package keel.core

import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.GitFailure
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ErrorsTest {
    private fun failure(
        kind: GitErrorKind,
        stderr: String = "fatal: something",
    ) = GitFailure(kind, "git something", 1, stderr)

    @Test
    fun everyKindOfFailureHasATitleAndANextStep() {
        GitErrorKind.entries.forEach { kind ->
            val error = ErrorAdvice.of(failure(kind))
            assertEquals(kind, error.kind)
            assertTrue(error.title.isNotBlank(), "$kind has no title")
            assertTrue(error.advice.isNotBlank(), "$kind has no advice")
        }
    }

    @Test
    fun theTechnicalDetailKeepsGitsOutputWithoutCredentials() {
        val stderr = "fatal: Authentication failed for 'https://someone:hunter2@example.com/repo.git/'"
        val error = GitException(failure(GitErrorKind.Authentication, stderr)).toUserError()

        assertTrue(error.detail.contains("Authentication failed"))
        assertFalse(error.detail.contains("hunter2"))
    }

    @Test
    fun aFileErrorIsReportedInPlainWords() {
        val error = IOException("/secret/path: Permission denied").toUserError()
        assertEquals(GitErrorKind.Unknown, error.kind)
        assertTrue(error.detail.contains("Permission denied"))
    }

    @Test
    fun loadableTurnsFailuresIntoAState() =
        runTest {
            assertEquals(Loadable.Ready(3), loadable { 3 })
            assertEquals(3, loadable { 3 }.valueOrNull)
            val git = loadable<Int> { throw GitException(failure(GitErrorKind.Corrupt)) }
            assertEquals(GitErrorKind.Corrupt, assertIs<Loadable.Failed>(git).error.kind)
            val io = loadable<Int> { throw IOException("gone") }
            assertIs<Loadable.Failed>(io)
            assertEquals(null, io.valueOrNull)
        }
}
