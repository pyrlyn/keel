package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemotesTest {
    @Test
    fun addsEditsAndRemovesRemotes() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            assertTrue(repository.remotes().isEmpty())

            repository.addRemote("origin", "https://example.com/team/app.git")
            repository.addRemote("backup", "git@example.com:team/app.git")
            assertEquals(
                listOf(
                    Remote("backup", "git@example.com:team/app.git", "git@example.com:team/app.git"),
                    Remote("origin", "https://example.com/team/app.git", "https://example.com/team/app.git"),
                ),
                repository.remotes().sortedBy { it.name },
            )
            assertEquals(
                GitErrorKind.AlreadyExists,
                failureKind { repository.addRemote("origin", "https://example.com/x.git") },
            )

            repository.setRemoteUrls("origin", "https://example.com/team/new.git", "git@example.com:team/new.git")
            assertEquals(
                Remote("origin", "https://example.com/team/new.git", "git@example.com:team/new.git"),
                repository.remotes().single { it.name == "origin" },
            )

            repository.setRemoteUrls("origin", "https://example.com/team/new.git", "")
            assertEquals(
                "https://example.com/team/new.git",
                repository.remotes().single { it.name == "origin" }.pushUrl,
            )
            // Clearing a push URL that is not set must not fail.
            repository.setRemoteUrls("origin", "https://example.com/team/new.git", "")

            repository.removeRemote("backup")
            assertEquals(listOf("origin"), repository.remotes().map { it.name })
        }

    @Test
    fun masksCredentialsInRemoteUrls() {
        val fake = "user:" + "p".repeat(12)
        val remote =
            Remote("origin", "https://$fake@example.com/team/app.git", "https://$fake@example.com/team/app.git")
        assertEquals("https://${Redactor.MASK}@example.com/team/app.git", remote.safeFetchUrl)
        assertEquals("https://${Redactor.MASK}@example.com/team/app.git", remote.safePushUrl)
    }

    @Test
    fun pushesWithUpstreamAndReportsWhenBehind() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            val remote = addBareRemote()
            assertNull(repository.lastFetched())

            repository.push(PushOptions("origin", "main", setUpstream = true))
            assertEquals("origin/main", repository.status().branch.upstream)

            val other = cloneOf(remote, "other")
            other.commit("theirs", "b.txt" to "1\n")
            other.git("push", "origin", "main")
            commit("ours", "c.txt" to "1\n")

            assertEquals(GitErrorKind.NonFastForward, failureKind { repository.push(PushOptions("origin", "main")) })

            val progress = mutableListOf<String>()
            repository.fetch(FetchOptions("origin")) { progress += it }
            assertNotNull(repository.lastFetched())
            val branch = repository.status().branch
            assertEquals(1 to 1, branch.ahead to branch.behind)
        }

    @Test
    fun pullsByMergeOrRebase() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            val remote = addBareRemote()
            repository.push(PushOptions("origin", "main", setUpstream = true))
            val other = cloneOf(remote, "other")

            other.commit("theirs 1", "b.txt" to "1\n")
            other.git("push", "origin", "main")
            commit("ours 1", "c.txt" to "1\n")
            repository.pull(PullStrategy.Merge)
            assertEquals(2, git("log", "-1", "--format=%P").trim().split(' ').size)
            assertEquals("1\n", read("b.txt"))

            repository.push(PushOptions("origin", "main"))
            other.git("pull", "--no-rebase")
            other.commit("theirs 2", "b.txt" to "2\n")
            other.git("push", "origin", "main")
            commit("ours 2", "c.txt" to "2\n")
            repository.pull(PullStrategy.Rebase)
            assertEquals("ours 2\ntheirs 2\n", git("log", "-2", "--format=%s"))
            assertEquals(1, git("log", "-1", "--format=%P").trim().split(' ').size)
        }

    @Test
    fun pullWithoutAnUpstreamSaysSo() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            addBareRemote()

            assertEquals(GitErrorKind.NoUpstream, failureKind { repository.pull(PullStrategy.Merge) })
        }

    @Test
    fun forcePushesOnlyOverWhatWasLastFetched() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            val remote = addBareRemote()
            repository.push(PushOptions("origin", "main", setUpstream = true))
            commit("second", "a.txt" to "2\n")
            repository.push(PushOptions("origin", "main"))

            git("commit", "--amend", "--message", "second, reworded")
            assertEquals(GitErrorKind.NonFastForward, failureKind { repository.push(PushOptions("origin", "main")) })
            repository.push(PushOptions("origin", "main", forceWithLease = true))
            assertEquals(head(), git("ls-remote", "origin", "refs/heads/main").substringBefore('\t'))

            // Someone pushes in between: the lease no longer holds and their commit must survive.
            val other = cloneOf(remote, "other")
            other.commit("theirs", "b.txt" to "1\n")
            other.git("push", "origin", "main")
            git("commit", "--amend", "--message", "second, reworded again")
            assertEquals(
                GitErrorKind.StaleLease,
                failureKind {
                    repository.push(PushOptions("origin", "main", forceWithLease = true))
                },
            )
            assertEquals(other.head(), git("ls-remote", "origin", "refs/heads/main").substringBefore('\t'))
        }

    @Test
    fun fetchPrunesDeletedRemoteBranchesOnRequest() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            val remote = addBareRemote()
            git("push", "origin", "main", "main:doomed")
            git("fetch", "origin")
            val other = cloneOf(remote, "other")
            other.git("push", "origin", "--delete", "doomed")

            repository.fetch(FetchOptions(prune = false))
            assertTrue(repository.branches().any { it.name == "origin/doomed" })

            repository.fetch(FetchOptions("origin", prune = true))
            assertFalse(repository.branches().any { it.name == "origin/doomed" })
        }

    @Test
    fun pushesTagsAlongWithTheBranch() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            addBareRemote()
            git("tag", "v1")

            repository.push(PushOptions("origin", "main", tags = true))

            assertTrue(repository.remoteHasTag("origin", "v1"))
        }

    @Test
    fun fetchFromAMissingRemoteFailsWithANetworkKind() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            repository.addRemote("origin", sandbox.resolve("nowhere.git").toString())

            assertEquals(GitErrorKind.Network, failureKind { repository.fetch(FetchOptions("origin")) })
        }

    @Test
    fun readsTheConfiguredPullStrategy() =
        repoTest {
            assertNull(repository.configuredPullStrategy())
            git("config", "pull.rebase", "false")
            assertEquals(PullStrategy.Merge, repository.configuredPullStrategy())
            git("config", "pull.rebase", "true")
            assertEquals(PullStrategy.Rebase, repository.configuredPullStrategy())
            git("config", "pull.rebase", "merges")
            assertEquals(PullStrategy.Rebase, repository.configuredPullStrategy())
        }

    @Test
    fun parsesRemoteListings() {
        val output =
            lines(
                "origin\thttps://example.com/a.git (fetch)",
                "origin\tgit@example.com:a.git (push)",
                "fork\t/tmp/my fork (fetch)",
                "fork\t/tmp/my fork (push)",
            )
        assertEquals(
            listOf(
                Remote("origin", "https://example.com/a.git", "git@example.com:a.git"),
                Remote("fork", "/tmp/my fork", "/tmp/my fork"),
            ),
            RemoteParser.parse(output),
        )
    }

    @Test
    fun mapsRemoteUrlsToWebAddresses() {
        val expected = "https://github.com/team/app"
        for (url in listOf(
            "https://github.com/team/app.git",
            "https://github.com/team/app",
            "https://github.com/team/app/",
            "http://github.com/team/app.git",
            "git@github.com:team/app.git",
            "ssh://git@github.com/team/app.git",
            "ssh://git@github.com:22/team/app.git",
            "git://github.com/team/app.git",
            "  git@github.com:team/app  ",
        )) {
            assertEquals(expected, HostUrl.web(url), url)
        }
        assertEquals(
            "https://gitlab.example.com/group/sub/app",
            HostUrl.web("git@gitlab.example.com:group/sub/app.git"),
        )
        assertEquals("https://example.com/team/app", HostUrl.web("https://user@example.com/team/app.git"))
        for (local in listOf("/srv/git/app.git", "../app", "file:///srv/git/app.git", "")) {
            assertNull(HostUrl.web(local), local)
        }
        assertEquals("$expected/commit/abc123", HostUrl.commit("git@github.com:team/app.git", "abc123"))
        assertEquals("$expected/tree/feature/x", HostUrl.branch("git@github.com:team/app.git", "feature/x"))
        assertNull(HostUrl.commit("/srv/git/app.git", "abc123"))
    }
}
