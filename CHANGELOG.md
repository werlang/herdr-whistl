# Changelog

All notable changes to Herdr Whistl. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.19.0] - 2026-12-29

### Added

- **Every prompt of the session, one tap away.** The list beside the pinned prompt is now a sheet with all your prompts,
  including those far above what is loaded, with a search field. Picking one opens the conversation right there, without
  loading everything in between, and a jump in progress can be cancelled.
- **Tool calls take one line.** Consecutive tool calls and thoughts are grouped: "Ran 3 commands, changed 2 files and 4
  more actions", with how many failed and what is running now. Tap to see each one.

### Changed

- **Chat history loads as you scroll.** Earlier messages arrive before you reach the top, without a button, and what you
  are reading stays in place. After a jump into the past, newer messages load the same way on the way down until the
  conversation is live again.
- Reading old messages in a long conversation no longer pauses new ones for good, and staying at the end keeps the
  conversation live however much history was loaded.
- Action labels always carry a number ("Searched code 1 time"), in English and Portuguese.

### Fixed

- Loading earlier messages could stop making progress and never reach the start of a session; it now always advances.
- A very large entry, such as a pasted image or a huge tool output, is shown shortened instead of disappearing.
- Reading a large transcript no longer holds up the interface.
- Loading history of a finished agent no longer makes its "finished" notice flicker.

## [0.18.2] - 2026-12-24

### Fixed

- **Chat no longer loses the final messages when a turn finishes while Whistl is in the background.** Returning to
  Chat after a turn completes now keeps auto-scroll armed when the accumulated batch lands, drains multi-chunk deltas
  in one refresh across Claude Code, Codex, Antigravity and OpenCode (up to 4 frames / ~1 MiB), wakes immediately when
  an agent transitions from Working to Done/Idle or reappears after reconnecting, runs one final transcript read before
  marking a finished terminal `Finished`, stops discarding Claude/Codex/Antigravity reads on terminal title spinners,
  reports `TransportLost` on half-open chat exec sockets, and tracks `session_part.time_updated` on OpenCode 2.4+ so
  late assistant parts written after an `idle` row stay visible.

## [0.18.1] - 2026-12-20

### Fixed

- **Pinned spaces start agents in their locked folder.** A pinned space now opens new agents in the folder the desktop
  locked for it instead of falling back to the space's old stored folder. Unpinned spaces, and pinned spaces without a
  locked folder, prefer a live terminal's working folder and then the space's folder. The desktop needs the matching
  spaces-plus 0.4.0 for the lock to be visible.

## [0.18.0] - 2026-12-18

### Changed

- **Model control rebuilt with effort slider and live model catalogs.** The Agent action sheet now says "Change model" /
  "Alterar modelo". Opening it lands on an effort slider with a large handle that applies on release and closes the
  popover, with a searchable model list on a second screen (or shown directly when a harness has no effort levels).
  Model lists come from each harness itself. OpenCode now switches models reliably, picks the right provider when
  several offer the same model, shows the effort actually in use, explains when it needs a first message, and waits
  briefly when its catalog is still starting. Claude's follow-up effort refusal no longer shows an effort as applied.

### Fixed

- **Agent renames sync both ways with the Herdr desktop.** Renaming an agent now writes its desktop tab's `name` in the
  core's `herdr-app` document and clears any leftover `whistl.name` label, and the tab's name wins on screen so a rename
  made on the desktop shows immediately. Terminals in no desktop tab (the desktop document is absent, the agent is not in
  a tab yet, or it is a sub-agent) still fall back to the `whistl.name` label, as does a blank tab name; panes in the same
  desktop tab share one name.

## [0.17.0] - 2026-12-16

### Changed

- **Spaces, pins, and agents sync in real time with Herdr desktop.** Whistl now reads and writes the core's
  `herdr-app` document as the single source of truth — opening, closing, renaming, moving, and pinning spaces
  (via the per-space `"spaces-plus"` field) reflect immediately on both clients. Existing spaces from the legacy
  `whistl` document are migrated once by id on first sync.
- **Agents started in Whistl appear on the desktop, and agent pins sync across clients.** New agents carry the
  `herdr.space` (and `herdr.tab` when present) labels alongside `whistl.space`, sub-agents inherit their parent's
  space, and pinning an agent uses the shared `herdr.pinned` core label instead of local device storage.

## [0.16.1] - 2026-12-13

### Changed

- **Model selection moves to the header menu.** The `⋯` menu shows the current model and effort, and its popover
  overlays the conversation below the header. The composer is the text field and Send again, full width for typing:
  the control no longer costs a row (0.15) nor typing width (0.16.0).

## [0.16.0] - 2026-12-12

### Added

- **See what a turn changed.** Under the reply that ends a turn, "Edited 3 files +42 −7" and a chip per file with its own
  counts, read from the edit tools' inputs as the Herdr desktop's agent-chat mod does; failed edits count nothing.
- **Jump between prompts.** With two or more prompts loaded, a button beside the pinned prompt lists them all, newest
  first and numbered, the current one marked; picking one jumps to it.
- **New replies type out.** A reply that arrives while you read the live tail is revealed a few words at a time instead
  of jumping in as a block; anything already seen, or read away from the tail, appears whole.

### Fixed

- A Codex `apply_patch` no longer appears twice (the call and the file-change event), and its row no longer claims
  "Changed 1 file" whatever the patch touched.
- A tool that writes an empty `patch` or `diff` beside its old and new text now counts that text, as the desktop does.
- A tool whose subject is its own name no longer repeats it ("mcp__board__get_item · mcp__board__get_item").
- A prompt pasted with a no-break space or a line separator is listed on one line, and a long prompt no longer wraps
  the prompt list to two lines.

### Changed

- **Model selection stays in the composer.** The model and effort chip sits beside Send in Chat and Terminal.
  Its anchored popover shows catalog notes and current selections, with search for catalogs above six models.
  Opening it leaves the conversation at its existing height.
- **Tool rows say what the call did.** "Ran 1 command", "Changed 2 files", "Searched code 1 time", in the present tense
  while the call runs, instead of the raw tool name and a running/done word.

## [0.15.0] - 2026-12-07

### Added

- **Switch a running agent's model from its own screen.** A model chip above the composer, in both Terminal and Chat,
  opens a curated catalog for Claude Code, Codex, Antigravity, Gemini CLI and OpenCode, with an effort row where the
  harness supports it, guarded custom ids for the harnesses that accept them, and a shortcut to each harness's own
  picker. The switch sends one command, waits up to six seconds for the terminal footer to confirm it, and keeps the
  last known model visible while a dialog covers the footer; offline, finished and blocked agents keep the chip but
  cannot switch.

### Changed

- **Chat opens on the current turn.** The first transcript window starts at the most recent user prompt instead of every
  turn the first tail read happened to contain; earlier turns stay one Earlier page away. A tail with no user prompt
  (assistant-only or notice-only) still shows what it has instead of an empty screen.

## [0.14.0] - 2026-12-07

### Added

- **The Chat's pinned prompt follows the scroll.** The strip above the conversation shows the most recent user turn up to where you are: at the bottom it is your last prompt, and scrolling up walks it back through earlier prompts, returning as you scroll down; tapping still jumps to that turn and pauses auto-follow.
- **A small button returns to the bottom of the conversation.** A compact floating button (48 dp target, no row taken from the terminal) appears only in Chat when there is content below, reaches the end of a 220-item window in about 140 ms, re-enables following, and replaces the old "Jump to latest" bar — including when you are reading an earlier page.

