package keel.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import keel.core.Notice
import keel.core.Notifier
import keel.core.TimeText

/** More toasts than this at once would cover the work; the rest are counted and kept in the activity list. */
const val MAX_VISIBLE_TOASTS = 3

const val ACTIVITY_TITLE = "Activity"
const val NO_ACTIVITY = "No recent activity"

/**
 * The toasts on show, newest first. Toasts never take keyboard focus by themselves, so an error does not
 * pull the caret out of the commit message; they are reached with Tab like any other control.
 */
@Composable
fun ToastHost(
    notifier: Notifier,
    onShowActivity: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val toasts by notifier.toasts.collectAsState()
    if (toasts.isEmpty()) return
    val visible = toasts.takeLast(MAX_VISIBLE_TOASTS).asReversed()
    val hidden = toasts.size - visible.size
    Column(
        modifier.width(Dimens.ToastWidth).padding(Dimens.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        visible.forEach { notice ->
            key(notice.id) { NoticeCard(notice, onDismiss = { notifier.dismiss(notice.id) }) }
        }
        if (hidden > 0) LinkButton("+$hidden more", onShowActivity)
    }
}

/**
 * One notice: severity in words, what happened, what to do next, and the technical detail on request.
 *
 * [onDismiss] is null in the activity list, where entries are a record and stay.
 */
@Composable
fun NoticeCard(
    notice: Notice,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
    time: String? = null,
) {
    val tone = keelColors.of(notice.severity)
    // Errors interrupt; a success must not talk over someone who is typing.
    val live = if (notice.severity.sticky) LiveRegionMode.Assertive else LiveRegionMode.Polite
    val progress = notice.progress
    Surface(
        modifier.fillMaxWidth().semantics { liveRegion = live },
        shape = RoundedCornerShape(Dimens.Corner),
        border = BorderStroke(Dimens.Border, tone),
        tonalElevation = Dimens.SpaceXs,
    ) {
        Column(Modifier.padding(Dimens.SpaceMd), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (progress != null) Spinner()
                Text(
                    "${notice.severity.label}: ${notice.title}",
                    Modifier.weight(1f),
                    color = tone,
                    style = MaterialTheme.typography.titleSmall,
                )
                if (time != null) Muted(time)
            }
            if (notice.message.isNotBlank()) Text(notice.message, style = MaterialTheme.typography.bodySmall)
            if (progress != null && progress.text.isNotBlank()) Muted(progress.text, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
                notice.actions.forEach { action ->
                    LinkButton(
                        action.label,
                        {
                            action.run()
                            onDismiss?.invoke()
                        },
                    )
                }
                progress?.cancel?.let { LinkButton("Cancel", it) }
                if (onDismiss != null && progress == null) LinkButton("Dismiss", onDismiss)
            }
            TechnicalDetail(notice.detail, copyText = notice.copyText)
        }
    }
}

/** Everything that was reported lately, so a toast that went away is not lost. */
@Composable
fun ActivityDrawer(
    notifier: Notifier,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val history by notifier.history.collectAsState()
    Row(modifier.fillMaxHeight()) {
        Box(Modifier.width(Dimens.Border).fillMaxHeight().background(keelColors.border))
        Column(
            Modifier
                .width(Dimens.ToastWidth + Dimens.SpaceXl)
                .fillMaxHeight()
                .background(keelColors.surface)
                .semantics { paneTitle = ACTIVITY_TITLE },
        ) {
            Toolbar {
                Text(
                    ACTIVITY_TITLE,
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                LinkButton("Close", onClose)
            }
            if (history.isEmpty()) {
                EmptyState(NO_ACTIVITY, message = "Results of fetches, commits and other operations appear here.")
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = Dimens.SpaceMd),
                    verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
                ) {
                    items(history, key = { it.id }) { notice ->
                        NoticeCard(notice, onDismiss = null, time = TimeText.relative(notice.time))
                    }
                }
            }
        }
    }
}
