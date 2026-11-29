package keel.core

import keel.core.testing.REPOSITORY_TEST_TIMEOUT
import keel.core.testing.testApp
import keel.git.Git
import keel.git.GitErrorKind
import keel.git.testing.TempRepo
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AppModelTest {
    private fun appTest(block: suspend TestScope.(app: AppModel, repo: TempRepo) -> Unit) =
        runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
            TempRepo.create().use { repo -> block(testApp(backgroundScope, repo), repo) }
        }

    @Test
    fun withNothingOpenThePickerIsShownAndCannotBeHidden() =
        appTest { app, _ ->
            assertTrue(app.pickerVisible.value)
            app.hidePicker()
            assertTrue(app.pickerVisible.value)
        }

    @Test
    fun openingARepositoryShowsItAndRemembersIt() =
        appTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val nested = Files.createDirectories(repo.root.resolve("src/deep"))

            val opened = assertIs<OpenOutcome.Opened>(app.open(nested))

            assertEquals(repo.root, opened.workspace.repository.root)
            assertFalse(opened.existing)
            assertEquals(listOf(opened.workspace), app.workspaces.value)
            assertFalse(app.pickerVisible.value)
            assertEquals(
                listOf(repo.root.toString()),
                app.context.recents.value.value
                    .map { it.path },
            )
        }

    @Test
    fun anOpenRepositoryIsFocusedInsteadOfOpenedTwice() =
        appTest { app, repo ->
            val first = assertIs<OpenOutcome.Opened>(app.open(repo.root)).workspace
            app.showPicker()

            val again = assertIs<OpenOutcome.Opened>(app.open(repo.root))

            assertTrue(again.existing)
            assertSame(first, again.workspace)
            assertEquals(1, app.workspaces.value.size)
            assertFalse(app.pickerVisible.value)
        }

    @Test
    fun aSecondWindowOnTheSameRepositoryIsAllowedWhenAskedFor() =
        appTest { app, repo ->
            val first = assertIs<OpenOutcome.Opened>(app.open(repo.root)).workspace

            val second = assertIs<OpenOutcome.Opened>(app.open(repo.root, newWindow = true))

            assertFalse(second.existing)
            assertEquals(2, app.workspaces.value.size)
            assertTrue(first.id != second.workspace.id)
        }

    @Test
    fun closingTheLastWindowBringsThePickerBack() =
        appTest { app, repo ->
            val workspace = assertIs<OpenOutcome.Opened>(app.open(repo.root)).workspace

            app.close(workspace)

            assertTrue(app.workspaces.value.isEmpty())
            assertTrue(app.pickerVisible.value)
        }

    @Test
    fun aFolderThatIsNotARepositoryOrIsGoneIsExplained() =
        appTest { app, repo ->
            val plain = Files.createDirectories(repo.sandbox.resolve("plain"))

            val notRepo = assertIs<OpenOutcome.Failed>(app.open(plain))
            val missing = assertIs<OpenOutcome.Failed>(app.open(repo.sandbox.resolve("nowhere")))

            assertEquals(GitErrorKind.NotARepository, notRepo.error.kind)
            assertEquals(GitErrorKind.PathMissing, missing.error.kind)
            assertTrue(app.workspaces.value.isEmpty())
            assertTrue(app.pickerVisible.value)
            assertTrue(
                app.context.recents.value.value
                    .isEmpty(),
            )
        }

    @Test
    fun createInitialisesARepositoryAndOpensIt() =
        appTest { app, repo ->
            val target = repo.sandbox.resolve("fresh")

            val opened = assertIs<OpenOutcome.Opened>(app.create(target, initialBranch = "trunk"))

            assertTrue(target.resolve(".git").exists())
            assertEquals("trunk", repo.git.exec(target, listOf("symbolic-ref", "--short", "HEAD")).trim())
            assertEquals(listOf(opened.workspace), app.workspaces.value)
        }

    @Test
    fun cloneCopiesARepositoryAndOpensIt() =
        appTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val remote = repo.addBareRemote()
            repo.git("push", "origin", TempRepo.DEFAULT_BRANCH)
            val target = repo.sandbox.resolve("copy")

            val opened = assertIs<OpenOutcome.Opened>(app.clone(" $remote ", target))

            assertEquals(target, opened.workspace.repository.root)
            assertTrue(target.resolve("a.txt").exists())
        }

    @Test
    fun aFailedCloneIsReportedAndOpensNothing() =
        appTest { app, repo ->
            val failed =
                assertIs<OpenOutcome.Failed>(
                    app.clone(repo.sandbox.resolve("no-such.git").toString(), repo.sandbox.resolve("copy")),
                )

            assertTrue(failed.error.title.isNotBlank())
            assertTrue(app.workspaces.value.isEmpty())
        }

    @Test
    fun theGitCheckAcceptsTheInstalledGit() =
        appTest { app, _ ->
            assertIs<Loadable.Loading>(app.gitCheck.value)

            app.checkGit().join()

            assertTrue(assertIs<Loadable.Ready<*>>(app.gitCheck.value).value.toString().isNotBlank())
        }

    @Test
    fun theGitCheckExplainsAMissingGit() =
        runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
            val home = Files.createTempDirectory("keel-app-")
            home.toFile().deleteOnExit()
            val context =
                AppContext(AppPaths(home, home), backgroundScope, gitFor = { Git("/nonexistent/keel-test-git") })
            val app = AppModel(context)

            app.checkGit().join()

            assertEquals(GitErrorKind.GitMissing, assertIs<Loadable.Failed>(app.gitCheck.value).error.kind)
        }
}