## [0.13.0] - 2026-12-06

### Added

- **Full GFM/CommonMark Markdown in Chat UI:** GFM tables with alignment and horizontal scrolling, nested blockquotes, horizontal rules, task lists (`[ ]`/`[x]`) and multi-block/ordered lists, `~~~` fenced code blocks, multi-line paragraphs with hard breaks, strikethrough/nested inline formatting/autolinks/escapes/entities, image attachment cards, and Markdown rendering inside expanded thinking rows.
- **Pinned last user prompt in Chat UI:** compact 2-line sticky strip at the top of the Chat surface across all 4 harnesses; tapping scrolls the prompt to the top and pauses auto-follow until scrolling back to the bottom edge (with `Jump to latest` preserved in detached history).
- **Spaces list sorting & Git probes:** sort menu with 6 modes (`Manual order`, `Alphabetical`, `Priority`, `Uncommitted changes`, `Unpushed commits`, `Last activity`), persisted `Keep pinned spaces first` toggle, and batched `machine.exec` Git status probes.

### Fixed

- **Active agents no longer swap places incessantly on the Agents and Space Detail lists:** `stampChanged` now updates recency only on terminal appearance or `state`/`status` transitions, ignoring high-frequency metadata churn (`title` spinners, `foreground`, `turn`, `keep`, `labels`) and repeated identical statuses while keeping pinned/attention ordering intact.

## [0.12.3] - 2026-12-05

### Fixed

- **OpenCode Chat renders agent replies again on OpenCode v2.4.4+.** Since OpenCode v2.4.4, assistant responses are
  stored in `session_part` rows rather than inline in `content`, which left OpenCode Chat blank. The reader now
  hydrates text, reasoning and tool parts from `session_part` while keeping compatibility with older stores; sessions
  recorded before the OpenCode update continue working as before.

## [0.12.2] - 2026-12-04

### Added

- **The chat remembers the last view you used.** Choosing Chat (or Terminal) on an agent becomes the starting view for
  the next agents you open, and the choice survives restarting the app. An agent whose harness has no transcript still
  opens in Terminal, so the shell is never hidden, while the Chat preference stays saved for the next agent that supports
  it.

### Changed

- **Chat renders the text it receives, and renders more of it.** Heading lines, bold, italic, inline code, indented lists
  and fenced code blocks (with a language header and horizontal scrolling instead of truncation) are formatted; links are
  tappable only for `http`/`https`, so a relative path or another scheme stays plain text. User and agent turns keep their
  line breaks, and clipping is surrogate-safe across the Claude, Codex and Antigravity mappers, so emoji and wide glyphs are
  no longer split.
- **Chat style follows the desktop agents.** Your turn sits on the right in a subtle tonal card, the agent answers at full
  width instead of a heavy bubble, code blocks carry a header, and the thought and tool rows are compact and secondary —
  all with the app's existing theme tokens, light and dark.

### Fixed

- **The status filters on the Agents tab counted zero.** The app only understood the object form of a `status` payload, so
  agents reporting the flat `{"app","state"}` shape (and statuses in a different case) fell out of every status chip while
  "All" kept working. Both shapes are accepted now, an event without a status no longer clears a known one, and each chip's
  count matches the rows it shows.

## [0.12.1] - 2026-12-04

### Fixed

- **The Codex chat now finds its own session on macOS.** The session locator only knew `/proc/<pid>/fd`, which does not
  exist there, so several Codex agents sharing one folder all looked alike and the Chat stayed on "waiting for the agent
  process to report the session" forever. It now falls back to `lsof -a -n -P -p <pid> -Fn` with the same rules as the
  `/proc` branch (rollout under the sessions root, spawned children skipped), and `lsof` never runs where `/proc`
  answers. `-n -P` also keeps it from reverse-resolving each of the agent's sockets, which cost a DNS round trip per
  locate.

## [0.12.0] - 2026-12-02

### Added

- **A tap on the terminal is a click at that cell.** A full-screen program that asked for the mouse (`mouseTrackingMode`
  other than `None`) now receives a press and a release at the tapped column and row, in SGR form when the program
  enabled it and in the classic `CSI M` encoding otherwise, clamped so the coordinate bytes stay inside a single byte.
  The cell comes from the same metrics that draw the screen — padding, scroll offset and the alternate screen included —
  and a program that did not ask for the mouse receives no bytes at all, keeping the tap as a keyboard request.
- **Hold the terminal to select and copy.** A long press anchors a selection on the cell under the finger, dragging
  extends it, and a floating bar offers Copy and Cancel; Copy writes the exact text of the screen to the clipboard, with
  no trailing padding and no duplicated continuation of a wide glyph. The frame is frozen while a selection is open so
  what is highlighted is what is copied, auto-scroll pauses, and a plain tap closes the selection instead of clicking the
  program. Selection works even where the program never asked for the mouse.

## [0.11.1] - 2026-12-01

### Fixed

- **The New agent button is back for a space that has no folder recorded.** The list only looked at the space's stored
  folder, so a space created with the default `~` — or one of the desktop's spaces that carries no folder at all — hid
  the `+` instead of offering it, even though launching already knew how to use the folder its terminals are working in.
  One placement rule now decides both the button and the launch: a pinned space keeps its locked folder, otherwise the
  deepest live terminal `cwd` of the space is used, and the stored folder is the last resort. The button follows the
  live state without reopening the screen, and an offline machine still blocks it.

## [0.11.0] - 2026-12-01

### Added

- **Agent questions in Chat.** A structured question (`AskUserQuestion`, `ask_question`, `question`,
  `request_user_input`) is no longer an opaque tool row: Claude Code, Codex, Antigravity and OpenCode transcripts map it
  to one normalized `ChatItem.Question` in the position the call occupies, with its options and descriptions clamped to
  two lines. The card shows whether it waits for an answer, was answered — naming the option the transcript identifies —
  or was cancelled by an interruption, in English and Brazilian Portuguese.
- **Answer a question from the phone.** Tapping an option on the live question card sends `down` × index then `enter` on
  the agent's terminal, and `Cancel` sends `esc`, reusing the existing keystroke path. A card accepts one answer, the
  guard is atomic and cleared when the session or reader changes, and nothing is sent in Terminal mode, for a card that
  is no longer the last pending question, or while the terminal is offline.

### Fixed

- **Launching an agent inside a space uses the space's live folder.** The desktop's precedence is now ported: a pinned
  space keeps its locked folder, otherwise the deepest live terminal `cwd` belonging to the space is probed and used, and
  the stored folder is the last resort. A space created with the default `~` — the case where agents opened in the home
  directory — now starts in the project the space is actually working in, and a space with no usable folder stays
  unavailable instead of silently falling back to home.
- **A folder verdict from a dead connection is no longer reused.** Starting an agent requires a path checked on the
  current connection, and a transient probe failure (timeout, unparsable output, unreadable home) is retried once before
  the space is reported unavailable.
- A tool call with no recognisable subject keeps its first sentence as the row title instead of rendering an empty row.
- The OpenCode mapper reads a question from `content`/`output` when its `metadata` object is empty.

## [0.10.1] - 2026-11-29

### Fixed

- OpenCode Chat waits for a uniquely identified session and clears stale messages when the terminal changes sessions.
- Codex Chat can find the interactive transcript behind newer background `codex exec` rollouts, even when the foreground
  process holds no transcript file open.

## [0.10.0] - 2026-11-29

### Added

