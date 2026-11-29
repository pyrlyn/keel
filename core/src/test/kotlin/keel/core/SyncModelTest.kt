package keel.core

import keel.core.testing.workspaceTest
import keel.git.PullStrategy
import keel.git.Remote
import keel.git.testing.TempRepo
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncModelTest {
    @Test
    fun withoutRemotesEverythingExplainsWhyItIsDisabled() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = SyncModel(workspace)
            assertIs<Loadable.Loading>(model.remotes.value)

            model.load().join()

            assertEquals(emptyList(), model.remotes.value.valueOrNull)
            assertNull(model.lastFetched.value)
            assertEquals(Availability.disabled(SyncModel.NO_REMOTES), model.fetchAvailability())
            assertEquals(Availability.disabled(SyncModel.NO_REMOTES), model.pushAvailability())

            model.fetch().join()

            val notice = workspace.lastNotice()
            assertEquals("Fetch is not available", notice.title)
            assertEquals(SyncModel.NO_REMOTES, notice.message)
            notice.actions.single().run()
            assertEquals(Destination.Remotes, workspace.destination.value)
            assertTrue(model.events.value.isEmpty())
        }

    @Test
    fun fetchBringsRemoteCommitsAndRecordsTheOutput() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            repo.contributor(remote).pushCommit("theirs", "b.txt")
            val model = SyncModel(workspace) { Instant.EPOCH }

            // Without a load first: the shortcut works from any screen.
            model.fetch().join()

            assertNotNull(model.lastFetched.value)
            assertEquals(
                listOf("origin"),
                model.remotes.value.valueOrNull
                    ?.map { it.name },
            )
            assertEquals(1, model.branch?.behind)
            val event = model.events.value.single()
            assertEquals(SyncEvent("Fetch", event.output, ok = true, time = Instant.EPOCH), event)
            assertTrue(event.output.isNotBlank())
            assertEquals("Fetched", workspace.lastNotice().title)
        }

    @Test
    fun fetchWithPruneDropsBranchesDeletedOnTheRemote() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            repo.git("push", "origin", "main:gone")
            repo.contributor(remote).git("push", "origin", "--delete", "gone")
            val model = SyncModel(workspace)

            model.fetch().join()
            assertTrue("origin/gone" in repo.git("branch", "--remotes"))

            model.setOptions(SyncOptions(prune = true))
            model.fetch().join()

            assertFalse("origin/gone" in repo.git("branch", "--remotes"))
            assertEquals(2, model.events.value.size)
        }

    @Test
    fun pullFastForwardsWithoutAsking() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            val theirs = repo.contributor(remote).pushCommit("theirs", "b.txt")
            val model = SyncModel(workspace)

            model.pull().join()

            assertNull(model.dialog.value)
            assertEquals(theirs, repo.head())
            assertEquals("Pulled", workspace.lastNotice().title)
            assertEquals(
                "Pull",
                model.events.value
                    .first()
                    .title,
            )
        }

    @Test
    fun aDivergedPullAsksForTheStrategy() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            repo.contributor(remote).pushCommit("theirs", "b.txt")
            repo.commit("mine", "c.txt" to "mine\n")
            val model = SyncModel(workspace)
            model.fetch().join()

            model.pull().join()

            assertEquals(SyncDialog.ChooseStrategy(ahead = 1, behind = 1), model.dialog.value)
            assertEquals("mine", repo.git("log", "-1", "--format=%s").trim())

            model.pull(PullStrategy.Rebase).join()

            assertNull(model.dialog.value)
            assertEquals("0", repo.git("rev-list", "--merges", "--count", "HEAD").trim())
            assertEquals(listOf("mine", "theirs", "first"), repo.subjects())
        }

    @Test
    fun theConfiguredStrategyAndThePanelOptionSkipTheQuestion() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            val other = repo.contributor(remote)
            other.pushCommit("theirs", "b.txt")
            repo.commit("mine", "c.txt" to "mine\n")
            repo.git("config", "pull.rebase", "true")
            val model = SyncModel(workspace)
            model.fetch().join()

            model.pull().join()

            assertNull(model.dialog.value)
            assertEquals("0", repo.git("rev-list", "--merges", "--count", "HEAD").trim())

            other.pushCommit("theirs again", "d.txt")
            repo.commit("mine again", "e.txt" to "mine\n")
            model.setOptions(SyncOptions(pullStrategy = PullStrategy.Merge))
            model.fetch().join()
            model.pull().join()

            assertEquals("1", repo.git("rev-list", "--merges", "--count", "HEAD").trim())
        }

    @Test
    fun pullWithoutAnUpstreamIsRefusedWithTheReason() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            val model = SyncModel(workspace)

            model.pull().join()

            assertEquals("Pull is not available", workspace.lastNotice().title)
            assertEquals(SyncModel.NO_UPSTREAM, workspace.lastNotice().message)
            assertEquals(Availability.disabled(SyncModel.NO_UPSTREAM), model.forcePushAvailability())
            model.askForcePush()
            assertNull(model.dialog.value)
        }

    @Test
    fun pushWithoutAnUpstreamAsksWhereToPublish() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val remote = repo.addBareRemote()
            val model = SyncModel(workspace)

            model.push().join()

            val dialog = assertIs<SyncDialog.Publish>(model.dialog.value)
            assertEquals("main", dialog.branch)
            assertEquals(listOf("origin"), dialog.remotes.map { it.name })
            assertEquals("", repo.git("ls-remote", "--heads", remote.toString()).trim())

            model.publish("origin").join()

            assertNull(model.dialog.value)
            assertEquals("origin/main", model.branch?.upstream)
            assertEquals(repo.head(), remote.head(repo))
            assertEquals("Published main to origin", workspace.lastNotice().title)

            val next = repo.commit("second", "a.txt" to "two\n")
            model.push().join()

            assertNull(model.dialog.value)
            assertEquals(next, remote.head(repo))
            assertEquals("Pushed to origin", workspace.lastNotice().title)
        }

    @Test
    fun pushCanIncludeTags() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            repo.commit("second", "a.txt" to "two\n")
            repo.git("tag", "v1")
            val model = SyncModel(workspace)

            model.setOptions(SyncOptions(pushTags = true))
            model.push().join()

            assertTrue("refs/tags/v1" in repo.git("ls-remote", "--tags", remote.toString()))
        }

    @Test
    fun aRejectedPushOffersPullAndAConfirmedForcePush() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            val theirs = repo.contributor(remote).pushCommit("theirs", "b.txt")
            val mine = repo.commit("mine", "c.txt" to "mine\n")
            val model = SyncModel(workspace)

            model.push().join()

            val rejected = workspace.lastNotice()
            assertEquals(Severity.Error, rejected.severity)
            assertTrue(rejected.title.startsWith("Push failed"))
            val labels = rejected.actions.map { it.label }
            assertTrue(labels.containsAll(listOf(SyncModel.PULL, SyncModel.FORCE_PUSH, SyncModel.SHOW_HISTORY)))
            assertFalse(
                model.events.value
                    .first()
                    .ok,
            )
            assertEquals(theirs, remote.head(repo))

            rejected.actions.single { it.label == SyncModel.FORCE_PUSH }.run()

            assertEquals(SyncDialog.ForcePush("origin", "main"), model.dialog.value)
            assertEquals(theirs, remote.head(repo))

            // The lease still names the commit of the last fetch, so the remote's new commit is protected.
            model.forcePush().join()
            assertNull(model.dialog.value)
            assertEquals(theirs, remote.head(repo))
            assertTrue(workspace.lastNotice().actions.any { it.label == SyncModel.FETCH })

            model.fetch().join()
            model.forcePush().join()

            assertEquals(mine, remote.head(repo))
            assertEquals("Pushed to origin", workspace.lastNotice().title)
        }

    @Test
    fun theHistoryActionOpensHistory() =
        workspaceTest { workspace, repo ->
            val remote = repo.published()
            repo.contributor(remote).pushCommit("theirs", "b.txt")
            repo.commit("mine", "c.txt" to "mine\n")
            val model = SyncModel(workspace)
            model.push().join()

            workspace
                .lastNotice()
                .actions
                .single { it.label == SyncModel.SHOW_HISTORY }
                .run()

            assertEquals(Destination.History(), workspace.destination.value)
        }

    @Test
    fun remotesCanBeAddedEditedAndRemoved() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            val model = SyncModel(workspace)
            model.load().join()

            assertEquals("Enter a name for the remote.", model.remoteNameError(" "))
            assertNotNull(model.remoteNameError("bad name"))
            assertEquals("A remote named \"origin\" already exists.", model.remoteNameError("origin"))
            assertNull(model.remoteNameError("upstream"))

            model.ask(SyncDialog.AddRemote)
            assertEquals(SyncDialog.AddRemote, model.dialog.value)
            model.addRemote(" upstream ", " $FIRST_URL ").join()

            assertNull(model.dialog.value)
            assertEquals(Remote("upstream", FIRST_URL, FIRST_URL), model.remote("upstream"))
            assertEquals("Added remote upstream", workspace.lastNotice().title)

            model.editRemote(model.remote("upstream"), SECOND_URL, PUSH_URL).join()
            assertEquals(Remote("upstream", SECOND_URL, PUSH_URL), model.remote("upstream"))

            // A blank fetch URL keeps the stored one; a blank push URL goes back to using it.
            model.editRemote(model.remote("upstream"), "", "").join()
            assertEquals(Remote("upstream", SECOND_URL, SECOND_URL), model.remote("upstream"))

            model.ask(SyncDialog.RemoveRemote(model.remote("upstream")))
            assertIs<SyncDialog.RemoveRemote>(model.dialog.value)
            model.removeRemote(model.remote("upstream")).join()

            assertNull(model.dialog.value)
            assertEquals(
                listOf("origin"),
                model.remotes.value.valueOrNull
                    ?.map { it.name },
            )
            assertEquals("Removed remote upstream", workspace.lastNotice().title)
        }

    @Test
    fun aFailedRemoteChangeIsReported() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            val model = SyncModel(workspace)
            model.load().join()

            model.addRemote("origin", FIRST_URL).join()

            assertEquals(Severity.Error, workspace.lastNotice().severity)
            assertEquals(
                1,
                model.remotes.value.valueOrNull
                    ?.size,
            )
        }

    @Test
    fun aRemoteUrlWithCredentialsIsNeverShownInFull() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("remote", "add", "origin", "https://someone:$PASSWORD@example.invalid/repo.git")
            val model = SyncModel(workspace)
            model.load().join()

            val remote = model.remote("origin")

            assertFalse(PASSWORD in remote.safeFetchUrl)
            assertFalse(PASSWORD in remote.safePushUrl)
        }

    @Test
    fun commandsCarryTheGlobalShortcutsAndTheirReasons() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            val model = SyncModel(workspace)
            workspace.refresh()
            model.load().join()

            val commands = syncCommands(model).associateBy { it.id }

            assertEquals(KeyAction.Fetch, commands.getValue("sync.fetch").action)
            assertEquals(KeyAction.Pull, commands.getValue("sync.pull").action)
            assertEquals(KeyAction.Push, commands.getValue("sync.push").action)
            assertTrue(commands.getValue("sync.fetch").availability().enabled)
            assertEquals(Availability.disabled(SyncModel.NO_UPSTREAM), commands.getValue("sync.pull").availability())
            assertEquals(
                Availability.disabled(SyncModel.NO_UPSTREAM),
                commands.getValue("sync.push.force").availability(),
            )
            assertEquals("main", commands.getValue("sync.push").context())

            commands.getValue("sync.remote.add").run()
            assertEquals(SyncDialog.AddRemote, model.dialog.value)

            commands.getValue("sync.push").run()
            testScheduler.runCurrent()
            workspace.attempt(Task("wait for the push to ask")) {}
            assertIs<SyncDialog.Publish>(model.dialog.value)
        }
}

