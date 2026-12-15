package io.github.werlang.whistl.domain

/**
 * The program hc reports in the foreground of a terminal (`foreground` on the wire; observed in terminal.list, the events
 * snapshot and the `foreground` event). It names the processes the app can follow, such as the Claude Code, Codex and
 * OpenCode CLIs.
 *
 * The metadata is optional and may be partial: an event that carries only one field leaves the others as they were (see
 * `AgentEventReducer`). A process that exits without a replacement leaves the whole object absent.
 *
 * @property pid the foreground process id on the machine, when reported.
 * @property name the foreground program's name, for example `claude` or `bash`.
 * @property argv the foreground program and its arguments, as hc reports them.
 * @property cwd the foreground program's working directory, when reported.
 */
data class Foreground(
    val pid: Long? = null,
    val name: String? = null,
    val argv: List<String> = emptyList(),
    val cwd: String? = null,
)

/**
 * A terminal (a process hc runs) as the app uses it. Built from hc's `Terminal` object (SPEC §5).
 *
 * Fields the app does not need are left out. Membership of a space is the label
 * `whistl.space=<space id>` (see [Agent.spaceId]).
 *
 * @property address hc's terminal id (`address` on the wire), for example `t15s`.
 * @property name the name given at run time, if any.
 * @property argv the program and its arguments, as passed to `terminal.run`.
 * @property cwd working directory on the core.
 * @property labels hc labels, including `whistl.space`.
 * @property state live or finished; `null` when hc sends a state this client does not know.
 * @property status agent status; `null` for a plain program or an unknown status.
 * @property turn hc's turn counter.
 * @property exitCode exit code once finished, else `null`.
 * @property createdMs creation time in epoch milliseconds, as hc reports it.
 * @property finishedMs finish time in epoch milliseconds, or `null` while live.
 * @property title terminal title, if any.
 * @property pid process id on the core, if reported.
 * @property signal terminating signal number, if the process was killed.
 * @property reason why it finished (for example `exited`), if reported.
 * @property keep whether hc keeps the terminal after it finishes.
 * @property where the top-level `where` an `hc ls` path may compose (`space / tab`), or `null` when absent. The RPC's
 *   `terminal.list` carries the same text as the label `where`, so the name rule reads both.
 * @property agentApp the core's `status.app` identifier (`claude-code`, `codex`, …), or `null` for a plain program. It is the
 *   last identity before argv and address when the core sends no name at all.
 * @property foreground the foreground process, when hc reports one. The chat adapters use it to find the running
 *   conversation: Claude Code the PID, Codex the PID/cwd/argv descriptor hint, and OpenCode the cwd while the dynamic
 *   title names the session; a partial event may leave fields `null`.
 * @property parent the address of the terminal that spawned this one (a sub-agent), or `null` for a top-level terminal.
 */
data class Terminal(
    val address: String,
    val name: String?,
    val argv: List<String>,
    val cwd: String?,
    val labels: Map<String, String>,
    val state: TerminalState?,
    val status: AgentStatus?,
    val turn: Long,
    val exitCode: Int?,
    val createdMs: Long?,
    val finishedMs: Long?,
    val title: String?,
    val pid: Long?,
    val signal: Int?,
    val reason: String?,
    val keep: Boolean,
    val where: String? = null,
    val agentApp: String? = null,
    val foreground: Foreground? = null,
    val parent: String? = null,
)
