package keel.core

import keel.git.Branch
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.OperationKind
import keel.git.PushOptions
import keel.git.Remote
import keel.git.Repository
import keel.git.StashRequest
import keel.git.branchNameError
import keel.git.branches
import keel.git.checkout
import keel.git.checkoutTracking
import keel.git.createBranch
import keel.git.deleteBranch
import keel.git.deleteRemoteBranch
import keel.git.mergedBranches
import keel.git.push
import keel.git.remotes
import keel.git.renameBranch
import keel.git.setUpstream
import keel.git.stashPop
import keel.git.stashPush
import keel.git.stashes
import keel.git.unsetUpstream
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/** The filters above the branch list. They combine: each one narrows the list further. */
enum class BranchFilter(
    val label: String,
) {
    LocalOnly("Local only"),
    Stale("Stale"),
    Merged("Already merged"),
}

/** The branch list the way the screen groups it, after search and filters. */
data class BranchGroups(
    val current: Branch? = null,
    val local: List<Branch> = emptyList(),
    val remote: List<Branch> = emptyList(),
) {
    /** In the order the rows appear on screen. */
    val all: List<Branch> get() = listOfNotNull(current) + local + remote
}

/** The dialogs of the Branches screen. One is open at a time. */
sealed interface BranchesDialog {
    data class Create(
        val startPoint: String = "",
    ) : BranchesDialog

    data class Rename(
        val branch: Branch,
    ) : BranchesDialog

    /** [merged] is false when deleting would leave commits on no branch; the dialog then says so. */
    data class Delete(
        val branch: Branch,
        val merged: Boolean,
    ) : BranchesDialog

    data class DeleteRemote(
        val branch: Branch,
    ) : BranchesDialog

    /** A remote branch is checked out as a new local branch that tracks it. */
    data class CheckoutRemote(
        val branch: Branch,
    ) : BranchesDialog

    /** Git refused to switch because uncommitted changes would be overwritten. */
    data class DirtyCheckout(
        val branch: Branch,
    ) : BranchesDialog

    data class SetUpstream(
        val branch: Branch,
        val candidates: List<Branch>,
    ) : BranchesDialog

    data class Publish(
        val branch: Branch,
        val remotes: List<Remote>,
    ) : BranchesDialog
}

