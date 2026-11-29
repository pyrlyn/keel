package keel.core

import keel.git.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How serious a notice is. The label is shown as text so severity never depends on colour alone. */
enum class Severity(
    val label: String,
) {
    Info("Info"),
    Success("Success"),
    Warning("Warning"),
    Error("Error"),
    ;

    /** Errors and warnings wait for the user; a success that lingers is only noise. */
    val sticky: Boolean get() = this == Warning || this == Error
}

data class NoticeAction(
    val label: String,
    val run: () -> Unit,
)

/** A long operation still running. [cancel] is null when the operation cannot be interrupted. */
data class NoticeProgress(
    val text: String = "",
    val cancel: (() -> Unit)? = null,
)

/**
 * One event shown as a toast and kept in the activity history.
 *
 * [detail] is the technical part (Git's stderr, hook output). It is redacted when the notice is created,
 * so "Copy details" can hand it to the clipboard as it is.
 */
data class Notice(
    val id: Long,
    val severity: Severity,
    val title: String,
    val message: String = "",
    val detail: String? = null,
    val actions: List<NoticeAction> = emptyList(),
    val progress: NoticeProgress? = null,
    val time: Instant = Instant.EPOCH,
) {
    /** What "Copy details" puts on the clipboard. */
    val copyText: String
        get() = listOfNotNull("${severity.label}: $title", message.ifBlank { null }, detail).joinToString("\n")
}

/**
 * The single place every screen reports to.
 *
 * [toasts] are on screen now; [history] also keeps the dismissed ones, newest first, so nothing is lost
 * when a toast goes away.
 */
class Notifier(
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now,
    private val autoDismiss: Duration = AUTO_DISMISS,
) {
    private val ids = AtomicLong()
    private val shown = MutableStateFlow<List<Notice>>(emptyList())
    private val past = MutableStateFlow<List<Notice>>(emptyList())
    val toasts: StateFlow<List<Notice>> = shown.asStateFlow()
    val history: StateFlow<List<Notice>> = past.asStateFlow()

    fun post(
        severity: Severity,
        title: String,
        message: String = "",
        detail: String? = null,
        actions: List<NoticeAction> = emptyList(),
    ): Long {
        val notice = notice(ids.incrementAndGet(), severity, title, message, detail, actions)
        shown.update { it + notice }
        record(notice)
        scheduleDismiss(notice)
        return notice.id
    }

    fun info(
        title: String,
        message: String = "",
    ): Long = post(Severity.Info, title, message)

    fun success(
        title: String,
        message: String = "",
    ): Long = post(Severity.Success, title, message)

    fun warning(
        title: String,
        message: String = "",
        actions: List<NoticeAction> = emptyList(),
    ): Long = post(Severity.Warning, title, message, actions = actions)

    fun error(
        error: UserError,
        actions: List<NoticeAction> = emptyList(),
    ): Long = post(Severity.Error, error.title, error.advice, error.detail, actions)

    /** Starts a progress toast that later calls update in place instead of adding toasts. */
    fun begin(
        title: String,
        cancel: (() -> Unit)? = null,
    ): Long {
        val notice = Notice(ids.incrementAndGet(), Severity.Info, title, progress = NoticeProgress(cancel = cancel))
        shown.update { it + notice.copy(time = clock()) }
        return notice.id
    }

    fun progress(
        id: Long,
        text: String,
    ) = shown.update { list ->
        list.map { if (it.id == id && it.progress != null) it.copy(progress = it.progress.copy(text = text)) else it }
    }

    /** Turns the progress toast [id] into its outcome, keeping its place on screen. */
    fun finish(
        id: Long,
        outcome: Notice,
    ) {
        val done = notice(id, outcome.severity, outcome.title, outcome.message, outcome.detail, outcome.actions)
        shown.update { list -> list.map { if (it.id == id) done else it } }
        record(done)
        scheduleDismiss(done)
    }

    fun dismiss(id: Long) = shown.update { list -> list.filter { it.id != id } }

    /** Dismisses the newest toast; false when there was none, so Escape can fall through. */
    fun dismissTop(): Boolean {
        val top = shown.value.lastOrNull { it.progress == null } ?: return false
        dismiss(top.id)
        return true
    }

    private fun notice(
        id: Long,
        severity: Severity,
        title: String,
        message: String,
        detail: String?,
        actions: List<NoticeAction>,
    ) = Notice(
        id = id,
        severity = severity,
        title = Redactor.redact(title),
        message = Redactor.redact(message),
        detail = detail?.let(Redactor::redact)?.ifBlank { null },
        actions = actions,
        time = clock(),
    )

    private fun record(notice: Notice) = past.update { (listOf(notice) + it).take(MAX_HISTORY) }

    private fun scheduleDismiss(notice: Notice) {
        if (notice.severity.sticky) return
        scope.launch {
            delay(autoDismiss)
            dismiss(notice.id)
        }
    }

    companion object {
        val AUTO_DISMISS = 5.seconds
        const val MAX_HISTORY = 200
    }
}
