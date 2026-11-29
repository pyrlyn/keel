package keel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import keel.core.Workspace

/**
 * Runs [load] when a screen appears and again each time the repository is seen to change, so no screen
 * goes on showing what was true before the last operation.
 */
@Composable
fun ReloadOnChange(
    workspace: Workspace,
    load: () -> Unit,
) {
    val generation by workspace.generation.collectAsState()
    LaunchedEffect(workspace, generation) { load() }
}
