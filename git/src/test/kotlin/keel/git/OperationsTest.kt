package keel.git

import keel.git.testing.TempRepo
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationsTest {
    /** `main` and `topic` both change `a.txt`; `topic` also adds `b.txt`. */
    private fun TempRepo.diverge() {
        commit("base", "a.txt" to lines("one", "two", "three"))
        git("switch", "--create", "topic")
        commit("Topic edit", "a.txt" to lines("one", "THEIRS", "three"), "b.txt" to "bee\n")
        git("switch", "main")
        commit("Main edit", "a.txt" to lines("one", "OURS", "three"))
    }

    @Test
    fun previewsMerges() =
        repoTest {
            commit("base", "a.txt" to "1\n")
            git("branch", "behind")
            git("switch", "--create", "ahead")
            commit("ahead 1", "b.txt" to "1\n")
            commit("ahead 2", "b.txt" to "2\n")
            git("switch", "main")

            val upToDate = repository.mergePreview("behind")
            assertTrue(upToDate.upToDate)
            assertTrue(upToDate.incoming.isEmpty())

            val fastForward = repository.mergePreview("ahead")
            assertTrue(fastForward.fastForward)
            assertFalse(fastForward.upToDate)
            assertEquals(listOf("ahead 2", "ahead 1"), fastForward.incoming.map { it.subject })
            assertTrue(fastForward.conflicts.isEmpty())

            commit("main 1", "c.txt" to "1\n")
            val clean = repository.mergePreview("ahead")
            assertFalse(clean.fastForward)
            assertTrue(clean.conflicts.isEmpty())
            assertEquals(2, clean.incoming.size)
            assertTrue(repository.status().clean)
        }

    @Test
    fun previewPredictsConflictsWithoutTouchingTheTree() =
        repoTest {
            diverge()
            write("scratch.txt", "untouched\n")

            val preview = repository.mergePreview("topic")

            assertEquals(listOf("a.txt"), preview.conflicts)
            assertEquals(listOf("Topic edit"), preview.incoming.map { it.subject })
            assertNull(repository.operationState())
            assertEquals(
                listOf(FileChange("scratch.txt", ChangeArea.Untracked, ChangeKind.Untracked)),
                repository.status().changes,
            )
        }

    @Test
    fun previewsRebases() =
        repoTest {
            diverge()

            val preview = repository.rebasePreview("topic")
            assertFalse(preview.upToDate)
            assertEquals(listOf("Main edit"), preview.replayed.map { it.subject })

            git("switch", "topic")
            val onBase = repository.rebasePreview("main~1")
            assertTrue(onBase.upToDate)
        }

    @Test
    fun mergesCleanlyWithOrWithoutFastForward() =
        repoTest {
            commit("base", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            val tip = commit("topic", "b.txt" to "1\n")
            git("switch", "main")

            repository.merge("topic")
            assertEquals(tip, head())

            git("reset", "--hard", "HEAD~1")
            repository.merge("topic", noFastForward = true)
            assertEquals(
                2,
                repository
                    .log()
                    .first()
                    .parents.size,
            )
            assertNull(repository.operationState())
        }

    @Test
    fun resolvesAMergeConflictSideBySide() =
        repoTest {
            diverge()

            assertEquals(GitErrorKind.Conflict, failureKind { repository.merge("topic") })

            val state = assertNotNull(repository.operationState())
            assertEquals(OperationKind.Merge, state.kind)
            assertEquals(git("rev-parse", "topic").trim(), state.subject)
            assertTrue(state.message.startsWith("Merge branch 'topic'"))
            assertNull(state.progress)

            val file = repository.conflictFiles().single()
            assertEquals(ConflictFile("a.txt", resolved = false, sides = ConflictSide.entries.toSet()), file)
            assertEquals(lines("one", "two", "three"), repository.conflictSide("a.txt", ConflictSide.Base))
            assertEquals(lines("one", "OURS", "three"), repository.conflictSide("a.txt", ConflictSide.Ours))
            assertEquals(lines("one", "THEIRS", "three"), repository.conflictSide("a.txt", ConflictSide.Theirs))
            assertEquals(1, ConflictText.conflictCount(read("a.txt")))

            repository.takeSide(file, ConflictSide.Theirs)
            assertEquals(lines("one", "THEIRS", "three"), read("a.txt"))
            assertFalse(repository.conflictFiles().single().resolved)

            repository.markResolved("a.txt")
            assertEquals(
                listOf(ConflictFile("a.txt", resolved = true, sides = ConflictSide.entries.toSet())),
                repository.conflictFiles(),
            )
            assertFalse(repository.status().hasConflicts)

            repository.markUnresolved("a.txt")
            assertFalse(repository.conflictFiles().single().resolved)
            assertTrue(repository.status().hasConflicts)

            repository.writeResolution("a.txt", lines("one", "BOTH", "three"))
            repository.markResolved("a.txt")
            repository.continueOperation(state, message = "Merge topic by hand\n\n# kept out")

            assertNull(repository.operationState())
            assertEquals("Merge topic by hand\n", git("log", "-1", "--format=%B").trimEnd('\n') + "\n")
            assertEquals(
                2,
                repository
                    .log()
                    .first()
                    .parents.size,
            )
            assertEquals(lines("one", "BOTH", "three"), read("a.txt"))
            assertTrue(repository.conflictFiles().isEmpty())
        }

    @Test
    fun concludesAMergeWithThePreparedMessage() =
        repoTest {
            diverge()
            assertFailsWith<GitException> { repository.merge("topic") }
            val state = assertNotNull(repository.operationState())
            repository.takeSide(repository.conflictFiles().single(), ConflictSide.Ours)
            repository.markResolved("a.txt")

            repository.continueOperation(state)

            assertTrue(git("log", "-1", "--format=%s").startsWith("Merge branch 'topic'"))
            assertEquals(lines("one", "OURS", "three"), read("a.txt"))
        }

    @Test
    fun cannotConcludeWhileAConflictIsOpen() =
        repoTest {
            diverge()
            assertFailsWith<GitException> { repository.merge("topic") }
            val state = assertNotNull(repository.operationState())

            assertEquals(GitErrorKind.Conflict, failureKind { repository.continueOperation(state) })
            assertNotNull(repository.operationState())
        }

    @Test
    fun abortsAMerge() =
        repoTest {
            diverge()
            val before = head()
            assertFailsWith<GitException> { repository.merge("topic") }

            repository.abortOperation(assertNotNull(repository.operationState()))

            assertNull(repository.operationState())
            assertEquals(before, head())
            assertTrue(repository.status().clean)
            assertEquals(lines("one", "OURS", "three"), read("a.txt"))
        }

    @Test
    fun takingASideThatDeletedTheFileRemovesIt() =
        repoTest {
            commit("base", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            git("rm", "a.txt")
            commit("Delete a")
            git("switch", "main")
            commit("Edit a", "a.txt" to "2\n")
            assertFailsWith<GitException> { repository.merge("topic") }

            val file = repository.conflictFiles().single()
            assertEquals(setOf(ConflictSide.Base, ConflictSide.Ours), file.sides)
            assertNull(repository.conflictSide("a.txt", ConflictSide.Theirs))

            repository.takeSide(file, ConflictSide.Theirs)
            assertFalse(Files.exists(root.resolve("a.txt")))
            repository.markResolved("a.txt")
            repository.continueOperation(assertNotNull(repository.operationState()))

            assertEquals("", git("ls-tree", "--name-only", "HEAD"))
        }

    @Test
    fun walksThroughARebaseWithAConflict() =
        repoTest {
            commit("base", "a.txt" to lines("one", "two", "three"))
            git("switch", "--create", "topic")
            commit("Topic clash", "a.txt" to lines("one", "TOPIC", "three"))
            commit("Topic extra", "b.txt" to "bee\n")
            git("switch", "main")
            commit("Main edit", "a.txt" to lines("one", "MAIN", "three"))
            git("switch", "topic")

            assertEquals(GitErrorKind.Conflict, failureKind { repository.rebase("main") })

            val state = assertNotNull(repository.operationState())
            assertEquals(OperationKind.Rebase, state.kind)
            assertEquals("topic", state.subject)
            assertEquals(1, state.step)
            assertEquals(2, state.totalSteps)
            assertEquals("step 1 of 2", state.progress)
            assertEquals("Topic clash", state.message)
            // In a rebase "ours" is the new base and "theirs" is the commit being replayed.
            assertEquals(lines("one", "MAIN", "three"), repository.conflictSide("a.txt", ConflictSide.Ours))
            assertEquals(lines("one", "TOPIC", "three"), repository.conflictSide("a.txt", ConflictSide.Theirs))

            repository.takeSide(repository.conflictFiles().single(), ConflictSide.Theirs)
            repository.markResolved("a.txt")
            repository.continueOperation(state)

            assertNull(repository.operationState())
            assertEquals("Topic extra\nTopic clash\nMain edit\nbase\n", git("log", "--format=%s"))
            assertEquals(lines("one", "TOPIC", "three"), read("a.txt"))
        }

    @Test
    fun skipsOrAbortsARebaseStep() =
        repoTest {
            commit("base", "a.txt" to lines("one", "two", "three"))
            git("switch", "--create", "topic")
            commit("Topic clash", "a.txt" to lines("one", "TOPIC", "three"))
            commit("Topic extra", "b.txt" to "bee\n")
            git("switch", "main")
            commit("Main edit", "a.txt" to lines("one", "MAIN", "three"))
            git("switch", "topic")
            val before = head()

            assertFailsWith<GitException> { repository.rebase("main") }
            repository.abortOperation(assertNotNull(repository.operationState()))
            assertNull(repository.operationState())
            assertEquals(before, head())
            assertEquals("topic", repository.status().branch.name)

            assertFailsWith<GitException> { repository.rebase("main") }
            repository.skipOperation(assertNotNull(repository.operationState()))
            assertNull(repository.operationState())
            assertEquals("Topic extra\nMain edit\nbase\n", git("log", "--format=%s"))
        }

    @Test
    fun rebaseRefusesADirtyTree() =
        repoTest {
            diverge()
            write("a.txt", "dirty\n")

            assertEquals(GitErrorKind.DirtyTree, failureKind { repository.rebase("topic") })
            assertNull(repository.operationState())
        }

    @Test
    fun reportsCherryPickAndRevertConflicts() =
        repoTest {
            diverge()
            val topic = repository.log(LogQuery(ref = "topic")).first()

            assertEquals(GitErrorKind.Conflict, failureKind { repository.cherryPick(topic) })
            val picking = assertNotNull(repository.operationState())
            assertEquals(OperationKind.CherryPick, picking.kind)
            assertEquals(topic.hash, picking.subject)
            assertTrue(picking.message.startsWith("Topic edit"))
            repository.skipOperation(picking)
            assertNull(repository.operationState())

            val base = repository.log().last()
            commit("Later edit", "a.txt" to lines("zero", "OURS", "three"))
            val mainEdit = repository.log().first { it.subject == "Main edit" }
            assertEquals(GitErrorKind.Conflict, failureKind { repository.revert(mainEdit) })
            val reverting = assertNotNull(repository.operationState())
            assertEquals(OperationKind.Revert, reverting.kind)
            assertEquals(mainEdit.hash, reverting.subject)
            repository.abortOperation(reverting)
            assertNull(repository.operationState())
            assertEquals("base", base.subject)
        }

    @Test
    fun concludesACherryPickAfterResolving() =
        repoTest {
            diverge()
            val topic = repository.log(LogQuery(ref = "topic")).first()
            assertFailsWith<GitException> { repository.cherryPick(topic) }
            val state = assertNotNull(repository.operationState())

            repository.takeSide(repository.conflictFiles().single(), ConflictSide.Theirs)
            repository.markResolved("a.txt")
            repository.continueOperation(state)

            assertNull(repository.operationState())
            assertEquals("Topic edit\n", git("log", "-1", "--format=%s"))
            assertEquals("bee\n", read("b.txt"))
        }

    @Test
    fun aPickThatChangesNothingIsNotAConflict() =
        repoTest {
            commit("base", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            commit("Same change", "a.txt" to "2\n")
            git("switch", "main")
            commit("Same change on main", "a.txt" to "2\n")
            val topic = repository.log(LogQuery(ref = "topic")).first()

            assertEquals(GitErrorKind.NothingToCommit, failureKind { repository.cherryPick(topic) })

            val state = assertNotNull(repository.operationState())
            assertEquals(OperationKind.CherryPick, state.kind)
            repository.skipOperation(state)
            assertNull(repository.operationState())
            assertEquals("Same change on main\n", git("log", "-1", "--format=%s"))
        }

    @Test
    fun mergeHasNoStepToSkip() =
        repoTest {
            val state = OperationState(OperationKind.Merge, subject = null)
            assertFailsWith<IllegalArgumentException> { repository.skipOperation(state) }
            assertEquals(listOf(false, true, true, true), OperationKind.entries.map { it.canSkip })
        }

    @Test
    fun readsTheConfiguredMergeTool() =
        repoTest {
            assertNull(repository.configuredMergeTool())
            git("config", "merge.tool", "meld")
            assertEquals("meld", repository.configuredMergeTool())
        }

    @Test
    fun runsTheConfiguredMergeTool() =
        repoTest {
            diverge()
            // Stands in for a real tool: it "resolves" by taking the incoming side.
            git("config", "merge.tool", "takeTheirs")
            git("config", "mergetool.takeTheirs.cmd", "cp \"\$REMOTE\" \"\$MERGED\"")
            git("config", "mergetool.takeTheirs.trustExitCode", "true")
            git("config", "mergetool.keepBackup", "false")
            assertFailsWith<GitException> { repository.merge("topic") }

            repository.runMergeTool("a.txt")

            assertEquals(lines("one", "THEIRS", "three"), read("a.txt"))
            assertTrue(repository.conflictFiles().single().resolved)
            assertFalse(repository.status().hasConflicts)
        }

    @Test
    fun forgetsResolvedFilesOnceTheOperationIsOver() =
        repoTest {
            diverge()
            assertFailsWith<GitException> { repository.merge("topic") }
            val state = assertNotNull(repository.operationState())
            repository.takeSide(repository.conflictFiles().single(), ConflictSide.Ours)
            repository.markResolved("a.txt")
            assertEquals(listOf(true), repository.conflictFiles().map { it.resolved })

            repository.continueOperation(state)

            // Git keeps its resolve-undo records after the merge commit; they are not conflicts any more.
            assertTrue(git("ls-files", "--resolve-undo").isNotEmpty())
            assertTrue(repository.conflictFiles().isEmpty())
        }

    @Test
    fun parsesUnmergedIndexRecords() {
        val output =
            "100644 aaa 1\ta.txt\u0000100644 bbb 2\ta.txt\u0000100644 ccc 3\ta.txt\u0000100644 ddd 2\tdir/only ours.txt\u0000"
        assertEquals(
            mapOf(
                "a.txt" to setOf(ConflictSide.Base, ConflictSide.Ours, ConflictSide.Theirs),
                "dir/only ours.txt" to setOf(ConflictSide.Ours),
            ),
            StageParser.parse(output),
        )
    }

    @Test
    fun marksOnlyTheNamedConflictResolvedWhenItLooksLikeAGlob() =
        repoTest {
            diverge()
            git("checkout", "-b", "other", "main")
            commit("other glob", "[ab].txt" to "other\n", "a.txt" to "other\n")
            git("switch", "topic")
            commit("topic glob", "[ab].txt" to "topic\n", "a.txt" to "topic\n")
            assertEquals(GitErrorKind.Conflict, failureKind { repository.merge("other") })
            assertEquals(listOf("[ab].txt", "a.txt"), repository.conflictFiles().map { it.path })

            write("[ab].txt", "resolved\n")
            repository.markResolved("[ab].txt")

            assertEquals(
                listOf("[ab].txt" to true, "a.txt" to false),
                repository.conflictFiles().map { it.path to it.resolved },
            )
        }
}
