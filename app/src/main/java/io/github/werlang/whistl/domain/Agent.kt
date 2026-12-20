package io.github.werlang.whistl.domain

/**
 * An agent: a terminal on a core, started in a space's folder (SPEC §1).
 *
 * Membership is the terminal label `whistl.space=<space id>`. Agents started elsewhere have no such
 * label and are matched by folder later (phase 3).
 *
 * @property terminal the terminal this agent runs in.
 */
data class Agent(val terminal: Terminal) {
    /**
     * The space this agent belongs to, from its space label; `null` when it carries none.
     *
     * Two labels mean the same thing: this app writes [SPACE_LABEL], and the Herdr desktop app writes [HERDR_SPACE_LABEL]
     * for the terminals it starts itself. A terminal of either kind belongs to a space, and one started on the desktop has
     * to be visible here too (0.7.1).
     */
    val spaceId: String?
        get() = terminal.labels[SPACE_LABEL] ?: terminal.labels[HERDR_SPACE_LABEL]

    /** Whether the terminal carries a non-empty `herdr.pinned` label, the shared pin written by the desktop and Whistl. */
    val isPinned: Boolean
        get() = !terminal.labels[HERDR_PINNED_LABEL].isNullOrEmpty()

    /**
     * The name to show with no desktop document in hand: the `whistl.name` label, else the `where` text, else the core
     * names (SPEC §1). The screens with the machine's desktop read call [terminalDisplayName] with the resolved tab name,
     * whose non-blank tab name wins first; a Rename writes that desktop tab when the terminal belongs to one and falls
     * back to the `whistl.name` label when it does not (SPEC §2.4).
     */
    val displayName: String
        get() = terminalDisplayName(terminal)

    companion object {
        /** The hc label that ties a terminal to a space. */
        const val SPACE_LABEL: String = "whistl.space"

        /** The space label the Herdr desktop app writes on the terminals it starts; a terminal of either kind is claimed. */
        const val HERDR_SPACE_LABEL: String = "herdr.space"

        /**
         * The tab label the Herdr desktop app writes on the terminals it starts in a tab. The desktop's document maps the tab
         * id to the space that owns it, so a terminal whose `herdr.space` is unknown can still resolve to its space by tab.
         */
        const val HERDR_TAB_LABEL: String = "herdr.tab"

        /**
         * The label that carries the Herdr desktop's `space / tab` text on paths that put it under `labels` (`hc` 0.1.19).
         * The same text may also arrive as the terminal's top-level `where`.
         */
        const val HERDR_WHERE_LABEL: String = "where"

        /** The hc label that carries a name the user chose when the terminal is in no Herdr desktop tab (SPEC §2.4). */
        const val NAME_LABEL: String = "whistl.name"

        /** The shared terminal pin label: any non-empty value means pinned; the desktop's `terminal.pin` writes it too. */
        const val HERDR_PINNED_LABEL: String = "herdr.pinned"
    }
}

/**
 * The name every surface shows for a terminal (SPEC §1, §2): the non-blank name of the Herdr desktop tab the terminal
 * resolves to, the Whistl rename label (`whistl.name`), its `where` text, the core's explicit name, the core's agent
 * identity, the program's file name, then the address.
 *
 * The tab is resolved by the terminal's own pane block in a tab's `root`, else by `herdr.tab` for a top-level terminal,
 * and its name is matched by exact id, never by splitting its name, so a tab named `Fix / Deploy` keeps its whole name.
 * `where` is `space / tab`; with the space's name in hand the exact prefix is removed, which also preserves ` / ` inside
 * the tab. Without that context the last ` / ` segment is used, which is documented in SPEC §1. The dynamic `title` is
 * deliberately not used: it is the program's running title, not the terminal's name.
 *
 * @param terminal the terminal to name.
 * @param tabName the non-blank name of the desktop tab the terminal resolves to, or `null` when it is in no tab or the
 *   tab has no non-blank name.
 * @param spaceName the name of the space the terminal matched, for removing the exact prefix of `where`.
 * @return the name to show.
 */
fun terminalDisplayName(
    terminal: Terminal,
    tabName: String? = null,
    spaceName: String? = null,
): String = tabName?.trim()?.takeIf { it.isNotEmpty() }
    ?: terminal.labels[Agent.NAME_LABEL]?.trim()?.takeIf { it.isNotEmpty() }
    ?: whereName(terminal.where, spaceName)
    ?: whereName(terminal.labels[Agent.HERDR_WHERE_LABEL], spaceName)
    ?: terminal.name?.trim()?.takeIf { it.isNotEmpty() }
    ?: terminal.agentApp?.trim()?.takeIf { it.isNotEmpty() }
    ?: terminal.argv.firstOrNull()?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
    ?: terminal.address

/**
 * The terminal's name out of the desktop's `where` text.
 *
 * @param where the `space / tab` text, or `null`.
 * @param spaceName the matched space's name, or `null` when there is no context.
 * @return the tab name, or `null` when [where] is blank.
 */
private fun whereName(where: String?, spaceName: String?): String? {
    val text = where?.trimStart()?.takeIf { it.isNotBlank() } ?: return null
    val space = spaceName?.trim()?.takeIf { it.isNotEmpty() }
    if (space != null && text.startsWith("$space / ")) {
        return text.removePrefix("$space / ").trim().takeIf { it.isNotEmpty() }
    }
    val separator = text.lastIndexOf(" / ")
    if (separator < 0) return text.trim().takeIf { it.isNotEmpty() }
    // Without the matched space's exact name there is no way to tell a " / " inside the tab from the separator. The last
    // segment is the documented fallback; the exact tab id above is what avoids the ambiguity when the document has it.
    return text.substring(separator + 3).trim().takeIf { it.isNotEmpty() }
}
