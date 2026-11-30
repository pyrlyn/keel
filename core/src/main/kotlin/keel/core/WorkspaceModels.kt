package keel.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The panel floating over a workspace window. One at a time: each of them owns the keyboard. */
enum class Overlay {
    Palette,
    BranchSwitcher,
}

/**
 * Everything one workspace window shows: the model of every screen, the commands they offer together,
 * and the window's own state (which panel floats over it, whether the activity list is open).
 *
 * [picker] is the application's one picker, because opening another repository leads to its window.
 */
class WorkspaceModels(
    val app: AppModel,
    val workspace: Workspace,
    val picker: PickerModel,
) {
    val sync = SyncModel(workspace)
    val changes = ChangesModel(workspace, onPull = { sync.pull() })
    val stash = StashModel(workspace)
    val tags = TagsModel(workspace)
    val history = HistoryModel(workspace, tags)
    val blame = BlameModel(workspace)
    val branches = BranchesModel(workspace)
    val operation = OperationModel(workspace)
    val settings = SettingsModel(app, workspace)

    private val session get() = app.context.session
    private val overlayFlow = MutableStateFlow<Overlay?>(null)
    private val activityFlow = MutableStateFlow(false)
    val overlay: StateFlow<Overlay?> = overlayFlow.asStateFlow()
    val activityOpen: StateFlow<Boolean> = activityFlow.asStateFlow()

    val palette =
        PaletteModel(
            commands = ::commands,
            recent = { session.current.recentCommands },
            onRun = ::remember,
        )

    /** The palette narrowed to branches, which it lists before anything is typed. */
    val switcher =
        PaletteModel(
            commands = { branchCommands(branches).filter { it.category == CommandCategory.Branches } },
            listed = setOf(CommandCategory.Branches),
        )

    fun paletteOf(overlay: Overlay): PaletteModel =
        when (overlay) {
            Overlay.Palette -> palette
            Overlay.BranchSwitcher -> switcher
        }

    /** Every command of this window, asked afresh each time so the list follows the repository. */
    fun commands(): List<Command> =
        windowCommands() +
            changesCommands(changes) +
            syncCommands(sync) +
            branchCommands(branches) +
            operationCommands(operation) +
            stashCommands(stash) +
            historyCommands(history) +
            tagsCommands(tags) +
            pickerCommands(picker)

    /**
     * Opens [overlay]. The branch list is read again first: it is otherwise only current while the
     * Branches screen is open, and both panels list branches.
     */
    fun open(overlay: Overlay): Job {
        val model = paletteOf(overlay)
        model.reset()
        overlayFlow.value = overlay
        return workspace.scope.launch {
            branches.load().join()
            // Ranked again with what was typed meanwhile, rather than reset under the user's hands.
            if (overlayFlow.value == overlay) model.setQuery(model.query.value)
        }
    }

    fun closeOverlay() {
        overlayFlow.value = null
    }

    fun toggleActivity() {
        activityFlow.update { !it }
    }

    fun closeActivity() {
        activityFlow.value = false
    }

    /** Escape: closes the activity list when it is open, otherwise dismisses the newest notification. */
    fun dismiss(): Boolean {
        if (activityFlow.value) {
            activityFlow.value = false
            return true
        }
        return workspace.notifier.dismissTop()
    }

    /**
     * Runs the command bound to a shortcut that works on every screen. A command that cannot run now
     * says why, since a key press that does nothing looks like a broken shortcut.
     */
    fun run(action: KeyAction): Boolean =
        when (action) {
            KeyAction.CommandPalette -> {
                open(Overlay.Palette)
                true
            }

            KeyAction.Dismiss -> {
                dismiss()
            }

            else -> {
                commands().firstOrNull { it.action == action }?.let(::invoke) != null
            }
        }

    /** Hands the models what a destination names; the other screens load themselves when shown. */
    fun show(destination: Destination) {
        when (destination) {
            is Destination.History -> {
                if (destination.commit != null || destination.path != null) {
                    history.show(destination.commit, destination.path)
                }
            }

            is Destination.Blame -> {
                blame.show(destination.path, destination.revision)
            }

            is Destination.Operation -> {
                operation.setup(destination.kind, destination.ref)
            }

            else -> {}
        }
    }

    private fun invoke(command: Command) {
        val availability = command.availability()
        if (availability.enabled) {
            command.run()
        } else {
            workspace.notifier.info("${command.title} is not available", availability.reason.orEmpty())
        }
    }

    private fun remember(id: String) {
        session.update { saved ->
            val recent = (listOf(id) + saved.recentCommands).distinct().take(PaletteModel.MAX_RECENT_COMMANDS)
            saved.copy(recentCommands = recent)
        }
    }

    private fun windowCommands(): List<Command> {
        val sections =
            Section.entries.map { section ->
                Command(
                    id = "show.${section.name.lowercase()}",
                    title = section.action?.title ?: "Show ${section.label}",
                    action = section.action,
                ) { workspace.navigate(Destination.of(section)) }
            }
        return sections +
            listOf(
                Command("view.refresh", KeyAction.Refresh.title, action = KeyAction.Refresh) {
                    workspace.refreshAsync()
                },
                Command("view.switchBranch", KeyAction.BranchSwitcher.title, action = KeyAction.BranchSwitcher) {
                    open(Overlay.BranchSwitcher)
                },
                Command("view.activity", KeyAction.ActivityHistory.title, action = KeyAction.ActivityHistory) {
                    toggleActivity()
                },
            )
    }
}
