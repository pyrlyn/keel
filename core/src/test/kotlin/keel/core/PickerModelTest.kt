package keel.core

import keel.core.testing.REPOSITORY_TEST_TIMEOUT
import keel.core.testing.testApp
import keel.git.Git
import keel.git.GitErrorKind
import keel.git.Identity
import keel.git.testing.TempRepo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PickerModelTest {
    private fun pickerTest(block: suspend TestScope.(model: PickerModel, repo: TempRepo) -> Unit) =
        runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
            TempRepo.create().use { repo -> block(PickerModel(testApp(backgroundScope, repo)), repo) }
        }

    /** Starts a clone with a stand-in `git` that never finishes, so the test decides when it stops. */
    private fun slowCloneTest(block: suspend TestScope.(model: PickerModel, clone: Job) -> Unit) =
        runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
            TempRepo.create().use { repo ->
                val slow =
                    Files.writeString(
                        repo.sandbox.resolve("slow-git"),
                        "#!/bin/sh\nexec sleep $SLOW_GIT_SECONDS\n",
                    )
                Files.setPosixFilePermissions(slow, PosixFilePermissions.fromString("rwx------"))
                val home = repo.sandbox.resolve("keel-home")
                val context = AppContext(AppPaths(home, home), backgroundScope, gitFor = { Git(slow.toString()) })
                val model = PickerModel(AppModel(context))
                model.ask(PickerDialog.Clone)

                val clone = model.clone("https://example.com/a.git", repo.sandbox.resolve("clone").toString())
                testScheduler.runCurrent()
                block(model, clone)
            }
        }

    private fun PickerModel.remember(vararg paths: Path) = paths.forEach { app.context.recents.touch(it.toString()) }

    private fun PickerModel.entry(path: Path): RepositoryEntry =
        entries.value.valueOrNull!!
            .first { it.path == path.toString() }

    private fun TempRepo.folder(name: String): Path = Files.createDirectories(sandbox.resolve(name))

    @Test
    fun loadMarksMissingFoldersAndSelectsTheRepositoryUsedLast() =
        pickerTest { model, repo ->
            val gone = repo.sandbox.resolve("gone")
            model.remember(repo.root, gone)
            assertIs<Loadable.Loading>(model.entries.value)

            model.load().join()

            assertFalse(model.entry(repo.root).missing)
            assertTrue(model.entry(gone).missing)
            assertEquals(gone.toString(), model.selected.value)
            assertEquals("gone", model.entry(gone).name)
            assertNotNull(model.entry(gone).lastOpened)
        }

    @Test
    fun theFirstLoadChecksGitAndReadsTheIdentity() =
        pickerTest { model, _ ->
            model.load().join()

            assertIs<Loadable.Ready<*>>(model.gitCheck.value)
            assertEquals(
                Identity(TempRepo.USER_NAME, TempRepo.USER_EMAIL),
                model.identity.value.valueOrNull,
            )
        }

    @Test
    fun anEmptyListSelectsNothingAndReturnAsksForAFolder() =
        pickerTest { model, _ ->
            model.load().join()

            assertEquals(emptyList(), model.rows.value)
            assertNull(model.selected.value)
            assertNull(model.activate())
            assertEquals(PickerDialog.OpenFolder, model.dialog.value)
        }

    @Test
    fun openEntersTheWorkspaceAndRemembersTheRepository() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")

            model.open(repo.root.toString()).join()

            assertEquals(
                listOf(repo.root),
                model.app.workspaces.value
                    .map { it.repository.root },
            )
            assertFalse(model.app.pickerVisible.value)
            assertNull(model.failure.value)
            assertNull(model.busy.value)
            assertEquals(listOf(repo.root.toString()), model.rows.value.map { it.path })
        }

    @Test
    fun openingAFolderInsideARepositoryOpensItsRoot() =
        pickerTest { model, repo ->
            repo.commit("first", "sub/a.txt" to "one\n")

            model.open(repo.root.resolve("sub").toString()).join()

            assertEquals(
                listOf(repo.root),
                model.app.workspaces.value
                    .map { it.repository.root },
            )
        }

    @Test
    fun aFolderThatIsNotARepositoryFailsAndKeepsThePicker() =
        pickerTest { model, repo ->
            val plain = repo.folder("plain")

            model.open(plain.toString()).join()

            val failure = assertNotNull(model.failure.value)
            assertEquals(plain.toString(), failure.path)
            assertEquals(GitErrorKind.NotARepository, failure.error.kind)
            assertTrue(model.app.pickerVisible.value)
            assertEquals(emptyList(), model.app.workspaces.value)

            model.dismissFailure()
            assertNull(model.failure.value)
        }

    @Test
    fun aMissingRecentFailsOnItsOwnRow() =
        pickerTest { model, repo ->
            val gone = repo.sandbox.resolve("gone")
            model.remember(gone)
            model.load().join()

            model.activate()!!.join()

            val failure = assertNotNull(model.failure.value)
            assertEquals(gone.toString(), failure.path)
            assertEquals(GitErrorKind.PathMissing, failure.error.kind)
        }

    @Test
    fun aRepositoryThatIsAlreadyOpenIsFocusedUnlessANewWindowIsAsked() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")
            model.open(repo.root.toString()).join()

            model.open(repo.root.toString()).join()
            assertEquals(1, model.app.workspaces.value.size)

            model.open(repo.root.toString(), newWindow = true).join()
            assertEquals(2, model.app.workspaces.value.size)
        }

    @Test
    fun pinningMovesARowToTheFrontAndBack() =
        pickerTest { model, repo ->
            val first = repo.folder("first")
            val second = repo.folder("second")
            model.remember(first, second)
            model.load().join()
            assertEquals(listOf(second, first).map(Path::toString), model.rows.value.map { it.path })

            model.togglePin(model.entry(first)).join()
            assertEquals(listOf(first, second).map(Path::toString), model.rows.value.map { it.path })
            assertTrue(model.entry(first).pinned)

            model.togglePin(model.entry(first)).join()
            assertEquals(listOf(second, first).map(Path::toString), model.rows.value.map { it.path })
        }

    @Test
    fun forgettingRemovesTheEntryButNotTheFolder() =
        pickerTest { model, repo ->
            val folder = repo.folder("kept")
            model.remember(folder)
            model.load().join()
            model.ask(PickerDialog.Forget(model.entry(folder)))
            assertIs<PickerDialog.Forget>(model.dialog.value)

            model.forget(model.entry(folder)).join()

            assertEquals(emptyList(), model.rows.value)
            assertNull(model.dialog.value)
            assertTrue(Files.isDirectory(folder))
        }

    @Test
    fun aMovedRepositoryIsRelocatedKeepingItsPin() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val gone = repo.sandbox.resolve("old-place")
            model.remember(gone)
            model.load().join()
            model.togglePin(model.entry(gone)).join()
            model.ask(PickerDialog.Locate(model.entry(gone)))

            model.folderChosen(repo.root)!!.join()

            val entry = model.rows.value.single()
            assertEquals(repo.root.toString(), entry.path)
            assertTrue(entry.pinned)
            assertFalse(entry.missing)
            assertNull(model.failure.value)
            assertNull(model.dialog.value)
        }

    @Test
    fun relocatingToAFolderWithoutARepositoryFailsOnTheRow() =
        pickerTest { model, repo ->
            val gone = repo.sandbox.resolve("old-place")
            model.remember(gone)
            model.load().join()

            model.relocate(model.entry(gone), repo.folder("plain")).join()

            val failure = assertNotNull(model.failure.value)
            assertEquals(gone.toString(), failure.path)
            assertEquals(GitErrorKind.NotARepository, failure.error.kind)
            assertEquals(
                gone.toString(),
                model.rows.value
                    .single()
                    .path,
            )
        }

    @Test
    fun searchFiltersByNameOrPathAndMovesTheSelection() =
        pickerTest { model, repo ->
            val alpha = repo.folder("alpha")
            val beta = repo.folder("beta")
            val gamma = repo.folder("nested/Gamma")
            model.remember(alpha, beta, gamma)
            model.load().join()

            model.setQuery("gam")
            assertEquals(listOf(gamma.toString()), model.rows.value.map { it.path })
            assertEquals(gamma.toString(), model.selected.value)

            model.setQuery("NESTED")
            assertEquals(listOf(gamma.toString()), model.rows.value.map { it.path })

            model.setQuery("no such repository")
            assertEquals(emptyList(), model.rows.value)
            assertNull(model.selected.value)

            model.setQuery("")
            assertEquals(3, model.rows.value.size)
        }

    @Test
    fun arrowKeysStepThroughRowsAndStopAtTheEnds() =
        pickerTest { model, repo ->
            val first = repo.folder("first")
            val second = repo.folder("second")
            model.remember(first, second)
            model.load().join()
            assertEquals(second.toString(), model.selected.value)

            model.move(1)
            assertEquals(first.toString(), model.selected.value)
            model.move(1)
            assertEquals(first.toString(), model.selected.value)
            model.move(-1)
            model.move(-1)
            assertEquals(second.toString(), model.selected.value)
        }

    @Test
    fun theSelectedRepositoryShowsItsBranchAndWhetherItIsDirty() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "changed\n")
            model.remember(repo.root)

            model.load().join()

            assertEquals(
                RepositoryDetail(repo.root.toString(), TempRepo.DEFAULT_BRANCH, dirty = true),
                model.detail.filterNotNull().first(),
            )
        }

    @Test
    fun cloneOpensTheNewCopy() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val destination = repo.sandbox.resolve("copies/clone")
            model.ask(PickerDialog.Clone)

            model.clone(repo.root.toString(), destination.toString()).join()

            assertNull(model.dialog.value)
            assertEquals(FormStatus(), model.form.value)
            assertEquals(
                listOf(destination),
                model.app.workspaces.value
                    .map { it.repository.root },
            )
            assertEquals("one\n", Files.readString(destination.resolve("a.txt")))
            assertEquals(listOf(destination.toString()), model.rows.value.map { it.path })
        }

    @Test
    fun aFailedCloneStaysInTheDialogWithTheError() =
        pickerTest { model, repo ->
            model.ask(PickerDialog.Clone)

            model
                .clone(
                    repo.sandbox.resolve("no-such-repository").toString(),
                    repo.sandbox.resolve("x").toString(),
                ).join()

            assertEquals(PickerDialog.Clone, model.dialog.value)
            val status = model.form.value
            assertFalse(status.running)
            assertNotNull(status.error)
            assertEquals(emptyList(), model.app.workspaces.value)
        }

    @Test
    fun cloneRefusesBadInputBeforeRunningGit() =
        pickerTest { model, repo ->
            val occupied = repo.folder("occupied")
            Files.writeString(occupied.resolve("file.txt"), "x")
            val empty = repo.folder("empty")

            assertNotNull(PickerModel.cloneProblem("", empty.toString()))
            assertNotNull(PickerModel.cloneProblem("https://example.com/a.git", " "))
            assertNotNull(PickerModel.cloneProblem("https://example.com/a.git", occupied.toString()))
            assertNotNull(
                PickerModel.cloneProblem("https://example.com/a.git", occupied.resolve("file.txt").toString()),
            )
            assertNull(PickerModel.cloneProblem("https://example.com/a.git", empty.toString()))
            assertNull(PickerModel.cloneProblem("https://example.com/a.git", repo.sandbox.resolve("new").toString()))

            model.clone("", empty.toString()).join()
            assertNotNull(model.form.value.error)
            assertFalse(model.form.value.running)
        }

    @Test
    fun cancellingACloneStopsGitAndSaysSo() =
        slowCloneTest { model, clone ->
            assertTrue(model.form.value.running)

            model.cancelClone()
            clone.join()

            assertEquals(FormStatus(progress = PickerModel.CANCELLED), model.form.value)
            assertEquals(PickerDialog.Clone, model.dialog.value)
            assertEquals(emptyList(), model.app.workspaces.value)
        }

    @Test
    fun closingTheCloneDialogStopsTheCloneQuietly() =
        slowCloneTest { model, clone ->
            model.dismiss()
            clone.join()
            model.ask(PickerDialog.Clone)

            assertEquals(FormStatus(), model.form.value)
        }

    @Test
    fun createInitialisesARepositoryAndOpensIt() =
        pickerTest { model, repo ->
            val target = repo.sandbox.resolve("fresh/project")
            model.ask(PickerDialog.Create)

            model.create(target.toString()).join()

            assertNull(model.dialog.value)
            assertTrue(Files.isDirectory(target.resolve(".git")))
            assertEquals(
                listOf(target.toRealPath()),
                model.app.workspaces.value
                    .map { it.repository.root },
            )
        }

    @Test
    fun createRefusesAnEmptyPathOrAFile() =
        pickerTest { model, repo ->
            val file = Files.writeString(repo.sandbox.resolve("file.txt"), "x")
            assertNotNull(PickerModel.createProblem(""))
            assertNotNull(PickerModel.createProblem(file.toString()))
            assertNull(PickerModel.createProblem(repo.sandbox.resolve("new").toString()))

            model.ask(PickerDialog.Create)
            model.create(" ").join()

            assertEquals(PickerDialog.Create, model.dialog.value)
            assertNotNull(model.form.value.error)
        }

    @Test
    fun theFolderPickerAnswerOpensOrIsIgnoredWhenCancelled() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")

            model.ask(PickerDialog.OpenFolder)
            assertNull(model.folderChosen(null))
            assertNull(model.dialog.value)
            assertEquals(emptyList(), model.app.workspaces.value)

            model.ask(PickerDialog.OpenFolder)
            model.folderChosen(repo.root)!!.join()
            assertEquals(1, model.app.workspaces.value.size)

            assertNull(model.folderChosen(repo.root), "no request is open any more")
        }

    @Test
    fun savingTheIdentityWritesGlobalConfigAfterValidation() =
        pickerTest { model, repo ->
            model.saveIdentity("New Name", "not an email").join()
            assertNotNull(model.identityError.value)
            assertEquals(TempRepo.USER_NAME, repo.git("config", "--global", "user.name").trim())

            model.saveIdentity(" ", "new@example.com").join()
            assertNotNull(model.identityError.value)

            model.saveIdentity(" New Name ", "new@example.com").join()

            assertNull(model.identityError.value)
            assertEquals("New Name", repo.git("config", "--global", "user.name").trim())
            assertEquals("new@example.com", repo.git("config", "--global", "user.email").trim())
            assertEquals(Identity("New Name", "new@example.com"), model.identity.value.valueOrNull)
        }

    @Test
    fun firstRunChoicesAreRemembered() =
        pickerTest { model, repo ->
            assertFalse(model.session.value.firstRunDone)
            assertTrue(model.settings.value.showTips)
            assertEquals(System.getProperty("user.home"), model.defaultCloneParent())

            model.finishFirstRun()
            model.setShowTips(false)
            model.ask(PickerDialog.CloneLocation)
            assertNull(model.folderChosen(repo.sandbox))

            assertTrue(model.session.value.firstRunDone)
            assertFalse(model.settings.value.showTips)
            assertEquals(repo.sandbox.toString(), model.settings.value.cloneDirectory)
            assertEquals(repo.sandbox.toString(), model.defaultCloneParent())

            model.setCloneDirectory(" ")
            assertNull(model.settings.value.cloneDirectory)
        }

    @Test
    fun askingFromAWorkspaceBringsThePickerBack() =
        pickerTest { model, repo ->
            repo.commit("first", "a.txt" to "one\n")
            model.open(repo.root.toString()).join()
            assertFalse(model.app.pickerVisible.value)

            model.ask(PickerDialog.Create)

            assertTrue(model.app.pickerVisible.value)
            assertEquals(PickerDialog.Create, model.dialog.value)
            model.dismiss()
            assertNull(model.dialog.value)
        }

    @Test
    fun commandsCoverTheActionsAndEveryKnownRepository() =
        pickerTest { model, repo ->
            val folder = repo.folder("known")
            model.remember(folder)

            val commands = pickerCommands(model)

            assertEquals(
                listOf(KeyAction.OpenRepository, KeyAction.CloneRepository, KeyAction.CreateRepository),
                commands.mapNotNull { it.action },
            )
            val recent = commands.single { it.category == CommandCategory.Repositories }
            assertEquals("Open known", recent.title)
            assertEquals(folder.toString(), recent.context())

            commands.first { it.action == KeyAction.CloneRepository }.run()
            assertEquals(PickerDialog.Clone, model.dialog.value)
        }

    @Test
    fun theFolderNameComesFromTheUrl() {
        assertEquals("keel", PickerModel.repositoryNameFrom("https://github.com/pyrlyn/keel.git"))
        assertEquals("keel", PickerModel.repositoryNameFrom("git@github.com:pyrlyn/keel.git"))
        assertEquals("keel", PickerModel.repositoryNameFrom("https://github.com/pyrlyn/keel/"))
        assertEquals("keel", PickerModel.repositoryNameFrom("host:keel.git"))
        assertEquals("keel", PickerModel.repositoryNameFrom("/srv/git/keel"))
        assertEquals("", PickerModel.repositoryNameFrom("  "))
    }

    private companion object {
        const val SLOW_GIT_SECONDS = 60
    }
}
