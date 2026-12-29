# Implementation notes (as built)

Where the implementation had to choose something the spec does not pin down. Read this with
`SPEC.md`.

## Agent menu model picker

The model popover is an overlay in the Agent screen, anchored below the header and aligned to its actions edge. Its
scrollable height is capped at 420 dp and overlays the conversation. The action sheet contains its trigger labeled
simply "Change model" / "Alterar modelo" (never repeating the active model or effort); the composer keeps only the text
field and Send because the model control must not take typing width. The Agent screen has no session picker.

The popover follows the desktop `agent-chat` mod's two-screen structure (`model-control.js`, `main.js`):

- **Effort screen first:** when the active (or staged) model exposes effort levels, the popover opens on the discrete
  effort slider (`Slider` with a custom 48 dp thumb target wrapping a 28 dp bright circle) positioned at
  `resolveEffortIndex` (exact match → `default`/`auto` alias when unknown → `medium` → middle). Dragging only updates
  the preview value; releasing (`onValueChangeFinished`) or tapping a stop label commits once and closes the popover.
  When a harness or model exposes no effort levels, the popover opens directly on the model list with no empty slider.
- **Model list second:** tapping the model header row opens the searchable list (search field shown only above 6
  models), grouped by provider for OpenCode and by family for Antigravity, with a check on the active model. Choosing a
  model with multiple effort levels stages it (`pendingModel`) and returns to the effort slider for that model; choosing
  a model with at most one effort stop applies it immediately and closes; choosing the already-active model closes
  without sending a redundant command. Returning via Back preserves `pendingModel`.
- **Faithful discovery:** curated model lists and `ModelNote` were removed. `MachineModelCatalogRepository` discovers
  models over the live machine's `machine.exec` using fixed `argv` arrays (no user input interpolated): Claude Code's
  `stream-json` initialize handshake, OpenCode's `GET /api/model` + `GET /api/provider`, Codex's `app-server`
  `model/list` FIFO script, and Antigravity's `agy models`. Results are cached per `(machineId, harnessId)` for 60 s,
  or 5 s for every harness while no catalog has landed yet; an OpenCode answer that is valid but empty is retried twice,
  750 ms apart, inside the same discovery call (virtual-time friendly `delay`); failed refreshes retain the last good
  catalog, and harnesses with no catalog show an honest "The harness did not report models" state alongside the native
  picker and optional custom id.
- **Switching:** Claude Code, Codex and Antigravity keep `ModelSwitcher`'s `terminal.send` path (`/model <id>`,
  `/effort <level>`, family variant ids or `--reasoning=<effort>`); a Claude follow-up `/effort` is sent only if the
  switch is still current for the same generation and terminal fingerprint, and a refused follow-up keeps the model as
  sent, drops any unapplied effort (keeping an effort the footer itself reported) and shows the matching notice even if
  the footer already confirmed the model before the follow-up; a newer switch or another terminal fingerprint is left
  untouched. OpenCode switches through its server API
  instead: `ModelCatalogRepository.switchOpenCodeModel` runs `opencode api --data <json> POST
  /api/session/<sessionId>/model` over a short machine lease, building `{"model":{"id","providerID","variant"}}` with
  kotlinx.serialization and validating the `ses_…` id before it enters the path. The request carries the raw model id
  exactly as discovery reported it (`ModelOption.providerModelId`, even when it starts with the provider id; catalog
  `ModelOption.id` is always provider-prefixed so two rows stay distinct) plus the provider id. One request carries
  model and effort; an effort-only change re-sends the current model ref with the new variant, `default` is explicit.
  The session id comes from one fresh reader opened on the OpenCode transcript seam and refreshed once, never from
  Chat's reader; placeholder title, `WaitingMetadata` and `WaitingTranscript` mean no session yet and fail with the
  first-message notice, while a missing service, `WaitingDatabase`, `ReadError`, timeout or exception ends refused with
  the existing notice. Nothing is ever sent as `/model` text to OpenCode. An OpenCode pending switch starts
  unaccepted and cannot be confirmed by any footer until the POST exits 0; the POST itself is skipped if the switch's
  generation or terminal fingerprint changed. On acceptance the latest frame already on screen is re-evaluated through
  the normal frame path (clearing the baseline), so a footer redrawn during the call confirms immediately and the 6 s
  timeout is scheduled only when it is still pending. `AgentViewModel` keeps the same pending, double-tap,
  footer-confirmation and 6 s settle states.
