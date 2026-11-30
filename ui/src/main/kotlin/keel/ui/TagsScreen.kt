package keel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Loadable
import keel.core.TagForm
import keel.core.TagsDialog
import keel.core.TagsModel
import keel.core.TimeText
import keel.git.Commit
import keel.git.Tag

private const val CREATE = "Create tag…"
private const val TAG_KINDS =
    "An annotated tag is a Git object with its own message, author and date, the kind meant for releases. " +
        "A lightweight tag is only a name for a commit."
private const val DETACHED_HEAD =
    "No branch will be checked out (a detached HEAD). Commits made in that state belong to no branch and " +
        "are easy to lose. Create a branch here if you plan to commit."
private const val MESSAGE_LINES = 3

private fun shortHash(hash: String): String = hash.take(Commit.SHORT_HASH_LENGTH)

private fun signature(tag: Tag): String = if (tag.signed) "Signed" else "Not signed"

private fun dated(tag: Tag): String? = tag.date?.let { "${tag.dateLabel}: ${TimeText.absolute(it.toInstant())}" }

/** A row as one sentence, so the list makes sense without its layout. */
private fun describe(
    tag: Tag,
    index: Int,
    count: Int,
): String =
    listOfNotNull(
        "Tag ${tag.name}",
        "${tag.typeLabel.lowercase()}, ${signature(tag).lowercase()}",
        "at commit ${shortHash(tag.target)} ${tag.targetSubject}",
        dated(tag),
        "${index + 1} of $count",
    ).joinToString(", ")

/** The Tags screen: a filterable list of tags and the detail of the selected one. */
@Composable
fun TagsScreen(
    model: TagsModel,
    modifier: Modifier = Modifier,
) {
    ReloadOnChange(model.workspace) { model.load() }
    val tags by model.tags.collectAsState()
    val searchFocus = remember { FocusRequester() }
    val listed = tags.valueOrNull?.isNotEmpty() == true
    KeyHandler(KeyContext.Tags) { action ->
        when (action) {
            KeyAction.CreateTag, KeyAction.CreateTagAlt -> true.also { model.askCreate() }

            // The filter field exists only while there is a list to filter.
            KeyAction.SearchTags -> listed.also { if (it) searchFocus.requestFocus() }

            KeyAction.OpenTagCommit -> model.selectedTag?.let(model::openInHistory) != null

            KeyAction.DeleteTag -> model.selectedTag?.let(model::askDelete) != null

            else -> false
        }
    }
    when (val state = tags) {
        Loadable.Loading -> {
            LoadingState("Loading tags…", modifier)
        }

        is Loadable.Failed -> {
            ErrorState(state.error, modifier, onRetry = { model.load() })
        }

        is Loadable.Ready -> {
            if (state.value.isEmpty()) {
                EmptyState("No tags yet", modifier, message = "Tags name a commit, usually a release. $TAG_KINDS") {
                    PrimaryButton(CREATE, { model.askCreate() }, shortcut = KeyAction.CreateTag.shortcut)
                }
            } else {
                TwoPane(modifier, list = { TagList(model, state.value, searchFocus) }, detail = { TagDetail(model) })
            }
        }
    }
}

