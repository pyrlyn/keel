package keel.core.testing

import keel.core.AppContext
import keel.core.AppModel
import keel.core.AppPaths
import keel.core.Workspace
import keel.git.testing.TempRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes

/**
 * Keel's services over a [TempRepo]: its files live in the repository's sandbox and every Git call uses
 * the sandbox's isolated configuration, so a test never reads or writes the developer's own settings.
 *
 * Pass a scope that outlives the test body and is cancelled afterwards, such as `backgroundScope` in
 * `runTest`: a workspace keeps a supervisor job that never completes by itself.
 */
fun testContext(
    scope: CoroutineScope,
    repo: TempRepo,
): AppContext {
    val home = repo.sandbox.resolve("keel-home")
    return AppContext(AppPaths(home, home), scope, gitFor = { repo.git })
}

fun testWorkspace(
    scope: CoroutineScope,
    repo: TempRepo,
): Workspace = Workspace(repo.repository, testContext(scope, repo), scope)

fun testApp(
    scope: CoroutineScope,
    repo: TempRepo,
): AppModel = AppModel(testContext(scope, repo))

/** Generous, because every step of such a test spawns a real `git`. */
val REPOSITORY_TEST_TIMEOUT = 3.minutes

/**
 * Runs a model test against a workspace over a fresh repository.
 *
 * Toasts dismiss themselves on the test's virtual clock, which runs ahead while the test waits for
 * `git`; assert on the notifier's history, which keeps everything.
 */
fun workspaceTest(block: suspend TestScope.(workspace: Workspace, repo: TempRepo) -> Unit) =
    runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
        TempRepo.create().use { repo -> block(testWorkspace(backgroundScope, repo), repo) }
    }
