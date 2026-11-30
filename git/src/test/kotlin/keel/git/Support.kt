package keel.git

import keel.git.testing.TempRepo
import kotlinx.coroutines.test.runTest
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes

/** Runs [block] against a fresh repository. The timeout is generous: every step spawns a real `git`. */
internal fun repoTest(block: suspend TempRepo.() -> Unit) =
    runTest(timeout = 3.minutes) {
        TempRepo.create().use { it.block() }
    }

internal suspend fun TempRepo.files(
    target: DiffTarget,
    options: DiffOptions = DiffOptions(),
): List<FileDiff> = (repository.diff(target, options) as DiffResult.Loaded).files

internal suspend fun TempRepo.fileDiff(
    target: DiffTarget,
    options: DiffOptions = DiffOptions(),
): FileDiff = files(target, options).single()

internal inline fun failureKind(block: () -> Unit): GitErrorKind = assertFailsWith<GitException> { block() }.kind

internal fun lines(vararg values: String): String = values.joinToString("") { "$it\n" }

internal fun numbered(
    count: Int,
    prefix: String = "line",
): String = (1..count).joinToString("") { "$prefix $it\n" }