private const val FIRST_URL = "https://example.invalid/first.git"
private const val SECOND_URL = "https://example.invalid/second.git"
private const val PUSH_URL = "https://example.invalid/push.git"
private const val PASSWORD = "not-a-real-password"

private fun Workspace.lastNotice(): Notice = notifier.history.value.first()

private fun SyncModel.remote(name: String): Remote =
    remotes.value.valueOrNull
        .orEmpty()
        .first { it.name == name }

/** One commit on `main`, pushed to a new bare `origin` that `main` tracks. Returns the remote's path. */
private fun TempRepo.published(): Path {
    commit("first", "a.txt" to "one\n")
    val remote = addBareRemote()
    git("push", "--set-upstream", "origin", "main")
    return remote
}

/** A second working copy of the remote, standing in for somebody else. */
private fun TempRepo.contributor(remote: Path): TempRepo = cloneOf(remote, "contributor")

private fun TempRepo.pushCommit(
    message: String,
    file: String,
): String {
    val hash = commit(message, file to "$message\n")
    git("push", "origin", "main")
    return hash
}

private fun TempRepo.subjects(): List<String> = git("log", "--format=%s").trim().lines()

/** The commit `main` points at in the bare repository at this path. */
private fun Path.head(repo: TempRepo): String =
    repo.git("ls-remote", toString(), "refs/heads/main").substringBefore('\t').trim()