- **Footer confirmation:** for every harness a pending target effort only confirms when the footer reports no effort or
  the same effort; a mismatch stays pending and settles after 6 s. Settling re-reads the latest frame once outside
  Pending, so an old footer replaces the remembered effort (and one with no readable footer leaves the choice alone).
  OpenCode's footer without an effort reads as `default`, and Codex's `extra high` reads as `xhigh`. An Antigravity
  family-only line reports no effort, confirms the pending target and keeps that target's variant and effort; it never
  invents `medium` and never overwrites a remembered effort. A custom model id only carries a target effort when its
  sent variant id encodes one. A refused Claude follow-up re-evaluates the latest frame after dropping the target
  effort, so an arrived model footer confirms and keeps its reported effort with the refusal notice still shown.
- **Observed effort:** a footer effort replaces `modelEffort` while no switch is pending (OpenCode's footer without an
  effort means `default`; other harnesses keep the remembered value). Releasing on an effort only skips sending when it
  matches an effort really observed or successfully sent, and opening the picker never stores an assumed default. Applying
  a model with `default` (or no effort stops) replaces the old model's remembered effort instead of carrying it over.
- **OpenCode footer resolution:** when several provider rows share a label, `TerminalModelParser` prefers the row whose
  provider label is also on the line, longest provider label first (`OpenCode Go` before `OpenCode`); if several remain,
  the detected model is marked ambiguous and an effort-only change opens the model list instead of sending to a guessed
  provider.

## Chat transcripts

The chat surface reads each harness's own transcript or store rather than reconstructing the conversation from the
terminal screen (SPEC §2.5, §5). The reader is harness-neutral at its seam: `core/chat/ChatTranscript.kt` defines the
normalized items and the `ChatHarnessAdapter`/`ChatTranscriptService` interfaces; `ClaudeTranscriptAdapter`,
`CodexTranscriptAdapter`, `OpenCodeTranscriptAdapter` and `AntigravityTranscriptAdapter` are registered without touching
the polling loop or the UI.

Resolution follows Claude Code's own layout: `~/.claude/sessions/<pid>.json` gives the session id and cwd, and
`~/.claude/projects/<dir>/<sessionId>.jsonl` holds the transcript, where `<dir>` is the cwd with every ASCII
non-alphanumeric replaced by `-`. The last resort is `~/.claude/projects/*/<sessionId>.jsonl`. The direct path is
checked on every round that has one, while a miss of the global scan is cached for 10 seconds from the last scan
that ran. The session metadata is re-read on every poll, so `/clear` and `/resume` reset the window even when the
PID is unchanged.

One fixed POSIX `sh` script, reused for every read (`app/src/main/assets/chat/claude-transcript.sh`), does the work,
passed as `sh -c <asset> whistl-chat <pid> <relPath> <offset> <maxBytes> <scanSid> [<endOffset>]`. Every value is a
positional argument, never interpolated into the script; the PID, the session id and the project directory are
validated in Kotlin. Kotlin resolves the project directory from the session metadata with Claude Code's own rule
(every UTF-16 unit outside ASCII `[A-Za-z0-9]` becomes `-`) and asks for the direct path when the metadata names a
cwd; the script scans `~/.claude/projects/*/<sessionId>.jsonl` only while that path is not confirmed and a previous
miss is older than 10 s.

The script prints ASCII sections: `@whistl-chat 1`; `@meta` (the metadata, at most 64 KiB) or `@nometa`; `@file
missing|direct|found <dir>`; `@size` and `@start` when a file was used; `@data` (with its base64 bytes when the
window is non-empty); `@end`; or
`@error nobase64|nohome`. It needs only POSIX `sh` builtins plus `head`, `tail`, `wc`, `base64` and, for the prompt
index, `dd` and `awk`. The transcript
bytes are capped at 256 KiB per read, and a refresh runs at most four `machine.exec` calls (a metadata probe,
the tail and its deltas; one in the steady state). The metadata and the raw transcript
bytes travel as base64, so a multi-byte character split by the byte cap is completed by the next window. A result the
core flags `truncated`, or one that timed out, is a read error, and the items already loaded stay in the feed.

