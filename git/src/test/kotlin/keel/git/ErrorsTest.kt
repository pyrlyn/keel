package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ErrorsTest {
    /** Looks like a hosting token but is assembled here, so no real secret is ever in the sources. */
    private val fakeToken = "ghp_" + "FAKE".repeat(6)

    @Test
    fun masksCredentialsInUrls() {
        assertEquals(
            "fatal: unable to access 'https://***@example.com/o/r.git/'",
            Redactor.redact("fatal: unable to access 'https://user:$fakeToken@example.com/o/r.git/'"),
        )
        assertEquals("ssh://***@example.com/o/r.git", Redactor.redact("ssh://git@example.com/o/r.git"))
        assertEquals("git@example.com:o/r.git", Redactor.redact("git@example.com:o/r.git"))
        assertEquals("https://example.com/o/r.git", Redactor.redact("https://example.com/o/r.git"))
    }

    @Test
    fun masksTokensHeadersAndKeys() {
        assertEquals("remote: token ***", Redactor.redact("remote: token $fakeToken").replace("token=***", "token ***"))
        assertFalse(Redactor.redact("seen $fakeToken in output").contains(fakeToken))
        assertFalse(Redactor.redact("github_pat_" + "x1".repeat(15)).contains("x1x1"))
        assertFalse(Redactor.redact("glpat-" + "y2".repeat(12)).contains("y2y2"))
        assertEquals("Bearer ***", Redactor.redact("Bearer abcdef123456"))
        assertFalse(Redactor.redact("Authorization: Bearer abcdef123456").contains("abcdef"))
        assertEquals("header basic ***", Redactor.redact("header basic dXNlcjpwYXNz"))
        assertEquals("password=*** next", Redactor.redact("password: hunter2fake next"))
        assertEquals("SECRET=***", Redactor.redact("SECRET = not-a-real-secret"))

        val key = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAfake\nlines\n-----END OPENSSH PRIVATE KEY-----"
        assertEquals("key: *** done", Redactor.redact("key: $key done"))
        assertEquals("cut: ***", Redactor.redact("cut: -----BEGIN RSA PRIVATE KEY-----\nAAAAfake"))
    }

    @Test
    fun leavesOrdinaryTextAlone() {
        val text = "error: pathspec 'token.txt' did not match any file(s) known to git"
        assertEquals(text, Redactor.redact(text))
        assertEquals("commit 1a2b3c4 by a@b.c", Redactor.redact("commit 1a2b3c4 by a@b.c"))
    }

    @Test
    fun describesACommandWithoutItsCredentials() {
        val url = "https://user:$fakeToken@example.com/o/r.git"
        assertEquals("git clone https://***@example.com/o/r.git dir", Git.describe(listOf("clone", url, "dir")))

        val failure =
            Git.failureOf(
                listOf("push", url),
                GitResult(128, "", "fatal: Authentication failed for '$url'\n"),
            )
        assertEquals(GitErrorKind.Authentication, failure.kind)
        assertEquals(128, failure.exitCode)
        assertFalse(failure.command.contains(fakeToken))
        assertFalse(failure.stderr.contains(fakeToken))
        assertEquals("fatal: Authentication failed for 'https://***@example.com/o/r.git'", failure.stderr)
        assertEquals(failure.stderr, GitException(failure).message)
    }

    @Test
    fun fallsBackToStdoutAndToTheCommandLine() {
        val fromStdout = Git.failureOf(listOf("commit"), GitResult(1, "nothing to commit, working tree clean\n", ""))
        assertEquals(GitErrorKind.NothingToCommit, fromStdout.kind)
        assertEquals("nothing to commit, working tree clean", fromStdout.stderr)

        val silent = GitException(Git.failureOf(listOf("frobnicate"), GitResult(3, "", "")))
        assertEquals(GitErrorKind.Unknown, silent.kind)
        assertEquals("git frobnicate failed with exit code 3", silent.message)
    }

    @Test
    fun classifiesGitMessages() {
        val cases =
            mapOf(
                "fatal: not a git repository (or any of the parent directories): .git" to GitErrorKind.NotARepository,
                "fatal: Unable to create '/r/.git/index.lock': File exists." to GitErrorKind.IndexLocked,
                "error: gpg failed to sign the data" to GitErrorKind.SigningFailed,
                "Aborting commit due to empty commit message." to GitErrorKind.EmptyMessage,
                "nothing to commit, working tree clean" to GitErrorKind.NothingToCommit,
                "fatal: could not read Username for 'https://example.com': terminal prompts disabled" to
                    GitErrorKind.Authentication,
                "git@example.com: Permission denied (publickey)." to GitErrorKind.Authentication,
                "fatal: unable to access 'https://example.com/': Could not resolve host: example.com" to
                    GitErrorKind.Network,
                "fatal: '/nope' does not appear to be a git repository" to GitErrorKind.Network,
                " ! [remote rejected] main -> main (pre-receive hook declined)" to GitErrorKind.HookRejected,
                " ! [rejected] main -> main (stale info)" to GitErrorKind.StaleLease,
                " ! [rejected] main -> main (non-fast-forward)" to GitErrorKind.NonFastForward,
                " ! [rejected] main -> main (fetch first)" to GitErrorKind.NonFastForward,
                "fatal: Need to specify how to reconcile divergent branches." to GitErrorKind.Diverged,
                "CONFLICT (content): Merge conflict in a.txt" to GitErrorKind.Conflict,
                "error: could not apply 1a2b3c4... Topic" to GitErrorKind.Conflict,
                "error: Your local changes to the following files would be overwritten by checkout:" to
                    GitErrorKind.DirtyTree,
                "error: cannot rebase: You have unstaged changes." to GitErrorKind.DirtyTree,
                "error: the branch 'topic' is not fully merged" to GitErrorKind.UnmergedBranch,
                "error: cannot delete branch 'main' used by worktree at '/r'" to GitErrorKind.BranchCheckedOut,
                "fatal: 'a..b' is not a valid branch name" to GitErrorKind.InvalidName,
                "fatal: a branch named 'topic' already exists" to GitErrorKind.AlreadyExists,
                "fatal: The current branch topic has no upstream branch." to GitErrorKind.NoUpstream,
                "There is no tracking information for the current branch." to GitErrorKind.NoUpstream,
                "fatal: path 'nope.txt' does not exist in 'HEAD'" to GitErrorKind.PathMissing,
                "error: patch failed: a.txt:1\nerror: a.txt: patch does not apply" to GitErrorKind.PatchFailed,
                "fatal: bad object 1a2b3c4" to GitErrorKind.Corrupt,
                "error: open(\"secret/\"): Permission denied" to GitErrorKind.PermissionDenied,
                "something nobody has seen before" to GitErrorKind.Unknown,
                "" to GitErrorKind.Unknown,
            )
        for ((output, kind) in cases) {
            assertEquals(kind, GitErrorKind.classify(output), output)
        }
    }

    @Test
    fun judgesTheMessageBeforeATrailingStatusSummary() {
        // `git stash pop` prints `git status` after its own message when it stops.
        val conflict =
            lines(
                "Auto-merging a.txt",
                "CONFLICT (content): Merge conflict in a.txt",
                "On branch main",
                "Unmerged paths:",
                "\tboth modified:   a.txt",
                "",
                "no changes added to commit (use \"git add\" and/or \"git commit -a\")",
            )
        assertEquals(GitErrorKind.Conflict, GitErrorKind.classify(conflict))

        val dirty =
            lines(
                "error: Your local changes to the following files would be overwritten by merge:",
                "\ta.txt",
                "Please commit your changes or stash them before you merge.",
                "Aborting",
                "On branch main",
                "no changes added to commit (use \"git add\" and/or \"git commit -a\")",
            )
        assertEquals(GitErrorKind.DirtyTree, GitErrorKind.classify(dirty))

        // A commit with nothing staged prints only the summary; a file name in it is not a diagnosis.
        val nothing =
            lines(
                "On branch main",
                "Untracked files:",
                "\tnotes/merge conflict.md",
                "\tindex.lock.bak",
                "",
                "nothing added to commit but untracked files present (use \"git add\" to track)",
            )
        assertEquals(GitErrorKind.NothingToCommit, GitErrorKind.classify(nothing))
        assertEquals(GitErrorKind.NothingToCommit, GitErrorKind.classify("HEAD detached at 1a2b3c4\nnothing to commit"))
    }

    @Test
    fun settlesOverlappingMessagesByOrder() {
        // A rejected lease also prints the generic "Updates were rejected" advice.
        val lease = " ! [rejected] main -> main (stale info)\nhint: Updates were rejected because the tip is behind"
        assertEquals(GitErrorKind.StaleLease, GitErrorKind.classify(lease))
        // A signing failure ends with "failed to write commit object", which must not hide the cause.
        assertEquals(
            GitErrorKind.SigningFailed,
            GitErrorKind.classify("error: gpg failed to sign the data\nfatal: failed to write commit object"),
        )
        assertTrue(GitErrorKind.entries.last() == GitErrorKind.Unknown)
    }
}
