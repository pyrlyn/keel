package keel.core

import keel.git.CoAuthor
import keel.git.CommitRequest
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.HeadCommit
import keel.git.Identity
import keel.git.OperationKind
import keel.git.commit
import keel.git.configValue
import keel.git.headCommit
import keel.git.identity
import keel.git.isPlausibleEmail
import keel.git.stageAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/** What the composer holds besides the staged changes themselves. */
data class CommitForm(
    val subject: String = "",
    val body: String = "",
    val amend: Boolean = false,
    val coAuthors: List<CoAuthor> = emptyList(),
    /** Null follows the user's `commit.gpgsign`; a value overrides it for this commit. */
    val sign: Boolean? = null,
    /** An author date in any format Git accepts; blank records "now". */
    val date: String = "",
    val allowEmpty: Boolean = false,
    val skipHooks: Boolean = false,
    /** The taller message editor. */
    val expanded: Boolean = false,
    /** Whether the rarely needed options are disclosed. */
    val advanced: Boolean = false,
) {
    /** Advisory only: a long subject is never refused. */
    fun subjectGuidance(): String {
        val length = subject.length
        return when {
            length > SUBJECT_LIMIT -> "$length characters: longer than $SUBJECT_LIMIT, many tools will cut it off."
            length > SUBJECT_RECOMMENDED -> "$length characters: longer than the recommended $SUBJECT_RECOMMENDED."
            else -> "$length of $SUBJECT_RECOMMENDED recommended characters."
        }
    }

    fun toRequest(): CommitRequest =
        CommitRequest(
            subject = subject,
            body = body,
            amend = amend,
            coAuthors = coAuthors,
            sign = sign,
            date = date.trim().ifEmpty { null },
            allowEmpty = allowEmpty,
            skipHooks = skipHooks,
        )

    companion object {
        const val SUBJECT_RECOMMENDED = 50
        const val SUBJECT_LIMIT = 72
    }
}

/** What the composer can offer to do about a warning. */
enum class CommitFix(
    val label: String,
) {
    OpenSettings("Open Settings"),
    OpenResolver("Open resolver"),
    StageAllAndCommit("Stage all and commit"),
}

/** One line of the composer's warning region. */
data class CommitWarning(
    val text: String,
    val fix: CommitFix? = null,
)

sealed interface CommitDialog {
    /** Asked before rewriting a commit that a remote already has. */
    data class AmendPublished(
        val head: HeadCommit,
    ) : CommitDialog
}

/**
 * The commit composer: the message and its draft, amend, trailers and options, and the commit itself.
 *
 * The draft is written on every edit, so closing the window or the app never loses a message. A failed
 * commit keeps the message and puts the failure in [error], next to the Commit action.
 */
