package keel.core

import keel.core.testing.workspaceTest
import keel.git.ConflictSide
import keel.git.OperationKind
import keel.git.testing.TempRepo
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationModelTest {
    @Test
    fun setupPreviewsAMergeAndListsTheOtherBranches() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "base\n")
            repo.git("checkout", "-b", "feature")
            repo.commit("theirs", "b.txt" to "new\n")
            repo.git("checkout", "main")
            val model = OperationModel(workspace)
            assertEquals(OperationMode.Loading, model.mode.value)

            model.setup(OperationKind.Merge, "feature").join()

            assertEquals(OperationMode.Setup, model.mode.value)
            val form = model.form.state.value
            assertEquals(listOf("feature"), form.candidates)
            val preview = assertIs<OperationPreview.Merge>(form.preview?.valueOrNull)
            assertEquals(listOf("theirs"), preview.commits.map { it.subject })
            assertTrue(preview.preview.fastForward)
            assertFalse(preview.upToDate)
            assertTrue(model.form.startAvailability().enabled)
        }

    @Test
    fun setupWithoutARefWaitsForOne() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "base\n")
            val model = OperationModel(workspace)

            // Cherry-pick has no setup form of its own; the form falls back to merge.
            model.setup(OperationKind.CherryPick, null).join()

            assertEquals(OperationKind.Merge, model.form.state.value.kind)
            assertNull(model.form.state.value.preview)
            assertFalse(model.form.startAvailability().enabled)

            model.start().join()
            assertEquals("Cannot start the merge", workspace.lastNotice().title)
        }

    @Test
    fun thePreviewSaysWhenThereIsNothingToDoOrTheRefIsUnknown() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "base\n")
            repo.git("branch", "same")
            val model = OperationModel(workspace)

            model.setup(OperationKind.Merge, "same").join()

            assertEquals(
                true,
                model.form.state.value.preview
                    ?.valueOrNull
                    ?.upToDate,
            )
            val blocked = model.form.startAvailability()
            assertFalse(blocked.enabled)
            assertTrue(blocked.reason.orEmpty().startsWith("Already up to date"))

            model.form.setRef("nowhere")
            assertEquals(Loadable.Loading, model.form.state.value.preview)
            model.load().join()

            val failed = assertIs<Loadable.Failed>(model.form.state.value.preview)
            assertEquals("No branch or commit named \"nowhere\"", failed.error.title)
            assertFalse(model.form.startAvailability().enabled)
        }

    @Test
    fun switchingToRebasePreviewsTheCommitsToReplay() =
        workspaceTest { workspace, repo ->
            repo.conflicting()
            val model = OperationModel(workspace)
            model.setup(OperationKind.Merge, "feature").join()
            val merge =
                assertIs<OperationPreview.Merge>(
                    model.form.state.value.preview
                        ?.valueOrNull,
                )
            assertEquals(listOf("a.txt"), merge.preview.conflicts)

            model.form.setKind(OperationKind.Rebase)
            model.form.setKind(OperationKind.Revert)
            model.load().join()

            assertEquals(OperationKind.Rebase, model.form.state.value.kind)
            val rebase =
                assertIs<OperationPreview.Rebase>(
                    model.form.state.value.preview
                        ?.valueOrNull,
                )
            assertEquals(listOf("ours"), rebase.commits.map { it.subject })
        }

    @Test
    fun aCleanMergeFinishesAndOpensHistory() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "base\n")
            repo.git("checkout", "-b", "feature")
            repo.commit("theirs", "b.txt" to "new\n")
            repo.git("checkout", "main")
            val model = OperationModel(workspace)
            model.setup(OperationKind.Merge, "feature").join()
            model.form.setNoFastForward(true)

            model.start().join()

            assertEquals("Merge finished", workspace.lastNotice().title)
            assertEquals(Destination.History(), workspace.destination.value)
            assertEquals("1", repo.git("rev-list", "--merges", "--count", "HEAD").trim())
            assertEquals(OperationMode.Setup, model.mode.value)
        }

    @Test
    fun aMergeThatConflictsOpensTheResolver() =
        workspaceTest { workspace, repo ->
            repo.conflicting()
            val model = OperationModel(workspace)
            model.setup(OperationKind.Merge, "feature").join()

            model.start().join()

            val mode = assertIs<OperationMode.Resolving>(model.mode.value)
            assertEquals(OperationKind.Merge, mode.state?.kind)
            assertEquals(Severity.Warning, workspace.lastNotice().severity)
            assertEquals("Merge stopped for conflicts", workspace.lastNotice().title)
            assertTrue(
                workspace.notifier.history.value
                    .none { it.severity == Severity.Error },
            )
            assertEquals(
                listOf("a.txt" to false),
                model.resolver.files.value
                    .map { it.path to it.resolved },
            )
            assertEquals("a.txt", model.resolver.selectedPath.value)
            val detail = model.shownDetail()
            assertEquals(1, detail.conflicts.size)
            assertEquals("ours\n", detail.sides[ConflictSide.Ours])
            assertEquals("theirs\n", detail.sides[ConflictSide.Theirs])
            assertEquals("base\n", detail.sides[ConflictSide.Base])
            assertEquals("your current branch", model.meaning(ConflictSide.Ours))
            assertEquals("the branch being merged in", model.meaning(ConflictSide.Theirs))
            assertEquals(OperationModel.BASE_MEANING, model.meaning(ConflictSide.Base))
            assertTrue(model.message.value.startsWith("Merge branch 'feature'"))
            assertEquals("Merge in progress", model.summary())
        }

    @Test
    fun takingASidePerConflictThenContinuingConcludesTheMerge() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)
            assertEquals(Availability.disabled(OperationModel.UNRESOLVED), model.continueAvailability())

            assertNotNull(model.resolver.takeForSelected(ConflictSide.Theirs)).join()

            assertEquals("theirs\n", repo.read("a.txt"))
            assertTrue(model.shownDetail().conflicts.isEmpty())
            assertNull(model.resolver.takeForSelected(ConflictSide.Ours))

            model.resolver.markResolved("a.txt").join()

            assertNull(model.dialog.value)
            assertTrue(
                model.resolver.files.value
                    .single()
                    .resolved,
            )
            assertEquals(0, model.resolver.unresolved)
            assertTrue(model.continueAvailability().enabled)

            model.setMessage("Merged by hand")
            model.continueOperation().join()

            assertEquals(OperationMode.Setup, model.mode.value)
            assertEquals("Merge finished", workspace.lastNotice().title)
            assertEquals(Destination.History(), workspace.destination.value)
            assertEquals("Merged by hand", repo.git("log", "-1", "--format=%s").trim())
            assertNull(workspace.operation.value)
        }

    @Test
    fun bothSidesCanBeKeptInOrder() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)

            model.resolver.chooseConflict(0, listOf(ConflictSide.Theirs, ConflictSide.Ours)).join()

            assertEquals("theirs\nours\n", repo.read("a.txt"))
        }

    @Test
    fun continuingIsRefusedWhileFilesAreUnresolved() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)

            model.continueOperation().join()

            assertEquals("Cannot continue yet", workspace.lastNotice().title)
            assertIs<OperationMode.Resolving>(model.mode.value)
            assertNotNull(workspace.operation.value)
        }

    @Test
    fun markingAFileWithMarkersAsksFirst() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)

            model.resolver.markResolved("a.txt").join()

            assertEquals(OperationDialog.MarkersRemain("a.txt", 1), model.dialog.value)
            assertFalse(
                model.resolver.files.value
                    .single()
                    .resolved,
            )

            model.dismiss()
            assertNull(model.dialog.value)
            model.resolver.confirmMarkResolved().join()
            assertFalse(
                model.resolver.files.value
                    .single()
                    .resolved,
            )

            model.resolver.markResolved("a.txt").join()
            model.resolver.confirmMarkResolved().join()

            assertNull(model.dialog.value)
            assertTrue(
                model.resolver.files.value
                    .single()
                    .resolved,
            )
        }

    @Test
    fun aResolutionCanBeTakenBack() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)
            model.resolver.takeSide(ConflictSide.Ours).join()
            assertEquals("ours\n", repo.read("a.txt"))
            model.resolver.markResolved("a.txt").join()
            assertTrue(
                model.resolver.files.value
                    .single()
                    .resolved,
            )

            model.resolver.markUnresolved("a.txt").join()

            assertFalse(
                model.resolver.files.value
                    .single()
                    .resolved,
            )
            assertEquals(1, model.resolver.unresolved)
            assertEquals("ours\n", repo.read("a.txt"))
        }

    @Test
    fun theResultCanBeEditedByHand() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)

            model.resolver.editResult("typed\n")

            assertTrue(model.shownDetail().edited)
            assertTrue(model.shownDetail().conflicts.isEmpty())
            assertTrue("<<<<<<<" in repo.read("a.txt"))

            // A refresh must not throw away what was typed.
            model.load().join()
            assertEquals("typed\n", model.shownDetail().result)

            model.resolver.saveResult().join()

            assertEquals("typed\n", repo.read("a.txt"))
            assertFalse(model.shownDetail().edited)

            model.resolver.editResult("typed again\n")
            model.resolver.markResolved("a.txt").join()

            assertEquals("typed again\n", repo.read("a.txt"))
            assertTrue(
                model.resolver.files.value
                    .single()
                    .resolved,
            )
        }

    @Test
    fun abortIsConfirmedAndPutsEverythingBack() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)
            model.resolver.takeSide(ConflictSide.Theirs).join()

            model.askAbort()

            assertEquals(OperationDialog.Abort(OperationKind.Merge), model.dialog.value)
            assertEquals("theirs\n", repo.read("a.txt"))
            assertNotNull(workspace.operation.value)

            model.abort().join()

            assertNull(model.dialog.value)
            assertEquals("ours\n", repo.read("a.txt"))
            assertNull(workspace.operation.value)
            assertEquals(OperationMode.Setup, model.mode.value)
            assertEquals(Destination.Changes, workspace.destination.value)
            assertEquals("Merge aborted", workspace.lastNotice().title)
            assertTrue(
                model.resolver.files.value
                    .isEmpty(),
            )
        }

    @Test
    fun aRebaseStepCanBeSkipped() =
        workspaceTest { workspace, repo ->
            repo.conflicting()
            val model = OperationModel(workspace)
            model.setup(OperationKind.Rebase, "feature").join()
            workspace.refresh()
            assertFalse(model.skipAvailability().enabled)

            model.start().join()

            val mode = assertIs<OperationMode.Resolving>(model.mode.value)
            assertEquals(OperationKind.Rebase, mode.state?.kind)
            assertEquals("Rebase stopped for conflicts", workspace.lastNotice().title)
            assertEquals("Rebase in progress, step 1 of 1", model.summary())
            assertEquals("your commit that is being replayed", model.meaning(ConflictSide.Theirs))
            assertTrue(model.skipAvailability().enabled)

            model.skip().join()

            assertEquals(OperationMode.Setup, model.mode.value)
            assertEquals("Rebase finished", workspace.lastNotice().title)
            assertEquals(listOf("theirs", "first"), repo.subjects())
        }

    @Test
    fun aRebaseContinuesAfterItsConflictIsResolved() =
        workspaceTest { workspace, repo ->
            repo.conflicting()
            val model = OperationModel(workspace)
            model.setup(OperationKind.Rebase, "feature").join()
            model.start().join()

            model.resolver.takeSide(ConflictSide.Theirs).join()
            model.resolver.markResolved("a.txt").join()
            model.continueOperation().join()

            assertEquals("Rebase finished", workspace.lastNotice().title)
            assertEquals(listOf("ours", "theirs", "first"), repo.subjects())
            assertEquals("ours\n", repo.read("a.txt"))
        }

    @Test
    fun aMergeHasNoStepToSkip() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)

            assertEquals(Availability.disabled("A merge has no step to skip."), model.skipAvailability())
            model.skip().join()

            assertEquals("Nothing to skip", workspace.lastNotice().title)
            assertNotNull(workspace.operation.value)
        }

    @Test
    fun stashConflictsUseTheSameResolverAndLeaveWhenDone() =
        workspaceTest { workspace, repo ->
            repo.stashConflict()
            val model = OperationModel(workspace)
            workspace.refresh()

            model.setup(OperationKind.Merge, null).join()

            assertEquals(OperationMode.Resolving(null), model.mode.value)
            assertEquals(OperationModel.STASH_LABEL, model.summary())
            assertEquals(OperationModel.STASH_THEIRS, model.meaning(ConflictSide.Theirs))
            assertEquals(OperationModel.STASH_OURS, model.meaning(ConflictSide.Ours))
            assertFalse(model.skipAvailability().enabled)

            model.resolver.takeSide(ConflictSide.Theirs).join()
            model.resolver.markResolved("a.txt").join()

            // Git no longer lists the file; the resolver keeps it until the user leaves.
            assertEquals(OperationMode.Resolving(null), model.mode.value)
            assertEquals(
                listOf("a.txt" to true),
                model.resolver.files.value
                    .map { it.path to it.resolved },
            )
            assertTrue(model.continueAvailability().enabled)

            model.continueOperation().join()

            assertEquals(OperationMode.Setup, model.mode.value)
            assertEquals(Destination.Changes, workspace.destination.value)
            assertEquals("All conflicts are resolved", workspace.lastNotice().title)
            assertEquals("stashed\n", repo.read("a.txt"))
        }

    @Test
    fun abortingStashConflictsRestoresTheFilesAndKeepsTheStash() =
        workspaceTest { workspace, repo ->
            repo.stashConflict()
            val model = OperationModel(workspace)
            model.load().join()

            model.askAbort()
            assertEquals(OperationDialog.Abort(null), model.dialog.value)
            model.abort().join()

            assertEquals("ours\n", repo.read("a.txt"))
            assertEquals("${OperationModel.STASH_LABEL} aborted", workspace.lastNotice().title)
            assertEquals(
                1,
                repo
                    .git("stash", "list")
                    .trim()
                    .lines()
                    .size,
            )
            assertEquals(OperationMode.Setup, model.mode.value)
        }

    @Test
    fun selectionMovesBetweenFilesAndConflicts() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to LONG_BASE, "b.txt" to "base\n")
            repo.git("checkout", "-b", "feature")
            repo.commit(
                "theirs",
                "a.txt" to LONG_BASE.replace("one", "THEIRS 1").replace("nine", "THEIRS 9"),
                "b.txt" to "theirs\n",
            )
            repo.git("checkout", "main")
            repo.commit(
                "ours",
                "a.txt" to LONG_BASE.replace("one", "OURS 1").replace("nine", "OURS 9"),
                "b.txt" to "ours\n",
            )
            val model = OperationModel(workspace)
            model.setup(OperationKind.Merge, "feature").join()
            model.start().join()

            assertEquals(
                listOf("a.txt", "b.txt"),
                model.resolver.files.value
                    .map { it.path },
            )
            assertEquals(2, model.shownDetail().conflicts.size)
            assertFalse(model.resolver.moveConflict(-1))
            assertTrue(model.resolver.moveConflict(1))
            assertEquals(1, model.resolver.selectedConflict.value)
            assertFalse(model.resolver.moveConflict(1))

            assertNotNull(model.resolver.takeForSelected(ConflictSide.Ours)).join()

            assertTrue("OURS 9" in repo.read("a.txt"))
            assertTrue("<<<<<<<" in repo.read("a.txt"))
            assertEquals(0, model.resolver.selectedConflict.value)

            assertNull(model.resolver.moveFile(-1))
            assertNotNull(model.resolver.moveFile(1)).join()

            assertEquals("b.txt", model.resolver.selectedPath.value)
            assertEquals("b.txt", model.shownDetail().file.path)
            assertNull(model.resolver.moveFile(1))

            model.resolver.select("a.txt").join()
            model.resolver.selectConflict(5)
            assertEquals("a.txt", model.shownDetail().file.path)
            assertEquals(0, model.resolver.selectedConflict.value)
        }

    @Test
    fun aFileThatIsNotTextOnlyOffersWholeSides() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.bin" to "base\u0000\n")
            repo.git("checkout", "-b", "feature")
            repo.commit("theirs", "a.bin" to "theirs\u0000\n")
            repo.git("checkout", "main")
            repo.commit("ours", "a.bin" to "ours\u0000\n")
            val model = OperationModel(workspace)
            model.setup(OperationKind.Merge, "feature").join()
            model.start().join()

            val detail = model.shownDetail()
            assertTrue(detail.binary)
            assertTrue(detail.sides.isEmpty())
            assertNull(model.resolver.takeForSelected(ConflictSide.Theirs))

            model.resolver.takeSide(ConflictSide.Theirs).join()
            model.resolver.markResolved("a.bin").join()

            assertEquals("theirs\u0000\n", repo.read("a.bin"))
            assertTrue(
                model.resolver.files.value
                    .single()
                    .resolved,
            )
        }

    @Test
    fun theMergeToolIsOfferedOnlyWhenGitHasOne() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)
            assertNull(model.resolver.mergeTool.value)

            val configured = TempRepo.create()
            configured.use { other ->
                other.git("config", "merge.tool", "keel-test-tool")
                // A tool that takes the remote side, so the test needs no real merge program.
                other.git("config", "mergetool.keel-test-tool.cmd", "cp \"\$REMOTE\" \"\$MERGED\"")
                other.git("config", "mergetool.keel-test-tool.trustExitCode", "true")
                other.git("config", "mergetool.keepBackup", "false")
                val otherWorkspace = keel.core.testing.testWorkspace(backgroundScope, other)
                val withTool = other.conflictedMerge(otherWorkspace)

                assertEquals("keel-test-tool", withTool.resolver.mergeTool.value)
                withTool.resolver.runMergeTool().join()

                assertEquals("theirs\n", other.read("a.txt"))
            }
        }

    @Test
    fun aRepositoryThatCannotBeReadShowsTheError() =
        workspaceTest { workspace, repo ->
            val model = repo.conflictedMerge(workspace)
            Files.move(repo.root.resolve(".git"), repo.root.resolve("git-moved-away"))

            model.load().join()

            // Still the resolver: the repository is mid-operation and Abort must stay within reach.
            assertIs<OperationMode.Resolving>(model.mode.value)
            assertNotNull(model.refreshError.value)

            val fresh = OperationModel(workspace)
            fresh.load().join()
            assertIs<OperationMode.Failed>(fresh.mode.value)
        }

    @Test
    fun commandsSayWhyTheyAreUnavailable() =
        workspaceTest { workspace, repo ->
            repo.conflicting()
            val model = OperationModel(workspace)
            workspace.refresh()
            val idle = operationCommands(model).associateBy { it.id }

            val nothing = Availability.disabled(OperationModel.NOTHING_IN_PROGRESS)
            assertEquals(nothing, idle.getValue("operation.continue").availability())
            assertEquals(nothing, idle.getValue("operation.abort").availability())
            assertEquals(nothing, idle.getValue("operation.skip").availability())
            assertEquals(nothing, idle.getValue("operation.resolver").availability())
            assertTrue(idle.getValue("operation.merge").availability().enabled)
            assertEquals(KeyAction.ContinueOperation, idle.getValue("operation.continue").action)
            model.askAbort()
            assertNull(model.dialog.value)

            idle.getValue("operation.rebase").run()
            assertEquals(Destination.Operation(OperationKind.Rebase), workspace.destination.value)

            model.setup(OperationKind.Merge, "feature").join()
            model.start().join()
            val busy = operationCommands(model).associateBy { it.id }

            assertTrue(busy.getValue("operation.resolver").availability().enabled)
            assertTrue(busy.getValue("operation.abort").availability().enabled)
            assertEquals(
                Availability.disabled(OperationModel.UNRESOLVED),
                busy.getValue("operation.continue").availability(),
            )
            assertEquals(
                Availability.disabled(OperationModel.FINISH_FIRST),
                busy.getValue("operation.merge").availability(),
            )
            assertEquals("Merge in progress", busy.getValue("operation.resolver").context())

            busy.getValue("operation.resolver").run()
            assertEquals(Destination.Operation(), workspace.destination.value)
            busy.getValue("operation.abort").run()
            assertEquals(OperationDialog.Abort(OperationKind.Merge), model.dialog.value)
        }
}

