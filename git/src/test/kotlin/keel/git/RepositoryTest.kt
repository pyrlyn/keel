package keel.git

import keel.git.testing.TempRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class RepositoryTest {
    @Test
    fun opensFromTheRootAndFromASubdirectory() =
        repoTest {
            commit("init", "src/deep/a.txt" to "1\n")

            val fromRoot = assertIs<OpenResult.Opened>(Repository.open(root, git))
            assertEquals(root, fromRoot.repository.root)
            assertEquals("repo", fromRoot.repository.name)

            val fromInside = assertIs<OpenResult.Opened>(Repository.open(root.resolve("src/deep"), git))
            assertEquals(root, fromInside.repository.root)
        }

    @Test
    fun explainsWhyAFolderCannotBeOpened() =
        repoTest {
            val missing = sandbox.resolve("nowhere")
            assertEquals(OpenResult.Missing(missing), Repository.open(missing, git))

            val plain = Files.createDirectories(sandbox.resolve("plain"))
            assertEquals(OpenResult.NotARepository(plain), Repository.open(plain, git))

            val file = write("a.txt", "1\n")
            assertEquals(OpenResult.NotARepository(file), Repository.open(file, git))
        }

    @Test
    fun reportsAnUnreadableFolder() =
        repoTest {
            val locked = Files.createDirectories(sandbox.resolve("locked"))
            // Root reads everything, so the check cannot be exercised when the tests run as root.
            if (!locked.toFile().setReadable(false) || Files.isReadable(locked)) return@repoTest
            try {
                assertEquals(OpenResult.PermissionDenied(locked), Repository.open(locked, git))
            } finally {
                locked.toFile().setReadable(true)
            }
        }

    @Test
    fun initialisesARepository() =
        repoTest {
            val created = Repository.init(sandbox.resolve("fresh/nested"), git = git)
            assertTrue(created.root.resolve(".git").exists())
            assertEquals(TempRepo.DEFAULT_BRANCH, created.status().branch.name)
            assertTrue(created.status().branch.unborn)

            val named = Repository.init(sandbox.resolve("named"), initialBranch = "trunk", git = git)
            assertEquals("trunk", named.status().branch.name)

            val blank = Repository.init(sandbox.resolve("blank"), initialBranch = " ", git = git)
            assertEquals(TempRepo.DEFAULT_BRANCH, blank.status().branch.name)
        }

    @Test
    fun clonesFromALocalPath() =
        repoTest {
            val tip = commit("init", "a.txt" to "1\n")
            val progress = mutableListOf<String>()

            val clone = Repository.clone(root.toString(), sandbox.resolve("copies/clone"), git) { progress += it }

            assertEquals(tip, clone.resolve("HEAD"))
            assertEquals("1\n", Files.readString(clone.root.resolve("a.txt")))
            assertEquals(listOf(root.toString()), clone.remotes().map { it.fetchUrl })
            assertTrue(progress.any { it.startsWith("Cloning into") }, progress.toString())
        }

    @Test
    fun cloneFailureIsClassified() =
        repoTest {
            val target = sandbox.resolve("failed")
            val source = sandbox.resolve("nope").toString()
            val failure = assertFailsWith<GitException> { Repository.clone(source, target, git) }.failure
            assertEquals("fatal: repository '$source' does not exist", failure.stderr)
            assertEquals("git clone --progress --end-of-options $source $target", failure.command)
            assertFalse(target.exists())
        }

    @Test
    fun resolvesRevisionsAndTheGitDirectory() =
        repoTest {
            assertNull(repository.resolve("HEAD"))
            assertFalse(repository.commitExists("HEAD"))
            val tip = commit("init", "a.txt" to "1\n")
            git("tag", "v1")

            assertEquals(tip, repository.resolve("HEAD"))
            assertEquals(tip, repository.resolve("v1"))
            assertTrue(repository.commitExists(tip))
            assertFalse(repository.commitExists("no-such-ref"))
            assertNull(repository.resolve("--help"))
            assertEquals(root.resolve(".git"), repository.gitDir())
        }

    @Test
    fun parsesGitVersions() {
        val apple = assertNotNull(GitVersion.parse("git version 2.54.0 (Apple Git-157)\n"))
        assertEquals(2 to 54, apple.major to apple.minor)
        assertEquals("git version 2.54.0 (Apple Git-157)", apple.raw)
        assertTrue(apple.supported)

        assertTrue(assertNotNull(GitVersion.parse("git version 2.38.1")).supported)
        assertFalse(assertNotNull(GitVersion.parse("git version 2.37.9")).supported)
        assertFalse(assertNotNull(GitVersion.parse("git version 1.9.5.msysgit.1")).supported)
        assertTrue(assertNotNull(GitVersion.parse("git version 3.0.0")).supported)
        assertNull(GitVersion.parse("zsh: command not found: git"))
    }

    @Test
    fun asksTheInstalledGitForItsVersion() =
        repoTest {
            assertTrue(assertNotNull(git.version()).supported)
        }

    @Test
    fun aMissingBinaryIsItsOwnKind() =
        repoTest {
            val absent = Git(executable = sandbox.resolve("no-git-here").toString())
            val failure = assertFailsWith<GitException> { absent.version() }.failure
            assertEquals(GitErrorKind.GitMissing, failure.kind)
            assertEquals(Git.EXIT_NOT_STARTED, failure.exitCode)
            assertEquals("git --version", failure.command)
        }

    @Test
    fun runReturnsFailuresAndExecThrowsThem() =
        repoTest {
            val result = git.run(root, listOf("rev-parse", "--verify", "nope"))
            assertFalse(result.ok)
            assertEquals(128, result.exitCode)

            val failure =
                assertFailsWith<GitException> {
                    git.exec(
                        root,
                        listOf("rev-parse", "--verify", "nope"),
                    )
                }.failure
            assertEquals("git rev-parse --verify nope", failure.command)
            assertEquals(128, failure.exitCode)

            val accepted = git.exec(root, listOf("rev-parse", "--verify", "nope"), RunOptions(okExitCodes = setOf(128)))
            assertEquals("", accepted)
        }

    @Test
    fun feedsStandardInputAndTheEnvironment() =
        repoTest {
            val hash = git.exec(root, listOf("hash-object", "--stdin"), RunOptions(stdin = "hello\n")).trim()
            assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", hash)

            val env = RunOptions(env = mapOf("KEEL_TEST_VALUE" to "from-env"))
            assertEquals(
                "from-env\n",
                git.exec(root, listOf("-c", "alias.show-env=!echo \$KEEL_TEST_VALUE", "show-env"), env),
            )
        }

    @Test
    fun reportsProgressLinesAsTheyArrive() =
        repoTest {
            val seen = mutableListOf<String>()
            val script = "!printf 'one\\rtwo\\n\\nthree' >&2"
            val result =
                git.run(
                    root,
                    listOf("-c", "alias.noisy=$script", "noisy"),
                    RunOptions(onProgress = {
                        seen +=
                            it
                    }),
                )

            assertEquals(listOf("one", "two", "three"), seen)
            assertEquals("one\rtwo\n\nthree", result.stderr)
        }

    @Test
    fun cancellationKillsTheProcessAndReturnsPromptly() {
        TempRepo.create().use { repo ->
            val marker = repo.sandbox.resolve("survived")
            val started = repo.sandbox.resolve("started")
            val script = "!touch '$started'; sleep $HANG_SECONDS; touch '$marker'"
            runBlocking {
                val call =
                    async(Dispatchers.Default) {
                        repo.git.run(repo.root, listOf("-c", "alias.hang=$script", "hang"))
                    }
                withTimeout(START_TIMEOUT) { while (!started.exists()) delay(POLL) }

                val cancelTime = measureTime { call.cancelAndJoin() }

                assertTrue(call.isCancelled)
                assertFailsWith<CancellationException> { call.await() }
                assertTrue(cancelTime < PROMPT, "cancelling took $cancelTime")
                // If the child outlived the cancel it would finish its sleep and leave the marker behind.
                assertNull(withTimeoutOrNull(SURVIVAL_WINDOW) { while (!marker.exists()) delay(POLL) })
            }
        }
    }

    private companion object {
        const val HANG_SECONDS = 3
        val START_TIMEOUT = 20.seconds
        val PROMPT = 2.seconds
        val SURVIVAL_WINDOW = 4.seconds
        val POLL = 20.milliseconds
    }
}