- **Chat for OpenCode.** The real transcript service registers OpenCode beside Claude Code and Codex. A fixed read-only
  `chat/opencode-transcript.py` reads the local `opencode.db` through a fixed `sh` trampoline that `exec`s
  `python3 -I -c` with separate argv positions and `?` bindings, never the `sqlite3` CLI, an extra driver, an export or a
  daemon. It resolves the session from the TUI's `OC | <title>` (a truncated title matches by prefix), prefers the exact
  foreground cwd, and switches the loaded id only on one unique title match; a sibling update cannot steal a conversation
  with no title evidence, ambiguous fallbacks wait, and two indistinguishable sessions are not guessed. `/new` and
  `/resume` under one PID still follow the changed title, and an in-flight read for the old title is discarded. The user,
  assistant, thinking, embedded tool result/status, compaction and interruption rows become the same normalized items and
  notices as the other adapters; wrappers, `/models`/`/effort` echoes and corrupt rows are skipped. Paging keeps the
  loaded session id, advances by the lowest `seq` read even through a fully corrupt page, and keeps the stable
  `seq * 4096 + part` item ids. The bounded forward query continues on `(time_updated, seq)`, so equal timestamps progress
  without loss or a stalled replay. Output is clipped structurally to 256 KiB of UTF-8 including metadata, JSON escapes
  and the LF, but row identity, tool status and the cursor survive clipping. A WAL store without `-wal`/`-shm` reports a
  recoverable waiting state instead of letting SQLite create them; a missing `python3` is a real exit 127 from the
  trampoline (not a `spawn_failed` RPC), confirmed by a fixed `command -v` probe, and shows Unsupported with its own
  English/Portuguese reason, while a broken database remains Retryable.
- **Chat for Antigravity.** The real transcript service registers Antigravity beside Claude Code, Codex and OpenCode. A
  fixed read-only `chat/antigravity-transcript.sh` locates the conversation under
  `~/.gemini/antigravity-cli/brain/<uuid>/.system_generated/logs` by the presence lock or file the foreground PID holds
  open (Linux `/proc`, or macOS `lsof` when present; a presence lock outranks a database, which outranks a brain file),
  then the loaded conversation, which stays even after the descriptor that confirmed it disappears, then a resume UUID
  from the CLI's own `--conversation`/`--resume`/`-r` flag, and only then a root `conversation_summaries.db` entry whose
  decoded workspace URI equals the terminal's exact cwd and whose transcript was created no earlier than the terminal.
  A resume flag is process-start information because the kernel argv normally does not change after `/resume` in the
  TUI, so it only decides the first locate and a static argv cannot pull a confirmed reader back; a valid hint whose
  transcript is not written yet waits for its UUID instead of adopting another cwd. Prompt text, other arguments and
  `whistl.name`/`whistl.space` labels are never hints; two equally strong descriptors or plausible conversations wait
  instead of guessing, and the terminal's Whistl name or title is never an identity. The metadata helper is optional and
  opens SQLite with `mode=ro&immutable=1`, creating no WAL or sidecars; it emits nothing while a live WAL or rollback
  journal exists and confirms the database identity, size and nanosecond times across the query; without `python3` the
  hint, descriptor and read paths still work. It reads the JSONL by byte offset with stable `offset * 4096 + part` ids,
  prefers `transcript_full.jsonl`, detects a shrink or an inode change and reloads the tail instead of merging
  conversations, and keeps the Claude
  reader's 3 s polling, 200-item/1 MiB tail window, 256 KiB backward page and 600-item/3 MiB paged cap. User turns,
  thinking, assistant text, tool calls and their results, warnings, errors and the compaction checkpoint become the same
  normalized items; injected system context and harness wrappers are filtered. Installed entries carry no call ids, so a
  result without an id is paired only by the format's proven call order, while a result with an id is paired only with
  that exact call and an unknown id is never paired at all. The command writes nothing on the machine; `python3` is
  optional and used only for the read-only metadata fallback.
- **Chat for Codex.** The real transcript service now registers Codex beside Claude Code. A fixed read-only
  `chat/codex-transcript.sh` finds rollouts under `$CODEX_HOME/sessions` or `~/.codex/sessions` and reads tails and
  backward pages by byte offset, positional argv and a 256 KiB cap, without Python or `jq` and without writing on the
  machine. On Linux the rollout the foreground PID holds open wins (newest first, so a stale `codex resume` argv
  snapshot cannot revert it); without a descriptor the loaded conversation is kept. Only the first discovery consults
  an announced `codex resume <uuid>`, then the terminal's exact cwd and creation time. The scan matches compact and
  spaced JSON alike, skips spawned-agent rollouts so they cannot fill the window, and reports when the candidate
  window was cut short so a single entry is not silently trusted. Subagents, other workspaces and ambiguous matches
  are refused instead of guessed. Every read carries the rollout's first line and its bytes are applied only when that
  line still confirms the terminal's exact, non-subagent conversation; an in-place replacement with a confirmed new
  id discards the loaded window instead of merging two conversations. `/clear`, a resumed thread under the same PID, a
  missing file and a truncation reset the identity and window. The normalized feed reads `event_msg.item_completed`
  (user, assistant, thinking, commands, file changes, MCP/agent items) and notices, never duplicates the mirrored
  `response_item` messages/reasoning or the `exec` mirror of a command, and pairs other `function_call`/
  `custom_tool_call` results by call id so interleaved tools keep their own output and ids as the window grows. The same
  polling, 200-item/1 MiB window, 600-item/3 MiB paged cap and stable ids as Claude Chat apply.

### Changed

- **Every harness either reads its transcript or says its name.** The Chat matrix now covers Claude Code, Codex, OpenCode
  and Antigravity, and nothing else enters a read poll. Every other known agent opens Chat with its canonical display
  name in "The Chat does not read <name> sessions yet; use Terminal.", and an unknown program uses its own defensive
  program identity rather than the terminal's Whistl name or title. A foreground PID owns the identity, so an agent that
  exited to a shell no longer inherits its old argv, while a wrapper that `exec`s another harness replaces the reader
  under the same PID and discards a read or page still in flight. OpenCode without `python3` keeps its own reason and no
  Retry until the harness changes, and then that reason is cleared.
- **The Agent screen's Terminal/Chat switch is compact.** The segmented strip under the header is gone, so the terminal
  gets its height back. The switch is one 48 dp icon next to the options, showing the current surface (a chat bubble in
  Chat, a terminal prompt in Terminal) with a localized description that names the state and the action; the action
  sheet opened from the Agent screen repeats it as **Show chat** / **Show terminal** and closes after switching. The
  Agents list and the Space detail keep their own menus. An agent whose harness has no adapter can now enter Chat to
  read why, instead of a disabled segment.

## [0.9.1] - 2026-11-28

### Fixed

- Dragging back through Claude Code (and other full-screen programs) pages the program again instead of stopping after one
  screen of old shell output.

## [0.9.0] - 2026-11-28

### Added

- **Chat beside the terminal, for Claude Code.** The Agent screen gains a native **Terminal / Chat** switch; Terminal
  stays the default and keeps its canvas, scrollback, resize, IME and per-line semantics across a toggle. Chat reads the
  harness's own JSONL transcript, shows user turns, assistant replies, thinking collapsed by default, tool calls with
  their results associated, and relevant notices while filtering harness reminders and reinjections. A backward page
  keeps the reading anchor, and new messages are followed only at the bottom. Messages and tool output are selectable;
  an assistant reply gets a light markdown subset (bold, inline code, fenced blocks, lists) with no new dependency.