/** Local and remote-tracking branches, and everything the Branches screen can do with them. */
class BranchesModel(
    val workspace: Workspace,
    private val now: () -> Instant = Instant::now,
) {
    private val repository get() = workspace.repository
    private val branchesFlow = MutableStateFlow<Loadable<List<Branch>>>(Loadable.Loading)
    private val errorFlow = MutableStateFlow<UserError?>(null)
    private val mergedFlow = MutableStateFlow<Set<String>>(emptySet())
    private val remotesFlow = MutableStateFlow<List<Remote>>(emptyList())
    private val queryFlow = MutableStateFlow("")
    private val filtersFlow = MutableStateFlow<Set<BranchFilter>>(emptySet())
    private val groupsFlow = MutableStateFlow(BranchGroups())
    private val selectedRef = MutableStateFlow<String?>(null)
    private val selectedFlow = MutableStateFlow<Branch?>(null)
    private val dialogFlow = MutableStateFlow<BranchesDialog?>(null)

    val branches: StateFlow<Loadable<List<Branch>>> = branchesFlow.asStateFlow()

    /** A failed refresh while a list is already on screen: the list stays and this is shown above it. */
    val refreshError: StateFlow<UserError?> = errorFlow.asStateFlow()
    val query: StateFlow<String> = queryFlow.asStateFlow()
    val filters: StateFlow<Set<BranchFilter>> = filtersFlow.asStateFlow()
    val groups: StateFlow<BranchGroups> = groupsFlow.asStateFlow()
    val selected: StateFlow<Branch?> = selectedFlow.asStateFlow()
    val dialog: StateFlow<BranchesDialog?> = dialogFlow.asStateFlow()

    fun load(): Job = workspace.scope.launch { reload() }

    private suspend fun reload() {
        when (val loaded = loadable { repository.branches() }) {
            is Loadable.Ready -> {
                // A repository with no commits has no HEAD to compare with, so nothing counts as merged yet.
                mergedFlow.value = orElse(emptySet()) { repository.mergedBranches() }
                remotesFlow.value = orElse(emptyList()) { repository.remotes() }
                errorFlow.value = null
                branchesFlow.value = loaded
            }

            is Loadable.Failed -> {
                if (branchesFlow.value is Loadable.Ready) {
                    errorFlow.value = loaded.error
                } else {
                    branchesFlow.value = loaded
                }
            }

            Loadable.Loading -> {}
        }
        regroup()
    }

    fun setQuery(text: String) {
        queryFlow.value = text
        regroup()
    }

    fun toggleFilter(filter: BranchFilter) {
        filtersFlow.update { if (filter in it) it - filter else it + filter }
        regroup()
    }

    fun select(branch: Branch?) {
        selectedRef.value = branch?.fullRef
        regroup()
    }

    fun isMerged(branch: Branch): Boolean = !branch.remote && branch.name in mergedFlow.value

    fun isStale(branch: Branch): Boolean {
        val date = branch.lastCommitDate ?: return false
        return Duration.between(date.toInstant(), now()) > STALE_AFTER
    }

    private fun regroup() {
        val all = branchesFlow.value.valueOrNull.orEmpty()
        val visible = all.filter(::matches)
        groupsFlow.value =
            BranchGroups(
                current = visible.firstOrNull { it.current },
                local = visible.filter { !it.remote && !it.current },
                remote = visible.filter { it.remote },
            )
        val wanted = selectedRef.value
        selectedFlow.value = all.firstOrNull { it.fullRef == wanted } ?: all.firstOrNull { it.current }
    }

    private fun matches(branch: Branch): Boolean {
        val filters = filtersFlow.value
        return branch.name.contains(queryFlow.value.trim(), ignoreCase = true) &&
            (BranchFilter.LocalOnly !in filters || !branch.remote) &&
            (BranchFilter.Stale !in filters || isStale(branch)) &&
            // The current branch is trivially merged into itself; the filter is for clean-up candidates.
            (BranchFilter.Merged !in filters || (isMerged(branch) && !branch.current))
    }

    fun dismiss() {
        dialogFlow.value = null
    }

    fun askCreate(startPoint: String = "") {
        dialogFlow.value = BranchesDialog.Create(startPoint)
    }

    fun askRename(branch: Branch) {
        if (!branch.remote) dialogFlow.value = BranchesDialog.Rename(branch)
    }

    /** Starts the delete flow. Nothing is deleted until the dialog is confirmed. */
    fun askDelete(branch: Branch) {
        val blocked = otherBranchAvailability(branch)
        when {
            !blocked.enabled -> workspace.notifier.warning("Cannot delete ${branch.name}", blocked.reason.orEmpty())
            branch.remote -> dialogFlow.value = BranchesDialog.DeleteRemote(branch)
            else -> dialogFlow.value = BranchesDialog.Delete(branch, merged = isMerged(branch))
        }
    }

    fun askSetUpstream(branch: Branch) {
        if (branch.remote) return
        val candidates =
            branchesFlow.value.valueOrNull
                .orEmpty()
                .filter { it.remote }
        dialogFlow.value = BranchesDialog.SetUpstream(branch, candidates)
    }

    fun askPublish(branch: Branch) {
        val remotes = remotesFlow.value
        if (branch.remote) return
        if (remotes.isEmpty()) {
            val open = NoticeAction(OPEN_REMOTES) { workspace.navigate(Destination.Remotes) }
            workspace.notifier.warning("No remote to publish ${branch.name} to", NO_REMOTE, listOf(open))
        } else {
            dialogFlow.value = BranchesDialog.Publish(branch, remotes)
        }
    }

    /** Deleting, merging and rebasing all need a branch other than the one that is checked out. */
    fun otherBranchAvailability(branch: Branch): Availability = Availability.unless(branch.current, IS_CURRENT)

    /**
     * Switches to [branch]. A remote branch cannot be checked out itself, so it opens the dialog that
     * creates a local branch tracking it. When uncommitted changes block the switch, the dialog with the
     * ways out opens instead of an error.
     */
    fun checkout(branch: Branch): Job {
        if (branch.remote) {
            dialogFlow.value = BranchesDialog.CheckoutRemote(branch)
            return finished()
        }
        return workspace.perform(Task("Switch to ${branch.name}")) {
            try {
                repository.checkout(branch.name)
                workspace.notifier.success("Switched to ${branch.name}")
            } catch (e: GitException) {
                if (e.kind != GitErrorKind.DirtyTree) throw e
                dialogFlow.value = BranchesDialog.DirtyCheckout(branch)
            }
        }
    }

    fun checkoutTracking(
        branch: Branch,
        localName: String,
    ): Job {
        dismiss()
        val task = Task("Check out ${branch.name}", success = "Switched to $localName, tracking ${branch.name}")
        return workspace.perform(task) { repository.checkoutTracking(branch.name, localName) }
    }

    /**
     * Switches with the uncommitted changes out of the way. They go into a stash first; with [bring] they
     * are re-applied on [branch], otherwise the stash stays in the list. A change that collides with the
     * other branch stops as a conflict, with the stash kept so nothing is lost.
     */
    fun checkoutWithStash(
        branch: Branch,
        bring: Boolean,
    ): Job {
        dismiss()
        val outcome = if (bring) " with your changes" else "; your changes are stashed"
        val success = "Switched to ${branch.name}$outcome"
        return workspace.perform(Task("Switch to ${branch.name}", success, retry = false)) {
            repository.stashPush(StashRequest("Before switching to ${branch.name}", includeUntracked = true))
            try {
                repository.checkout(branch.name)
            } catch (e: GitException) {
                // The switch did not happen, so the changes go back where they were.
                repository.popLatestStash()
                throw e
            }
            if (bring) repository.popLatestStash()
        }
    }

    /** The problem with [name] as a new branch name, or null. Git itself judges what is legal. */
    suspend fun nameError(name: String): String? {
        val taken =
            branchesFlow.value.valueOrNull
                .orEmpty()
                .any { !it.remote && it.name == name.trim() }
        if (taken) return "A branch named \"${name.trim()}\" already exists."
        return try {
            repository.branchNameError(name.trim())
        } catch (e: GitException) {
            e.toUserError().title
        }
    }

    /** The problem with [rev] as a start point, or null. Blank means HEAD. */
    suspend fun startPointError(rev: String): String? =
        try {
            if (rev.isBlank() || repository.commitExists(rev.trim())) null else "No commit found for \"${rev.trim()}\"."
        } catch (e: GitException) {
            e.toUserError().title
        }

    fun create(
        name: String,
        startPoint: String = "",
        checkout: Boolean = true,
    ): Job {
        dismiss()
        val task = Task("Create branch ${name.trim()}", success = "Created branch ${name.trim()}")
        return workspace.perform(task) {
            repository.createBranch(name.trim(), startPoint.trim().ifEmpty { null }, checkout)
        }
    }

    /**
     * Renames a local branch. With [updateUpstream] the new name is also pushed to the remote of the old
     * upstream and tracked; the old remote branch is left for the user to delete.
     */
    fun rename(
        branch: Branch,
        newName: String,
        updateUpstream: Boolean = false,
    ): Job {
        dismiss()
        val name = newName.trim()
        val remote = branch.upstream?.substringBefore('/')?.takeIf { updateUpstream }
        val task = Task("Rename ${branch.name}", success = "Renamed ${branch.name} to $name", progress = remote != null)
        return workspace.perform(task) { report ->
            // A retry after the push failed must not rename again.
            if (repository.resolve("refs/heads/$name") == null) repository.renameBranch(branch.name, name)
            if (remote != null) repository.push(PushOptions(remote, name, setUpstream = true), report)
        }
    }

    /** Deletes a local branch. [force] is for a branch that is not merged, after the stronger confirmation. */
    fun delete(
        branch: Branch,
        force: Boolean = false,
    ): Job {
        dismiss()
        val task = Task("Delete ${branch.name}", success = "Deleted branch ${branch.name}")
        return workspace.perform(task) { repository.deleteBranch(branch.name, force) }
    }

    fun deleteRemote(branch: Branch): Job {
        dismiss()
        val remote = branch.remoteName ?: return finished()
        val task = Task("Delete ${branch.name}", success = "Deleted ${branch.shortName} on $remote", progress = true)
        return workspace.perform(task) { repository.deleteRemoteBranch(remote, branch.shortName) }
    }

    /** Makes [branch] track [upstream]; null stops it tracking anything. */
    fun setUpstream(
        branch: Branch,
        upstream: String?,
    ): Job {
        dismiss()
        val tracks = if (upstream == null) "no longer tracks a remote branch" else "now tracks $upstream"
        return workspace.perform(Task("Set upstream of ${branch.name}", "${branch.name} $tracks")) {
            if (upstream == null) {
                repository.unsetUpstream(branch.name)
            } else {
                repository.setUpstream(branch.name, upstream)
            }
        }
    }

    /** Pushes [branch] to [remote] and tracks it, through the same code path as Push on the Remotes screen. */
    fun publish(
        branch: Branch,
        remote: String,
    ): Job {
        dismiss()
        return workspace.scope.launch { workspace.publish(branch.name, remote) }
    }

    /** Opens the merge or rebase setup with [branch] as the other side. */
    fun combine(
        kind: OperationKind,
        branch: Branch,
    ) {
        if (!branch.current) workspace.navigate(Destination.Operation(kind, branch.name))
    }

    companion object {
        /** "Stale" is not defined by Git; Keel calls a branch stale when its last commit is this old. */
        const val STALE_AFTER_DAYS = 90L
        val STALE_AFTER: Duration = Duration.ofDays(STALE_AFTER_DAYS)
        const val OPEN_REMOTES = "Open Remotes"
        const val NO_REMOTE = "Add a remote on the Remotes screen first."
        const val IS_CURRENT = "This is the current branch. Switch to another branch first."
    }
}

