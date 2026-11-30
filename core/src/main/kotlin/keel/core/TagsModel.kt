package keel.core

import keel.git.GitException
import keel.git.Tag
import keel.git.TagRequest
import keel.git.branchNameError
import keel.git.checkoutDetached
import keel.git.createBranch
import keel.git.createTag
import keel.git.deleteRemoteTag
import keel.git.deleteTag
import keel.git.pushAllTags
import keel.git.pushTag
import keel.git.remoteHasTag
import keel.git.remotes
import keel.git.tagNameError
import keel.git.tags
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What came of trying to create a branch at a commit. */
internal sealed interface BranchAttempt {
    /** Git rejects the name; nothing was run. */
    data class Invalid(
        val message: String,
    ) : BranchAttempt

    /** The operation ran and failed; the workspace has already reported why. */
    data object Failed : BranchAttempt

    data object Created : BranchAttempt
}

/**
 * Creates branch [name] at [start] and switches to it, after asking Git whether the name is legal.
 *
 * History and Tags both offer "create a branch here" as the way out of a detached HEAD, so the check
 * and the wording live in one place.
 */
internal suspend fun Workspace.branchAt(
    name: String,
    start: String,
    startLabel: String,
): BranchAttempt {
    val problem =
        try {
            repository.branchNameError(name)
        } catch (e: GitException) {
            notifier.error(e.toUserError())
            return BranchAttempt.Failed
        }
    if (problem != null) return BranchAttempt.Invalid(problem)
    // The dialog stays open on failure and is itself the way to try again, so the toast offers no Retry.
    val task = Task("Create branch $name", success = "Created branch $name at $startLabel", retry = false)
    val created = attempt(task) { repository.createBranch(name, start) }
    return if (created) BranchAttempt.Created else BranchAttempt.Failed
}

/** Reads something outside a screen's own load; a failure becomes an error notice and null. */
internal suspend fun <T : Any> Workspace.readOrReport(block: suspend () -> T): T? =
    when (val result = loadable(block)) {
        is Loadable.Ready -> result.value
        is Loadable.Failed -> null.also { notifier.error(result.error) }
        Loadable.Loading -> null
    }

/** The create-tag form. It lives in the model so a failed attempt loses nothing the user typed. */
data class TagForm(
    val name: String = "",
    /** A commit, branch or tag; HEAD unless the user picked a commit in History. */
    val target: String = TagsModel.HEAD,
    val annotated: Boolean = true,
    val message: String = "",
    val sign: Boolean = false,
) {
    /** A signed tag is always a tag object, so it needs a message like any annotated tag. */
    val needsMessage: Boolean get() = annotated || sign
}

/** What is wrong with a [TagForm], field by field. */
data class TagProblems(
    val name: String? = null,
    val target: String? = null,
    val message: String? = null,
) {
    val any: Boolean get() = name != null || target != null || message != null
}

sealed interface TagsDialog {
    data class Create(
        val form: TagForm,
        val problems: TagProblems = TagProblems(),
    ) : TagsDialog

    data class Delete(
        val tag: Tag,
    ) : TagsDialog

    /** The second step of a delete: the tag is gone locally and still exists on [remotes]. */
    data class DeleteRemote(
        val name: String,
        val remotes: List<String>,
    ) : TagsDialog

    /** Confirms a push. [tag] is null for "push all tags". */
    data class Push(
        val tag: Tag?,
        val remotes: List<String>,
        val remote: String,
    ) : TagsDialog

    data class Checkout(
        val tag: Tag,
    ) : TagsDialog

    /** Asks for the name of a branch to create at [tag]. [error] is about the name in [attempted]. */
    data class Branch(
        val tag: Tag,
        val attempted: String = "",
        val error: String? = null,
    ) : TagsDialog
}