- **Foreground process metadata.** `terminal.list`, the events snapshot, `created` and the observed `foreground` event
  decode the optional `{argv, cwd, name, pid}` object tolerantly. Partial events preserve omitted fields, explicit nulls
  clear them, and `restarted`, `finished` and `lost` clear a stale PID. A missing PID is shown as an honest waiting
  state; there is no extra metadata RPC, no periodic list poll and no `hc get` subprocess.

### Changed

- **Chat polling is bounded and quiet.** It runs immediately and then about every 3 seconds only while Chat is selected,
  the Agent destination is visible, the app is started and the machine is connected. Reads are single-flight with a
  bounded timeout, and a late result is discarded when the mode or target changes. A failed read backs off through 6,
  12 and 24 seconds and then waits 30 seconds; a success or Retry resets the cadence. A conversation that starts over
  (a new harness session) shows a short notice, and a window left in the history offers **Jump to latest**.
- **Unsupported agents say why Chat is off.** An agent whose harness this build cannot read has the Chat segment
  disabled, with a caption that Chat is available for Claude Code agents.
- **The transcript reader is incremental.** It resolves the session by PID, checks the direct project path first and
  falls back to the global lookup while that path is unknown, remembering a miss for ten seconds. At most two fixed
  `machine.exec` calls per refresh read the session metadata and only the new bytes, carrying a partial line,
  recovering from truncation/rotation and skipping a giant line without rescanning the file.

## [0.8.1] - 2026-11-25

### Fixed

- **Space and terminal names inherited from the remote machine.** Herdr desktop spaces are adopted with their document name
  even when their folder is blank, synced with CAS retry ordering while preserving explicit renames made in Whistl, and
  terminal names resolve through the fallback chain (`whistl.name`, exact desktop tab id, `labels.where`/`where`, core name,
  `status.app`, `argv`, and address).
- **Spaces card rhythm matches Machines.** Space cards use the same 10 dp card spacing and inner padding rhythm as the
  Machines list.

## [0.8.0] - 2026-11-21

### Added

- **A warning before a subscription window runs out.** With watch notifications on, a provider window that reaches 90% used
  (10% or less left) is announced on its own **Usage limits** channel: the machine, the provider, the window and how much
  remains. It is posted once per machine, provider, window and reset cycle — the reset time names the cycle — so a new cycle
  alerts again, a window that falls below 90% re-arms before crossing it again, and an offline or failed answer neither
  alerts nor forgets.
- **A space's own menu, on the space's own screen.** Space detail's header gains the overflow menu the Spaces list already
  had: **Pin/Unpin**, **Move up**, **Move down**, **Rename** and **Close space**. **Close space** asks first and then returns
  to the previous screen; every action is off while the machine is offline, and the moves stop at the edge of the pin
  section.

### Changed

- **A machine's state reads the same on every screen.** Machines, Spaces, New space and Space detail share one label and
  one colour per state, instead of all of them calling the machine "offline".
- **Waiting for you is amber, and the limits line is not the working blue.** A pending host-key confirmation shows in
  amber ("needs you") instead of red; a machine's limits line is muted, turns amber at 20 or fewer left, and red at none.
- **The agent's controls dim when they cannot be used.** While the agent is offline or finished, the shortcut keys, the
  arrows, the field and Send sit at 38% opacity on the field's own background; with text to send, Send takes the accent.
- **The agent's status bar keeps the agent's name whole.** "offline" and "finished" are said in fewer words, so
  "[machine] space · agent" no longer truncates before the message; TalkBack still reads the full sentence.
- **Empty states offer the next step.** "Add machine" in Machines, "New space" in Spaces without repeating "No spaces
  yet", clearer guidance in the Agents list with no agents, and "Tap + to start an agent or a terminal." in a space.
- **The host-key sheets name the machine they are about**: "First connection to X" and "The host key of X changed",
  instead of "Add machine".
- **Long folder paths keep their last segment.** Spaces, Space detail and the folder picker truncate a path in the
  middle, with agent counts set in sans and paths in monospace.
- **Emulated amd64 Docker builds are refused on aarch64 by default.** `scripts/gradle` stops with exit code 2 and points to the
  amd64 build host (`ssh -o User=root wsl`); `WHISTL_ALLOW_EMULATED=1` is the explicit opt-in.
- **One agent sheet, wherever an agent appears.** The Agents list, a space's agent rows and the Agent screen open the same
  sheet — the agent's name and address, then **Interrupt**, **Close & Remove** in the error colour with its question asked
  inside the sheet, **Rename**, **Pin/Unpin** and **Check limits**, in that order. A pin set in one place is the pin the
  others show, and the separate close sheet and duplicate action list on the Agent screen are gone.
- **Reconnect waits in the agent's header, and the status bar keeps the message whole.** While the machine is offline, or its
  last error is one a new attempt can fix, the header offers **Reconnect** and starts the same immediate attempt as the
  Machines card, without leaving the screen. A refused login, an unknown host key or a changed one still need the user's
  settings or decision first, so no Reconnect is offered there. The status itself now appears only in the status bar, and the
  bar's priority is reversed: the right-hand message keeps its whole width, and the place "[machine] space · agent" is what
  ellipsises.
- **A machine exists only once it connects.** Adding a machine writes a provisional record, enough for the first connection
  to run, and makes it permanent the first time the machine reaches connected. Closing the sheet before that — by **Close**,
  drag or back — discards the record and its saved credentials. A failed attempt offers **Retry**, **Edit** and **Close**:
  Retry keeps the record and tries again; Edit discards it and reopens the form with the fields as typed and the password
  empty. A changed host key still offers only **Remove machine** or **Close**.
- **The Agents list's order is now written down.** Pinned agents come first; inside the pinned and the unpinned groups the
  agents that need you (blocked or error) come first, then the other live terminals, newest update first. It is the order the
  list already followed, now stated in SPEC §2.4.
- **Every list's add button is the accent, and Space detail's names what it adds.** The three lists fill their FAB with the
  theme's accent, and Space detail's is extended with the icon and **+ New agent**, so the one thing it starts is written on
  the button.
- **Herdr Whistl heads Machines only.** Spaces, Agents and Settings show their own title instead of repeating the brand; the
  splash and Settings' About panel still name the app.
- **Shorter Portuguese filter chips.** The Agents filters read **Você**, **Ativos**, **Parados** and **Sem espaço**, so the
  row stays readable on a phone.
- **New space waits for a machine that can hold one.** With no machine connected, the + and the empty list's **New space**
  button are off, and a notice under the header says to connect one in Machines. The notice gives the disabled button a
  reason on screen, not only in its description.

### Fixed

- **The notification hint in Settings lines up with the other rows** of its card.
- **Portuguese limits agree in number**: "restantes", and "1 restante" when one is left, in the machine and agent limits.
- **A missing space says so**, with a "Space not found" card explaining it and a "Back to Spaces" button, instead of an
  empty screen.

## [0.7.9] - 2026-11-19

### Added

- **Structured Claude token setup guidance in limits.** `limits.py` now returns stable error codes (`claude_token_setup_required`, `claude_not_configured`, `claude_token_expired`) while leaving transient HTTP 429/5xx failures uncoded. The agent menu renders localized English and Portuguese guidance with Notice, Warning, and Error tones pointing to `claude setup-token` and `~/.config/agent-limits/claude-token`.
- **Limits architecture documented in `docs/SPEC.md` (§10)**, covering the provider probe and Claude token resolution flow.