private fun finished(): Job = Job().apply { complete() }

private suspend fun Repository.popLatestStash() {
    stashes().firstOrNull()?.let { stashPop(it) }
}

/** For data the list can do without: a failure here must not hide the branches themselves. */
private suspend fun <T> orElse(
    fallback: T,
    read: suspend () -> T,
): T =
    try {
        read()
    } catch (_: GitException) {
        fallback
    }

/**
 * The palette entries of the Branches feature: its actions, and one entry per branch for switching.
 * Built from the model's current list each time, so call it when the palette opens.
 */
fun branchCommands(model: BranchesModel): List<Command> {
    val all =
        model.branches.value.valueOrNull
            .orEmpty()
    val current = all.firstOrNull { it.current }
    val needsBranch = { Availability.unless(current == null, "No branch is checked out.") }
    val actions =
        listOf(
            Command("branches.create", "Create branch…", action = KeyAction.CreateBranch) { model.askCreate() },
            Command(
                "branches.rename",
                "Rename current branch…",
                context = { current?.name },
                availability = needsBranch,
            ) { current?.let(model::askRename) },
            Command(
                "branches.publish",
                "Publish current branch…",
                context = { current?.name },
                availability = needsBranch,
            ) { current?.let(model::askPublish) },
        )
    val switches =
        all.map { branch ->
            Command(
                id = "branches.switch.${branch.fullRef}",
                title = "Switch to ${branch.name}",
                category = CommandCategory.Branches,
                context = { branchContext(branch) },
                availability = { Availability.unless(branch.current, "This is the current branch.") },
            ) { model.checkout(branch) }
        }
    return actions + switches
}

private fun branchContext(branch: Branch): String =
    when {
        branch.current -> "Current branch"
        branch.remote -> "Remote branch"
        else -> listOfNotNull(branch.upstream, branch.divergence).joinToString(", ").ifEmpty { "Local branch" }
    }
