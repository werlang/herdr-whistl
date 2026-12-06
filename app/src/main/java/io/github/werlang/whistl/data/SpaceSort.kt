package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.AgentStatus
import java.text.Collator
import java.util.Locale

/** The Spaces menu order and the stable IDs stored on this device. */
enum class SpaceSortMode(val id: String) {
    Manual("manual"),
    Name("name"),
    Priority("priority"),
    Dirty("dirty"),
    Unpushed("unpushed"),
    Activity("activity"),
    ;

    /** Only these modes need a Git snapshot. */
    val usesGit: Boolean get() = this == Dirty || this == Unpushed
}

/** Device preferences for the Spaces list. Manual order already has its own pinned section. */
data class SpaceSort(val mode: SpaceSortMode = SpaceSortMode.Manual, val pinnedFirst: Boolean = false)

/**
 * Orders one machine's flat list for display. The input is the repository's manual order. The stable sort preserves
 * that order for every tie, including when two names differ only by case.
 */
internal fun orderSpaces(
    manual: List<SpaceRecord>,
    sort: SpaceSort,
    locale: Locale,
    agents: Map<String?, List<MachineAgent>>,
    git: Map<SpaceGitFolder, SpaceGitCounts>,
): List<SpaceRecord> {
    val comparator = when (sort.mode) {
        SpaceSortMode.Manual -> return manual
        SpaceSortMode.Name -> {
            val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
            Comparator<SpaceRecord> { left, right -> collator.compare(left.name, right.name) }
        }
        SpaceSortMode.Priority -> {
            val ranks = agents.mapValues { (_, list) -> list.maxOfOrNull(::spacePriority) ?: 0 }
            compareByDescending { ranks[it.id] ?: 0 }
        }
        SpaceSortMode.Dirty -> compareByDescending { git[it.gitFolder()]?.changes ?: 0L }
        SpaceSortMode.Unpushed -> compareByDescending { git[it.gitFolder()]?.ahead ?: 0L }
        SpaceSortMode.Activity -> {
            val activity = agents.mapValues { (_, list) -> list.maxOfOrNull { it.updatedMs } }
            compareByDescending { activity[it.id] }
        }
    }
    val ordering = if (sort.pinnedFirst) compareBy<SpaceRecord> { !it.pinned }.then(comparator) else comparator
    return manual.sortedWith(ordering)
}

/** Uses the Spaces priority ranks, which differ from the Agents list's attention and status ranks. */
private fun spacePriority(agent: MachineAgent): Int = when {
    agent.agent.terminal.isWaitingForUser() -> 3
    agent.agent.terminal.status == AgentStatus.Idle -> 2
    agent.agent.terminal.status == AgentStatus.Done -> 1
    else -> 0
}
