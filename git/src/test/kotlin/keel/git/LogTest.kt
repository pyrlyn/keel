package keel.git

import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogTest {
    @Test
    fun anUnbornRepositoryHasNoHistory() =
        repoTest {
            assertTrue(repository.log().isEmpty())
        }

    @Test
    fun listsNewestFirstAndPages() =
        repoTest {
            val hashes = (1..5).map { commit("commit $it", "a.txt" to "$it\n") }

            val all = repository.log()
            assertEquals(hashes.reversed(), all.map { it.hash })
            assertEquals(listOf(hashes[3]), all.first().parents)
            assertTrue(all.last().parents.isEmpty())
            assertEquals(keel.git.testing.TempRepo.USER_NAME, all.first().authorName)
            assertEquals(keel.git.testing.TempRepo.USER_EMAIL, all.first().committerEmail)
            assertEquals(hashes[4].take(Commit.SHORT_HASH_LENGTH), all.first().shortHash)

            assertEquals(listOf("commit 3", "commit 2"), repository.log(skip = 2, limit = 2).map { it.subject })
            assertTrue(repository.log(skip = 5).isEmpty())
        }

    @Test
    fun searchesMessagesAuthorsAndHashes() =
        repoTest {
            commit("Add parser", "a.txt" to "1\n")
            write("a.txt", "2\n")
            git("add", "--all")
            git(
                "-c",
                "user.name=Ada Lovelace",
                "-c",
                "user.email=ada@example.com",
                "commit",
                "--message",
                "Tune engine",
            )
            val third = commit("Fix PARSER crash [#12]", "a.txt" to "3\n")

            assertEquals(
                listOf(
                    "Fix PARSER crash [#12]",
                    "Add parser",
                ),
                repository.log(LogQuery(search = "parser")).map {
                    it.subject
                },
            )
            assertEquals(listOf("Tune engine"), repository.log(LogQuery(search = "lovelace")).map { it.subject })
            assertEquals(
                listOf("Fix PARSER crash [#12]"),
                repository.log(LogQuery(search = "[#12]")).map { it.subject },
            )
            assertEquals(listOf(third), repository.log(LogQuery(search = third.take(7))).map { it.hash })
            assertEquals(
                listOf("Add parser"),
                repository.log(LogQuery(search = "parser"), skip = 1, limit = 5).map { it.subject },
            )
            assertTrue(repository.log(LogQuery(search = "no such thing")).isEmpty())
        }

    @Test
    fun filtersByPathRefAndDate() =
        repoTest {
            commit("touch a", "a.txt" to "1\n")
            commit("touch b", "b.txt" to "1\n")
            git("switch", "--create", "topic")
            commit("topic work", "a.txt" to "2\n")
            git("switch", "main")

            assertEquals(listOf("topic work", "touch a"), repository.log(LogQuery(path = "a.txt")).map { it.subject })
            assertEquals(listOf("touch b", "touch a"), repository.log(LogQuery(ref = "main")).map { it.subject })
            assertEquals(3, repository.log().size)
            assertTrue(repository.log(LogQuery(until = "2000-01-01")).isEmpty())
            assertEquals(3, repository.log(LogQuery(since = "2000-01-01")).size)

            assertTrue(LogQuery().keepsGraph)
            assertTrue(LogQuery(ref = "main", since = "2000-01-01").keepsGraph)
            assertFalse(LogQuery(search = "x").keepsGraph)
            assertFalse(LogQuery(path = "a.txt").keepsGraph)
        }

    @Test
    fun labelsCommitsWithTheirRefs() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            git("tag", "v1.0")
            addBareRemote()
            git("push", "--set-upstream", "origin", "main")
            git("branch", "feature/login")
            commit("second", "a.txt" to "2\n")

            val (second, first) = repository.log()
            assertEquals(
                setOf(RefLabel("HEAD", RefKind.Head), RefLabel("main", RefKind.LocalBranch)),
                second.refs.toSet(),
            )
            assertEquals(
                setOf(
                    RefLabel("v1.0", RefKind.Tag),
                    RefLabel("origin/main", RefKind.RemoteBranch),
                    RefLabel("feature/login", RefKind.LocalBranch),
                ),
                first.refs.toSet(),
            )
        }

    @Test
    fun labelsADetachedHead() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")
            git("switch", "--detach", first)

            val detached = repository.log().single { it.hash == first }
            assertEquals(listOf(RefLabel("HEAD", RefKind.Head)), detached.refs)
        }

    @Test
    fun leavesStashInternalsOutOfHistory() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            write("a.txt", "wip\n")
            git("stash", "push")

            assertEquals(listOf("first"), repository.log().map { it.subject })
        }

    @Test
    fun describesOneCommit() =
        repoTest {
            commit("init", "old.txt" to numbered(10), "gone.txt" to "x\n", "edit.txt" to "1\n")
            git("mv", "old.txt", "new.txt")
            delete("gone.txt")
            val hash =
                commit(
                    "Reshuffle files\n\nWhy: tidy up.\n\nMore detail.",
                    "edit.txt" to "2\n",
                    "added.txt" to "new\n",
                )

            val detail = repository.commitDetail(hash)
            assertEquals("Reshuffle files", detail.commit.subject)
            assertEquals("Why: tidy up.\n\nMore detail.", detail.body)
            assertEquals(
                setOf(
                    ChangedFile("added.txt", DiffStatus.Added),
                    ChangedFile("edit.txt", DiffStatus.Modified),
                    ChangedFile("gone.txt", DiffStatus.Deleted),
                    ChangedFile("new.txt", DiffStatus.Renamed, originalPath = "old.txt"),
                ),
                detail.files.toSet(),
            )
        }

    @Test
    fun comparesTwoCommits() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n", "b.txt" to "1\n")
            commit("second", "a.txt" to "2\n")
            val third = commit("third", "c.txt" to "1\n")

            assertEquals(
                listOf(ChangedFile("a.txt", DiffStatus.Modified), ChangedFile("c.txt", DiffStatus.Added)),
                repository.changedFiles(first, third),
            )
            assertEquals(listOf("third", "second"), repository.commitsBetween(first, third).map { it.subject })
            assertTrue(repository.commitsBetween(third, first).isEmpty())
            assertEquals(listOf("third"), repository.commitsBetween(first, third, limit = 1).map { it.subject })
        }

    @Test
    fun recognisesHashLikeSearches() {
        assertTrue(LogParser.looksLikeHash("abc1"))
        assertTrue(LogParser.looksLikeHash("ABCDEF0123456789"))
        assertFalse(LogParser.looksLikeHash("abc"))
        assertFalse(LogParser.looksLikeHash("parser"))
    }

    @Test
    fun parsesNameStatusRecords() {
        val records =
            listOf(
                "M",
                "a.txt",
                "R087",
                "old.txt",
                "new.txt",
                "C100",
                "src.txt",
                "copy.txt",
                "A",
                "b.txt",
                "D",
                "c.txt",
            )
        val output = records.joinToString("") { it + "\u0000" }
        assertEquals(
            listOf(
                ChangedFile("a.txt", DiffStatus.Modified),
                ChangedFile("new.txt", DiffStatus.Renamed, "old.txt"),
                ChangedFile("copy.txt", DiffStatus.Copied, "src.txt"),
                ChangedFile("b.txt", DiffStatus.Added),
                ChangedFile("c.txt", DiffStatus.Deleted),
            ),
            NameStatusParser.parse(output),
        )
    }
}