/** The Tags screen: the list, its filter and selection, and the create, delete, push and checkout flows. */
class TagsModel(
    val workspace: Workspace,
) {
    private val repository get() = workspace.repository
    private val tagsFlow = MutableStateFlow<Loadable<List<Tag>>>(Loadable.Loading)
    private val filterFlow = MutableStateFlow("")
    private val selectedFlow = MutableStateFlow<String?>(null)
    private val dialogFlow = MutableStateFlow<TagsDialog?>(null)

    val tags: StateFlow<Loadable<List<Tag>>> = tagsFlow.asStateFlow()
    val filter: StateFlow<String> = filterFlow.asStateFlow()

    /** The name of the selected tag. */
    val selected: StateFlow<String?> = selectedFlow.asStateFlow()
    val dialog: StateFlow<TagsDialog?> = dialogFlow.asStateFlow()

    val selectedTag: Tag? get() = tagsFlow.value.valueOrNull?.firstOrNull { it.name == selectedFlow.value }

    private val visible: List<Tag> get() = matching(tagsFlow.value.valueOrNull.orEmpty(), filterFlow.value)

    /** Reads the tags. What is on screen stays there until the new list arrives. */
    fun load(): Job =
        workspace.scope.launch {
            tagsFlow.value = loadable { repository.tags() }
            keepSelectionVisible()
        }

    fun setFilter(text: String) {
        filterFlow.value = text
        keepSelectionVisible()
    }

    fun select(name: String?) {
        selectedFlow.value = name
    }

    fun openInHistory(tag: Tag) = workspace.navigate(Destination.History(commit = tag.target))

    fun dismiss() {
        dialogFlow.value = null
    }

    /** Opens the create form. History passes the commit the user picked there as [target]. */
    fun askCreate(target: String = HEAD) {
        dialogFlow.value = TagsDialog.Create(TagForm(target = target))
    }

    fun editForm(form: TagForm) {
        if (dialogFlow.value is TagsDialog.Create) dialogFlow.value = TagsDialog.Create(form)
    }

    /** Checks the form and creates the tag. On any failure the form stays open with its text. */
    fun create(): Job =
        workspace.scope.launch {
            val asked = dialogFlow.value as? TagsDialog.Create ?: return@launch
            val target =
                asked.form.target
                    .trim()
                    .ifEmpty { HEAD }
            val form = asked.form.copy(name = asked.form.name.trim(), target = target)
            val problems = workspace.readOrReport { problemsOf(form) } ?: return@launch
            if (problems.any) {
                dialogFlow.value = TagsDialog.Create(form, problems)
                return@launch
            }
            // The open form is the way to try again; a Retry button would create the tag behind it.
            val task = Task("Create tag ${form.name}", success = "Created tag ${form.name}", retry = false)
            val created =
                workspace.attempt(task) {
                    repository.createTag(
                        TagRequest(form.name, form.target, form.needsMessage, form.message.trim(), form.sign),
                    )
                }
            if (created) {
                selectedFlow.value = form.name
                dismiss()
            }
        }

    fun askDelete(tag: Tag) {
        dialogFlow.value = TagsDialog.Delete(tag)
    }

    /**
     * Deletes the tag locally, then looks for it on the remotes. Deleting there is a separate step with
     * its own confirmation, because it affects everyone who uses the remote.
     */
    fun delete(): Job =
        workspace.scope.launch {
            val tag = (dialogFlow.value as? TagsDialog.Delete)?.tag ?: return@launch
            dismiss()
            val task = Task("Delete tag ${tag.name}", success = "Deleted tag ${tag.name} from this repository")
            if (!workspace.attempt(task) { repository.deleteTag(tag.name) }) return@launch
            val holders = mutableListOf<String>()
            // Asking a remote needs the network, so it gets a progress toast and can be cancelled.
            val check = Task("Looking for tag ${tag.name} on the remotes", progress = true, retry = false)
            workspace.attempt(check) {
                for (remote in repository.remotes()) {
                    if (repository.remoteHasTag(remote.name, tag.name)) holders += remote.name
                }
            }
            if (holders.isNotEmpty()) dialogFlow.value = TagsDialog.DeleteRemote(tag.name, holders)
        }

    fun deleteRemote(): Job =
        workspace.scope.launch {
            val asked = dialogFlow.value as? TagsDialog.DeleteRemote ?: return@launch
            dismiss()
            for (remote in asked.remotes) {
                val task =
                    Task(
                        "Delete tag ${asked.name} from $remote",
                        success = "Deleted tag ${asked.name} from $remote",
                        progress = true,
                    )
                workspace.attempt(task) { repository.deleteRemoteTag(remote, asked.name) }
            }
        }

    /** Opens the push confirmation for [tag], or for every tag when it is null. */
    fun askPush(tag: Tag?): Job =
        workspace.scope.launch {
            val names = workspace.readOrReport { repository.remotes().map { it.name } } ?: return@launch
            if (names.isEmpty()) {
                workspace.notifier.warning("There is no remote to push to", NO_REMOTE)
            } else {
                val preferred = names.firstOrNull { it == DEFAULT_REMOTE } ?: names.first()
                dialogFlow.value = TagsDialog.Push(tag, names, preferred)
            }
        }

    fun chooseRemote(remote: String) {
        val asked = dialogFlow.value as? TagsDialog.Push ?: return
        if (remote in asked.remotes) dialogFlow.value = asked.copy(remote = remote)
    }

    fun push(): Job =
        workspace.scope.launch {
            val asked = dialogFlow.value as? TagsDialog.Push ?: return@launch
            dismiss()
            val tag = asked.tag
            if (tag == null) {
                val what = "all tags to ${asked.remote}"
                workspace.attempt(Task("Push $what", success = "Pushed $what", progress = true)) {
                    repository.pushAllTags(asked.remote)
                }
            } else {
                val what = "tag ${tag.name} to ${asked.remote}"
                workspace.attempt(Task("Push $what", success = "Pushed $what", progress = true)) {
                    repository.pushTag(asked.remote, tag.name)
                }
            }
        }

    fun askCheckout(tag: Tag) {
        dialogFlow.value = TagsDialog.Checkout(tag)
    }

    fun checkoutDetached(): Job {
        val tag = (dialogFlow.value as? TagsDialog.Checkout)?.tag ?: return workspace.scope.launch { }
        dismiss()
        return workspace.perform("Check out tag ${tag.name}", success = "Checked out ${tag.name} (detached HEAD)") {
            // The full ref, so a branch with the same name cannot be checked out by mistake.
            repository.checkoutDetached(TAG_REF_PREFIX + tag.name)
        }
    }

    fun askBranch(tag: Tag) {
        dialogFlow.value = TagsDialog.Branch(tag)
    }

    fun createBranch(name: String): Job =
        workspace.scope.launch {
            val asked = dialogFlow.value as? TagsDialog.Branch ?: return@launch
            when (val result = workspace.branchAt(name, TAG_REF_PREFIX + asked.tag.name, "tag ${asked.tag.name}")) {
                is BranchAttempt.Invalid -> dialogFlow.value = asked.copy(attempted = name, error = result.message)
                BranchAttempt.Failed -> Unit
                BranchAttempt.Created -> dismiss()
            }
        }

    private suspend fun problemsOf(form: TagForm): TagProblems {
        val invalid = repository.tagNameError(form.name)
        val taken = "A tag named \"${form.name}\" already exists.".takeIf { invalid == null && tagExists(form.name) }
        val known = repository.commitExists(form.target)
        return TagProblems(
            name = invalid ?: taken,
            target = "\"${form.target}\" is not a commit in this repository.".takeUnless { known },
            message = MESSAGE_REQUIRED.takeIf { form.needsMessage && form.message.isBlank() },
        )
    }

    /** The list on screen may be older than the repository, so the name is also checked against Git. */
    private suspend fun tagExists(name: String): Boolean = repository.resolve(TAG_REF_PREFIX + name) != null

    private fun keepSelectionVisible() {
        val names = visible.map { it.name }
        if (selectedFlow.value !in names) selectedFlow.value = names.firstOrNull()
    }

    companion object {
        const val HEAD = "HEAD"
        const val DEFAULT_REMOTE = "origin"
        const val MESSAGE_REQUIRED = "An annotated tag needs a message."
        const val NO_REMOTE = "Add a remote on the Remotes screen first."
        private const val TAG_REF_PREFIX = "refs/tags/"

        /** The tags whose name, message or target commit contains [filter], ignoring case. */
        fun matching(
            tags: List<Tag>,
            filter: String,
        ): List<Tag> {
            val needle = filter.trim()
            if (needle.isEmpty()) return tags
            return tags.filter { tag ->
                listOf(tag.name, tag.message, tag.targetSubject, tag.target)
                    .any { it.contains(needle, ignoreCase = true) }
            }
        }
    }
}

/** The Tags entries of the command palette. They work from any screen: the dialogs are mounted per window. */
fun tagsCommands(model: TagsModel): List<Command> {
    val needsTag = { Availability.unless(model.selectedTag == null, "Select a tag on the Tags screen first.") }
    val selectedName = { model.selectedTag?.name }
    return listOf(
        Command("tags.create", "Create tag…", action = KeyAction.CreateTag, run = { model.askCreate() }),
        Command("tags.push", "Push selected tag…", context = selectedName, availability = needsTag) {
            model.selectedTag?.let { model.askPush(it) }
        },
        Command("tags.pushAll", "Push all tags…") { model.askPush(null) },
        Command("tags.checkout", "Check out selected tag…", context = selectedName, availability = needsTag) {
            model.selectedTag?.let(model::askCheckout)
        },
        Command(
            "tags.delete",
            "Delete selected tag…",
            action = KeyAction.DeleteTag,
            context = selectedName,
            availability = needsTag,
        ) { model.selectedTag?.let(model::askDelete) },
    )
}
