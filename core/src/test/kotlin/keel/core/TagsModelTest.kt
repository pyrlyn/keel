package keel.core

import keel.core.testing.workspaceTest
import keel.git.Tag
import keel.git.testing.TempRepo
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TagsModelTest {
    @Test
    fun loadListsTagsAndSelectsOne() =
        tagsTest { model, repo ->
            repo.git("tag", "v1")
            repo.git("tag", "--annotate", "v2", "--message", "Second release")
            assertIs<Loadable.Loading>(model.tags.value)

            model.load().join()

            val tags = loaded(model).associateBy { it.name }
            assertEquals(setOf("v1", "v2"), tags.keys)
            assertFalse(tags.getValue("v1").annotated)
            assertTrue(tags.getValue("v2").annotated)
            assertEquals("Second release", tags.getValue("v2").message)
            assertNotNull(model.selectedTag)
        }

    @Test
    fun aRepositoryWithoutTagsLoadsAnEmptyList() =
        tagsTest { model, _ ->
            model.load().join()

            assertEquals(emptyList(), loaded(model))
            assertNull(model.selected.value)
        }

    @Test
    fun theFilterNarrowsTheListAndKeepsTheSelectionInsideIt() =
        tagsTest { model, repo ->
            repo.git("tag", "alpha")
            repo.git("tag", "--annotate", "beta", "--message", "Release notes")
            model.load().join()

            model.setFilter("NOTES")

            assertEquals("beta", model.selected.value)
            assertEquals(listOf("beta"), TagsModel.matching(loaded(model), model.filter.value).map { it.name })
            model.setFilter("no such tag")
            assertNull(model.selected.value)
        }

    @Test
    fun createMakesAnAnnotatedTagAtHead() =
        tagsTest { model, repo ->
            model.askCreate()
            model.editForm(TagForm(name = " v1 ", message = "First release"))

            model.create().join()

            assertNull(model.dialog.value)
            assertEquals("tag", repo.git("cat-file", "-t", "v1").trim())
            assertEquals(repo.head(), repo.git("rev-parse", "v1^{commit}").trim())
            assertEquals("v1", model.selected.value)
            assertEquals("Created tag v1", lastNotice(model).title)
        }

    @Test
    fun createMakesALightweightTagAtAPickedCommit() =
        tagsTest { model, repo ->
            val first = repo.head()
            repo.commit("second", "b.txt" to "two\n")

            model.askCreate(first)
            val form = assertIs<TagsDialog.Create>(model.dialog.value).form
            assertEquals(first, form.target)
            model.editForm(form.copy(name = "old", annotated = false))
            model.create().join()

            assertEquals("commit", repo.git("cat-file", "-t", "old").trim())
            assertEquals(first, repo.git("rev-parse", "old").trim())
        }

    @Test
    fun createMarksWhatIsWrongAndKeepsTheForm() =
        tagsTest { model, repo ->
            repo.git("tag", "taken")
            model.askCreate()

            model.editForm(TagForm(name = "", target = "nowhere", message = ""))
            model.create().join()
            val empty = assertIs<TagsDialog.Create>(model.dialog.value)
            assertEquals("Enter a tag name.", empty.problems.name)
            assertEquals("\"nowhere\" is not a commit in this repository.", empty.problems.target)
            assertEquals(TagsModel.MESSAGE_REQUIRED, empty.problems.message)

            model.editForm(TagForm(name = "bad name", annotated = false))
            model.create().join()
            assertEquals("\"bad name\" is not a valid tag name.", problems(model).name)
            assertNull(problems(model).message)

            model.editForm(TagForm(name = "taken", message = "Again"))
            model.create().join()
            assertEquals("A tag named \"taken\" already exists.", problems(model).name)
            assertEquals("Again", assertIs<TagsDialog.Create>(model.dialog.value).form.message)
            assertEquals(listOf("taken"), repo.git("tag", "--list").lines().filter { it.isNotBlank() })
        }

    @Test
    fun aFailedCreateKeepsTheMessageTheUserTyped() =
        tagsTest { model, repo ->
            // Git refuses to write a ref whose lock file exists, as when another process is tagging.
            repo.write(".git/refs/tags/v9.lock", "")
            model.askCreate()
            model.editForm(TagForm(name = "v9", message = "A long message nobody wants to retype"))

            model.create().join()

            val form = assertIs<TagsDialog.Create>(model.dialog.value).form
            assertEquals("A long message nobody wants to retype", form.message)
            val notice = lastNotice(model)
            assertEquals(Severity.Error, notice.severity)
            assertFalse(notice.actions.any { it.label == Workspace.RETRY })
        }

    @Test
    fun deleteRemovesTheLocalTagAndAsksNothingMoreWithoutARemoteCopy() =
        tagsTest { model, repo ->
            repo.addBareRemote()
            repo.git("tag", "v1")
            model.load().join()

            model.askDelete(loaded(model).single())
            assertIs<TagsDialog.Delete>(model.dialog.value)
            model.delete().join()

            assertEquals("", repo.git("tag", "--list").trim())
            assertNull(model.dialog.value)
        }

    @Test
    fun deletingATagThatIsOnARemoteOffersTheRemoteDeleteAsASecondStep() =
        tagsTest { model, repo ->
            repo.addBareRemote()
            repo.git("tag", "v1")
            repo.git("push", "origin", "v1")
            model.load().join()

            model.askDelete(loaded(model).single())
            model.delete().join()

            assertEquals(TagsDialog.DeleteRemote("v1", listOf("origin")), model.dialog.value)
            assertTrue(repo.git("ls-remote", "--tags", "origin").contains("refs/tags/v1"))

            model.deleteRemote().join()

            assertNull(model.dialog.value)
            assertEquals("", repo.git("ls-remote", "--tags", "origin").trim())
            assertEquals("Deleted tag v1 from origin", lastNotice(model).title)
        }

    @Test
    fun pushSendsOneTagOrAllOfThem() =
        tagsTest { model, repo ->
            repo.addBareRemote()
            repo.git("tag", "v1")
            repo.git("tag", "v2")
            model.load().join()
            val first = loaded(model).first { it.name == "v1" }

            model.askPush(first).join()
            assertEquals(TagsDialog.Push(first, listOf("origin"), "origin"), model.dialog.value)
            model.push().join()

            assertEquals(listOf("refs/tags/v1"), remoteTags(repo))
            assertEquals("Pushed tag v1 to origin", lastNotice(model).title)

            model.askPush(null).join()
            model.push().join()

            assertEquals(listOf("refs/tags/v1", "refs/tags/v2"), remoteTags(repo))
        }

    @Test
    fun pushPrefersOriginAndLetsTheUserChooseAnotherRemote() =
        tagsTest { model, repo ->
            repo.addBareRemote("backup")
            repo.addBareRemote()
            repo.git("tag", "v1")

            model.askPush(null).join()
            assertEquals("origin", assertIs<TagsDialog.Push>(model.dialog.value).remote)

            model.chooseRemote("nowhere")
            assertEquals("origin", assertIs<TagsDialog.Push>(model.dialog.value).remote)
            model.chooseRemote("backup")
            model.push().join()

            assertEquals(listOf("refs/tags/v1"), remoteTags(repo, "backup"))
            assertEquals(emptyList(), remoteTags(repo))
        }

    @Test
    fun pushWithoutARemoteWarnsInsteadOfAsking() =
        tagsTest { model, _ ->
            model.askPush(null).join()

            assertNull(model.dialog.value)
            val notice = lastNotice(model)
            assertEquals(Severity.Warning, notice.severity)
            assertEquals(TagsModel.NO_REMOTE, notice.message)
        }

    @Test
    fun checkoutDetachesHeadAtTheTag() =
        tagsTest { model, repo ->
            repo.git("tag", "v1")
            repo.commit("second", "b.txt" to "two\n")
            model.load().join()
            val tag = loaded(model).single()

            model.askCheckout(tag)
            assertEquals(TagsDialog.Checkout(tag), model.dialog.value)
            model.checkoutDetached().join()

            assertNull(model.dialog.value)
            assertEquals(tag.target, repo.head())
            assertEquals("HEAD", repo.git("rev-parse", "--abbrev-ref", "HEAD").trim())
        }

    @Test
    fun aBranchCanBeCreatedAtTheTagInsteadOfDetaching() =
        tagsTest { model, repo ->
            repo.git("tag", "v1")
            repo.commit("second", "b.txt" to "two\n")
            model.load().join()
            val tag = loaded(model).single()
            model.askBranch(tag)

            model.createBranch("bad name").join()
            val rejected = assertIs<TagsDialog.Branch>(model.dialog.value)
            assertEquals("bad name", rejected.attempted)
            assertNotNull(rejected.error)

            model.createBranch("release").join()

            assertNull(model.dialog.value)
            assertEquals("release", repo.git("rev-parse", "--abbrev-ref", "HEAD").trim())
            assertEquals(tag.target, repo.head())
        }

    @Test
    fun openInHistoryNavigatesToTheTargetCommit() =
        tagsTest { model, repo ->
            repo.git("tag", "v1")
            model.load().join()

            model.openInHistory(loaded(model).single())

            assertEquals(Destination.History(commit = repo.head()), model.workspace.destination.value)
        }

    @Test
    fun dismissClosesTheDialog() =
        tagsTest { model, _ ->
            model.askCreate()
            model.dismiss()
            assertNull(model.dialog.value)
        }

    @Test
    fun commandsNeedASelectedTagExceptCreateAndPushAll() =
        tagsTest { model, repo ->
            val commands = tagsCommands(model).associateBy { it.id }
            assertTrue(commands.getValue("tags.create").availability().enabled)
            assertTrue(commands.getValue("tags.pushAll").availability().enabled)
            assertFalse(commands.getValue("tags.delete").availability().enabled)
            assertFalse(commands.getValue("tags.push").availability().enabled)
            assertFalse(commands.getValue("tags.checkout").availability().enabled)

            repo.git("tag", "v1")
            model.load().join()

            assertEquals("v1", commands.getValue("tags.delete").context())
            commands.getValue("tags.delete").run()
            assertIs<TagsDialog.Delete>(model.dialog.value)
            commands.getValue("tags.checkout").run()
            assertIs<TagsDialog.Checkout>(model.dialog.value)
            commands.getValue("tags.create").run()
            assertIs<TagsDialog.Create>(model.dialog.value)
        }

    private fun tagsTest(block: suspend TestScope.(model: TagsModel, repo: TempRepo) -> Unit) =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            block(TagsModel(workspace), repo)
        }

    private fun loaded(model: TagsModel): List<Tag> = assertIs<Loadable.Ready<List<Tag>>>(model.tags.value).value

    private fun problems(model: TagsModel): TagProblems = assertIs<TagsDialog.Create>(model.dialog.value).problems

    private fun lastNotice(model: TagsModel): Notice =
        model.workspace.notifier.history.value
            .first()

    private fun remoteTags(
        repo: TempRepo,
        remote: String = "origin",
    ): List<String> =
        repo
            .git("ls-remote", "--tags", remote)
            .lines()
            .filter { it.isNotBlank() }
            .map { it.substringAfter('\t') }
}