### Fixed

- **Desktop space adoption and terminal matching.** Spaces from the Herdr desktop app are adopted by id, `herdr.tab` labels are matched, and unknown space labels trigger a refresh so desktop terminals land in their space reliably.

## [0.7.8] - 2026-11-11

### Fixed

- **Claude: the reason is now the truth, and there is a way through.** The token is looked for in this order: the token
  `claude setup-token` produces (`CLAUDE_CODE_OAUTH_TOKEN`, or `~/.config/agent-limits/claude-token` — the same token written
  down once, which survives a reboot and reaches the core's ssh session), every `~/.claude/.credentials.json` on the machine,
  and the macOS Keychain. Every token found is tried; the first one the endpoint accepts answers.

  When none does, the app asks the CLI itself (`claude auth status`) and reports what it says: **not signed in** → run
  `claude auth login`, or `claude setup-token`; **signed in but the token is expired and cannot be renewed** → the same
  remedy, because a five-hour login cannot renew itself; **signed in but the token cannot be read from here** (a Keychain only
  the desktop session may open) → `claude setup-token` and set the variable. Before, all three said "not signed in", which was
  false for two of them.

## [0.7.7] - 2026-11-11

### Fixed

- **The limits sheet no longer clips its numbers.** Each window puts its name and its numbers on one line above the bar, so the
  value is never squeezed out of the right edge on a phone, and the block scrolls inside the sheet instead of pushing the
  actions off the screen. The same block sat flush against both edges in the agent screen's own menu; it now has the sheet's
  side padding, like the list's.
- **A shorter reason when every token is refused:** `the endpoint refused the token (401): run claude once to refresh the
  login`.

## [0.7.6] - 2026-11-11

### Added

- **Antigravity limits.** The four quotas its CLI reports — Gemini weekly and five-hour, the Claude/GPT bundle, and the Argon
  weekly — read from the read-only `agy -p "/usage"` print mode, which asks no model anything. It reports what is left, so the
  values are turned into what is spent, like every other provider.
- **Check limits and Rename in the agent screen's own menu**, the sheet behind the ⋯ inside an agent. Same actions, same
  components as the list's: a rename field with the current name in it, and the limits block under the actions.

### Fixed

- **Claude reported "no credentials" on machines where it is signed in.** The token was looked for in the login of the process
  running the command, and the login often belongs to another account on the same box. Every `~/.claude/.credentials.json` on
  the machine is read now, every token found is tried against the endpoint, and when none is accepted the reason says which
  codes came back — "run `claude` once to refresh the login" instead of "not signed in".

## [0.7.5] - 2026-11-11

### Added

- **Check limits, from an agent's menu.** The action sheet of any agent gains **Check limits**: it asks that agent's machine and
  shows, provider by provider, a bar per window with what is left and when it resets — `7d · 22 left · 4h 59m` — coloured by
  how full it is. Numbers that came from the cache say `cached`; a provider that could not be asked says why, in the sheet.

  It is asked on the tap, not when the sheet opens: renaming an agent should not spend a second on three providers, and a
  second tap while the command runs starts nothing.

### Changed

- **The machine card's name and state share the first line**, so the limits line of every machine lines up down the list.

## [0.7.4] - 2026-11-11

### Added

- **What the agents have left of their subscription, on the machine card.** The provider closest to running out, with its
  window and the time until it resets — `Codex 7d · 22 of 100 left · resets 4h 59m` — in the card's colour for that range.

  No server is involved. The app ships the command in its own assets and runs it **on the machine**, through the core's
  `machine.exec`, as one `python3 -c` argument: nothing is installed there, no file is written, and the OAuth token never
  leaves the machine. `python` is tried when `python3` is missing, and a machine with neither says so instead of showing an
  empty card.

  Providers: Claude (5-hour and 7-day), Codex (5-hour and 7-day, token never refreshed — the CLI owns that rotation) and
  OpenCode Go (rolling, weekly, monthly). A provider that cannot be asked is reported as such: "could not ask" and "nothing
  left" are different answers.

## [0.7.3] - 2026-11-11

### Added

- **The spaces of the Herdr desktop app appear here on their own.** Both apps keep their spaces in the same core, in
  different documents; a refresh now reads the desktop's `herdr-app` and adopts the spaces this app does not have yet — id
  kept, so the terminals the desktop started resolve to them by label instead of by folder guesswork. A space whose folder is
  already here is not duplicated.

### Fixed

- **Finished terminals are no longer listed anywhere.** They keep no screen, so the Agents list filled with black panes that
  had nothing to open and nothing to send, and the machine and space cards counted them. They are hidden from the list, the
  filters, and every count. They stay on the core until the desktop app removes them.

## [0.7.2] - 2026-11-11

### Fixed

- **Scrolling a full-screen program, such as a Claude Code session.** The pane used to page the program only when it had
  nothing of its own to scroll; Claude draws 62 rows into a ~30-row pane, so the drag scrolled a stale render while the program
  repainted over it and the transcript never moved. The rule is now the frame: no rows above the screen means a full-screen
  program, and the drag presses **Page Up / Page Down** at it — the same keys that move it from the CLI.

## [0.7.1] - 2026-11-11

### Changed

- **The footer bar of the agent takes the status colour**, the same ones the dots use: blue while it works, amber when it
  waits for you, green when it is done, grey when it is idle or offline.

### Fixed

- **An agent started on the desktop shows up in its space here.** The Herdr desktop app labels its terminals
  `herdr.space`, with ids from its own document; this app only read `whistl.space`, so a Claude session started on the Mac
  read as "no space" and never appeared under its folder. Both labels now claim a terminal, and when the id is unknown the
  **folder** decides — the deepest one wins, so a terminal in `web/app` lands in `web/app` and not in `web`.

## [0.7.0] - 2026-11-11

### Added

- **A notification when an agent finishes.** The app keeps a foreground service that watches the agents it already
  follows, and announces the one that stops working — by name, with its space, and a tap opens the app. An agent that
  stops to **ask** for the user is not announced: it has not finished, it is waiting.
- **Settings › Notify when an agent finishes**, on by default, with the reason written under it.
- The permission is asked on Android 13+ and a refusal is not an error: the app works, the user is simply not told.

## [0.6.6] - 2026-11-11

### Fixed

- **The New agent button follows the app's own pattern.** It was a wide button with a label, drawn inside the list; it is
  now the same floating `+` the Machines and Spaces screens use, drawn by the same place in the app, so the three lists
  add things the same way.

## [0.6.5] - 2026-11-11

### Added

- **New agent, in the Agents tab.** With the list filtered to a space, a New agent button opens the picker for that
  space — the installed agents of its machine and the machine's shell — and the agent that starts opens straight into
  its screen. Creating an agent no longer needs a detour through the space's own screen.

### Changed

- **The splash waits up to three seconds** for the machines, instead of 1.5.

## [0.6.4] - 2026-11-11

### Added

- **The app opens on its mark.** A splash with the mark and the name, shown while the machines load and gone as soon as
  they are: at least 450 ms, never more than 1.5 s.

### Changed

- **A space opens the Agents list, filtered to that space**, the way a machine opens Spaces filtered to it — one list
  with a banner saying which space it shows, not a screen of its own. Starting an agent in the space moved to the
  space's menu ("New agent"), one step from the list.
- **The tip about holding Send is shorter in Portuguese** ("Enviado · segure p/ teclas"), so the status bar fits it
  whole.

## [0.6.3] - 2026-11-11

### Added

- **The bar's keys repeat while held**, the way the arrows already did: holding ⌫ keeps erasing, which is what clearing a
  printed line needs.
- **A "No space" chip on the Agents list.** Terminals no space claims are out of the way but no longer out of reach.

### Changed

- **The keyboard's Return breaks the line instead of sending.** The field grows to four lines and the button is the only
  way out, so a long prompt can be written before it goes.
- **The tip about holding Send stays for eight seconds** instead of two: it is the only place that gesture is explained.
- **"Spaces" is "Ambientes" in Portuguese**, in the tab, the buttons, the empty states and the notices.

## [0.6.2] - 2026-11-11

### Added

- **A ⌫ key on the bar.** The field's own backspace only edits what was typed there; the program's prompt is the
  program's line, and erasing it needs DELETE from a keyboard. The new key sends exactly that.
- **The hold gesture is taught once.** The first line a user sends says, in the status bar for two seconds, that holding
  Send presses the text as keys — the visible half of the button was all anyone could find.

### Fixed

- **Ctrl takes the next letter even with text in the field.** The combination only applied to an empty field, so with a
  half-written line `Ctrl` then `x` inserted an `x` instead of pressing `ctrl+x`. What the Ctrl press takes is the
  character just typed, and the line already there is left alone.
- **The Agents list shows only agents a space claims.** The unfiltered list was filled with bare terminals — probes and
  anything started outside the app — that no space holds and nobody opened from here.

### Removed

- **Paste.** The clipboard key is out of the bar and out of Settings for this iteration.

## [0.6.1] - 2026-11-11

### Added

- **Send as keys: hold the Send button.** Tap sends the line with Return, as before; holding sends the same text as
  keys, without Return, and empties the field. That is what a TUI asks for when it waits on one key — the `m` after a
  leader like `Ctrl+X` — and the field alone could not express it.

Ctrl on the bar already combined with the next character typed, so `Ctrl` then `x` presses `ctrl+x` without filling the
field. Together the two give a leader sequence without leaving the screen. Proved on the emulator against a terminal
running `cat -v`, which printed `^Xm` — the exact bytes of `ctrl+x` followed by a bare `m`.

## [0.6.0] - 2026-11-11

### Changed

- **The screen has a text field again.** A compact line right under the status bar, with a Send button beside it: what
  you type stays there until you send it, and Send delivers the line and the Return the terminal understands. The
  invisible field and the per-keystroke forwarding of 0.5.x are gone from this screen — the interface is being taken
  back to a field plus a button, on purpose.
- **An empty field says whose line it is**: the machine's user (`root`), so the row is never a blank box.
- **The keyboard and paste buttons are out for this iteration.** The shortcut keys keep their own row below the field.

Proved on the emulator against a real agent: typing `xy` left the terminal untouched, the field held it, and Send
delivered it as a line (the agent answered).

## [0.5.9] - 2026-11-11

### Fixed

- **Backspace erased only the last key.** Resetting the field to a bare sentinel left the caret before it, so every
  backspace after the first deleted nothing. The field now keeps what was typed (up to 64 characters) with the sentinel
  last and the caret after it: each press eats the sentinel, reports the deletion, and the terminal erases its own line —
  proved on the emulator by typing `abc`, deleting it, and then deleting text that was already in the prompt.
- **The keyboard no longer helps.** The field is typed as ASCII, so no automatic capitalisation, no smart punctuation and
  no space after a period: a terminal takes the keys it is given.

## [0.5.8] - 2026-11-11

### Fixed

- **Backspace now erases text that was not typed on the phone.** The invisible keyboard field was empty, and a text field
  with nothing in it gives the IME nothing to delete: pressing backspace reported nothing, so the key was lost. The field
  now always keeps one zero-width character, so every backspace deletes something and reaches the terminal — which is what
  a prompt, a paste or anything already on the line needed.
- **A drag never fires a key.** An arrow sent on touch-down, so sliding a thumb along the bar pressed whatever it crossed.
  A tap now sends its key on release, and a drag sends nothing.
- **A single tap is never a repeat.** An arrow held for 400 ms starts repeating every 120 ms; shorter than that it is one
  key.

### Changed

- **The message line is gone.** What was sent, or why input is off, now shows for two seconds in the status bar, in place
  of the status, which comes back on its own; a line of chrome above the keys cost a row of terminal all the time.
- **Paste is a bar key.** It scrolls with the other keys and can be added or removed in Settings, like any of them.
- **Narrower arrows.** Each arrow cell is 40 dp wide instead of 48 dp, so the bundle takes less of the bar.

## [0.5.7] - 2026-11-11

### Added

- **An arrow keeps sending while it is held.** One tap is one key, as before; holding walks the cursor back through a
  long line instead of needing one tap per column.
- **A drag pages a full-screen program.** With no lines above its screen there is nothing to scroll, so the pane has
  nothing to move — a drag now sends `pageup`/`pagedown` to the program, which scrolls its own view.

### Fixed

- **Ctrl works on the phone's keyboard.** The bar's Ctrl latch only reached bar keys, so Ctrl then `c` typed on the
  soft keyboard sent a plain `c`. The latch now combines with the next typed letter: `ctrl+c`, measured as SIGINT on
  the machine.
- **Shift produces uppercase.** The core lowercases a bare uppercase letter, so `A` arrived as `a`; it now travels as
  `shift+a`. Measured on hc 0.1.19: `shift+a` reaches the program as `A`.
- **A freshly opened terminal scrolls.** The core keeps the scrollback, but the app never asked for it, so a terminal
  opened now had nothing above its screen; the stream now attaches with the core's history.

## [0.5.6] - 2026-11-11

### Fixed

- **Every key arrived as if Enter had been pressed with it.** The core's `terminal.send` pastes text **and then submits it
  with Enter** — its own schema says so — so sending one character per keystroke pressed Enter once per character. Keys
  now travel as `terminal.keys` names (`a`, `enter`, `tab`, `space`, `backspace`, `esc`), which press the key and nothing
  else. Measured on hc 0.1.19: `keys a` + `keys b` + `keys enter` reaches the program as `ab\n`; `send a` + `send b`
  reaches it as `a\nb\n`.
- **A character the core cannot press is reported, not sent.** `terminal.keys` takes named keys and a single printable
  ASCII character; an accent or an emoji has no key name, and sending it as text would submit the line, so it is dropped
  with a notice instead of corrupting what was typed.

## [0.5.5] - 2026-11-11

### Changed

- **Every key goes to the terminal as it is pressed**, the way a keyboard does on a computer: no buffer, no waiting for
  Enter, no timer. The terminal's own line editor — or the TUI — decides what a character means and echoes it.

### Fixed

- **The terminal scrolls, and stays where you put it.** The view jumped to the bottom on every frame, and a TUI emits
  frames constantly (cursor, spinner), so scrolling up was undone immediately. Following the output now happens only
  while the view is already at the bottom.

## [0.5.4] - 2026-11-11

### Changed

- **A line is sent by the user, not by a timer.** Typing collects the line and nothing reaches the terminal until Enter
  is pressed; the line being typed shows above the keys, with "Enter sends" beside it. Backspace edits that line first
  and only then deletes on the terminal, a key from the bar sends the line before the key, and a paste lands at once.
  The 40 ms flush of 0.5.3 is gone: guessing when a person is done typing is not a rule that survives contact with a
  TUI.

## [0.5.3] - 2026-11-11

### Fixed

- **Typing sent one command per key.** Every character was its own `terminal.send`, and a TUI redrew between them: in
  opencode the line stuttered and the agent answered keystroke by keystroke. A burst of typing now goes as one command
  after a 40 ms pause; Enter sends what came before it and the carriage return, in order, without waiting.

## [0.5.2] - 2026-11-11

### Fixed

- **The folder picker could not read the home folder.** `cd -- "$1"` with the path `~` looks for a directory literally
  named `~`, because a shell does not expand a tilde that is already inside a variable — the picker opened on "~" and
  said it could not be read. The home comes from `printf %s "$HOME"` now, and a typed `~/…` path is expanded the same
  way before it is listed. Reproduced and verified against the machine: `cd -- "~"` fails, `printf %s "$HOME"` does not.
- **The keyboard never came up in the agent.** The invisible field was enabled only while there was text to send, which
  is never, so it could not take focus; the paste button had the same gate. Both follow the terminal's ability to take
  typing now, and the IME is asked for one frame after the focus lands instead of in the same frame.
- **The terminal did not scroll.** A tap handler added for the keyboard sat in front of the scroll: it ate the drag.
  It is gone; the keyboard has its own button.
- **"Choose a folder" could do nothing** when the New space sheet had not emitted its state yet: the machine now comes
  from the machines themselves, and a picker with no machine says why instead of staying silent.

## [0.5.1] - 2026-11-11

### Added

- **Browse the machine's folders when creating a space.** The folder field has a browse button: the picker opens at the
  machine's home, walks down into folders and up again, and "Use this folder" fills the field. The path still can be
  typed. Reading a folder is `machine.exec` with a constant argv and the path as a positional argument, so a folder
  name is never part of a command.
- **A pinned agent looks pinned**: a pin next to its name, in the list and inside its space.

### Changed

- **The order of the agents list** is now: what needs you first (blocked or errored), then by the last change, with
  finished agents last — inside the pinned group and inside the rest, which are still two separate groups.
- **The keyboard's row**: show/hide the keyboard is the first icon, paste is the second, then the shortcut keys. Tapping
  the terminal takes the keyboard too.
- **Closing an agent asks in the app's standard confirmation sheet** — a title naming the agent, one line saying what
  happens, Cancel and an error-coloured button — instead of a second line inside the action sheet.

### Fixed

- "No spaces yet" sits under the machines now, not above them.
- The goldens' uniqueness guard ignores the `._` files a Mac copy brings along.

## [0.5.0] - 2026-11-11

### Added

- **The terminal takes the keyboard directly.** The text field and the Send button are gone: what you type goes to the
  agent as you type it, the way a terminal works. Deletions travel as DELETE, Enter as a carriage return, and the
  terminal draws the line. A **paste button** sends the phone's clipboard at the cursor.
- **Pin an agent** from its row menu: a pinned agent sorts first in the list and in its space. It is a device
  preference, nothing is sent to the core.

### Changed

- **One set of actions everywhere.** Every agent row — in the Agents list and inside a space — has the same menu:
  Interrupt, Close & Remove, Rename, Pin. "Stop" is gone: closing already stops, and two ways to end a process invited
  the wrong tap. Removing asks once, inside the sheet. Long press is gone; the overflow button is the only way in.
- **The app mark sits in every header**, as a small rounded square to the left of the title.

### Fixed

- The footer no longer disappears on a space's detail.
- A space filtered from a machine shows "No spaces yet" under that machine's name, where it belongs.
- The agent card's odd top padding, caused by the menu button being bottom-aligned inside the name row.
- CI now renders the goldens only when a push touches UI files.

## [0.4.0] - 2026-11-10

### Added

- **A menu on every agent row.** Overflow button or long press opens Interrupt, Stop, Close and remove, and Rename —
  the same actions the agent's own screen offers, without opening the terminal. Acting from the list does not attach
  the terminal's stream: it takes the machine's lease, sends one command and releases it. Rename is a `whistl.name`
  label, because the core cannot rename a live terminal, and the list shows it over the original name.
- **Tapping a machine opens its spaces.** The Spaces list filters to that machine, with a banner naming it and one tap
  to show every machine again.
- **The app icon**, reproduced as an adaptive vector from the delivered art (IoU 0.947 against the source).

- **Check for updates, and install the new version from the app.** Settings now has an Updates card: it reads the
  newest release, offers the download, and hands the file to the installer. Nothing is installed on trust — the APK
  must hash to the published `sha256` *and* carry exactly the signers of the app that downloaded it, so a tampered
  release page cannot produce an installable file. Any mismatch deletes the download and says which check refused it.
  The file travels to the installer through a `FileProvider` restricted to `cache/updates`, and the system still asks
  the user to allow installs from this app.

## [0.3.5] - 2026-11-10

### Changed

- **The terminal font steps down while the keyboard is open.** With the IME up the pane is roughly half its height and
  a TUI kept drawing the same rows into it, so the text you were reading scrolled off the top. The font is now 85% of
  the chosen size while the keyboard is visible, the cell metrics derive from it, and the pane reports the larger
  column/row count to the core — the TUI reflows into the space instead of the window panning.
- **The arrow bundle reads as one control.** The four segments keep their 48 dp targets; the glyph drops one type
  scale and the separators thin from 1 dp to 0.5 dp.

## [0.3.4] - 2026-11-10

### Added

- **Every installed agent is detected, not just two.** The probe reported `codex`, `gemini` and `aider` and the parser
  threw them away because they were not in a two-entry table. Detection now keeps every name the probe prints
  (labelled and started by its own command), the table names fourteen agents (claude, codex, gemini, agy, opencode,
  cursor-agent, aider, goose, amp, crush, qwen, copilot, droid, cline), and the probe script is generated from that
  table so the two cannot drift. Results are prefixed with `AGENT:`, so a login banner is never read as an agent.

### Fixed

- **The arrow bundle does not collapse after one press.** Collapsing meant reopening it for every line you stepped
  back; it is now a segmented control — four 48 dp segments in one rounded container, separated by hairlines, always
  available.


## [0.3.3] - 2026-11-10

### Fixed

- **The keyboard resizes the terminal.** Opening the keyboard only panned the window: the terminal kept its rows and
  columns and slid up, so a TUI never reflowed. The activity now resizes for the IME and the pane reports the smaller
  size, so the core redraws to fit the space above the keyboard.
- **The arrow bundle is one key in the bar.** It was drawn as four cells at once, which reads as four separate keys.
  Collapsed it shows the bundle's notation; tapping reveals the four arrows, and sending one collapses it again.


## [0.3.2] - 2026-11-10

### Added

- **The arrow keys are one bundle.** Enabling or disabling any of the four arrows enables or disables all of
  them, moving one moves the whole bundle, and Settings shows a single "Arrow keys" entry. In the terminal bar
  the four share one compact cluster instead of four separate buttons.
- Block elements and box drawing are drawn as shapes instead of through a font fallback, so a TUI banner and a
  box border render at the right size: `█ ▀ ▄`, all shades, every light/heavy/double line, rounded corners,
  diagonals and the partial strokes.

### Fixed

- The `opencode` banner no longer renders as thick misaligned boxes, and text that follows a block character in
  the same run is no longer offset by the fallback advance.


## [0.3.1] - 2026-11-10

### Fixed

- **Sending text to an agent no longer crashes.** herdr-core answers `terminal.send` with
  `"started": true`, while the client expected a timestamp (`"started": null`, as the recorded fixture
  has it), so every send that returned a flag died in the decoder with `Failed to parse literal 'true'
  as a long value at path: $.started`. The field now accepts both shapes; only a numeric value is a
  start time.


## [0.3.0] - 2026-11-09

### Added

- **The agent screen is a real terminal.** The framed `terminal.attach` stream is rendered through a VT
  emulator: ANSI 16/256/truecolour, bold/underline/inverse, the cursor, and the alternate screen, so
  `vim` and `htop` work instead of arriving as plain text.
- The pane size follows the window: the size you see is the size herdr-core gets (a `RESIZE` frame on
  the attached channel), never a 1x1.
- Recorded 256-colour and alternate-screen protocol fixtures, plus screenshot coverage for a coloured
  agent screen and one in the alternate buffer.

### Changed

- The terminal is drawn from cells on a Canvas; the text view is gone.

### Known limitations

- `terminal-core` 1.0.8 drops the line above the cursor when the pane shrinks.
- `vim`'s `:q!` sent as a line does not reach herdr-core's command line (`hc send` of a command does).


## [0.2.0] - 2026-11-09

### Added

- **Edit machine**: change a machine's name, host, user or port from its card menu. Changing the
  name touches nothing; changing user or port keeps the pinned host key and forces a reconnect;
  changing the host invalidates the pin and asks for the fingerprint again.
- The machine card says **why** a connection failed: unreachable, connection refused, login
  refused, host key rejected, or herdr-core missing for that login.
- Agent terminal output is exposed to screen readers line by line.
- New screenshot goldens for the states the matrix added: empty and missing space detail, an
  unresolved `~` folder, machine issues, and settings at 1.3× in Portuguese.

### Fixed

- **The app could not connect on Android 13 and newer.** sshj resolves its crypto through a
  provider named `BC`; from API 33 the app relied on the platform's stripped BouncyCastle, which has
  no X25519 key-pair generator, so key exchange failed before authentication. The bundled provider
  is now registered on every API level; `minSdk` stays 26.
- **Agents disappeared after reopening the app.** The events snapshot decoded `status` as a string
  while herdr-core sends `{app, state}`, so the whole snapshot was dropped.
- A superseded connection attempt no longer applies its result to the card.
- A failed `~` resolution is no longer remembered as "no home" for the life of the session.
- Ctrl latched on the shortcut bar no longer leaks into `Send`; with an empty field and Ctrl armed,
  the next typed character is sent as Ctrl+`<char>`.
- An agent on a machine that drops is reported as offline, not finished.
- New space and Rename say why they did nothing when the machine dropped.
- Removed dead code from the phase-6 list and corrected stale comments on shipped screens.

## [0.1.0] - 2026-11-08

### Added

- First public build. Machines over SSH (key or password) with trust-on-first-use host keys,
  Spaces grouped per machine with pinning and ordering, a live Agents list with filters and a
  blocked badge, a tmux-style agent terminal with a sticky-Ctrl shortcut bar, and Settings for
  language (System/English/Português), terminal font size, theme and shortcut keys.
- herdr-core 0.1.18 protocol client with recorded conformance fixtures, Ed25519 keys held in the
  Android Keystore, no telemetry and no network traffic other than SSH to hosts you add.

[Unreleased]: https://github.com/werlang/herdr-whistl/compare/v0.10.1...HEAD
[0.10.1]: https://github.com/werlang/herdr-whistl/compare/v0.10.0...v0.10.1
[0.10.0]: https://github.com/werlang/herdr-whistl/compare/v0.9.1...v0.10.0
[0.9.1]: https://github.com/werlang/herdr-whistl/compare/v0.9.0...v0.9.1
[0.9.0]: https://github.com/werlang/herdr-whistl/compare/v0.8.1...v0.9.0
[0.8.1]: https://github.com/werlang/herdr-whistl/compare/v0.8.0...v0.8.1
[0.8.0]: https://github.com/werlang/herdr-whistl/compare/v0.7.9...v0.8.0
[0.7.9]: https://github.com/werlang/herdr-whistl/compare/v0.7.8...v0.7.9
[0.7.8]: https://github.com/werlang/herdr-whistl/compare/v0.7.7...v0.7.8
[0.7.7]: https://github.com/werlang/herdr-whistl/compare/v0.7.6...v0.7.7
[0.7.6]: https://github.com/werlang/herdr-whistl/compare/v0.7.5...v0.7.6
[0.7.5]: https://github.com/werlang/herdr-whistl/compare/v0.7.4...v0.7.5
[0.7.4]: https://github.com/werlang/herdr-whistl/compare/v0.7.3...v0.7.4
[0.7.3]: https://github.com/werlang/herdr-whistl/compare/v0.7.2...v0.7.3
[0.7.2]: https://github.com/werlang/herdr-whistl/compare/v0.7.1...v0.7.2
[0.7.1]: https://github.com/werlang/herdr-whistl/compare/v0.7.0...v0.7.1
[0.7.0]: https://github.com/werlang/herdr-whistl/compare/v0.6.6...v0.7.0
[0.6.6]: https://github.com/werlang/herdr-whistl/compare/v0.6.5...v0.6.6
[0.6.5]: https://github.com/werlang/herdr-whistl/compare/v0.6.4...v0.6.5
[0.6.4]: https://github.com/werlang/herdr-whistl/compare/v0.6.3...v0.6.4
[0.6.3]: https://github.com/werlang/herdr-whistl/compare/v0.6.2...v0.6.3
[0.6.2]: https://github.com/werlang/herdr-whistl/compare/v0.6.1...v0.6.2
[0.6.1]: https://github.com/werlang/herdr-whistl/compare/v0.6.0...v0.6.1
[0.6.0]: https://github.com/werlang/herdr-whistl/compare/v0.5.9...v0.6.0
[0.5.9]: https://github.com/werlang/herdr-whistl/compare/v0.5.8...v0.5.9
[0.5.8]: https://github.com/werlang/herdr-whistl/compare/v0.5.7...v0.5.8
[0.5.7]: https://github.com/werlang/herdr-whistl/compare/v0.5.6...v0.5.7
[0.5.6]: https://github.com/werlang/herdr-whistl/compare/v0.5.5...v0.5.6
[0.5.5]: https://github.com/werlang/herdr-whistl/compare/v0.5.4...v0.5.5
[0.5.4]: https://github.com/werlang/herdr-whistl/compare/v0.5.3...v0.5.4
[0.5.3]: https://github.com/werlang/herdr-whistl/compare/v0.5.2...v0.5.3
[0.5.2]: https://github.com/werlang/herdr-whistl/compare/v0.5.1...v0.5.2
[0.5.1]: https://github.com/werlang/herdr-whistl/compare/v0.5.0...v0.5.1
[0.5.0]: https://github.com/werlang/herdr-whistl/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/werlang/herdr-whistl/compare/v0.3.5...v0.4.0
[0.3.4]: https://github.com/werlang/herdr-whistl/compare/v0.3.3...v0.3.4
[0.3.3]: https://github.com/werlang/herdr-whistl/compare/v0.3.2...v0.3.3
[0.3.2]: https://github.com/werlang/herdr-whistl/compare/v0.3.1...v0.3.2
[0.3.1]: https://github.com/werlang/herdr-whistl/compare/v0.3.0...v0.3.1
[0.3.0]: https://github.com/werlang/herdr-whistl/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/werlang/herdr-whistl/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/werlang/herdr-whistl/releases/tag/v0.1.0
