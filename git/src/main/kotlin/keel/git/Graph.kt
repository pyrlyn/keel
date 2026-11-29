package keel.git

/**
 * How one commit row is drawn in the graph column.
 *
 * A lane is a vertical track. Each row says where the commit's node sits and which tracks enter from the
 * row above and leave towards the row below, so rows can be drawn one at a time in a virtualized list.
 */
data class GraphRow(
    val lane: Int,
    /** Lanes that run straight through this row without touching the node. */
    val passing: List<Int>,
    /** Lanes arriving from above that end at this node. */
    val incoming: List<Int>,
    /** Lanes leaving this node downwards, one per parent. */
    val outgoing: List<Int>,
    val laneCount: Int,
)

/** Assigns lanes to commits given in topological order (children before parents). */
object GraphLayout {
    fun compute(commits: List<Commit>): List<GraphRow> {
        // lanes[i] is the hash the lane is waiting for, or null when the lane is free.
        val lanes = mutableListOf<String?>()
        return commits.map { commit -> place(commit, lanes) }
    }

    private fun place(
        commit: Commit,
        lanes: MutableList<String?>,
    ): GraphRow {
        val waiting = lanes.indices.filter { lanes[it] == commit.hash }
        val lane = waiting.firstOrNull() ?: firstFree(lanes)
        val passing = lanes.indices.filter { lanes[it] != null && lanes[it] != commit.hash }
        // Every child that was waiting for this commit converges on its node; their lanes are free again.
        waiting.forEach { lanes[it] = null }
        set(lanes, lane, null)

        val outgoing = mutableListOf<Int>()
        commit.parents.forEachIndexed { index, parent ->
            val existing = lanes.indexOf(parent)
            val target =
                when {
                    // The first parent continues in the commit's own lane, which keeps a branch straight. It only
                    // joins a lane further left: joining one to the right would bend the trunk towards a side branch.
                    index == 0 -> if (existing in 0 until lane) existing else lane

                    existing >= 0 -> existing

                    else -> firstFree(lanes)
                }
            set(lanes, target, parent)
            outgoing += target
        }
        while (lanes.isNotEmpty() && lanes.last() == null) lanes.removeLast()
        val used = (passing + waiting + outgoing + lane).max() + 1
        return GraphRow(lane, passing, waiting, outgoing.distinct(), used)
    }

    private fun firstFree(lanes: MutableList<String?>): Int {
        val free = lanes.indexOf(null)
        return if (free >= 0) free else lanes.size
    }

    private fun set(
        lanes: MutableList<String?>,
        index: Int,
        value: String?,
    ) {
        while (lanes.size <= index) lanes += null
        lanes[index] = value
    }
}