The reader carries a partial line, notices a smaller file or a new session id, and starts from a 256 KiB tail. The
window itself is `core/chat/TranscriptWindow.kt`, shared with Codex and Antigravity: one contiguous byte range of
complete lines. `windowStart` moves only when bytes enter or leave the old edge, so a poll cannot undo a page's
progress, and dropping lines at the newest edge moves the cursor back with them.
`ChatTranscriptReader.updateReading(atTail)` picks the edge that gives way over the caps (200 items/1 MiB live, 600
items/3 MiB once paged). `TranscriptPager` runs `earlier`, `later` and `seek` over it, up to four reads until something
new is visible. A line larger than a read is clipped by `TruncatedJson.kt` (first 56 KiB, last 8 KiB) at its real
offset, never skipped. While detached, a refresh asks for one byte at the cursor: enough for the size and session
checks, not the 256 KiB it would discard. Item ids derive from the absolute byte offset of their line and its index
inside that line, so a prepended page keeps the ids already on screen. Only the prompt index reads the file from its
start, in 32 MiB blocks scanned on the machine (`ChatPromptIndexer`, the scripts' `index` mode), and only while the
prompt list is open. It writes nothing on the machine, and starts no daemon. The UI
renders assistant replies and expanded thoughts with the pure-Kotlin O(n) GFM markdown parser in `ui/agent/ChatMarkdown.kt`
and the Compose renderer in `ui/agent/ChatMarkdownView.kt` (headings, paragraphs with soft/hard breaks, bold, italic,
strikethrough, inline code, links with nested spans, autolinks, escapes, HTML entities, GFM pipe tables via a custom
two-pass `Layout`, blockquotes, horizontal rules, nested/multi-block/task lists, fenced code blocks with ` ``` `/`~~~`,
and image attachment cards); user turns, tool output and notices remain plain text without markdown interpretation.

The list draws **rows**, not items: `chatBlocks` (`ui/agent/ToolGroups.kt`) groups the window once per read, on the view
model's `chatWork` dispatcher, and `chatRows` expands the open groups. Every scroll index counts rows, and
`indexOfItem` finds the row, or the closed group, that shows an item. `ChatPageBudget` (`ui/agent/ChatPaging.kt`) caps
the automatic pages: 8 per gesture and direction, 3 earlier ones unasked, none after a jump to a prompt or once the
gesture is over (at rest, no page in flight or needed). A `LazyColumn`
follows its first row by key only when the key survives and moved about a hundred rows or fewer, so `chatAnchor`
computes the position for the other cases and a `SideEffect` requests it before the layout that shows the new rows.

`chatWork` runs one block at a time because the reader is not thread-safe. `chatReads` is a mutex held from each window
read to its publication; the prompt index stays outside it because it never touches the window.

`ChatTranscript` precomputes `(rowIndex, ChatItem.User)` pairs from the rows and derives the pinned prompt via
`resolvePinnedUser` inside `derivedStateOf`, reading `listState.firstVisibleItemIndex` (rather than
`visibleItemsInfo.firstOrNull()`, which can report a preceding item peeking into `contentPadding`) and
`atBottom = followForced || (!listState.canScrollForward && !pinnedFocus)` so scrolling does not recompose item rows.
The floating circular to-bottom button (`AGENT_CHAT_TO_BOTTOM_TAG`, 38 dp visual circle in a 48 dp touch target)
replaces the separate detached-only bottom-center bar for both live scrolled-up windows and `detached` history mode;
on live windows it performs a two-stage smooth-fast scroll (instant `scrollToItem` to `targetIndex - 6` when farther
away, `animateScrollToItem(targetIndex)`, a 150 ms `FastOutSlowInEasing` `animateScrollBy` for any remaining tail of
the last item, and a final `scrollToItem(targetIndex, Int.MAX_VALUE)` safety snap), cancelling immediately on
`DragInteraction.Start`.

The foreground PID comes from the core's optional `foreground` object (`terminal.list`, the snapshot, `created` and the
observed `foreground` event). It is never obtained with an `hc get` subprocess or a targeted metadata poll. Codex uses
the same object's `cwd`, `argv` (for `codex resume <uuid>`) and `pid` (for the Linux open-descriptor hint).

### Parity with the agent-chat mod (Dec 2026)

The reference is the mod's uncommitted 11 Dec 2026 changes (`change-stats.js`, `transcript-blocks.js`,
`paced-reveal.js`, `prompt-outline.js`). The ports keep its numbers: the unit tests assert values produced by running
the mod's JavaScript on the same inputs.

- **Where the action and the counts live.** `core/chat/ChatToolAction.kt` holds the mod's name tables and title
  fallbacks; `core/chat/ChangeStats.kt` is `change-stats.js`. A mapper calls `toolFacts(name, input, title)` once, when
  it builds the `ChatItem.Tool`, and the item keeps only the action and its per-file `changes`, not the input: a
  whole-file write would otherwise stay in memory on every poll. `ChatItem.Tool`'s `action` defaults to a
  classification by name and title, so a mapper or a test that has only text still gets one. A Codex `apply_patch`
  `custom_tool_call` is mirrored, like `exec`: its `FileChange` event carries the same edit, the mod reads only the
  events, and showing both put two rows for one patch with the call's row claiming "Changed 1 file" whatever the
  patch touched. A Codex `FileChange` with a `failed` or `declined` status is `Failed`, so its file stays out of the
  summary and the failure still shows when no call row survives.
- **Where the port knowingly reads more than the mod.** `ChangeStats.codexFileChanges` also accepts Codex's
  `{"kind":{"type":"…"}}` shape beside `{"type":"…"}`; the mod reads only `type`, so a delete written with `kind`
  counts its lines as removed here and as added there. The event's own shape is the authority, and a delete that
  carries `content` is rare enough that the divergence was kept rather than reproduced. Everything else is compared
  against the mod's own JavaScript (an oracle of 29 generated cases, plus fuzz runs), and an empty `patch`/`diff`
  string is treated as absent, as the mod's truthiness test does.
- **Where the turn summary is attached.** Mappers never fill `ChatItem.Assistant.changes`; the view model passes each
  window through `withTurnChanges` (live read, earlier page, Jump to latest), which merges the turn's non-failed edits
  and puts them on the turn's last reply. A failure that arrives with the result is honoured because the summary is
  recomputed from the window on every read, not stored at call time. The summary moves to a newer reply of the same
  turn as it arrives, as the mod's `lastReply` does.
- **Tool groups.** `summarizeToolGroup` is the mod's: at most two clauses, running actions first, then commands, edits
  and agents, shown in transcript order, and the rest counted. A group needs two members and may be thoughts alone; its
  member rows are list rows, so a long open group composes only what shows. The mod's "Worked for 12s"/"Working" was not
  ported. Row and group share the `agent_chat_action_*_done`/`_live` plurals, with the number in every form of both
  languages (Portuguese `one` also matches 0, lint's `ImpliedQuantity` is an error and `StringsParityTest` compares the
  two), so a single search says "Searched code 1 time" where the mod has no number.
- **Prompt list.** `ui/agent/PromptOutline.kt` is the pure `promptOutline`, the union of the prompt index and the loaded
  window; `PromptOutlineSheet.kt` draws it. The button lives beside the pinned strip
  (not floating over the list, as in the mod), so it never covers a message. Picking a loaded prompt calls the same
  `jumpToPrompt` lambda as the strip, which sets `pinnedTargetId` and the pin's focus state. Any other goes through
  `onSeekPrompt`, and the same lambda runs when the window that holds it arrives. The Chat reads oldest to newest, so
  the list's "newest first" is the mod's order and numbering.
- **Paced reveal.** `ui/agent/PacedReveal.kt` is the pure part (`nextRevealLength`, `revealStart`); `\s` is matched
  with JavaScript's own whitespace set so a cut lands where the mod's would. The view model owns the state
  (`ChatUiState.reveal`: item id, whole text, shown length) and a clock in `viewModelScope` that steps every 60 ms and
  stops itself when the reply is whole. A reveal starts only when the read is a live, attached, same-session `Ready`
  refresh, the previous read of this Chat activation was one too (`revealPrimed`), and the screen reports that the
  reader follows the tail (`onChatReadingTail`). The first step is drawn with the poll's own state, so a new reply never
  shows an empty frame. The poll builds its state synchronously after its last suspension, so it cannot overwrite a
  step the clock just took; a poll that brings the same reply continues from `reveal.shown`. `stopChatLoop` (Terminal
  mode, leaving the screen, ON_STOP), `discardChatReader`, `clearOpenCodeWindow`, an earlier page and Jump to latest
  finish the reveal and, except the last two, clear `revealPrimed`. The items always hold the whole text: the list draws
  `reveal.visible` for that one row, and its follow effect is keyed on `reveal.shown` so the growing reply stays in view.
- **Not ported.** The mod's byte-offset JSONL tail and folder watch (`jsonl-tail.js`) stay out: the app reads by line
  with `tail -n +N`/`sed` on purpose, for busybox hosts. The mod's screen parser has no counterpart here (the Chat
  never parses the terminal screen), so its failed-edit rule has nothing to apply to.

### Codex

`app/src/main/assets/chat/codex-transcript.sh` is one fixed POSIX `sh` body with three positional modes. `locate` scans
`${CODEX_HOME:-$HOME/.codex}/sessions` for `YYYY/MM/DD/rollout-*.jsonl` files and returns up to 16 candidates with an
`@open` flag, mtime, size and base64 first line. It first checks `/proc/<pid>/fd` on Linux for a rollout held open by
the terminal's foreground PID. The bounded scan collapses JSON whitespace before matching the JSON-escaped exact cwd,
so compact and spaced forms match alike; it skips first lines carrying `parent_thread_id` or an object `source`, so a
fan-out of children cannot fill the window and hide the parent, emits the exact-cwd rollouts first, keeps other
`cwd`-bearing files as a fallback after them, and sets `@more 1` when the window ended before every exact-cwd rollout.
`read` returns one byte window of a validated relative rollout path and always includes the first line (`@session`),
not only on a tail read, so an increment or a backward page can prove the bytes still belong to the same conversation;
`index` answers the same way with prompt candidates.
The script uses `find`, `sort`, `head`, `tail`, `wc`, `grep`, `sed`, `date`, `base64`, `dd`, `awk` and Linux `readlink`;
it does not need Python or `jq`.

Kotlin parses the first line's `session_meta.payload` (`id`, `cwd`, `timestamp`, `source`, `parent_thread_id`) and
refuses children (`parent_thread_id` or an object `source`) and any cwd but the terminal's. An open descriptor wins
first and is resolved newest-first: it is the rollout the process itself is writing, so `/clear` and a resumed thread
under the same PID are followed even when the previous rollout is still open, and a stale `codex resume` argv snapshot
does not choose an older open descriptor. Without an open descriptor the loaded conversation is kept; only the first
discovery consults a `codex resume <uuid>` in the terminal or foreground argv, even when its rollout predates the
terminal. Otherwise a rollout must have been created within 5 s before the terminal's creation time, and two plausible
rollouts in one cwd — or a single candidate from a window the asset marked `@more` — are ambiguous; a cached rollout is
kept instead of switching on mtime. Discovery runs again after 10 s of quiet rather than gating on the reader's frozen
terminal status. Every read must confirm the terminal's exact, non-subagent conversation before its bytes are applied;
a changed first line with a new session id is adopted only after that confirmation, discards the loaded window and
reloads the new tail, so an in-place replacement of the same path is never appended to the old items. A truncation, a
missing file or an unconfirmed first line resets the identity and window.

The mapper reads the `event_msg`/`item_completed` stream (`UserMessage`, `AgentMessage`, `Reasoning`,
`CommandExecution`, `FileChange`, `McpToolCall`, `ImageView`, `CollabAgentToolCall`, `SubAgentActivity`) plus the
compaction, interruption, warning and error notices. The mirrored `response_item.message` and `reasoning` entries are
ignored. `response_item` calls named `exec`/`exec_command` are the `CommandExecution` mirror and are skipped; other
`function_call`/`custom_tool_call` entries are paired with their `_output` by `call_id`, so interleaved calls keep
their own results, and an agent activity whose id is a `call_` id is left to that call stream. The choice depends on
the tool family, not on which other items are in the current byte window, so growing or paging the window does not
erase an independent tool. Ids, byte caps, partial-line handling and backward paging use the same rules and shared
line splitter as Claude.

### OpenCode

`app/src/main/assets/chat/opencode-transcript.py` is one fixed Python body started by the fixed `sh` trampoline
`command -v python3 >/dev/null 2>&1 || exit 127; exec python3 -I -c "$@"`, with one of four positional modes
(`poll`/`earlier`/`from`/`index`). The spawned program is `sh`, so a machine without `python3` yields a real exit 127
instead of hc's `spawn_failed` before an `ExecResult`; the body and all values stay in separate argv positions. It opens
`~/.local/share/opencode/opencode.db` through an escaped `file:…?mode=ro` URI, sets `temp_store=MEMORY` and fixed `?`
bindings; the title predicate mirrors the reference `titleClause`, a trailing `…`/`...` matching by prefix with `%`, `_`
and `\` escaped. `session_v2` must have `parent_id is null`; a unique title match in the exact foreground cwd is the only
evidence that switches the loaded id, so `/new`/`/resume` follow a changed title but a sibling updating in the same cwd
cannot steal a conversation whose title is absent or ambiguous. With no loaded id, the fallback is that exact directory
plus `time_created >= terminal.createdMs - 5 s` only when one candidate remains; two indistinguishable sessions return
`nosession`. The reader calls `updateTarget` before each read; a new id resets the window, and `earlier` binds the loaded
id and a `seq` cutoff. A child session is never selected.

The forward query is `LIMIT`-bounded and ordered by the `(time_updated, seq)` continuation key, selected with two `?`
bindings; the frame returns both halves as `since`/`since_seq`. Rows with equal timestamps advance by `seq`, the boundary
row is replayed idempotently, and its hash replaces a change that kept the same seq and time. The script clips every
string recursively before serializing, trying field caps from 4000 down to 0 and keeping every key/list/row shape.
Session `title`/`directory` are clipped to 256/1024 characters, and the 256 KiB UTF-8 bound covers the metadata, JSON
escapes, row separators and the LF. A page stopped by the cap moves the cursor only past completed rows and sets `more`,
so no changed row is skipped; a pathological row still travels with `data: null`. Backward pages advance from the lowest
`seq` read, so a page of only corrupt rows still reaches the older valid messages. The mapper maps user text (wrappers
removed, `/models`/`/effort` echoes skipped), assistant `reasoning`/`text`/`tool` parts (embedded `state.status` and
`state.content`/`error`), and the `error`/`idle`/`compaction` notices; ids are `seq * 4096 + part`, and a corrupt row is
skipped. A WAL database with a missing `-wal`/`-shm` is reported as `WaitingDatabase` without opening it, so SQLite
cannot create the sidecars; the check/open race is documented in SPEC §5. A 127 from the trampoline is confirmed by the
fixed `command -v python3` probe before it becomes Unsupported/MissingPython; a broken database or any other failure
stays Retryable. The app reads the terminal's `cwd` and dynamic `title` from the foreground object, not from an extra RPC
or list poll, and discards an in-flight read whose title changed before it completed.

### Antigravity

`app/src/main/assets/chat/antigravity-transcript.sh` is one fixed POSIX `sh` body with `locate`, `read` and `index`
modes. The locator never searches transcript text. A descriptor the foreground PID holds wins first: descriptors count
only inside `$HOME/.gemini/antigravity-cli`, ranked presence lock > conversation database > brain file, and two sessions
in the same strongest group are ambiguous instead of chosen by glob order or mtime. The loaded conversation then stays,
even after the descriptor that confirmed it disappears; a resume hint cannot revert it. Without a descriptor or loaded
session it reads a resume UUID only from `--conversation`, `--resume` or `-r` on the real Antigravity program position
(unwrapping `sh -c`, `env`, launchers and runtime scripts); a UUID in a prompt, other argument,
`whistl.name`/`whistl.space` label, display name or title is data. A resume flag is process-start information, because
the kernel argv normally does not change after `/resume` in the TUI, so a descriptor or loaded conversation always wins.
The reader still sends `hint_priority` 1: a valid hint whose transcript is not written yet emits that UUID as a pending
candidate, so the reader waits for it rather than adopting a cwd match.

The cwd fallback opens `conversation_summaries.db` through optional `python3` with a `file:…?mode=ro&immutable=1` URI and
`PRAGMA query_only=1`, keeps only rows whose `parent_conversation_id` is empty, parses `workspace_uris` as JSON, decodes
each `file:` URI and compares the local path to the terminal cwd by equality, and lets the script apply the 5 s birth
bound. `immutable=1` ignores a live WAL, so it emits nothing while `-wal` has bytes or a `-journal` exists, retrying
briefly for a checkpoint, and it compares the database device/inode/size/nanosecond mtime/ctime before and after the
query before printing a row. It creates no WAL, journal or sidecar; if `python3` is absent the hint/descriptor/read
paths still run and only this fallback is unavailable. The loaded conversation's path is still resolved to a newly
appeared `transcript_full.jsonl` even when the terminal reports no cwd, hint or descriptor, and an empty cwd is passed
through so PID/hint discovery is never blocked. `read` and `index` share the checks: validated relative JSONL path, byte
window, device/inode identity and base64 payload.

## Tilde and relative folders in spaces

The `whistl` document stores the folder exactly as typed (`~`, `~/code/web-app`, an absolute path).
herdr-core does not expand `~`. On each connection the app reads HOME for tilde paths and probes the
folder with a throwaway terminal running `argv = ["pwd"]`. The app passes the absolute path from the
probe to agent launches and uses it to match agent `cwd`s. It caches successful paths locally for
offline display. Failures stay visible on their space rows and are checked again on refresh or
reconnect. A timeout, unreadable HOME or bad output also gets one retry on the current pass.

## Spaces Git status probe

`data/SpaceGitStatus.kt` (`SpaceGitStatus` and `SpaceGitProbe`) refreshes dirty and unpushed counts for each
eligible machine in one batch per machine. It runs one fixed POSIX `sh` script via `machine.exec` as
`sh -c <script> whistl-spaces-git <id> <folder> ...`, passing every `(id, folder)` pair as positional `argv`
values without shell interpolation. Inside the script, only `~` and `~/` prefixes are expanded explicitly via
`case`; `$HOME` and other shell variables are left literal.

Each folder runs with `LC_ALL=C` and
`git -C "$folder" --no-optional-locks -c core.fsmonitor=false status --porcelain=v2 --branch --ahead-behind`.
`awk` counts both `X` and `Y` status columns independently on `1`/`2` entries (each non-`.` column counts as
one change), counts `?` (untracked) and `u` (unmerged) lines, and reads `ahead` from `# branch.ab +A -B`.
Directories outside a Git repository (`fatal: not a git repository (`) emit `0\t0`; any other error ends the
batch with `exit 1` and preserves the machine's last known snapshot.

`SpaceGitProbe` sets a `9.0` s server deadline (`machine.exec` `timeoutSeconds = 9.0`) and a `10_000` ms
client deadline (`withTimeoutOrNull`), and `SpaceGitStatus.observe` enforces a 30 s per-machine window between
attempts (including after a failure). `parseSpaceGitCounts` requires a trailing newline and tab-separated
`<id>\t<changes>\t<ahead>` rows where every requested ID appears exactly once with nonnegative counts before
updating the snapshot atomically.

## SSH crypto provider: bundled BouncyCastle on every API level

Android registers its own provider named `BC`, a stripped copy with no X25519. sshj's key exchange
(`curve25519-sha256`) asks the provider named `BC` for X25519 before it reads the server's host key.
On API 35 that lookup failed (phase 7 r1c, device diagnostic, release-signed debug build):

    NoSuchAlgorithmException: no such algorithm: X25519 for provider BC
      at SecurityUtils.getKeyPairGenerator <- DHBase.<init> <- Curve25519SHA256 <- KeyExchanger.gotKexInit

So the connection stopped before the host-key sheet, and the app showed "could not reach the machine".

The earlier decision (phase 4 decision 2) bundled BouncyCastle only below API 33, because the platform
had Ed25519 from there. That reasoning covered Ed25519 signatures. It missed that sshj also needs X25519
key agreement, which the platform's `BC` lacks at every level. `CryptoProviders.install` now replaces the
platform's `BC` with the bundled BouncyCastle (`bcprov`) at position 1 on every API level and points sshj
at it. `minSdk` stays 26. `bcpkix` stays for the EST code path (see `app/build.gradle.kts`).

Two tests cover this. `CryptoProvidersBehaviourTest` puts a decoy `BC` with no X25519 in front, installs
through the production path, and runs sshj's X25519 lookup and an Ed25519 sign and verify. It fails on the
old code with the message above. R8 is not the cause: the failure reproduces on the non-minified debug build.

A release build cannot diagnose this class of failure, because logging is a no-op there. The failure stage
the user sees (unreachable, refused, login, host key, unsupported core, or failed inside the app) is the
only signal a release user gets. To see the exception, use a debug build.

## `terminal.interrupt` fixture

`docs/protocol-fixtures/interrupt.json` is **recorded** from hc 0.1.18 (herdr-core), not hand-written. It was recorded
from the live core before phase 4 round 1 and re-recorded on 2026-11-08 with an identical result:
`{"key":"ctrl+c","outcome":"exited"}`. Its test is the conformance row `terminal.interrupt | interrupt.json` in
`ConformanceCases.kt`, which `ConformanceTest` runs.

To re-record it:

1. Start a probe terminal: `hc run --bg --name probe sleep 300`.
2. Call `terminal.interrupt` on it through the app's connection, with the JSON-RPC logging wrapper on.
3. Save the exact response line over `docs/protocol-fixtures/interrupt.json`, then run
   `scripts/gradle testDebugUnitTest`; the `terminal.interrupt | interrupt.json` row must still pass.

The one synthetic fixture is `event_missed_synthetic.json`: hc 0.1.18 could not be made to emit `missed` on
demand, so both shapes SPEC §5 allows are written by hand. The other event fixtures are recorded. See
`docs/event-shapes.md`.

## Screenshot goldens are macOS-recorded

Robolectric rasterises with the host's fonts, so goldens recorded on macOS do not compare equal on
Linux. CI therefore runs unit tests, lint and both assemblies, and the Roborazzi comparison
(`scripts/gradle check`, which includes `verifyRoborazziDebug`) is a local gate on the machine the
goldens were recorded on. If CI ever needs the screenshots, record them on the CI image and commit
those.

## Release signing

`assembleRelease` produces `app-release-unsigned.apk`. No signing configuration is committed;
`*.jks`, `*.keystore` and `keystore.properties` are git-ignored. Wire your own key to publish.

## FakeCore

`FakeCore` and the seeded demo data live in `src/testDebug` / `src/debug`, are reachable only from
debug builds, and are asserted absent from the release dex in CI and in the phase reports.

## Agents list ordering stability

`AgentsViewModel`, `SpaceDetailViewModel` (via `sortWithPinned` → `sortForAgentsScreen`), and
`SpaceSortMode.Activity` all sort by `MachineAgent.updatedMs`. In `DefaultAgentsRepository.stampChanged`,
`isOrderSignificantChange(previous, next)` advances `updated` only on first appearance (`previous == null`),
lifecycle state transitions (`previous.state != next.state`), or status changes
(`previous.status != next.status`). High-frequency metadata churn (`title`, `foreground`, `turn`, `keep`,
`labels`, `agentApp`, and repeated pings with the same status) is ignored so concurrent active agents
keep a stable order instead of overtaking each other.
