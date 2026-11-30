package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BranchesTest {
    @Test
    fun listsLocalAndRemoteBranchesWithTracking() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            val remote = addBareRemote()
            git("push", "--set-upstream", "origin", "main")
            git("remote", "set-head", "origin", "main")
            git("switch", "--create", "feature/login")
            val second = commit("Login form", "b.txt" to "1\n")
            git("push", "--set-upstream", "origin", "feature/login")
            commit("Local only", "b.txt" to "2\n")
            git("switch", "main")

            // Someone else pushes to main, so main is behind after the next fetch.
            val other = cloneOf(remote, "other")
            other.commit("Theirs", "c.txt" to "1\n")
            other.git("push", "origin", "main")
            git("fetch", "origin")

            val branches = repository.branches().associateBy { it.name }
            assertEquals(setOf("main", "feature/login", "origin/main", "origin/feature/login"), branches.keys)

            val main = branches.getValue("main")
            assertTrue(main.current)
            assertFalse(main.remote)
            assertEquals("refs/heads/main", main.fullRef)
            assertEquals(first, main.commit)
            assertEquals("origin/main", main.upstream)
            assertEquals(0, main.ahead)
            assertEquals(1, main.behind)
            assertEquals("1 behind", main.divergence)
            assertEquals("first", main.lastCommitSubject)
            assertNotNull(main.lastCommitDate)

            val feature = branches.getValue("feature/login")
            assertFalse(feature.current)
            assertEquals(1, feature.ahead)
            assertEquals("1 ahead", feature.divergence)
            assertEquals("feature/login", feature.shortName)
            assertNull(feature.remoteName)

            val remoteFeature = branches.getValue("origin/feature/login")
            assertTrue(remoteFeature.remote)
            assertEquals(second, remoteFeature.commit)
            assertEquals("origin", remoteFeature.remoteName)
            assertEquals("feature/login", remoteFeature.shortName)
            assertNull(remoteFeature.divergence)
        }

    @Test
    fun marksAnUpstreamThatIsGone() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            addBareRemote()
            git("switch", "--create", "topic")
            git("push", "--set-upstream", "origin", "topic")
            git("push", "origin", "--delete", "topic")

            val topic = repository.branches().single { it.name == "topic" }
            assertTrue(topic.upstreamGone)
            assertEquals("origin/topic", topic.upstream)
            assertNull(topic.ahead)
            assertNull(topic.divergence)
        }

    @Test
    fun describesDivergence() {
        fun branch(
            ahead: Int?,
            behind: Int?,
        ) = Branch("b", "refs/heads/b", false, false, "abc", "origin/b", false, ahead, behind, null, "")

        assertEquals("up to date", branch(0, 0).divergence)
        assertEquals("2 ahead, 3 behind", branch(2, 3).divergence)
        assertNull(branch(null, null).divergence)
    }

    @Test
    fun createsSwitchesRenamesAndDeletes() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")

            repository.createBranch("topic")
            assertEquals("topic", repository.status().branch.name)

            repository.createBranch("old-point", startPoint = first, checkout = false)
            assertEquals("topic", repository.status().branch.name)
            assertEquals(first, repository.branches().single { it.name == "old-point" }.commit)

            repository.checkout("main")
            assertEquals("main", repository.status().branch.name)

            repository.renameBranch("topic", "feature/renamed")
            assertEquals(setOf("main", "old-point", "feature/renamed"), repository.branches().map { it.name }.toSet())

            repository.deleteBranch("feature/renamed")
            assertEquals(setOf("main", "old-point"), repository.branches().map { it.name }.toSet())
            assertEquals(GitErrorKind.AlreadyExists, failureKind { repository.createBranch("old-point") })
        }

    @Test
    fun refusesToDeleteAnUnmergedBranchUnlessForced() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            commit("unmerged work", "b.txt" to "1\n")
            git("switch", "main")

            assertEquals(setOf("main"), repository.mergedBranches())
            assertEquals(GitErrorKind.UnmergedBranch, failureKind { repository.deleteBranch("topic") })
            assertEquals(GitErrorKind.BranchCheckedOut, failureKind { repository.deleteBranch("main") })

            repository.deleteBranch("topic", force = true)
            assertEquals(listOf("main"), repository.branches().map { it.name })
        }

    @Test
    fun refusesToSwitchOverCollidingLocalChanges() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            commit("topic", "a.txt" to "2\n")
            git("switch", "main")
            write("a.txt", "local\n")

            assertEquals(GitErrorKind.DirtyTree, failureKind { repository.checkout("topic") })
            assertEquals("local\n", read("a.txt"))
        }

    @Test
    fun tracksAndDeletesRemoteBranchesAndSetsUpstreams() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            addBareRemote()
            git("push", "origin", "main", "main:shared")
            git("fetch", "origin")

            repository.checkoutTracking("origin/shared", "shared")
            val shared = repository.branches().single { it.name == "shared" }
            assertTrue(shared.current)
            assertEquals("origin/shared", shared.upstream)

            repository.checkout("main")
            assertNull(repository.branches().single { it.name == "main" }.upstream)
            repository.setUpstream("main", "origin/main")
            assertEquals("origin/main", repository.branches().single { it.name == "main" }.upstream)
            repository.unsetUpstream("main")
            assertNull(repository.branches().single { it.name == "main" }.upstream)

            repository.deleteRemoteBranch("origin", "shared")
            assertFalse(repository.branches().any { it.name == "origin/shared" })
            assertEquals("", git("ls-remote", "--heads", "origin", "shared"))
        }

    @Test
    fun validatesBranchNames() =
        repoTest {
            assertNull(repository.branchNameError("feature/login-form"))
            assertEquals("Enter a branch name.", repository.branchNameError("  "))
            for (bad in listOf("has space", "-leading-dash", "double..dot", "ends.lock", "@{-1}", "a~b", "trailing/")) {
                assertNotNull(repository.branchNameError(bad), bad)
            }
        }
}