class CommitModel(
    val workspace: Workspace,
) {
    private val repository get() = workspace.repository
    private val draftKey = repository.root.toString()
    private val formFlow =
        MutableStateFlow(
            workspace.app.drafts
                .get(draftKey)
                .let { CommitForm(subject = it.subject, body = it.body) },
        )
    private val headFlow = MutableStateFlow<HeadCommit?>(null)
    private val identityFlow = MutableStateFlow<Identity?>(null)
    private val signDefaultFlow = MutableStateFlow(false)
    private val committingFlow = MutableStateFlow(false)
    private val errorFlow = MutableStateFlow<UserError?>(null)
    private val dialogFlow = MutableStateFlow<CommitDialog?>(null)
    private val committedFlow = MutableStateFlow(0)

    val form: StateFlow<CommitForm> = formFlow.asStateFlow()

    /** The commit amend would rewrite; null before the first commit. */
    val head: StateFlow<HeadCommit?> = headFlow.asStateFlow()

    /** Null until it has been read. */
    val identity: StateFlow<Identity?> = identityFlow.asStateFlow()

    /** What `commit.gpgsign` asks for when the form does not override it. */
    val signByDefault: StateFlow<Boolean> = signDefaultFlow.asStateFlow()
    val committing: StateFlow<Boolean> = committingFlow.asStateFlow()

    /** Why the last commit did not happen; cleared by the next edit or attempt. */
    val error: StateFlow<UserError?> = errorFlow.asStateFlow()
    val dialog: StateFlow<CommitDialog?> = dialogFlow.asStateFlow()

    /** Grows with every commit made here, so the screen can hand focus back to the file list. */
    val committed: StateFlow<Int> = committedFlow.asStateFlow()

    fun load(): Job =
        workspace.scope.launch {
            try {
                headFlow.value = repository.headCommit()
                identityFlow.value = repository.identity()
                signDefaultFlow.value = repository.configValue(SIGN_KEY) == "true"
            } catch (_: GitException) {
                // The Changes list reports the broken repository; the composer keeps what it knew.
            }
        }

    fun setSubject(text: String) = edit { it.copy(subject = text) }

    fun setBody(text: String) = edit { it.copy(body = text) }

    /**
     * Turns amend on or off. Turning it on with an empty message brings in the last commit's message;
     * turning it off puts the draft back if that message was left untouched.
     */
    fun setAmend(on: Boolean) {
        if (on && !amendAvailability().enabled) return
        val last = headFlow.value
        formFlow.update { form ->
            when {
                on && last != null && form.subject.isBlank() && form.body.isBlank() -> {
                    form.copy(amend = true, subject = last.subject, body = last.body)
                }

                !on && last != null && form.subject == last.subject && form.body == last.body -> {
                    val draft = workspace.app.drafts.get(draftKey)
                    form.copy(amend = false, subject = draft.subject, body = draft.body)
                }

                else -> {
                    form.copy(amend = on)
                }
            }
        }
        errorFlow.value = null
    }

    fun setSign(on: Boolean) = formFlow.update { it.copy(sign = on.takeIf { value -> value != signDefaultFlow.value }) }

    fun setDate(text: String) = formFlow.update { it.copy(date = text) }

    fun setAllowEmpty(on: Boolean) = formFlow.update { it.copy(allowEmpty = on) }

    fun setSkipHooks(on: Boolean) = formFlow.update { it.copy(skipHooks = on) }

    fun setExpanded(on: Boolean) = formFlow.update { it.copy(expanded = on) }

    fun setAdvanced(on: Boolean) = formFlow.update { it.copy(advanced = on) }

    /** Collapses the tall editor and keeps the draft; false when it was not expanded. */
    fun collapse(): Boolean {
        if (!formFlow.value.expanded) return false
        setExpanded(false)
        return true
    }

    /** The problem with a co-author entry, or null when it can be added. */
    fun coAuthorProblem(
        name: String,
        email: String,
    ): String? =
        when {
            name.isBlank() -> CO_AUTHOR_NAME
            !isPlausibleEmail(email) -> CO_AUTHOR_EMAIL
            formFlow.value.coAuthors.any { it.email.equals(email.trim(), ignoreCase = true) } -> CO_AUTHOR_TWICE
            else -> null
        }

    /** Adds a `Co-authored-by` trailer; false when the entry is not acceptable. */
    fun addCoAuthor(
        name: String,
        email: String,
    ): Boolean {
        if (coAuthorProblem(name, email) != null) return false
        formFlow.update { it.copy(coAuthors = it.coAuthors + CoAuthor(name.trim(), email.trim())) }
        return true
    }

    fun removeCoAuthor(coAuthor: CoAuthor) = formFlow.update { it.copy(coAuthors = it.coAuthors - coAuthor) }

    /** Whether Commit can run now, and the reason when it cannot. */
    fun availability(): Availability {
        val status = workspace.status.value.valueOrNull
        val form = formFlow.value
        val operation = workspace.operation.value
        return when {
            committingFlow.value -> Availability.disabled(COMMITTING)
            status == null -> Availability.disabled(NO_STATUS)
            status.hasConflicts -> Availability.disabled(CONFLICTS)
            operation != null && operation.kind != OperationKind.Merge -> Availability.disabled(blocked(operation.kind))
            identityFlow.value?.complete == false -> Availability.disabled(NO_IDENTITY)
            form.subject.isBlank() -> Availability.disabled(EMPTY_SUBJECT)
            nothingToRecord() -> Availability.disabled(NOTHING_STAGED)
            else -> Availability.Enabled
        }
    }

    /** Amend is unsafe before the first commit and in the middle of a merge, rebase, pick or revert. */
    fun amendAvailability(): Availability {
        val operation = workspace.operation.value
        return when {
            headFlow.value == null -> Availability.disabled(NOTHING_TO_AMEND)
            operation != null -> Availability.disabled("Finish or abort the ${operation.kind.verb} before amending.")
            else -> Availability.Enabled
        }
    }

    /** What the user should know before committing, in the order it matters. */
    fun warnings(): List<CommitWarning> {
        val status = workspace.status.value.valueOrNull
        val operation = workspace.operation.value
        val form = formFlow.value
        return buildList {
            if (status?.hasConflicts == true) add(CommitWarning(CONFLICTS, CommitFix.OpenResolver))
            when (operation?.kind) {
                null -> Unit
                OperationKind.Merge -> add(CommitWarning(MERGE_IN_PROGRESS, CommitFix.OpenResolver))
                else -> add(CommitWarning(blocked(operation.kind), CommitFix.OpenResolver))
            }
            if (identityFlow.value?.complete == false) add(CommitWarning(NO_IDENTITY, CommitFix.OpenSettings))
            if (form.amend && headFlow.value?.published == true) add(CommitWarning(AMEND_PUBLISHED))
            if (form.skipHooks) add(CommitWarning(HOOKS_SKIPPED))
            if (status != null && nothingToRecord()) {
                // With conflicts present, "stage all" would mark them resolved.
                val canStageAll = status.changes.isNotEmpty() && !status.hasConflicts
                add(CommitWarning(NOTHING_STAGED, CommitFix.StageAllAndCommit.takeIf { canStageAll }))
            }
        }
    }

    fun apply(fix: CommitFix) {
        when (fix) {
            CommitFix.OpenSettings -> workspace.navigate(Destination.Settings)
            CommitFix.OpenResolver -> workspace.navigate(Destination.Operation())
            CommitFix.StageAllAndCommit -> stageAllAndCommit()
        }
    }

    /**
     * Commits the staged changes. Returns null when nothing was started: the commit was refused (see
     * [error]) or a confirmation is now on screen.
     */
    fun commit(): Job? {
        val availability = availability()
        if (!availability.enabled) return refuse(availability)
        val last = headFlow.value
        if (formFlow.value.amend && last?.published == true) {
            dialogFlow.value = CommitDialog.AmendPublished(last)
            return null
        }
        return run(stageAll = false)
    }

    /**
     * The amend shortcut. With no message yet it only switches amend on, so the user sees the message
     * that will be kept; with a message it commits as an amend.
     */
    fun amend(): Job? {
        val availability = amendAvailability()
        if (!availability.enabled) return refuse(availability)
        val hadMessage = formFlow.value.subject.isNotBlank()
        setAmend(true)
        return if (hadMessage) commit() else null
    }

    /** Runs the amend the user confirmed in [CommitDialog.AmendPublished]. */
    fun confirm(): Job? {
        if (dialogFlow.value !is CommitDialog.AmendPublished) return null
        dialogFlow.value = null
        return run(stageAll = false)
    }

    fun dismissDialog() {
        dialogFlow.value = null
    }

    /** The explicit "stage everything, then commit": never what plain Commit does. */
    fun stageAllAndCommit(): Job? {
        val availability = availability()
        if (!availability.enabled && availability.reason != NOTHING_STAGED) return refuse(availability)
        return run(stageAll = true)
    }

    private fun run(stageAll: Boolean): Job {
        val request = formFlow.value.toRequest()
        val task = Task(if (request.amend) "Amend" else "Commit", success = "Committed: ${request.subject.trim()}")
        return workspace.scope.launch {
            committingFlow.value = true
            errorFlow.value = null
            try {
                workspace.attempt(task) { record(request, stageAll) }
            } finally {
                committingFlow.value = false
            }
        }
    }

    /** Also what the error toast's Retry runs, so everything that follows a commit happens in here. */
    private suspend fun record(
        request: CommitRequest,
        stageAll: Boolean,
    ) {
        try {
            if (stageAll) repository.stageAll()
            repository.commit(request)
        } catch (e: GitException) {
            errorFlow.value = e.toUserError()
            throw e
        }
        errorFlow.value = null
        formFlow.update { CommitForm(advanced = it.advanced) }
        workspace.app.drafts.set(draftKey, Draft())
        committedFlow.update { it + 1 }
    }

    private fun refuse(availability: Availability): Job? {
        val reason = availability.reason.orEmpty()
        val kind =
            when (reason) {
                EMPTY_SUBJECT -> GitErrorKind.EmptyMessage
                NOTHING_STAGED -> GitErrorKind.NothingToCommit
                else -> GitErrorKind.Unknown
            }
        errorFlow.value = UserError(kind, reason, advice = "")
        return null
    }

    private fun nothingToRecord(): Boolean {
        val form = formFlow.value
        val staged =
            workspace.status.value.valueOrNull
                ?.hasStaged ?: false
        // A merge with every conflict resolved may have nothing left to stage and still needs its commit.
        return !staged && !form.amend && !form.allowEmpty && workspace.operation.value == null
    }

    private fun edit(change: (CommitForm) -> CommitForm) {
        val form = formFlow.updateAndGet(change)
        errorFlow.value = null
        // While amending, the fields may hold the last commit's message, which is not an unsent draft.
        if (!form.amend) workspace.app.drafts.set(draftKey, Draft(form.subject, form.body))
    }

    companion object {
        const val COMMITTING = "The commit is being made."
        const val NO_STATUS = "The repository status is not available yet."
        const val CONFLICTS = "Resolve the conflicts before committing."
        const val NO_IDENTITY = "Git does not know your name and email yet. Set them in Settings."
        const val EMPTY_SUBJECT = "Write a subject line first."
        const val NOTHING_STAGED = "Nothing is staged. Stage the changes this commit should record."
        const val NOTHING_TO_AMEND = "There is no commit to amend yet."
        const val MERGE_IN_PROGRESS = "A merge is in progress. Committing concludes it."
        const val AMEND_PUBLISHED =
            "The last commit is already on a remote. Amending rewrites history other people may have; you will " +
                "be asked to confirm."
        const val HOOKS_SKIPPED = "Hooks are skipped: the pre-commit and commit-msg checks will not run."
        const val CO_AUTHOR_NAME = "Enter the co-author's name."
        const val CO_AUTHOR_EMAIL = "Enter the co-author's email address."
        const val CO_AUTHOR_TWICE = "That co-author is already listed."
        private const val SIGN_KEY = "commit.gpgsign"
    }
}

private fun blocked(kind: OperationKind) = "${kind.label} in progress. Continue or abort it in the resolver."
