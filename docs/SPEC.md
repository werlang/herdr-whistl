# Herdr Whistl — product and technical spec

A minimalist Android app to coordinate coding agents running in
[Herdr](https://herdr.dev)'s herdr-core (`hc`) on your own machines. Community
app, not affiliated with Herdr. No server, no account, no telemetry: the phone
talks straight to each machine over SSH.

Interactive prototype (source of truth for layout and flows):
https://claude.ai/artifact/GErDLM34YhtZjk5vTV9j3a

## 1. Concepts

| Concept | What it is | Where it lives |
|---|---|---|
| **Machine** | A computer reachable over SSH that runs herdr-core. | App storage (connection settings, pinned host key, credentials encrypted). |
| **Space** | A named folder on one machine where agents work. Pure app abstraction. | The core's `herdr-app` document (the desktop's and Whistl's single source of truth), cached locally. The legacy `whistl` document is migrated once and never authoritative again. |
| **Agent** | A terminal on a machine's core, started in the space's folder. | The core. Membership is a terminal resolved to a doc space by its `herdr.space` / `whistl.space` label, its `herdr.tab`, its `cwd`, or its parent/ancestor chain (sub-agents). Pinning is the shared terminal label `herdr.pinned`. |

An agent belongs to the first of these matches on its machine: the
`whistl.space` label from this app, or `herdr.space` from Herdr desktop,
naming a space by id; the `herdr.tab` label naming a tab the desktop's
document maps to a space; a space whose folder equals the terminal's `cwd`,
the deepest folder winning when spaces nest. A sub-agent (a terminal whose
`parent` names another terminal on the same machine) that matches no space
directly inherits the space of its parent/ancestor. Otherwise the agent
shows under "No space" in the Agents tab; a terminal whose space was closed
also falls there.

**Names.** A space's identity is its `id`; its label is the `herdr-app`
document's `name`. A blank or missing name follows the desktop's naming rule:
the last path segment of a non-blank `folder` (`~/code/web-app` -> `web-app`),
falling back to the `id` only when both name and folder are blank. The folder
is an optional attribute: a space with `folder: ""` is still shown, with its
name, and keeps no invented folder line. A blank folder is not `/`: it never
matches a terminal by `cwd`, is never probed, and cannot start an agent until
it has a folder.

A terminal's desktop tab is resolved from the `herdr-app` document: the tab
whose `root` tree contains (recursively through `children`) a `block` whose
`content.terminal` equals the terminal's address; otherwise, only for a
terminal with no `parent` (a sub-agent never takes its parent's tab), the tab
whose id is the terminal's `herdr.tab` label when that tab exists in the
document; otherwise none. A terminal's name is the first available of: the
non-blank `name` of that desktop tab (so a name set or renamed on the desktop
shows here); the non-blank `whistl.name` label; the tab name in `labels.where`
(or the top-level `where` older `hc ls` output composes), with the matched
space's exact `name / ` prefix removed; when the space was renamed here, the
raw desktop name is used for that prefix, because the Herdr text does not
change with the Whistl name. An empty or non-string `where` is ignored so the
next source is read, and a blank tab after the separator is not a name; the
terminal's explicit core `name`; the core's `status.app` (kept when a later
status event carries only a string); the program's file name; the address.
The dynamic `title` is never used. With no space context, `where` falls back
to its last ` / ` segment, which is why the resolved tab is tried first. This
rule is the same on the Spaces card, Space detail, Agents list, Agent header
and finished-agent notification.

## 2. Screens (see prototype)

Bottom navigation, 4 destinations: **Machines, Spaces, Agents, Settings**.
The Agents destination shows a badge with the count of agents in `blocked`.
The brand name **Herdr Whistl** heads Machines only; the splash and Settings'
About panel name it too, while Spaces, Agents and Settings show their own title.
Each list's add button (FAB) is filled with the theme's accent (`primary`
container, `onPrimary` content); only Space detail's is extended, with the icon
and the label **New agent**.

1. **Machines** — cards: name, status pill (connected / connecting / offline /
   error), `user@host[:port]`, `N agents · hc <version>`, installed agents, and
   the limits line when the limits command answered: muted while there is room,
   amber (`blocked`) with 20 or fewer left, red (`danger`) at 0 — no longer the
   `working` blue. A host key to confirm is amber too (a decision the user has
   to make); a changed host key and every other error use the error colour.
   FAB/+ opens **Add machine**: host, user, port (default 22), display name
   (default: first host label), auth = SSH key (default) | password.
   SSH key mode shows this device's public key with a Copy button and the
   hint "add it to ~/.ssh/authorized_keys". Connect → first-connection
   host-key confirmation (algorithm + SHA256 fingerprint) → Trust and connect →
   detection of installed agents. Connect adds the machine **provisionally**:
   the record exists so the first connection can run (host key, login), and it
   becomes permanent the first time the machine reaches connected. Closing the
   sheet before that — Close, drag or back, or the sheet going away — discards
   the provisional record and its saved credentials. A failed attempt (login
   refused, unreachable, core missing, connection refused, unsupported protocol
   generation, internal failure) offers **Retry · Edit · Close**: Retry keeps the
   provisional record and tries again; Edit discards it and reopens the form
   with name, host, port, user and login method as typed, and the password field
   empty. A changed host key still offers only Remove machine or Close, and
   closing without a successful connection never trusts the presented key.
   The host-key sheet is titled for the context —
   "First connection to <machine>" or "The host key of <machine> changed", never
   "Add machine". Card menu: Edit machine, Reconnect, Remove
   (confirm; spaces of that machine leave the app, agents keep running there).
   Reconnect restarts the session: a connected machine's session is closed and
   connected again (connecting → connected); an offline machine makes one
   immediate attempt (phase 7 r5). Tapping a card opens **Spaces filtered to
   that machine** (§2.2), because the question "what is running there?" comes
   before "edit this machine".
   **Edit machine** (phase 7 P2) opens the Add machine sheet prefilled with the
   stored name, host, user, port and login method, titled "Edit machine", with
   Save in place of Connect. The saved password is never shown: a blank password
   field keeps the saved one. Save is enabled only when a field differs from the
   stored machine, and disabled again when it is typed back. Four rules, as
   implemented in `MachinesRepository.edit`:
   - **R1, name only:** stored in place. The pinned host key and the live session
     are not touched.
   - **R2, user, port, login method or a new password:** the pinned host key is
     kept (same host, same key). The session closes and reconnects with the new
     settings when the machine is held. A machine waiting for a host-key decision,
     or blocked by a changed key, keeps that state until the user decides. A port
     change is the exception: the new port presents its own key, so the connection
     starts again and that key is compared with the pin. A pending key is asked
     again, a changed key is blocked again, and nothing is re-pinned (phase 7 r8).
   - **R3, host:** the pinned host key is forgotten and the session closes. The
     next connection goes through first-connection confirmation again, with the
     new host's fingerprint. The old host's fingerprint is never compared with, or
     saved for, the new host. A changed-key block is cleared, since its key was the
     old host's. Cancelling the confirmation leaves the new host with no pin and no
     session, in the host-key state until the user trusts the key or removes the
     machine.
   - **R4, identity:** the machine keeps its id and the machine count is unchanged,
     so its spaces (keyed by machine id) stay listed under it.
   An empty list shows a button that opens **Add machine**.
2. **Spaces** — grouped by machine. Manual order puts pinned spaces first, then follows user order. A machine
   card tapped on the Machines screen shows **only that machine's group**, with
   a banner naming it and one tap to show every machine again; the filter lives
   in the container because Spaces is a bottom destination without arguments. Row: name,
   a status dot and the name of each agent, "waiting" badge if any agent is blocked,
   `N agents · folder`. The count is sans and only the folder monospace; a long folder
   truncates in the middle, keeping its last segment (and so does the New space
   folder picker). A space with no folder shows the count alone: no empty path
   and no "folder not checked" line. A group whose machine is not connected shows the same real
   state label and colour as its Machines card — connecting, offline, login
   refused, host key — in the header and in New space's machine picker, instead
   of a generic "offline"; its rows are dimmed.
   The header sort menu offers Manual order, Alphabetical (case-insensitive in
   the app locale), Priority (blocked, idle, done, then everything else),
   Uncommitted changes (conflicts + staged + unstaged + untracked), Unpushed
   commits (ahead of upstream), and Last activity (latest known agent update,
   with empty spaces last). Group order stays fixed. Each key applies to the
   flat list within a machine, with ties following manual order. Priority and
   activity read the maximum over the row's live agents. In a non-manual mode,
   **Keep pinned spaces first** is optional and the list's row menu hides the
   move actions. This device remembers the selected mode and toggle, which
   default to Manual order and off.
   The two Git sorts can refresh on screen entry, selecting either Git sort,
   machine (re)connect, or the header's Git refresh button. A refresh sends a
   single read-only `machine.exec` batch per visible connected machine, with a
   30-second cache window and a deadline of at most 10 seconds. Blank folders
   need no probe. Git reads return zero for a non-repository directory. A
   failed or incomplete batch leaves the machine's last known counts in place,
   or zero where no result was ever read.
   + opens **New space**: pick an added machine, folder (default `~`), name
   (default: last folder segment). Row menu: Pin/Unpin, Move up, Move down,
   Rename, Close space (confirm; kills its agents). New space — the + and the
   empty list's button — is off while no machine is connected, and a notice
   under the header says to connect one in Machines. An empty list shows a
   button that opens **New space**, and the groups do not repeat "No spaces
   yet".
3. **Space detail** — header `name` + `machine:folder`, the folder truncated in
   the middle; a space with no folder shows only `machine:`. When the machine is
   not connected it shows the machine's real state in its colour. The header has the space's own overflow menu: Pin/Unpin,
   Move up, Move down, Rename and Close space, with every action off while the
   machine is offline (and the moves off at the edge of the pin section).
   Closing the space confirms first and returns to the previous screen.
   Agent rows: name, id, status pill on its own line.
   Extended FAB **+ New agent** in the accent colour (enabled while connected with a resolved folder) →
   **picker only**: the agents installed on that machine + "Terminal" (the
   machine's shell). No task text box. Tapping an option starts it and opens it.
   The launch resolves `cwd` in desktop order: when the space is pinned and the desktop locked its folder
   (`spaces-plus.locked_folder`, see §5), only that locked folder is used — a failed check does not fall back to a live
   terminal; otherwise the deepest `cwd` of a live terminal in that space (breaking depth ties by terminal address),
   otherwise the space's own `folder`. A pinned space with no locked folder (including when the desktop's `spaces-plus`
   mod is absent or older than 0.4.0) follows the same rule as an unpinned one: live terminal's cwd, then `folder`.
   Every chosen path is verified on the current connection before `terminal.run`, and live paths are never written back
   to the core document. Blank folders with no live terminal and failed or pending probes keep the picker disabled.
   Timeouts, unreadable HOME and bad probe output get one automatic retry after the other folders are checked. A later
   document refresh or connection tries failed probes again.
   An empty list says "Tap + to start an agent or a terminal."; a space that is
   gone shows a "Space not found" card with an explanation and **Back to
   Spaces**.
4. **Agents** — every agent in a doc space on connected machines (including
   sub-agents inheriting their ancestor's space), plus **No space** for
   terminals no space claims (including terminals whose space was closed);
   filter chips All / Needs you / Working / Idle / No space with counts.
   Pinned agents come first; the pin is the core label `herdr.pinned`, shared
   with the desktop (the old device-only store migrates once when matching
   live terminals appear). Inside the pinned and the unpinned groups the
   agents that need you (blocked or error) come first, then the other live
   terminals, then the finished ones, newest order-significant update first
   (appearance and lifecycle state or status changes; metadata churn such as
   `title`, `foreground`, `turn`, `keep`, or `labels` does not advance recency
   so active agents keep a stable order).
   Each row has an **action sheet** (its overflow button, or a long press), the
   same component the agent's own screen opens: the agent's name and address,
   then **Interrupt** (only while the agent is live), **Close & Remove** in the
   error colour, **Rename**, **Pin/Unpin** and **Check limits**, in that order.
   The actions are the same and in the same order wherever an agent is shown.
   Close & Remove asks once, inside the sheet itself, with Cancel and an
   error-coloured confirm. Acting from the list does not open the terminal's
   stream: it takes the machine's lease, sends one command and releases it.
   Rename writes the `name` of the agent's Herdr desktop tab in the `herdr-app`
   document when the terminal resolves to one (the §1 resolution: its pane
   block in a tab `root`, else a top-level terminal's `herdr.tab`), keeping
   every other space, tab, `root` and unknown field untouched, and clears a
   non-blank `whistl.name` label best-effort once the tab is renamed. Panes in
   the same desktop tab share that tab's name, and a sub-agent never renames
   its parent's tab. When the terminal is in no tab — the desktop document is
   absent, the agent is not in a tab yet, or it is a sub-agent — Rename falls
   back to writing the `whistl.name` label. The resolved desktop tab's
   non-blank name wins over `whistl.name`, `where` and every name the terminal
   was started with, on the row, the card, the Agent header and the
   notification; a blank or missing tab name falls through the §1 order. A
   blank name is refused without sending anything. Every action reports itself under the chips: interrupted,
   closed, renamed, pinned, unpinned, machine offline, agent already gone, or the
   core refused it. With no agent anywhere, the empty list says how to start the
   first one — connect a machine, open a space and start one there — unlike an
   empty filter, which says "No agents with this status."
5. **Agent** — a tmux-like **terminal**, with a **Terminal / Chat** switch and Terminal as the default. The
   switch is one 48 dp icon in the header, next to the options: it shows the surface that is current — a chat bubble
   in Chat, a terminal prompt in Terminal — and its localized description states both the state and the action
   ("Chat shown. Show terminal."). There is no switch strip between the header and the terminal, so the terminal keeps
   every line the composer does not need. The Agent screen's action sheet repeats the switch in words as **Show chat**
   or **Show terminal** and closes after it; the Agents list and the Space detail keep their menus unchanged. The
   switch changes only the surface: the terminal stream stays attached while Chat shows, so toggling back keeps the
   emulator's canvas, cursor, alternate screen, scrollback, pane size, scroll position and IME state, and restores the
   input row's line-by-line semantics. Terminal mode is otherwise the screen described below: a full-height monospace
   screen, a one-line status bar
   `[machine] space · agent    status`, where the pair is `space / tab` from the Herdr document (never the dynamic
   title), then a horizontally scrolling **shortcut key bar**, then a text field + Send. The screen is the
   terminal's own: its bytes come from a framed stream (`terminal.attach`, §5.1) into a VT emulator, and the screen
   draws the emulator's cells on a Canvas. Colour (16, 256 and 24-bit), bold, italic, underline, strike-through,
   dim, inverse, the cursor and the alternate screen (htop, vim) are drawn as the program sent them. While the program
   is on the alternate screen the pane shows only the program's own screen: the main screen's history stays in the
   emulator but is hidden until the program leaves it, and a drag pages the program (PgUp/PgDn) instead of scrolling
   that older output. The pane is
   measured in cells and the core is told the size with a RESIZE frame (§5.1). While the IME is visible the font is
   85% of the chosen size, and the cell metrics are derived from it, so the shorter pane reports more rows to the
   core and the TUI reflows instead of scrolling off the top. Each line is also a node of its own, so a screen
   reader moves line by line (phase 7 r6). Output that outruns the redraw never shows half an update: every frame is
   one state of the emulator, redrawn at most every 33 ms. `Ctrl` is a sticky modifier: armed, the next bar key is
   sent with Ctrl (`ctrl+<key>`).
   With Ctrl armed and the field empty, one typed letter is sent as its Ctrl combination (`s` → `ctrl+s`), is not
   inserted, and Ctrl disarms; a digit or punctuation is inserted and Ctrl stays armed; typing into a field that has
   text, or a paste or IME commit of more than one character, inserts and keeps Ctrl armed (phase 7 r9, user
   decision). Send never applies Ctrl: the text goes out plainly and clears the latch (phase 7 r5 amendment U3).
   The key bar and the terminal-only gestures belong to Terminal; the composer is shared, and both surfaces show it
   (Send goes through `terminal.send`; a long press presses the text as keys). Tapping the terminal viewport asks for
   the keyboard and, when the program enabled mouse tracking (`mouseTrackingMode != None`), maps the touch with the
   canvas cell metrics to 1-based program grid coordinates and writes a primary press+release over the attached stream's
   DATA channel (SGR `CSI < 0 ; col ; row M`/`m` when DECSET 1006 is on, otherwise classic `CSI M` with coordinates
   clamped at 223); with `None`, or outside the active grid, no bytes are sent. Holding (~500 ms) on the terminal never
   clicks: it anchors a cell selection on a frozen snapshot of the current frame (including when mouse tracking is
   `None`), extends on drag, draws a highlight on the grid, and shows a floating Copy / Cancel bar that copies exact
   line text (trimming trailing padding and keeping wide glyphs once) via `AndroidClipboardWriter` before resuming live
   output. While selection is active, a tap clears it without clicking the program.
   **Chat** shows the harness's own transcript, never a parse of the terminal screen, when a registered harness
   adapter recognises the agent (Claude Code, Codex, OpenCode and Antigravity). The last Terminal/Chat choice is
   persisted in `SettingsRepository` and becomes the initial surface for future agents; when the saved preference is
   Chat and an opened terminal is `Unsupported`, it opens in Terminal so the shell is never hidden while keeping Chat
   saved for the next supported agent. It shows the user turns (right-aligned tonal surface),
   the assistant's replies (full-width prose on the screen background), its thinking collapsed and visually secondary by
   default, compact tool calls with their result associated by the
   harness call id when one arrived, and the relevant notices (interruption, compaction, a command, a command error,
   a harness warning or error). Harness reminders, reinjections, sidechains, local command output and
   tool-result-only entries are filtered. Messages, thinking, tool output and notices are selectable text; an
   assistant reply and an expanded thought get full GFM markdown rendered with Compose and `AnnotatedString` without
   external dependencies: `#`–`######` headings (with optional closing ATX `#`s), paragraphs with soft/hard line breaks,
   `**bold**`/`__bold__`, `*italic*`/`_italic_`, `***bold italic***`, `~~strikethrough~~`, inline monospace code (1+ backticks),
   `[label](url)` links (with nested formatting, `http://`/`https://` only) and `<https://...>`/bare autolinks, backslash
   escapes and common HTML entities, GFM pipe tables (with column alignments, escaped pipes, inline-code pipes and
   horizontally scrollable custom `Layout` sizing), blockquotes (including nested blocks), horizontal rules, multi-level
   ordered/unordered/task lists (`-`/`*`/`+`, `1.`/`1)` with arbitrary start, `[ ]`/`[x]` checkboxes, multi-block items),
   fenced code blocks (` ``` ` and `~~~`, with optional language header and horizontal scroll without truncation), and
   discreet image attachment cards (`![alt](src)`).
   Tool output stays monospace, horizontally scrollable (no line truncation), and collapsed until opened. A structured
   question from any of the four harnesses is rendered as
   a card in transcript order, with the first prompt in the call, its choices and their descriptions. When the terminal
   is live and connected and the card is the last `Running` question with no later `User` turn, tapping choice *i* sends
   `down` × *i* then `enter` via `terminal.keys`, and Cancel sends `esc`; each card accepts one tap and disables itself
   in an "Answering…" state to prevent double sends. Disconnected, finished, answered, cancelled or superseded cards stay
   read-only. Its result updates the same card to answered or cancelled. Selected choices appear when the transcript
   identifies them. Replies still use the shared composer or Terminal. Those four adapters are the whole read matrix: every other
   `KnownAgents` entry enters Chat with `NoAdapter` and its canonical display name, and an unknown program enters with
   its own defensive program identity; the terminal's Whistl name and dynamic title are never a harness name. The
   surface says why in both cases ("The Chat does not read <name> sessions yet; use Terminal."), and no reader is opened
   and no poll runs. A plain shell with no harness identity keeps the generic reason. The header icon and the sheet action
   always switch, so the reason is reachable. The transcript is
   read-only: nothing is written, installed or left behind on the machine.
   On opening an agent, and after Jump to latest, the initial window starts at the most recent user prompt inside the
   bounded tail, so Chat opens on the current turn instead of every entry the tail happened to contain; earlier turns
   then load by themselves as described below. That trim applies only to a fresh tail (the
   first read, a session change, a truncation or Jump to latest), never to a live append or a backward page, so reading
   history is not cut again. A tail with no user prompt (assistant-only or notice-only) is shown unchanged rather than
   blanked; a tail that shows nothing at all, because one huge line or hidden entries filled it, is completed backwards
   in the same refresh, and an empty transcript simply stays empty.
   **History loads by itself.** When less than 1.5 viewports remain above what is visible, one earlier page is read, one
   at a time, and each published page looks again, so short pages chain until the top is far. A drag, fling, key or
   accessibility scroll loads pages only the way it goes, at most 8 in a row: earlier ones going up, newer ones going
   down. The way is the movement asked for, so it counts even when everything fits the screen and the list cannot move,
   and a gesture that turns back by more than the touch slop loads the new way. A gesture is over once the list rests, no
   page is in flight and none is needed: the pages it did not use are gone, so a window that shrinks later asks for
   nothing in its name and a live chat stays live. With no scroll at all, only 3 earlier
   pages load, to fill the screen when a conversation opens. Nothing loads by itself after a failure, during a jump to a
   prompt or under a session notice, nor unless the state is ready or finished. The page in flight ("Loading…") and
   its Retry after a failure float over the top of the list: they take no row and move nothing, and Retry both clears
   the failure and loads. The row being read keeps its exact place whatever the page's length, even when the page
   extends the tool group it belongs to; if that row's height changed, the next surviving row is held instead.
   While the tail is followed, pages that fill a short conversation neither move it nor stop following.
   A window holds 200 items or 1 MiB until it is paged, then 600 items or 3 MiB. Which edge gives way depends on what
   the user is reading: at the tail the oldest entries are dropped and the window stays live; above it the newest are
   dropped by a page, or new ones are not appended by a poll, and the window is **detached**, showing history only. An
   earlier page the user asked for, with a scroll or Retry, always advances: over the caps it drops the newest entries
   even while the last row is on screen, as when a long run of tools is one closed group, so following stops and the
   button to the tail appears. A page that only fills the screen never detaches the window. A
   detached window grows forward the same way: near its end, after a scroll down, newer pages load ("Loading
   newer messages…" or Retry over the bottom of the list) and the oldest entries give way. The end of a detached window
   is not the tail, so following stays off there; once a page reaches the end of the transcript the window is live
   again, and following resumes if the list rests at its very end. The view follows new messages only while it is at
   the bottom; when the last message grows, the bottom stays visible. The
   status banner is fixed above the list, so a failure and its Retry stay visible at any scroll position. Above that
   banner, outside the list, a compact strip pins the most recent user prompt at or above the top of the viewport
   (showing the last user prompt while at the tail, and falling back to the first user prompt when scrolled above it)
   in up to two lines, with an ellipsis when needed, and a localized content description. Tapping it scrolls that prompt
   to the top — even when little content follows it — and following stays paused until the user scrolls to the bottom edge,
   so a reply that arrives or grows cannot pull the view away; a half-visible long reply is not the end. The strip is drawn
   only in Chat and only while the window holds a user turn; a window with no user turn shows nothing. A small floating
   circular "scroll to bottom" button (bottom-right overlay in Chat only, 48 dp touch target, hidden when at the bottom
   of a live window) smoothly and rapidly scrolls back to the tail and re-arms following; in a detached history window,
   the strip remains and tapping the same floating button discards the detached pages and restores live following at the tail.
   Only an actual user scroll (touch drag or accessibility scroll) disengages tail following; a layout pass that appends
   new items — such as a completed turn arriving in one batch on return from background — keeps following armed so the
   list scrolls to the newest message.
   Chat is
   polled immediately and then about
   every 3 seconds, and only while Chat is selected, the Agent destination visible and the app started (ON_START); a
   read talks to the machine only while it is connected, and a `TransportLost` during a chat `machine.exec` is reported
   on the machine lease so a half-open socket triggers reconnection promptly. A poll is woken when this terminal's
   lifecycle state, foreground PID, harness identity or listed presence in the events snapshot changes, when a
   connection comes back, when this agent leaves `Working` for `Done` or `Idle` (which also resets transient error
   backoff), or when entering or leaving the exact OpenCode placeholder; repeated `turn` ticks, other agents' status
   events, and non-placeholder title changes never wake it. When a terminal leaves `Live` (e.g. `Finished`), Chat runs
   one final transcript read while connected before publishing `Finished` so messages written just before exit are not
   lost. A harness change under
   the same PID — a wrapper that `exec`s another agent —
   replaces the reader and discards an answer in flight, including a pagination or jump publication. An OpenCode foreground PID change also immediately clears its visible window before a replacement reader runs. A title change is
   still seen by the next scheduled poll: the reader receives the current terminal before each read, so OpenCode follows
   `/new` or `/resume` under the same PID when the dynamic `OC | <title>` changes. The exact `OpenCode` placeholder
   immediately clears the window and paging errors, invalidates in-flight reads, and waits for attributable metadata. Each read is single-flight with a bounded timeout,
   and a late result is discarded when the mode or target changes; a dynamic-title change during the read discards the
   result only for OpenCode (where the title identifies the session, so the old title's session is never published as
   the new conversation), never for Claude Code, Codex or Antigravity. When an in-flight read is discarded, the loop
   preserves any wake that arrived meanwhile and retries promptly (~250 ms) instead of sleeping a full 3 s interval.
   Pages in both directions, a jump to a prompt and Jump to latest run one at a time with the polls, each published
   before the next starts, and have 20 seconds instead of 8 (Jump to latest keeps 8); the prompt scan runs beside them
   because it does not touch the window. For OpenCode none of them starts until the reader is bound to the current
   signature. Decoding, mapping and grouping run off the main thread. Stopping Chat or replacing a reader cancels the
   pages asked for and clears their loading state; an old completion cannot clear a newer request. A page of a finished
   agent's history leaves it finished. A turn change alone does not discard a read. A failed
   read backs off to 6,
   12 and 24 seconds and then every 30 seconds, and a successful read, Retry, or finishing a turn (`Working` → `Done`/`Idle`) resets it to 3 seconds. The states are
   distinct: unsupported harness, waiting for metadata, waiting for the transcript, waiting for a safe database read,
   offline, connecting, read error (with Retry), a machine without `base64` (its own message, no Retry), an OpenCode
   host without `python3` (Unsupported with its own reason, no Retry), and finished; a session change shows a transient
   notice, and each paging direction, the jump to a prompt and the prompt scan have their own loading and retry states.
   The session and its file or store are resolved and read by the fixed `machine.exec` command described in §5.
   The Chat follows the agent-chat mod of the Herdr desktop (its 11 Dec 2026 changes) in how it words tools, sums a
   turn's changes, lists prompts and reveals replies. Each tool call has an **action** — read, list, edit, command,
   code search, web search, agent, plan or other — decided from its name with the mod's tables (`ls` lists, `task`
   starts an agent, `todowrite` writes the plan, `write_to_file` edits, `glob` searches code, `read_url_content`
   searches the web) and, for a name the tables do not know, from its title (`Listed…`, `Searched code…`). Its row says
   what it did in its tense: "Ran 1 command" once it ended, "Running 1 command" while it runs, "Changed 2 files" for
   an edit that touched two; only a failure adds a word ("failed"). Two or more **consecutive tool calls and
   thoughts** share one 48 dp line, closed by default; a single one keeps its own row, and a reply, prompt, question or
   notice always ends the run and is never folded. The line names at most two actions, joined by "and" and in transcript
   order, choosing the running ones first, then commands, edits and agents, then reads and searches, and counts the
   rest: "Ran 3 commands, changed 2 files and 4 more actions". Edits count distinct files. While a call runs, the line
   is in the present tense for that action and adds the newest running call's subject, with a turning icon. Beside it
   are how many calls failed and how many there are; a run of thoughts alone says "3 thoughts". A tap shows every member
   under the line, each with its own row, and another closes it. What was opened stays open when a page or a new call
   extends the group or its row scrolls away, until the conversation changes; opening one never scrolls its line away.
   The mod's "Worked for 12s" header has no counterpart. Under the **last reply of a turn** (prompt to prompt), when the
   turn edited files, a line says "Edited N files +A −R" with a pencil, then one chip per file (its basename and its own
   "+a −r"), the first five, then "+N more". The counts come from the edit tools' own inputs, the mod's `change-stats.js`: an
   old/new pair (or the chunks of a multi-edit) is a multiset difference of lines, a unified diff or an `apply_patch`
   envelope counts its `+`/`-` lines, and a whole-file write counts every line as added because what it replaced is not
   recorded; a failed edit counts nothing and its file is left out; a file an
   edit named without its text gets a chip with no numbers, never "+0 −0"; "+" uses the theme's success colour and
   "−" its error colour. A **prompt list** button sits beside the pinned strip when the session has two
   or more known prompts, or when the window does not hold all of it. It opens a sheet with **every prompt of the
   session**, loaded or not, newest first, each on one line of at most 160 characters, with the count, a search field
   that matches the prompt's text without regard to case, and the prompt the strip names marked and in view. While the
   sheet is open the session is scanned from its start, block by block, and the list fills in ("Finding every prompt…");
   closing it stops the scan and keeps what was found, and a later opening goes on from there. A finished scan is not
   repeated by polls while the session is the same; prompts typed after it come from the window. A failed scan says so
   with Retry, and the next successful poll tries again as well. Prompts are numbered from the first one of the session;
   one that is loaded but not reached by the scan has no number until its position is certain. Picking a loaded prompt
   jumps to it exactly as tapping the strip does. Picking any other opens the window at that prompt with one read,
   without loading what lies between: its row shows the progress and Cancel, the sheet closes when it arrives, and the
   window is detached unless it reaches the end. If the sheet is closed meanwhile, the same notice floats over the list.
   A newer pick replaces the one in flight; a failure offers Retry and Dismiss, and neither a failure nor Cancel changes
   the window. After either jump no page loads until the user scrolls. When a
   **new reply** arrives on the live tail, it types out: the read that brings it draws its first step at once and each
   later step lands 60 ms after the previous one, showing 1/20 of what is still hidden, at least
   6 and at most 120 characters, a cut finishing its word when the word ends within 24 characters, never splitting an
   emoji; more than 2,400 hidden characters jump to their last stretch, and a reply over 24,000 characters appears at
   once. A poll during the reveal continues it from what is on screen, never restarting it. Nothing is revealed again:
   the first read, an earlier page, Jump to latest, a new reader or session, Terminal mode, leaving the screen or the
   app, and scrolling above the tail all show the text whole, and a reveal in progress finishes at once. The reply's
   text is whole in the conversation the whole time; only the drawing is cut, so selecting and copying use what is
   shown and the text is never altered.
   The Agent header's **actions menu** contains the model item in both Terminal and Chat. Its label and accessibility
   description name only the action ("Change model"/"Alterar modelo"), never the active model or effort; the current
   model and effort are shown once the popover opens. The composer contains only the text field and Send, so model
   controls never take typing width. The item appears only for known agent harnesses. Identity follows the same
   foreground precedence as Chat (§5): a foreground process, unwrapped through shells, launchers and runtimes, owns
   the identity; otherwise `status.app` and the terminal's `argv` stand in. The Whistl name and dynamic title are never
   harness identities. When the machine is offline, the terminal is gone or finished, or the agent is blocked, switching
   is disabled.
   Tapping the menu item opens a popover anchored below the header, aligned to the right edge of the header actions.
   It overlays the conversation and never changes its height; its height is capped at 420 dp and lists scroll internally.
   The popover is a two-screen control matching the Herdr desktop agent-chat mod:
   - **Effort screen (default when the active model offers effort levels):** opens on a header row showing the active
     (or staged) model name, provider or harness label, and a "Models"/"Modelos" chevron button that opens the model
     list, followed by a discrete effort slider positioned on the current effort stop (resolved by exact match, then
     `default`/`auto` alias when unknown, then `medium`, then the middle of the scale). The slider uses a Material 3
     `Slider` with a custom thumb (at least 48 dp touch target, visually a ~28–32 dp bright circle), localized stop
     labels, and the active/previewed stop in text. Dragging previews without sending any command; releasing the slider
     (or tapping a stop label) applies the effort — together with any staged model — once and closes the popover.
     Releasing on the stop already in use without a staged model closes the popover without sending anything only when
     that effort was really observed in the footer or successfully sent; with an unknown effort, releasing on any stop
     sends. A footer that shows an effort replaces the remembered one when no switch is pending; for OpenCode a footer
     with no effort means `default`, while on the other harnesses a footer with no effort keeps the remembered one.
     Applying a model with the `default` stop does not leave the previous model's effort remembered. When the
     harness or current model exposes no effort levels (or discovery returned none), the popover opens directly on the
     model list with no empty slider.
   - **Model list (second screen):** shows a back button to the effort screen (preserving any staged model) whenever an
     effort screen is available, a search field only above six models (showing the query when no models match), rows
     with a 48 dp minimum touch target, the real model name, optional description text reported by the harness itself
     (never invented notes), and a check on the current model. OpenCode catalogs with provider metadata group by
     provider with the active provider first and the others alphabetical; Antigravity groups flat effort-suffixed
     entries into one row per family. Picking a model that offers multiple effort stops stages it (`pendingModel`) and
     returns to the effort screen showing that model's stops (with an explicit Apply/Cancel bar as well as slider
     release); picking a model with no effort choices (at most one stop) applies it immediately and closes the popover;
     picking the already-active model closes the popover without sending a redundant command. The custom id field
     ("Other model…"/"Outro modelo…") and the native picker action ("More models…"/"Mais modelos…") keep their existing
     harness support, and both close the popover when submitted.
   **Faithful catalog discovery:** the app never invents curated model lists as if they came from the harness. For the
   four harnesses with a CLI discovery path, Whistl queries the remote machine through `machine.exec` with fixed `argv`
   arrays (nothing interpolated): Claude Code (`claude -p --input-format stream-json --output-format stream-json
   --verbose --no-session-persistence --bare` initialize handshake), OpenCode (`opencode api GET /api/model` and
   `GET /api/provider`), Codex (`codex app-server` `model/list` JSON-RPC handshake), and Antigravity (`agy models`).
   Results are cached per machine and harness for 60 seconds, or 5 seconds for every harness while no catalog has been
   discovered yet; a failed refresh keeps the last good catalog. For OpenCode, a valid but empty answer is retried up to
   two more times, 750 ms apart, inside the same discovery call before it counts as empty. When a harness has no
   discovery command or discovery fails with no cached catalog, the popover shows an honest empty state ("The harness
   did not report models"/"O harness não informou os modelos") alongside the native picker action and, where supported,
   the custom model id field.
   Model and effort changes use Whistl's `terminal.send` path (`/model <id>`, `/effort <level>`, Antigravity family
   variant ids, or Codex `--reasoning=<level>`), except OpenCode, which switches through its server API:
   `opencode api --data <json> POST /api/session/<sessionId>/model` with
   `{"model":{"id":<raw model id as reported>,"providerID":<provider id>,"variant":<effort or "default">}}`,
   the model id kept exactly as the harness reported it even when it starts with the provider id (catalog rows stay
   distinct), the JSON built by serialization and the session id validated as `ses_…` before it enters the path. The
   session id comes from one fresh OpenCode transcript read through the Chat seam, never from Chat's own reader. One
   request carries the model and effort; an effort-only change re-sends the current model reference with the new
   variant. Placeholder titles and the waiting-for-session transcript states (`WaitingMetadata`, `WaitingTranscript`)
   mean OpenCode has no session yet; a missing transcript service, `WaitingDatabase`, `ReadError`, a timeout or an
   exception ends refused with the existing refused notice. When there is no session yet or the API call fails, nothing
   is sent to the terminal and no `/model <id>` text fallback is used: the switch ends refused, with a notice that
   OpenCode needs a first message before its model can be changed here when there is no session yet, or the existing
   refused notice otherwise. An OpenCode switch stays pending and cannot be confirmed by a footer until the API exits 0,
   so stale footers never hide a refusal or missing session and a second switch stays refused while the call is in
   flight. When the API exits 0 the latest frame already on screen is re-evaluated immediately through the same
   confirmation path, so a new footer redrawn while the call was in flight confirms at once even on an idle TUI, while
   an old footer still does not confirm. OpenCode's footer resolves a model name shared by several providers to the row whose provider label also
   appears on the line, preferring the longest provider label; if it is still ambiguous an effort-only change opens
   the model list instead of guessing. A second tap while a switch is pending sends nothing. For every harness, a
   pending switch with a target effort is confirmed only when the footer reports the same effort (or reports none;
   OpenCode without an effort reads as `default`); a mismatch stays pending and settles as unverified after six seconds.
   When that timeout settles, the latest frame is re-read once with the phase no longer pending, so a footer that still
   reports the old effort replaces the remembered one; with no readable footer the chosen effort stays. A family-only
   line (Antigravity's "Switched to Gemini 4 Neon") reports no effort, confirms any variant of that family while pending
   and keeps the target variant/effort instead of inventing one, and never overwrites a remembered effort.
   Codex's `extra high` footer reads as `xhigh`. A custom model id only remembers an effort when the sent variant id
   itself carries one; the next footer sets it otherwise. For Claude Code, applying a staged model together with an
   effort sends
   `/model <id>` followed shortly by `/effort <level>`; the follow-up is sent only if the switch is still current for
   the same foreground program. If the follow-up effort command is refused — whether the footer has already confirmed
   the model or not — the model stays as sent, any unapplied effort is dropped (an effort the footer itself reported
   stays), the matching notice is shown, and a model footer that already arrived is re-evaluated so it can confirm with
   its reported effort while the refusal notice stays visible; state belonging to a newer switch or another terminal
   is left untouched.
   The OpenCode POST is likewise sent only if the switch is still current for the same foreground program. A custom
   id is trimmed and refused when blank, over 128 characters or containing whitespace or an ISO control character. A
   native picker closes the popover, returns Chat to Terminal so the picker is visible, and flashes the opened command.
   A pending switch stays visible until the terminal confirmation line or footer confirms it within six seconds (flashing
   the confirmed model or effort in the status bar) or settles into a remembered choice after six seconds; a refusal
   (offline, gone, blocked or refused) shows the existing notice and leaves the control ready for a clean retry.
   Menu: the same action sheet as the Agents list (§2.4) — Interrupt (Ctrl+C), Close & Remove, Rename, Pin/Unpin,
   Check limits — with the agent's name and address at the top; only when the sheet is opened from this screen does it
   also offer **Show chat** or **Show terminal** (the surface not currently shown), and it closes after that action.
   Close & Remove asks inside the sheet, then closes the screen. Dismissing the sheet also drops the question or the
   rename field, so it reopens on the actions.
   The status lives only in the status bar, never repeated in the header: the
   header holds the back arrow, the name and address, the current-mode icon, the agent options, and — while the machine
   can be retried — Reconnect.
   While the machine has no connection (offline or connecting), the screen keeps
   the agent's last known status and space; its status bar says `offline`, and `finished ·
   read-only` only when the core reported the program finished (phase 7 r7).
   The bar's message is a short notice, not an instruction: Reconnect is in the
   header, and TalkBack reads the full sentence behind either notice.
   Reconnect appears when a new attempt can help — the machine is offline, or
   its last error was a refused port, a missing or unsupported core, or a
   failure inside the app — and never while connected or connecting, for a
   refused login, or for an unknown or changed host key, which need the user's
   settings or decision first. It starts the same immediate attempt as the
   Machines card menu, without leaving the screen.
   The message on the right of the status bar never truncates — `offline`,
   `finished · read-only` and the short sent/refused hints stay whole — and the
   place `[machine] space · agent` is what ellipsises when the row runs out of
   room. While offline or finished, the bar keys, the arrows, the
   text field and Send are dimmed (the field keeps its background, its content
   at 38% opacity); with an active agent and text, Send uses the accent colour.
6. **Settings** — General: Language (System / English / Português), terminal
   font size (S/M/L), theme (System / Dark / Light). Shortcut keys: list in bar
   order with move up / move down / remove, "Add key" sheet listing the keys
   not in the bar, "Restore defaults". Updates: the version installed and a
   button that checks the release feed; it only ever offers a release whose
   APK carries this app's signing key (§6). About: name, version, one-line
   privacy statement, open-source licenses.

Available shortcut keys: Esc, Tab, Ctrl (modifier), ↑ ↓ ← →, Enter, ^C, ^D,
Home, End, PgUp, PgDn, `/`, `|`, `~`, `-`. Defaults: Esc, Tab, Ctrl, ↑, ↓, ←, →, Enter.

The four arrows are **one bundle**: Settings enables, disables and moves them as a single entry
("Arrow keys"), and the order inside the bundle is fixed. In the bar the bundle is **one segmented
control**: four 48 dp segments in a single rounded container, separated by hairlines and never
collapsed, so one tap sends one arrow and stepping back several lines is one tap per line. A stored bar that holds a partial bundle is completed on
load, so no bar ever shows one arrow alone. A single key moved past the bundle steps over it instead
of landing between its arrows.

## 3. Design system

Native Material 3 + Compose, adapted to the prototype. Calm, dense, dark-first,
terminal-native. System sans for UI (Roboto); **JetBrains Mono** (bundled in
`app/src/main/res/font/`, OFL) for addresses, paths, keys and the terminal.

Dark tokens (default):

| Token | Hex | Use |
|---|---|---|
| background | `#121417` | screens |
| surface | `#1B1E23` | cards, sheets |
| outline | `#262A30` | card borders, dividers |
| field | `#0D0F11` | inputs, segmented tracks |
| terminal | `#0A0B0C` | terminal screen (always dark, both themes) |
| onSurface | `#E8EAED` | primary text |
| muted | `#A5ABB3` | secondary text |
| dim | `#8A9099` | tertiary text (≥4.5:1 on background) |
| accent | `#5EC2B7` | primary actions, selection, tmux bar |
| onAccent | `#0B1F1D` | text on accent |
| working | `#7FB2FF` | status |
| blocked | `#F5B860` | status, badges |
| done | `#7BD88F` | status, connected |
| idle | `#A5ABB3` | status, offline |
| danger | `#FF8A80` | destructive actions |

Light theme: same roles, values chosen for ≥4.5:1 text contrast on `#F7F8F9`
backgrounds (e.g. accent `#16786F`, blocked `#8F5600`, working `#2459B8`,
done `#24733D`, danger `#B3261E`). The terminal stays dark.

FABs are filled with the theme's accent (`primary` container, `onPrimary`
content): icon-only on the three lists, extended with the icon and the label
`New agent` on the Space detail. The brand name **Herdr Whistl** appears only on
Machines, the splash and Settings' About.

Shape: cards 14dp radius, sheets 22dp top radius, chips/pills fully rounded.
Card list rhythm: card lists (Machines, Spaces) share one card grammar — 14dp
radius, 1dp `outlineVariant` border, `surface` fill, 14dp inner padding
(`start`/`top`/`bottom`, 6dp `end` before the overflow button), 6dp between
lines inside a card, and **10dp vertical spacing between cards** (each group
header and each space card is its own `LazyColumn` item, never stacked with 0dp
inside a single group item).
Spacing on a 4dp grid; screen gutter 16dp. Touch targets ≥48dp. Status is
never color-only: always a text label next to the dot. Every icon-only button
has a content description. Dynamic type: layouts must survive 1.3× font scale.
Bottom sheets (ModalBottomSheet) for every create/menu/confirm flow, as in the
prototype. Motion: Material defaults; respect "remove animations".

## 4. Architecture

Single `:app` module, package `io.github.werlang.whistl`, Kotlin, Jetpack
Compose, Material 3, coroutines + Flow, unidirectional data flow.

```
ui/          screens, components, theme, navigation (Navigation Compose)
ui/*/        one ViewModel per screen exposing StateFlow<UiState>; events in, state out
domain/      models (Machine, Space, Agent, AgentStatus, ShortcutKey…) and pure logic
data/        repositories: MachinesRepository, SpacesRepository, AgentsRepository, SettingsRepository
core/rpc/    HcClient: JSON-RPC 2.0 over a line transport
core/ssh/    SshTransport (sshj), HostKeyStore, KeyManager
core/secure/ Android Keystore AES-GCM wrapper for secrets at rest
```

Manual constructor injection through one `AppContainer` (no DI framework).
Every repository depends on interfaces so tests use fakes. A `FakeCore`
(in-memory implementation of the same interfaces, seeded like the prototype)
backs Compose previews, screenshot tests and a debug-only "demo mode".

## 5. Protocol facts (measured against hc 0.1.18; fixtures in `docs/protocol-fixtures/`)

- Transport: SSH exec channel running `hc connect`; JSON-RPC 2.0, **one JSON
  message per line** each way. First call `hello` (result: `core{id,name}`,
  `features`, `generation`, `methods`, `version`). Require `generation == 1`.
- **`events.subscribe` takes over its connection**: after it, that connection
  answers no further calls. Use one SSH session with **two exec channels**: a
  command channel and an events channel.
- `events.subscribe {labels?}` → result `{seq, terminals:[Terminal]}` snapshot,
  then notifications `{"method":"event","params":{type, terminal, seq, data}}`
  with `type` ∈ created, lost, restarted, keep, finished, removed, status,
  turn, title, labels, size, foreground, doc; `heartbeat` every 15 s; `missed` + new
  snapshot if the subscriber fell behind. No heartbeat for 40 s ⇒ connection dead.
  A failed subscription on a connected machine is retried on the same connection,
  with a backoff from 1 s doubling to 30 s; the backoff resets only after the
  subscription has stayed up for 30 s. When the machine leaves `Connected`, its
  agents leave the list and a pending retry is cancelled (phase 7 r8).
- `terminal.list {labels?, all?}` → `{terminals, machines, hidden_finished}`.
- Each terminal may carry an optional `foreground` object `{argv, cwd, name, pid}` (observed; see
  `docs/event-shapes.md`). `terminal.list`, the events snapshot, a `created` event and the `foreground` event all
  decode it tolerantly; a partial `foreground` event keeps the fields it omits and an explicit `null` clears one.
  `restarted`, `finished` and `lost` clear it, so a stale PID after a restart cannot start a transcript read.
  The chat reads the foreground PID, cwd and argv from this object (Codex uses the PID for its descriptor hint,
  the cwd for exact matching and argv for an announced resume; OpenCode uses the exact cwd to constrain matches while
  the dynamic `OC | <title>` names the session; Antigravity uses the PID for its descriptor hint, a process-start resume
  flag in argv and the workspace URI in `conversation_summaries.db` when neither is available); it never polls a separate
  target just to repair it.
- `terminal.run {argv, cwd, labels: {herdr.space, whistl.space, herdr.tab?}, keep?, no_parent:true, no_notify:true}` →
  Terminal (has `address`). The app always passes `no_parent` and `no_notify`.
- `terminal.read {terminal, lines}` → `{text, complete, how}`: plain text, no
  colour and no cell attributes. The Agent screen does not use it any more (phase
  8 r3): it shows the terminal from `terminal.attach` on a framed connection
  (§5.1). The folder probe still reads with it.
- `terminal.run` has no size parameter in hc 0.1.14 (`rpc.discover`); every
  terminal is created at the core's 200×120. The app cannot size it.
- `terminal.list` and `events.subscribe` decode each terminal entry on its own:
  an entry that does not decode is skipped and counted (class name in the log),
  the others are kept. `status` is a string, or for an agent the object
  `{"app":"claude-code","state":"idle"}`; the app reads its `state` (phase 7
  r5 U4). Fixtures: `events_snapshot_agent_status.json`,
  `terminal_list_agent_status.json`.
- `terminal.send {terminal, text}` pastes text and presses Enter.
- `terminal.keys {terminal, keys:["ctrl+c","up","enter","esc","tab",…]}`.
- **Claude Code transcript (`machine.exec`, read-only).** Claude Code writes `~/.claude/sessions/<pid>.json`
  (`sessionId`, `cwd`) and `~/.claude/projects/<dir>/<sessionId>.jsonl`, where `<dir>` is the cwd with every ASCII
  non-alphanumeric replaced by `-`. One fixed POSIX `sh` script, passed from the app's assets as the body of
  `sh -c`, does all the work:
  `sh -c <asset> whistl-chat <pid> <relPath> <offset> <maxBytes> <scanSid> [<endOffset>]`, or
  `… <offset> <maxBytes> <scanSid> <blockBytes> index` for the prompt index below. Every value is a
  positional argument, never interpolated. Its stdout is ASCII sections: `@whistl-chat 1`; `@meta` (the session
  metadata, at most 64 KiB, base64) or `@nometa`; `@file missing`, `@file direct` or `@file found <dir>`; `@size <n>`
  and `@start <n>` when a file was used; `@data` (followed by its base64 bytes when the window is non-empty);
  `@end`; or `@error nobase64` / `@error nohome`. It needs only POSIX `sh` builtins plus `head`, `tail`, `wc`,
  `base64` and, for the index, `dd` and `awk`, and the transcript bytes are capped at 256 KiB per read. The app
  validates the session id and project directory, tries the direct path whenever the metadata names a cwd, and scans
  `~/.claude/projects/*` only while the direct path is not confirmed and a previous miss is older than 10 s. A refresh
  drains incremental deltas across at most four `machine.exec` calls (up to ~1 MiB per refresh while not detached; one
  in the steady state, or two for a metadata probe / session change / truncation plus its tail).
  A result the core flags `truncated`, or one that timed out, is a read error, and the items already loaded stay in the
  feed. Nothing is written on the machine: no `hc get` subprocess, remote temporary file, daemon or extra polling is
  used. The reader keeps a partial line, resets on a new session id or a smaller
  file, and derives every item id from its line's byte offset and the item's index inside the line, so a prepended page
  never changes an id already on screen.
- **Paging and seeking (Claude Code, Codex, Antigravity).** The three JSONL readers share one window: a contiguous byte
  range of complete lines, from the oldest byte read to the cursor of the next forward read. A tail keeps 200 items or
  1 MiB; once paged, 600 items or 3 MiB. The caller says before each read whether the user is at the tail: if so the
  oldest lines go and the window stays live, otherwise the newest go (the cursor goes back with them, so no gap is
  left) or appends pause, and the window is detached. `earlier` reads the 256 KiB that end at the oldest byte read, so a
  page always advances, even one with nothing visible in it. The one exception is a page that only fills the screen: with
  the window at its caps and the user at the tail, it takes no more. For a page the user asked for, the caller never says
  they are at the tail, so the newest lines go instead; `later` reads 256 KiB from the cursor of a detached window
  and makes it live when it reaches the end of the file. Both repeat until something new is visible, at most four
  commands a request, and keep the pages read before a failure. `seek` takes a prompt's id, reads one page at the line
  offset it encodes, and replaces the window only when that line still maps to that prompt. A page that no longer joins
  the window, or a file that shrank, reads the tail again instead of joining two places.
  A line larger than one read is not skipped: it is shown clipped, from its first 56 KiB and last 8 KiB. When both ends
  fall inside string values they are joined, which keeps the fields written after one huge value; otherwise the start
  alone is kept, cut after its last complete value or character and closed as valid JSON. Going back, the pages inside
  such a line are remembered until its start appears; going forward, the cursor passes it when its newline arrives.
- **Prompt index.** Each of the four assets has an `index` mode that returns only prompts, from the start of the
  session. The three `sh` scripts scan a block of 32 MiB per call from a line start with `dd` and `awk`, and a line that
  crosses the end of the block is read to its newline. They answer like a read, with the same identity checks, but
  `@data` (base64) holds one `<line offset> <line start>` row per candidate and a last row `@next <offset> <0|1>`: where
  the next call starts and whether the file goes on. The scan stops before an unfinished last line and before anything
  written after the file's size was taken. The rows stay under 176 KiB (under 256 KiB in base64); when they are full,
  `@next` names the first line that did not fit. The script checks the fields that separate a prompt from a tool result,
  a sidechain or a harness entry on the whole line, then sends at most its first 2 KiB, with inline image data removed
  (Codex and Antigravity also drop hidden context blocks); the app closes that JSON and maps it with the window's own
  mapper, so an indexed prompt has the id it has in the window. OpenCode's mode returns up to 200 prompts per call with
  at most 2,048 characters of text and continues by `seq`. A completed index scans only what was added when it is asked
  again, and a shorter transcript or another session starts it over.
- **Codex transcript (`machine.exec`, read-only).** Codex keeps one JSONL rollout per thread under
  `${CODEX_HOME:-$HOME/.codex}/sessions/YYYY/MM/DD/rollout-<timestamp>-<thread id>.jsonl`. One fixed POSIX `sh` asset,
  `chat/codex-transcript.sh`, has three modes and every value is a positional argument:
  `sh -c <asset> whistl-codex locate <cwd> <created_ms> <resume_id> <pid> <max_candidates> <meta_max>` returns up to
  16 rollout files (`@candidate`, `@open`, `@mtime` in epoch milliseconds, `@size`, `@meta` + base64 first line) plus
  `@more 1` when the candidate cap or the separate 256-path metadata scan budget can hide a plausible rollout;
  `sh -c <asset> whistl-codex read <relPath> <offset> <maxBytes> <endOffset> <metaMax>` returns `@file`, `@size`,
  `@start`, the first line on every read that touches the file (`@session` + base64), `@data` + base64 and `@end`,
  capped at 256 KiB; `sh -c <asset> whistl-codex index <relPath> <offset> <maxBytes> <blockBytes> <metaMax>` answers the
  same way with the prompt index above in `@data`. Paths are relative to the sessions directory and validated as
  `YYYY/MM/DD/rollout-*.jsonl`. The command writes nothing and needs only POSIX `sh` builtins plus `find`, `sort`,
  `head`, `tail`, `wc`, `grep`, `sed`, `date`, `base64`, `dd` and `awk` (index only) and, on Linux, `readlink`; it does
  not use Python or `jq`. Locate collapses JSON whitespace before
  matching the JSON-escaped cwd, so compact and spaced `session_meta` lines are found alike, and skips rollouts whose
  first line carries `parent_thread_id` or an object `source` so spawned agents cannot fill the window and hide the
  parent. It skips non-interactive `codex exec` rollouts (`source` the string `"exec"`) the same way, so such runs never
  fill the output window or become a fallback candidate; metadata inspection is capped before first-line extraction.
  With no resume hint and a positive terminal creation time, a portable modification-age filter excludes clearly old
  files before the 256-path limit, with a two-day guard for rounding and clock skew; if the remote clock is unavailable
  the scan stays unfiltered. The exact modification-time cutoff still applies to candidates. Discovery can still wait
  when more than 256 potentially recent paths remain; it never guesses past that limit. Exec rollouts stay listed through the PID's own descriptor and an explicit
  resume, so a terminal that itself runs `codex exec` is still read. Any other `cwd`-bearing rollout is kept as a fallback after the exact-cwd ones. On
  Linux, locate checks `/proc/<pid>/fd` for a rollout the terminal's foreground process holds open and marks it
  `@open 1` (the path must still be under the sessions directory); where `/proc/<pid>/fd` is absent (macOS) and `lsof`
  is installed, it reads the same descriptors from `lsof -a -n -P -p <pid> -Fn` (no host or port name lookups) with the same rules;
  `lsof` runs once per locate and never when `/proc` answers. Without either, several same-cwd rollouts stay ambiguous. Codex's TUI may write its rollout through a shared
  app-server daemon, so the foreground process can hold no descriptor of its own and the time/cwd fallback is the only
  path; that fallback must exclude `codex exec` runs to stay unambiguous. Kotlin parses the first line's
  `session_meta.payload` and rejects rollouts with `parent_thread_id` or an object `source` (spawned agents), plus any
  cwd but the terminal's exact one, and in the time/cwd fallback also a `source` of `"exec"`. The
  open-descriptor candidate wins, newest first, so a stale `codex resume <uuid>` in the argv snapshot cannot pull the
  reader back to an older open rollout. Without an open descriptor the loaded conversation is kept; only the first
  discovery consults an announced resume, even for an old rollout. Otherwise the first session must have been created
  no earlier than the terminal (5 s clock skew), and two plausible sessions in one cwd — or a window `@more` cut short
  — are ambiguous rather than guessed. The lookup runs again after 10 s of quiet, independent of the frozen terminal
  status, so a changed descriptor follows `/clear` and a resumed thread under the same PID. Every read carries the
  first line and the reader applies no bytes unless it still confirms the terminal's exact, non-subagent
  conversation; a changed first line with a new id is adopted only after that confirmation and the loaded window is
  discarded instead of merging two conversations. A missing file, a truncation or a first line that no longer
  confirms the terminal resets the session identity and loaded window. The steady state is one `machine.exec` per
  poll, with the same 3 s polling, byte-offset ids, partial-line rule, window and paging as the Claude reader. The
  mapper reads `event_msg.item_completed` (`UserMessage`, `AgentMessage`, `Reasoning`, `CommandExecution`, `FileChange`,
  `McpToolCall`, `ImageView`, `CollabAgentToolCall`, `SubAgentActivity`) and the compaction/interruption/warning/error
  notices; the mirrored `response_item.message` and `reasoning` entries are never shown twice. `response_item` calls
  named `exec`/`exec_command` are the mirror of `CommandExecution` and are skipped; other `function_call`/
  `custom_tool_call` entries and their `_output` results are paired by `call_id`, including interleaved calls, and an
  agent activity whose id is a `call_` id is left to that call stream. The policy depends on the tool family, not on
  which other items happen to be in the current byte window.
- **OpenCode transcript (`machine.exec`, read-only).** OpenCode 2.x keeps its store at
  `~/.local/share/opencode/opencode.db`: `session_v2` (id, parent_id, directory, title, model, times),
  `session_message` (one JSON row per user/assistant/system message, ordered by `seq`), and, from OpenCode v2.4.4,
  `session_part` (per-message parts ordered by `ordinal`, hydrated in one page-scoped `IN` query whenever an assistant
  row has empty or missing inline `content`, with fingerprint and byte size reflecting the hydrated payload). One fixed Python asset,
  `chat/opencode-transcript.py`, is the body of a fixed `sh` trampoline:
  `sh -c 'command -v python3 >/dev/null 2>&1 || exit 127; exec python3 -I -c "$@"' <label> <body> <db> …`. The spawned
  program is therefore `sh`, which exists even when the interpreter does not, so a missing `python3` is a real exit 127
  instead of hc's `spawn_failed` error before any `ExecResult` exists. Every value after the body is a separate positional
  argument: `<db> poll <title> <cwd> <sinceTime> <sinceSeq> <limit> <knownSessionId> <minCreatedMs> <untitled>
  <strictTitle>`, `<db> earlier <sessionId> <beforeSeq> <limit>`, `<db> from <sessionId> <firstSeq> <limit>` (rows from
  `firstSeq` on, oldest first) or `<db> index <sessionId> <afterSeq> <limit>` (prompts only). The script expands a
  leading `~` with the remote `HOME`, opens an escaped `file:…?mode=ro` URI, sets `query_only` and `temp_store=MEMORY`
  (a read must not leave a temporary b-tree on disk), and uses fixed statements with `?` bindings for the title, cwd,
  session id, cutoff, cursor and limit; a title carrying quotes, `%`, `_` or SQL text is data, never SQL. It needs only
  the Python standard library plus its built-in `sqlite3`; there is no `sqlite3` CLI, extra driver, export, temporary
  file or daemon, and nothing is written on the machine.

  The resolved session is the known session id unless one unique title match proves a switch. The `OpenCode` home/untitled
  placeholder is shared by home and every untitled session, so neither a NULL-title row nor a cached id identifies the
  foreground session. Chat clears the loaded conversation and waits without reading the store until a real title arrives;
  the script also returns no session for the placeholder flag. A no-session answer drops the loaded conversation. The terminal's `OC | <title>`
  (a trailing `…`/`...` matches by prefix, as in the fixed `titleClause`) is looked up in the foreground
  cwd when one is known, preferring the exact directory; exactly one match is adopted, so `/new` and `/resume` under one
  PID are followed when the title changes. A fresh reader requires a recognized named `OC |` title and a unique title match until attributed, including after a
  PID replacement or when the PID is absent. A recognized, materially different title, including one following the
  placeholder, clears the window and cursors before the next read and also requires a unique title match until resolved;
  zero or multiple matches and transient errors cannot reuse the previous session or the cwd/time fallback. While waiting
  strictly, only a recognized named `OC |` title can be queried; arbitrary or bare titles cannot resolve the session. Otherwise the known id stays on a missing or ambiguous title match. The production reader never uses a cwd/time fallback before attribution; the script retains that fallback for legacy non-strict invocations. With a known cwd, a session in
  another workspace is never chosen, and `parent_id` must be null, so a child of another conversation is never selected;
  without a cwd the title may still select its session. A changed id discards the old
  window. A backward page binds the loaded session id and a `seq < beforeSeq` cutoff, so it keeps the same conversation
  and its stable item ids.

  The command prints one JSON document. It returns at most 256 KiB per call, measured as UTF-8 bytes of the serialized
  document including the clipped session metadata, every JSON escape, the row separators and the trailing LF. Session
  `title`/`directory` are clipped to fixed caps (256/1024 characters) before serialization, so no stored title can own
  the frame. Long message strings are clipped recursively while keys, list lengths, row identity, the row's original
  fingerprint/byte length and the tool `status` survive; a pathological row that still does not fit travels with
  `data: null` so the cursor can move past it. The forward query is bounded and ordered by the explicit continuation key
  `(time_updated, seq)` — where, on OpenCode v2.4.4+ stores with `session_part`, `time_updated` is the effective
  maximum of `session_message.time_updated` and the message's `session_part.time_updated` so late part updates after a
  subsequent row (such as `idle`) are still selected; it selects rows after the returned pair with `?` bindings, plus the equal-time boundary row so a
  change that kept both `seq` and time is visible, and a page stopped by the byte cap sets the cursor to the last
  completed row, so the next poll resumes at the first omitted row. Rows sharing one `time_updated` still advance by
  `seq`; the boundary row is replayed idempotently, and its fingerprint lets the app replace it. `more` is true while changed rows remain unsent, and an incremental `refresh()` drains up to four frames per poll while `more` is true and the cursor advances. Item ids are
  `seq * 4096 + part`, and an assistant row's thinking, text and tool parts keep their own indexes. The mapper reads
  `user.text`, assistant `content` parts (`reasoning`, `text`, `tool` with embedded `state.status` and
  `state.content`/`error`), and the `error`/`idle`/`compaction` notices; harness wrappers and `/models`/`/effort` echoes
  are filtered, a corrupt row is skipped and never fails the read.

  Backward pages advance from the lowest `seq` actually read, not from the first visible item: a page made entirely of
  corrupt rows still moves to the older valid messages instead of repeating itself, and `has_earlier` is the script's
  answer about rows below that cursor. `later` and `seek` use the `from` mode: the rows after the newest `seq` read, or
  the page that starts at the prompt's `seq`, which must still map to that prompt; `more` says whether the window stays
  detached. The poll's continuation key does not move while detached, so the first poll after the window is live again
  replays what changed meanwhile, and a changed row older than the window is left to a backward page. The steady state
  is one `machine.exec` per poll, with the same 3 s polling, caps, trimming rule and four-command limit as the JSONL
  readers. A SQLite database in WAL mode whose `-wal`/`-shm` sidecars are absent is not opened: `mode=ro` would create
  them, so the command reports a recoverable waiting state and the 3 s poll retries after the writer recreates them. If
  the writer closed and the sidecars stay absent, the state keeps waiting rather than creating them. The check is
  immediately before the open and is not atomic with a writer closing in that instant; if that race
  happens SQLite may still create the missing sidecars, which is the documented limitation of read-only WAL access
  (https://sqlite.org/wal.html#read_only_databases). `immutable=1` is deliberately not used because the database is live
  and may change while the writer runs. A missing `python3` is a real exit 127 from the fixed `sh` trampoline (never a
  `spawn_failed` RPC, because `sh` itself starts), confirmed by the fixed `sh -c 'command -v python3 … || exit 127'`
  probe; that maps to Unsupported with its own English/Portuguese reason and no Retry. A host where even `sh` cannot be
  spawned remains a Retryable read error. A broken database, a timeout, a truncated result or any other failure also
  remains a Retryable read error. A timeout or cancellation is never turned into an empty conversation.
- **Antigravity transcript (`machine.exec`, read-only).** Antigravity keeps one JSONL conversation per UUID under
  `~/.gemini/antigravity-cli/brain/<uuid>/.system_generated/logs/`, as `transcript_full.jsonl` when the CLI wrote it,
  otherwise `transcript.jsonl`. One fixed POSIX `sh` asset, `chat/antigravity-transcript.sh`, has three modes and every
  value is a positional argument:
  `sh -c <asset> whistl-antigravity locate <cwd> <created_ms> <session_hint> <pid> <max_candidates> <current_path>
  <hint_priority>`, `sh -c <asset> whistl-antigravity read <relPath> <offset> <maxBytes> <endOffset>` and
  `sh -c <asset> whistl-antigravity index <relPath> <offset> <maxBytes> <blockBytes>`, which answers like `read` with
  the prompt index above in `@data`. The cwd may
  be empty when the core omits it. `hint_priority` is `1` for a strong resume hint and `0` for a caller that knows only
  a weak initial-argv reading. Every resume flag is process-start information, because the kernel argv normally does not
  change after `/resume` in the TUI; the reader sends `1`, so a valid hint whose transcript is not written yet waits for
  its UUID, while the locate order still puts a descriptor or loaded conversation first. Locate returns `@candidate`,
  `@open`, `@hint`, `@created`, `@mtime`, `@size`, `@cwd`, `@more` and `@end`; read returns
  `@file missing|direct`, `@size`, `@fileid`, `@start`, `@data` + base64, `@end`, or
  `@error nobase64|nohome|badpath`. Paths are relative to `brain` and validated as
  `<uuid>/.system_generated/logs/transcript(_full)?.jsonl`.

  Identity has a fixed priority: a conversation the foreground PID holds open (a `presence/<uuid>.lock` outranks a
  `conversations/<uuid>.db`, which outranks a brain file — Linux `/proc/<pid>/fd`, or macOS `lsof` only when `/proc` is
  absent and lsof is installed); the conversation already loaded, which stays even when the descriptor that confirmed it
  disappears and is never cleared just because the static argv differs; a resume UUID from the CLI's own
  `--conversation`/`--resume`/`-r` flag in the process argv, which is process-start information and only decides the
  first locate when no descriptor or loaded conversation exists; then the verified metadata fallback. A UUID in a prompt,
  another argument, a label (`whistl.name`, `whistl.space`), the display name or the dynamic title is never a session
  hint. The fallback opens `~/.gemini/antigravity-cli/conversation_summaries.db` read-only, keeps only root
  conversations (empty `parent_conversation_id`), decodes each `workspace_uris` file URI and compares the local path by
  equality, and
  requires the transcript's birth time to be no earlier than the terminal (5 s clock skew). It never searches transcript
  text. The optional helper uses `python3` with `mode=ro&immutable=1`; because that option ignores a live WAL, it
  emits nothing while `-wal` has bytes or a `-journal` exists (it waits briefly for a checkpoint), and it confirms the
  database's device, inode, size and nanosecond mtime/ctime are unchanged across the query before emitting. It creates
  neither a WAL nor a journal/sidecar; without `python3` the hint, descriptor and read paths still work and only the
  metadata fallback is unavailable. Two
  equally strong open descriptors or plausible conversations wait instead of guessing by glob order or mtime, and a
  fallback window the command cut short is ambiguous. A descriptor or a valid resume hint that names a transcript not
  written yet waits for that UUID rather than adopting another cwd. The full transcript replaces the compressed one when
  it appears, and a changed path or UUID discards the loaded window instead of merging two conversations.

  Every read carries the device and inode; a replaced file (even at the same size) or a shrink is read again from its
  tail. A trailing partial line does not advance the cursor, and item ids
  are `line byte offset * 4096 + part index`, so a backward page keeps every id on screen. The steady state is one
  `machine.exec` per poll, with the same 3 s polling, window and paging as the Claude reader. The mapper reads
  `USER_INPUT` (harness XML removed and `/model`/`/effort` echoes filtered),
  `PLANNER_RESPONSE`/`EXECUTOR_RESPONSE`/`MODEL_RESPONSE` (thinking,
  tool calls and assistant text), `GENERIC` results, `ERROR_MESSAGE`, `WARNING_MESSAGE`/`SYSTEM_WARNING` and the
  `CHECKPOINT` compaction; `SYSTEM_MESSAGE` injected context is skipped. Installed transcripts carry no call ids: one
  `GENERIC` result follows each announced call in call order, and that order is the only id-less pairing the format
  proves. A result carrying a `tool_call_id` is paired only with the call of exactly that id; an unknown id is never
  paired with another call. A corrupt line is skipped and never fails the read. The command writes nothing, needs only
  POSIX `sh` builtins plus `head`, `tail`, `wc`, `stat`, `base64`, `sleep`, `dd` and `awk` (index only) and, on
  Linux, `readlink`; `python3` is optional and used only for the read-only metadata fallback.

- **The chat harness matrix (current control).** Only the four adapters above are read, and only they enter a reader
  poll. The Claude Code adapter recognises `claude-code`/`claude`, Codex recognises `codex`, OpenCode recognises
  `opencode`, and Antigravity recognises `antigravity`/`agy`/`antigravity-cli`. Every other `KnownAgents.table` entry —
  Gemini CLI, Cursor Agent, Aider, Goose, Amp, Crush, Qwen Code, GitHub Copilot, Droid and Cline — enters Chat with
  `NoAdapter` and its canonical display name; an unknown program uses its own basename bounded and stripped of control
  characters; a plain shell or generic runtime gets the generic reason. The foreground PID owns the identity: a terminal
  whose original argv is `claude` but whose foreground process is `bash` is not read, while a wrapper that `exec`s
  another harness is followed and replaces the reader under the same PID. Only the program position is inspected
  (executable, shell command word, `env`/launcher argument or runtime script); words after it, including a prompt that
  names another agent, stay data. A partial foreground with only a PID leaves a positive `status.app` in charge, while
  a known foreground name or argv overrides it. The terminal's Whistl name and dynamic title are never a harness name.
  Unsupported agents never wake the read poll, never open a reader and never call `machine.exec`; their reason is an
  enum plus a formatted name in the screen's locale. OpenCode without `python3` keeps
  its own `MissingPython` reason and no Retry while that harness is current; changing the harness clears that reason.
- `terminal.interrupt`, `terminal.kill`, `terminal.rm`, `terminal.label`.
- `machine.exec {argv, timeout?}` → `{code, stdout, stderr, timed_out, truncated}` where **stdout/stderr are base64**.
  The optional process timeout is in seconds.
- `doc.get {name}` → `{value, version}` (version 0 = never written).
  `doc.set {name, value, version}` is compare-and-set: a stale version fails
  with `error.data.kind == "conflict"`. Always read–modify–write with retry.
- Errors: JSON-RPC `error{code,message,data{kind,hint}}`; `kind` is stable
  (`not_found`, `conflict`, …). Map kinds to typed exceptions.
- Terminal `status` ∈ idle, working, done, blocked, error, or null for plain
  programs; `state` ∈ live, finished.

### 5.1 Framed mode (phase 8 P0; measured on hc 0.1.14 on the rpi5)

Fixtures: `hello_framed.json`, `attach_result.json`, `attach_frames.bin`
(layout in `docs/protocol-fixtures/README.md`), `attach_resize.json`,
`attach_window.json`, `attach_close.json`, `attach_needs_framed.json`,
`frame_kinds.json`. Capture and recording: `tools/framed-capture/`.

- **Switch.** `hello {"framed": true}` on a line connection, as id 1. The reply is
  one JSON line with `"framed": true` (`features` includes `framed` and `attach`).
  From the byte after that line's newline the connection carries frames only; a
  JSON line sent after the switch gets no reply. `terminal.attach` on a connection
  that is not framed fails with `kind: needs_framed`.
- **Frame.** `channel u32 LE | kind u8 | length u32 LE | payload[length]`, one
  after another, no separator. Channel 0 is the JSON-RPC channel: kind 0 carries
  one request or reply, without a newline; ids go on from the hello (the first call
  is id 2). Another channel is one terminal's stream.
- **Length cap.** A header that declares more than 16 MiB (16777216 bytes) is
  refused as soon as the header is read, before its payload is buffered. The
  connection fails with `FrameTooLarge`. A frame may arrive split across reads; a
  stream that ends inside a frame fails with `TransportLost`, and one that ends
  between frames is fine.
- **Attach.** `terminal.attach {terminal, cols, rows, display?, history?}` (cols and
  rows are u16; `display` is `{fg, bg, cursor, cell: [w, h]}` with null fields left
  out) replies `{"channel": N, "terminal": {…}}`. Channel N then carries the first
  paint, then the live bytes. The official client fills `display` from the outer
  terminal's answers to OSC 10, 11 and 12 and CSI 16 t (its request holds the
  answers as sent).

| kind | name | sent by | payload |
|---|---|---|---|
| 0 | DATA | both | core → client: the program's bytes (first paint, then live output). Client → core: keys and pasted bytes. |
| 1 | CREDIT | client → core | u32 LE: the DATA payload bytes the client has handled. Sent after each DATA frame, with that frame's length. |
| 2 | CLOSE | both | Client → core: detach, empty payload; the core answers with an empty CLOSE and ends the stream. Core → client, when the program ends: JSON `{"exit_code", "finished_ms", "reason", "signal"}`, with `reason` `exited` (exit code set) or `killed` (signal set). |
| 3 | RESIZE | client → core | u16 LE cols, then u16 LE rows. The core sends no frame back; it emits a `size` event on the events stream. |
| 4 | FOCUS | client → core | one byte: 0 focus out, 1 focus in. The core writes `ESC [ O` or `ESC [ I` to the program only while it has DECSET 1004 on. |
| 5 | FACTS | client → core | JSON `{"fg", "bg", "cursor", "cell": [w, h]}`, the shape of `display`. The official client sends it after a resize, when its answers have changed. The core answers later colour queries with the new value: `#112233` came back as `rgb:1111/2222/3333` (before it, `rgb:ffff/ffff/ffff`). |

Kinds not in the table are not sent by the core. The client passes them on as they
arrive, and the session skips and counts them without keeping the payload
(`skippedFrames`), so the stream stays in step.

- **CREDIT.** The core may run ahead of the client by a window: 262144 bytes
  (256 KiB) of DATA payload before any CREDIT. Each CREDIT n adds n to the
  allowance: 100000 granted released exactly 100000 more bytes, and the rest of a
  flood arrived as soon as it was granted. The credit is per channel, for DATA
  from the core only: the core never sends CREDIT, and 307200 bytes of keys sent
  as DATA were accepted without any credit back (`attach_window.json`).
- **Failures.** A refused attach is `needs_framed` (`attach_needs_framed.json`).
  A hello reply without `framed: true` leaves the connection in line mode.
- **Not measured yet.** `events.subscribe` in framed mode: the schema says its
  events arrive on a channel with credit. Phase 8 P1 measures it before the app
  relies on it.
- **The app's use (phase 8 r3).** Each open Agent screen holds one framed
  connection of its own: one more `hc connect` exec channel on the machine's
  SSH session, so the command and events channels are untouched. The stream
  sends `hello {framed: true}`, then `terminal.attach {terminal, cols, rows,
  display}` with the pane's size in cells and the viewer's colours (`display`).
  The first paint (and the live bytes) go to the emulator; each DATA frame is
  credited once the emulator has taken it. A pane-size change sends RESIZE with
  the new cols and rows (u16 LE each). When the machine's connection is lost,
  the stream is closed and the screen shows offline; when the connection is
  back, the stream attaches again with `resumed: true`, and the emulator keeps
  the screen it has (decision(assumed): a resumed attach carries no first
  paint). The stream's log lines carry the channel, the size and whether it
  resumed, and nothing else.
- **Core finding: programs that read keys on their command line (hc 0.1.14).**
  `terminal.send` (and `hc send`) pastes the text but does not drive vim's
  command line: reproduced with no app attached, `hc send <t> ':q!'` leaves vim
  on `:q!:q!` and vim keeps running, and `hc keys <t> enter` does not run it
  either. This is a herdr-core behaviour, not a Whistl bug; the app's Send path
  is unchanged. To be reported to the core. In the same runs htop took `q`
  from Send without trouble, so the fault is specific to the command line.
- **Unverified against hc 0.1.14.** `terminal.attach` with `resumed` is sent by
  the app; hc 0.1.14's schema for that field was not read in this round (the test
  host had no hc; see the phase 8 r3 report). A core that refuses the field makes
  the app attach plainly after the next drop, and the emulator still keeps the
  screen.

Installed agents: herdr-core has no API for it (Herdr desktop does it itself).
Run `machine.exec ["sh","-lc", <script>]` with the list of agents the app knows
(claude, codex, gemini, agy, opencode, cursor-agent, aider, goose, amp, crush,
qwen, copilot, droid, cline), each checked with `command -v`, at most once a
minute per machine. The list lives in one Kotlin table (`KnownAgents`) with
display name and argv, and the script is built from that table so the two cannot
drift.

Detection is a probe, not a whitelist: whatever the script reports is offered,
and a name outside the table is labelled and started by its own command. Dropping
unknown names is how a machine with five CLIs showed only the two that happened
to be in the table.

### Spaces: `herdr-app` is the single source of truth (0.7.7)

The desktop keeps its spaces in `herdr-app` on each machine's core. Whistl
reads and writes that same document via `doc.get` / `doc.set` compare-and-set
and keeps a copy in `SpacesCache` for offline display. Its top-level JSON
contains only `spaces`; every space has `id`, `name`, `folder` and `tabs`:

```json
{ "spaces": [ { "id": "sp_<16 hex>", "name": "web-app", "folder": "~/code/web-app",
  "tabs": [ { "id": "tb…", "name": "Claude Code", "root": { … } } ],
  "spaces-plus": { "pinned": true, "locked_folder": "/abs/path" } } ] }
```

- **Every write is raw-preserving.** Each space object stays a raw
  `JsonObject`: writes preserve `tabs`, per-tab `root`, unknown tab fields,
  unknown space fields on both mutated and untouched spaces, and unknown keys
  inside `spaces-plus`. No extra top-level key is ever written. A new space
  appends `{ "id", "name", "folder", "tabs": [] }`. Identity is always the
  `id`; duplicate folders are distinct spaces.
- **Array order is manual order.** `SpaceRecord.order` is the space's index in
  `herdr-app`'s `spaces` array. Move up/down swaps the raw object with its
  neighbour inside the same pinned group, preserving `SpaceOps` semantics.
  Rename updates `name`; close kills the live terminals belonging to the space
  then removes it from the array (and it never comes back); create appends.
- **Pin and effective location are `spaces-plus`.** `spaces-plus.pinned` is the
  pin: `setPinned(true|false)` updates that key inside the space's `spaces-plus`
  object, keeping any other keys there. On read, pinned iff
  `spaces-plus.pinned == true`; absent or `false` is unpinned. While the space
  is pinned, the desktop's `spaces-plus` mod may write
  `spaces-plus.locked_folder` (a non-blank string; the key exists only while
  pinned, and absent, blank or another type means no lock). A pinned space's
  effective location is that locked folder; otherwise it is the document's
  `folder`. `SpaceRecord.folder` holds this effective location, so the folder
  probe, cwd matching, Git status, the header and `FolderState` all follow it;
  the document's raw `folder` is never overwritten with a lock or a live path.
  When the pin state changes, Whistl removes `locked_folder` in the same write
  so a lock from an earlier pin cannot come back on a later one; pinning an
  already pinned space leaves it. Whistl never writes a `locked_folder` value.
  The `spaces-plus` mod is optional: without it, or with a version that does not
  write `locked_folder`, there is no lock and launches use the live terminal's
  cwd then the space's `folder`, while Whistl's pin still lives in the document
  and the desktop preserves it.
- **Unnamed spaces** use the desktop's rule: `defaultSpaceName(folder)` for a
  non-blank folder, falling back to the `id` only when both name and folder are
  blank.
- **One-time legacy migration.** On refresh, if the old `whistl` document
  (`{ "v": 1, "spaces": [ { "id", "name", "folder", "pinned", "order" } ] }`)
  has no `"migratedToHerdrApp": true` and a non-empty `spaces` array, each
  legacy space whose id is not already in `herdr-app` is appended with its
  `sp_...` id, name, folder, `tabs: []`, and `spaces-plus.pinned = true` when
  it was pinned; duplicate folders are preserved. The legacy document is then
  marked `"migratedToHerdrApp": true` via CAS while keeping its old spaces and
  unknown fields, so old Whistl clients keep working and new Whistl never
  treats `whistl` as authority again — closing a migrated space cannot
  re-import it.
- **The tab map is kept per machine, in memory.** One successful read gives
  `spaces[].tabs[].id`, their owning `spaces[].id` and their names; the owner
  and the name published together come from the same read. A failed read keeps
  the last map. It is never written to the document.
- **Matching precedence** is: `whistl.space` / `herdr.space` by space id;
  `herdr.tab` through the tab map; then `cwd` (exact folder first, then the
  deepest folder that is a prefix); else, for a sub-agent (`parent`), the
  space its parent/ancestor resolves to on the same machine (cycle-guarded);
  then no space. The Agents list's `All` / status chips show terminals bound
  to a doc space plus their sub-agents; a terminal whose space was closed is
  under `No space`.
- **Starting an agent** writes both `herdr.space=<id>` (so the desktop creates
  a new tab in that space, or attaches to `herdr.tab=<tab id>` when given) and
  `whistl.space=<id>` for compatibility. Agent pinning uses the shared
  `herdr.pinned` terminal label (`"1"` pinned, `""` unpinned); the old local
  pin store is migrated once onto matching live terminals.
- **An unknown desktop label asks for one immediate refresh.** When a terminal
  arrives with a `herdr.space` or `herdr.tab` that resolves to no known space
  on its machine, the app requests one re-read of the documents, deduplicated
  per (machine, label). The space then appears without waiting for a `doc`
  event, and a label the desktop's document does not hold cannot cause a
  refresh loop.

## 6. Security (non-negotiable)

- SSH via **sshj** with strict host-key checking: trust on first use only
  after the user confirms the fingerprint; a changed key blocks the connection
  with a clear warning (never auto-accept). Pinned keys stored per machine.
- Client key: Ed25519 generated on device. Private key and any saved password
  encrypted at rest with an AES-256-GCM key in the **Android Keystore**
  (non-exportable). Never logged, never in backups
  (`android:allowBackup="false"`, `dataExtractionRules` excluding everything).
- No `INTERNET` traffic except SSH to user-configured hosts and the update
  check the user asks for. No analytics, no crash reporters, no third-party
  network SDKs.
- **Updates are verified twice before they are offered (§2 Screens, Settings).**
  The newest release is read over HTTPS from `api.github.com`; only the asset
  `herdr-whistl-<version>.apk` with its published `.sha256` beside it is a
  candidate, and a link that is not HTTPS is refused. The download is capped at
  32 MB and its SHA-256 is computed while it streams. Before anything is
  installed, the APK's signers must be **exactly the signers of the installed
  app**, read from the file with `PackageManager` — so a tampered release page,
  a wrong checksum or a swapped file cannot produce an installable APK, because
  the installed app already knows its own key. Any mismatch deletes the file;
  the user is told which check refused it. The file reaches the installer
  through a `FileProvider` restricted to `cache/updates`, and the system still
  asks the user to allow installs from this app.
- Shell injection: never build shell strings from user input. `argv` arrays
  only; the one `sh -lc` script for detection is a constant.
- Validate inputs: host (hostname / IPv4 / IPv6), port 1–65535, user
  (POSIX name chars), space folder (no NUL / newlines), names length-capped.
- Release build: R8 minify + resource shrinking, `debuggable=false`,
  cleartext disabled by network security config, `FLAG_SECURE` optional
  setting is out of scope.
- SSH crypto provider: sshj uses the bundled BouncyCastle, under the name `BC`,
  on every API level (`minSdk` stays 26). It is inserted at position 1, which
  replaces the platform's own `BC`: a stripped copy with no X25519, so sshj's
  key exchange (`curve25519-sha256`) cannot run on it (phase 7 r1c).
- Connection failures are classified by their cause, not their message (see
  `core/ssh/FailureStage.kt`). Only a network failure is "could not reach the
  machine", and it goes offline with a retry. A refused port, a login refusal,
  an unsupported core and a failure inside the app are errors that do not retry
  on their own. A failure inside the app is never shown as "could not reach".
- A missing `hc` on the login (the `hc` channel exits with status 127, "command
  not found") is `CoreMissing`: "herdr-core not found", an error with no automatic
  retry, and the install hint (phase 7 r3). The status is read after a bounded
  wait of 2 s, since it can arrive after the end of the stream (phase 7 r8).
- A failed `printenv HOME` probe for a space is `HomeUnreadable` ("Could not read
  the machine’s home folder just now. It is tried again the next time the space
  is read."): it is not remembered for the connection, so the next read tries again. Only a real empty HOME is "no home", which is kept for the
  connection (phase 7 r4).
- Logs: a `Log` wrapper that is a no-op in release; never log terminal text,
  hosts or credentials. Because release logs nothing, a release build cannot
  diagnose a failure inside the SSH stack: the failure stage the user sees is the
  only signal there. The internal-failure log line holds class names only, in
  debug builds.

## 7. i18n

All user-visible text in `res/values/strings.xml` (English, default) and
`res/values-pt-rBR/strings.xml`; positional args (`%1$s`); `<plurals>` for
counts. Per-app language via `AppCompatDelegate.setApplicationLocales` and
`res/xml/locales_config.xml`. No hard-coded user-visible strings in Kotlin
(lint `HardcodedText` / `SetTextI18n` as errors). Product names (Claude Code,
Codex…) and key glyphs (Esc, ↑) are not translated.

## 8. Quality gates

- `scripts/gradle check assembleDebug` passes (unit tests + Android lint, lint
  warnings as errors for i18n, a11y and security categories).
- Unit tests: domain logic, ViewModels (with fakes), HcClient against the
  recorded fixtures, KnownAgents parsing, input validation, doc
  read–modify–write conflict retry, shortcut key editing.
- Screenshot tests with **Roborazzi** (Robolectric, JVM) for every screen in
  dark and light, en and pt-BR. Goldens in `app/src/test/screenshots/` are
  recorded with `scripts/gradle recordRoborazziDebug` and compared by
  `scripts/gradle check` (and `verifyRoborazziDebug`); a differing frame fails
  the build. Goldens are recorded on macOS and fonts rasterise per platform, so
  the comparison runs on macOS only (CI: the macOS `screenshots` job).
- KDoc on public types and non-obvious functions.

## 9. As built

- **Known limit: the emulator loses one line on a row shrink (phase 8 r3).**
  `io.github.johnan:terminal-core` 1.0.8 drops the line directly above the
  cursor when the screen shrinks in rows: measured on the device, a 24-row
  screen with 500 lines and the cursor below them, shrunk to 12 rows, loses
  `line 0499`; the rest of the history is kept in order. The device test
  `aResizeMidStreamKeepsTheTextAndTheNewLines` pins exactly that loss, so any
  other loss, a reordering or a duplicate fails it, and a change of the engine
  that fixes or moves the loss shows up there too. Accepted for this round and
  documented here; it is not worked around in Whistl.
- **Terminal emulator (phase 8 r3).** `io.github.johnan:terminal-core:1.0.8`
  (Apache-2.0, pure Kotlin, no native code). Its classes are compiled for Java
  21, so the JVM 17 unit tests cannot load them: `core/vt/JohnanEngine.kt` is
  the only file that imports it, behind the `VtEngine` seam. The cell mapping,
  the xterm palette (`core/vt/Xterm256.kt`) and the history cache are pure
  Kotlin and run in the JVM tests on a scripted engine. The engine's own
  behaviour runs as instrumented tests on the device (`app/src/androidTest`,
  `scripts/gradle connectedDebugAndroidTest`), on the recorded attach streams in
  `docs/protocol-fixtures/`.
- **The alternate screen exposes the main scrollback (phase 8 r3 follow-up).**
  While the alternate screen is active, `terminal-core` 1.0.8 keeps returning
  the main screen's scrollback from `snapshotScreenState()`. A frame built from
  it carried stale shell history above htop or Claude Code, so the Agent screen
  read it as scrollable history and the drag stopped paging the program.
  `VtSnapshot.alternateScreen` now carries
  `ScreenBuffer.isUsingAlternateScreen()`, and `VtScreen.frame` leaves the
  history out while it is set; the engine keeps it, so it comes back when the
  program leaves the alternate screen. The device test
  `theAlternateScreenIsReportedAndHidesTheMainHistory` pins the engine side, and
  `VtScreenAlternateTest` and `AgentAlternatePagingTest` pin the frame and the
  drag.

Implementation choices that this spec does not pin down (tilde resolution, the bundled BouncyCastle
as the SSH provider on every API level, the recorded `terminal.interrupt` fixture, screenshot platform, release signing) are recorded
in `docs/IMPLEMENTATION-NOTES.md`. Contributions follow `CONTRIBUTING.md`.

## 10. Limits

**Check limits** in an agent's action sheet asks the machine the agent runs on, because the
credentials — and therefore the limits — belong to the machine, not to the agent. The app ships
`app/src/main/assets/limits.py` and runs it over the core's `machine.exec` as
`python3 -c <script>`; nothing is installed or written on the machine. The script prints one JSON
document with a `providers` entry per provider it asked (`claude`, `codex`, `antigravity`,
`opencode`). A provider that answers has `ok: true` and its windows; one that cannot is kept with
`ok: false`, a human-readable `error`, and — when the app can explain the failure — a stable
`error_code`. The last good answer is cached on the machine
(`~/.cache/agent-limits/<provider>.json`, seven days) and returned with `cached: true` when a fresh
ask fails, so a temporary failure does not erase the numbers.

**Claude's long-lived token.** Claude Code's own login is a short-lived token the CLI rotates, and
an SSH session usually cannot read or renew it. The reliable source is the long-lived token made by
`claude setup-token`, written once to `~/.config/agent-limits/claude-token` (or exported as
`CLAUDE_CODE_OAUTH_TOKEN`). The script tries that token first, then every
`~/.claude/.credentials.json` on the machine, then the macOS Keychain. A Claude limit failure
carries one of three codes: `claude_token_setup_required` (an account exists but no token is
readable), `claude_not_configured` (no account and no token), and `claude_token_expired` (a token
was found, but every attempt was refused with HTTP 401 or 403). All three name
`claude setup-token` and that file; none claims the machine is signed out, because a login in
another home is still a login. A non-auth HTTP failure (429, 5xx) keeps its HTTP error and carries
no code.

**Reading the failure.** In the sheet, pending setup (`claude_token_setup_required`,
`claude_not_configured`) is a neutral notice in the `dim` colour; an expired token
(`claude_token_expired`) is a warning in `working`; any other failure, and any provider that sent
no code, is an error in `blocked`. The words and the colour both keep "setup is still pending"
apart from "the query really failed".

**The 90% alert.** With notifications enabled, a provider window that reaches 90% used (10% or
less left) is announced on the **Usage limits** channel: the machine's name, the provider, the
window and how much remains. It is posted once per machine, provider, window and reset cycle —
the reset time identifies the cycle — so a new cycle alerts again, and a window that drops below
90% re-arms before crossing it again. An offline or failed answer neither alerts nor forgets:
coming back does not repeat a notification already posted.