@Composable
private fun TagList(
    model: TagsModel,
    tags: List<Tag>,
    searchFocus: FocusRequester,
) {
    val filter by model.filter.collectAsState()
    val selected by model.selected.collectAsState()
    val visible = TagsModel.matching(tags, filter)
    Column(Modifier.fillMaxSize()) {
        Toolbar {
            SearchField(
                filter,
                model::setFilter,
                Modifier.weight(1f),
                label = "Filter tags",
                focusRequester = searchFocus,
            )
            PrimaryButton(CREATE, { model.askCreate() }, shortcut = KeyAction.CreateTag.shortcut)
        }
        SectionHeader("Tags", count = visible.size)
        if (visible.isEmpty()) {
            EmptyState("No tag matches \"${filter.trim()}\"") { LinkButton("Clear filter", { model.setFilter("") }) }
        } else {
            LazyColumn(Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(visible.size, 1) }) {
                itemsIndexed(visible, key = { _, tag -> tag.name }) { index, tag ->
                    ListRow(
                        selected = tag.name == selected,
                        description = describe(tag, index, visible.size),
                        onClick = { model.select(tag.name) },
                        onDoubleClick = { model.openInHistory(tag) },
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Muted(listOfNotNull(shortHash(tag.target), dated(tag)).joinToString(" · "), maxLines = 1)
                        }
                        Badge(tag.typeLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun TagDetail(model: TagsModel) {
    val tags by model.tags.collectAsState()
    val selected by model.selected.collectAsState()
    val tag = tags.valueOrNull?.firstOrNull { it.name == selected }
    if (tag == null) {
        EmptyState("No tag selected", message = "Select a tag to see its message and target commit.")
        return
    }
    val copy = LocalCopyText.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text(tag.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            Badge(tag.typeLabel)
            Badge(signature(tag))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            PrimaryButton("Push…", { model.askPush(tag) })
            SecondaryButton("Check out…", { model.askCheckout(tag) })
            SecondaryButton("Copy name", { copy(tag.name) })
            DangerButton("Delete…", { model.askDelete(tag) })
        }
        SecondaryButton("Push all tags…", { model.askPush(null) })
        TagFacts(tag)
        SectionHeader("Target commit")
        SelectionContainer { Text("${shortHash(tag.target)} ${tag.targetSubject}") }
        LinkButton("Show commit in History", { model.openInHistory(tag) })
    }
}

@Composable
private fun TagFacts(tag: Tag) {
    SectionHeader("Message")
    when {
        !tag.annotated -> Muted("A lightweight tag has no message, tagger or date of its own.")
        tag.message.isBlank() -> Muted("This tag has no message.")
        else -> SelectionContainer { Text(tag.message) }
    }
    if (tag.annotated) {
        SectionHeader("Tagger")
        Text(listOfNotNull(tag.taggerName, tag.taggerEmail?.let { "<$it>" }).joinToString(" ").ifEmpty { "Unknown" })
    }
    dated(tag)?.let { Muted(it) }
}

/** Every dialog the Tags flows can open. Mounted once per window, so the flows also work from History. */
@Composable
fun TagsDialogs(model: TagsModel) {
    val dialog by model.dialog.collectAsState()
    when (val shown = dialog) {
        null -> {}

        is TagsDialog.Create -> {
            CreateTagDialog(model, shown)
        }

        is TagsDialog.Delete -> {
            ConfirmDialog(
                title = "Delete tag ${shown.tag.name}?",
                message =
                    "The tag is removed from this repository; the commit it points at stays. " +
                        "If the tag also exists on a remote, you are asked about that next.",
                confirmLabel = "Delete tag",
                onConfirm = { model.delete() },
                onDismiss = model::dismiss,
            )
        }

        is TagsDialog.DeleteRemote -> {
            val remotes = shown.remotes.joinToString(", ")
            ConfirmDialog(
                title = "Also delete ${shown.name} from $remotes?",
                message =
                    "The tag is gone from this repository and still exists on $remotes. Deleting it there " +
                        "removes it for everyone who uses that remote.",
                confirmLabel = "Delete from remote",
                onConfirm = { model.deleteRemote() },
                onDismiss = model::dismiss,
            )
        }

        is TagsDialog.Push -> {
            PushTagDialog(model, shown)
        }

        is TagsDialog.Checkout -> {
            val tag = shown.tag
            DetachedHeadDialog(
                title = "Check out tag ${tag.name}?",
                target = "Tag ${tag.name} points at commit ${shortHash(tag.target)} ${tag.targetSubject}.",
                onDismiss = model::dismiss,
                onBranch = { model.askBranch(tag) },
                onDetach = { model.checkoutDetached() },
            )
        }

        is TagsDialog.Branch -> {
            BranchNameDialog(
                start = "tag ${shown.tag.name} (commit ${shortHash(shown.tag.target)})",
                attempted = shown.attempted,
                error = shown.error,
                onCreate = { model.createBranch(it) },
                onDismiss = model::dismiss,
            )
        }
    }
}

@Composable
private fun CreateTagDialog(
    model: TagsModel,
    shown: TagsDialog.Create,
) {
    val form = shown.form
    val problems = shown.problems
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun edit(next: TagForm) = model.editForm(next)
    KeelDialog(
        "Create a tag",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Create tag", { model.create() })
        },
    ) {
        val wide = Modifier.fillMaxWidth()
        KeelTextField(
            form.name,
            { edit(form.copy(name = it)) },
            "Tag name",
            wide,
            problems.name,
            focusRequester = focus,
        )
        KeelTextField(
            form.target,
            { edit(form.copy(target = it)) },
            "Target commit",
            wide,
            error = problems.target,
            hint = "HEAD, a branch, a tag or a commit hash",
            code = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            KeelChip("Annotated", form.needsMessage, { edit(form.copy(annotated = true)) })
            // A signature lives in the tag object, which a lightweight tag does not have.
            KeelChip("Lightweight", !form.needsMessage, { edit(form.copy(annotated = false, sign = false)) })
        }
        Muted(TAG_KINDS)
        if (form.needsMessage) {
            KeelTextField(
                form.message,
                { edit(form.copy(message = it)) },
                "Message",
                wide,
                error = problems.message,
                singleLine = false,
                minLines = MESSAGE_LINES,
            )
        }
        LabeledCheckbox(
            "Sign the tag with your GPG or SSH key",
            form.sign,
            { edit(form.copy(sign = it, annotated = form.annotated || it)) },
        )
    }
}

@Composable
private fun PushTagDialog(
    model: TagsModel,
    shown: TagsDialog.Push,
) {
    val tag = shown.tag
    ConfirmDialog(
        title = if (tag == null) "Push all tags to ${shown.remote}?" else "Push tag ${tag.name} to ${shown.remote}?",
        message =
            if (tag == null) {
                "Every tag that ${shown.remote} does not have yet is published there, where others can fetch it."
            } else {
                "The tag is published on ${shown.remote}, where others can fetch it."
            },
        confirmLabel = "Push",
        onConfirm = { model.push() },
        onDismiss = model::dismiss,
        destructive = false,
    ) {
        if (shown.remotes.size > 1) {
            Muted("Remote")
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                shown.remotes.forEach { remote ->
                    KeelChip(remote, remote == shown.remote, { model.chooseRemote(remote) })
                }
            }
        }
    }
}

/**
 * Warns that a checkout leaves no branch checked out and offers a branch instead. [target] says in
 * words which commit is about to be checked out.
 */
@Composable
internal fun DetachedHeadDialog(
    title: String,
    target: String,
    onDismiss: () -> Unit,
    onBranch: () -> Unit,
    onDetach: () -> Unit,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) { initial.requestFocus() }
    KeelDialog(
        title,
        onDismiss,
        buttons = {
            SecondaryButton("Cancel", onDismiss)
            SecondaryButton("Check out detached", onDetach)
            PrimaryButton("Create branch…", onBranch, Modifier.focusRequester(initial))
        },
    ) {
        Text(target)
        Text(DETACHED_HEAD)
        content()
    }
}

/**
 * Asks for the name of a branch to create at [start]. [error] is Git's verdict on [attempted], the
 * name tried last; it shows until the name is changed.
 */
@Composable
internal fun BranchNameDialog(
    start: String,
    attempted: String,
    error: String?,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    PromptDialog(
        title = "Create a branch",
        label = "Branch name",
        confirmLabel = "Create branch",
        onConfirm = onCreate,
        onDismiss = onDismiss,
        validate = { name -> error.takeIf { name.trim() == attempted } },
    ) {
        Muted("The branch starts at $start and is checked out.")
    }
}