class GraphTest {
    private val date = OffsetDateTime.parse("2024-01-01T00:00:00Z")

    private fun commit(
        hash: String,
        vararg parents: String,
    ) = Commit(hash, parents.toList(), "a", "a@example.com", date, "a", "a@example.com", date, hash)

    /** Every lane leaving a row must be picked up by the next row, or the drawn lines would break. */
    private fun assertConnected(rows: List<GraphRow>) {
        rows.zipWithNext().forEachIndexed { index, (upper, lower) ->
            assertEquals(
                (upper.passing + upper.outgoing).toSet(),
                (lower.passing + lower.incoming).toSet(),
                "lanes between row $index and row ${index + 1}",
            )
        }
        rows.forEachIndexed { index, row ->
            assertFalse(row.lane in row.passing, "row $index: node sits on a passing lane")
            assertTrue(row.incoming.isEmpty() || row.lane in row.incoming, "row $index: node misses its incoming lane")
            assertTrue(
                (row.passing + row.incoming + row.outgoing + row.lane).all { it < row.laneCount },
                "row $index: laneCount",
            )
        }
        assertTrue(rows.last().outgoing.isEmpty() && rows.last().passing.isEmpty())
    }

    @Test
    fun aLinearHistoryStaysInOneLane() {
        val rows = GraphLayout.compute(listOf(commit("c", "b"), commit("b", "a"), commit("a")))
        assertEquals(
            listOf(
                GraphRow(0, emptyList(), emptyList(), listOf(0), 1),
                GraphRow(0, emptyList(), listOf(0), listOf(0), 1),
                GraphRow(0, emptyList(), listOf(0), emptyList(), 1),
            ),
            rows,
        )
        assertConnected(rows)
    }

