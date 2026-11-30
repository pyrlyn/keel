package keel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import keel.core.ChromeText
import keel.core.Destination
import keel.core.KeyAction
import keel.core.Loadable
import keel.core.Section
import keel.core.Severity
import keel.core.Workspace
import keel.git.OperationKind
import keel.git.OperationState
import keel.git.RepoStatus
import java.time.Instant

const val OPEN_RESOLVER = "Open resolver"

/** What the chrome's sync area shows and runs. Plain values, so the shell does not know the feature. */
class SyncControls(
    val lastFetched: Instant?,
    val fetch: () -> Unit,
    val pull: () -> Unit,
    val push: () -> Unit,
)

/** Where the chrome's own buttons lead. */
class ShellActions(
    val openPicker: () -> Unit,
    val switchBranch: () -> Unit,
    val openPalette: () -> Unit,
    val showActivity: () -> Unit,
)

/**
 * The frame every workspace screen sits in: which repository and branch this is, how it stands against
 * its upstream, what operation is in progress, and the way to every other screen.
 */
@Composable
fun WorkspaceShell(
    workspace: Workspace,
    sync: SyncControls,
    actions: ShellActions,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val loaded by workspace.status.collectAsState()
    val operation by workspace.operation.collectAsState()
    val status = loaded.valueOrNull
    Column(modifier.fillMaxSize().background(keelColors.background)) {
        TitleBar(workspace, status, operation, sync, actions)
        Rule()
        (loaded as? Loadable.Failed)?.let { failed ->
            Banner(Severity.Error, failed.error.title, Modifier.padding(Dimens.SpaceSm), failed.error.advice) {
                SecondaryButton("Retry", { workspace.refreshAsync() })
            }
        }
        OperationBanner(workspace, status, operation)
        Row(Modifier.weight(1f)) {
            Sidebar(workspace, status)
            Box(Modifier.width(Dimens.Border).fillMaxHeight().background(keelColors.border))
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    }
}

@Composable
private fun Rule() {
    Box(Modifier.fillMaxWidth().height(Dimens.Border).background(keelColors.border))
}

@Composable
private fun TitleBar(
    workspace: Workspace,
    status: RepoStatus?,
    operation: OperationState?,
    sync: SyncControls,
    actions: ShellActions,
) {
    val name = workspace.repository.name
    Toolbar(Modifier.background(keelColors.surface)) {
        Text(
            name,
            Modifier.semantics {
                heading()
                contentDescription = "Repository $name"
            },
            style = MaterialTheme.typography.titleMedium,
        )
        val branch = status?.let { ChromeText.branch(it.branch) } ?: "Loading"
        SecondaryButton(
            branch,
            actions.switchBranch,
            Modifier.semantics { contentDescription = "Current branch: $branch. Switch branch" },
            shortcut = KeyAction.BranchSwitcher.shortcut,
        )
        if (operation != null) Badge(ChromeText.operationTitle(operation), tone = keelColors.warning)
        Box(Modifier.weight(1f))
        SyncIndicator(workspace, status, sync)
        LinkButton("Repositories", actions.openPicker)
        LinkButton("Commands", actions.openPalette)
        LinkButton(ACTIVITY_TITLE, actions.showActivity)
    }
}

@Composable
private fun SyncIndicator(
    workspace: Workspace,
    status: RepoStatus?,
    sync: SyncControls,
) {
    val busy by workspace.busy.collectAsState()
    val idle = busy == null
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        if (!idle) Spinner()
        Column {
            Text(
                busy ?: status?.let { ChromeText.sync(it.branch) }.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
            Muted(ChromeText.fetched(sync.lastFetched), maxLines = 1)
        }
        SecondaryButton("Fetch", sync.fetch, enabled = idle, shortcut = KeyAction.Fetch.shortcut)
        SecondaryButton("Pull", sync.pull, enabled = idle, shortcut = KeyAction.Pull.shortcut)
        SecondaryButton("Push", sync.push, enabled = idle, shortcut = KeyAction.Push.shortcut)
    }
}

/**
 * Stays up on every screen until the operation is finished or aborted, and also when conflicts are left
 * without an operation (after applying a stash), since those block committing just the same.
 */
@Composable
private fun OperationBanner(
    workspace: Workspace,
    status: RepoStatus?,
    operation: OperationState?,
) {
    val conflicts = status?.let { ChromeText.conflicts(it) }
    val title = operation?.let { ChromeText.operationTitle(it) } ?: ChromeText.UNRESOLVED.takeIf { conflicts != null }
    if (title == null) return
    val message = operation?.let { ChromeText.operationMessage(it, status) } ?: conflicts.orEmpty()
    Banner(Severity.Warning, title, Modifier.padding(Dimens.SpaceSm), message) {
        PrimaryButton(
            OPEN_RESOLVER,
            { workspace.navigate(Destination.Operation(operation?.kind ?: OperationKind.Merge)) },
        )
    }
}

@Composable
private fun Sidebar(
    workspace: Workspace,
    status: RepoStatus?,
) {
    val destination by workspace.destination.collectAsState()
    Column(
        Modifier
            .width(
                Dimens.SidebarWidth,
            ).fillMaxHeight()
            .background(keelColors.sidebar)
            .padding(vertical = Dimens.SpaceSm),
    ) {
        Section.entries.forEach { section ->
            val changes = status?.changes?.size?.takeIf { section == Section.Changes && it > 0 }
            val shortcut = section.action?.shortcut
            val description =
                listOfNotNull(
                    section.label,
                    changes?.let { "$it changed files" },
                    shortcut?.spoken(),
                ).joinToString(", ")
            ListRow(destination.section == section, description, { workspace.navigate(Destination.of(section)) }) {
                Text(section.label, Modifier.weight(1f), maxLines = 1)
                if (changes != null) Badge(changes.toString())
                if (shortcut != null) Muted(shortcut.label(), maxLines = 1)
            }
        }
    }
}