private const val LONG_BASE = "one\ntwo\nthree\nfour\nfive\nsix\nseven\neight\nnine\n"

private fun Workspace.lastNotice(): Notice = notifier.history.value.first()

private fun OperationModel.shownDetail(): ConflictDetail = checkNotNull(resolver.detail.value?.valueOrNull)

private fun TempRepo.subjects(): List<String> = git("log", "--format=%s").trim().lines()

/** `main` ("ours") and `feature` ("theirs") both rewrite the only line of `a.txt`. */
private fun TempRepo.conflicting() {
    commit("first", "a.txt" to "base\n")
    git("checkout", "-b", "feature")
    commit("theirs", "a.txt" to "theirs\n")
    git("checkout", "main")
    commit("ours", "a.txt" to "ours\n")
}

/** A merge of `feature` stopped on its one conflict, with the model showing the resolver. */
private suspend fun TempRepo.conflictedMerge(workspace: Workspace): OperationModel {
    conflicting()
    val model = OperationModel(workspace)
    model.setup(OperationKind.Merge, "feature").join()
    model.start().join()
    return model
}

/** A stash that no longer applies cleanly: popping it leaves `a.txt` conflicted with no operation running. */
private fun TempRepo.stashConflict() {
    commit("first", "a.txt" to "base\n")
    write("a.txt", "stashed\n")
    git("stash")
    commit("ours", "a.txt" to "ours\n")
    runCatching { git("stash", "pop") }
}