    @Test
    fun aMergeOpensASecondLaneThatClosesAtTheForkPoint() {
        val rows =
            GraphLayout.compute(
                listOf(
                    commit("merge", "main2", "topic1"),
                    commit("topic1", "base"),
                    commit("main2", "base"),
                    commit("base"),
                ),
            )
        assertEquals(
            listOf(
                GraphRow(0, emptyList(), emptyList(), listOf(0, 1), 2),
                GraphRow(1, listOf(0), listOf(1), listOf(1), 2),
                GraphRow(0, listOf(1), listOf(0), listOf(0), 2),
                GraphRow(0, emptyList(), listOf(0, 1), emptyList(), 2),
            ),
            rows,
        )
        assertConnected(rows)
    }

    @Test
    fun unrelatedTipsGetTheirOwnLanes() {
        val rows =
            GraphLayout.compute(
                listOf(
                    commit("tipA", "a1"),
                    commit("tipB", "b1"),
                    commit("a1", "root"),
                    commit("tipC", "b1"),
                    commit("b1", "root"),
                    commit("root"),
                ),
            )
        assertEquals(listOf(0, 1, 0, 2, 1, 0), rows.map { it.lane })
        assertConnected(rows)
    }

    @Test
    fun staysConnectedOnARealHistoryWithMerges() =
        repoTest {
            commit("base", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            commit("topic 1", "b.txt" to "1\n")
            commit("topic 2", "b.txt" to "2\n")
            git("switch", "main")
            commit("main 1", "c.txt" to "1\n")
            git("merge", "--no-edit", "topic")
            git("switch", "--create", "second", "HEAD~1")
            commit("second 1", "d.txt" to "1\n")
            git("switch", "main")
            git("merge", "--no-edit", "second")
            commit("after", "a.txt" to "2\n")

            val commits = repository.log()
            val rows = GraphLayout.compute(commits)
            assertEquals(commits.size, rows.size)
            assertTrue(commits.first { it.subject.startsWith("Merge branch 'topic'") }.isMerge)
            assertConnected(rows)
        }

    @Test
    fun filtersHistoryByTheLiteralPathWhenItLooksLikeAGlob() =
        repoTest {
            commit("touch glob", "[ab].txt" to "1\n")
            commit("touch a", "a.txt" to "1\n")

            assertEquals(
                listOf("touch glob"),
                repository.log(LogQuery(path = "[ab].txt")).map { it.subject },
            )
        }
}
