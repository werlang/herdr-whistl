# Implementation notes (as built)

Where the implementation had to choose something the spec does not pin down. Read this with
`SPEC.md`.

## Chat transcripts

The chat surface reads each harness's JSONL transcript rather than reconstructing the conversation from the terminal
screen (SPEC §2.5, §5). The reader is harness-neutral at its seam: `core/chat/ChatTranscript.kt` defines the
normalized items and the `ChatHarnessAdapter`/`ChatTranscriptService` interfaces; `ClaudeTranscriptAdapter` and
`CodexTranscriptAdapter` are registered without touching the polling loop or the UI.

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
`@error nobase64|nohome`. It needs only POSIX `sh` builtins plus `head`, `tail`, `wc` and `base64`. The transcript
bytes are capped at 256 KiB per read, and a refresh runs at most two `machine.exec` calls (a metadata probe plus the
tail on a first round, a session change or a truncation; one in the steady state). The metadata and the raw transcript
bytes travel as base64, so a multi-byte character split by the byte cap is completed by the next window. A result the
core flags `truncated`, or one that timed out, is a read error, and the items already loaded stay in the feed.

The reader carries a partial line, notices a smaller file or a new session id, skips a line larger than one read
(256 KiB), starts from a 256 KiB tail, pages backwards 256 KiB at a time, and keeps about 200 normalized items inside
a 1 MiB byte window. A successful backward page puts the window in a paged state: later appends are trimmed against
3 MiB and 600 items, and when those caps are exceeded the reader detaches instead of dropping the history being read,
so the user's pages stay until `latest()`. While detached, a refresh asks for one byte at the cursor: enough for the
size and session checks, not the 256 KiB it would discard. A page that lies wholly inside one line larger than a read
(or contains no complete line older than the window start) moves the window start to the page's first line, or to the
page offset when it has none, so the next tap makes progress instead of repeating the same command. Item ids derive
from the absolute byte offset of their line and its index inside that line, so a prepended page keeps the ids already
on screen. It never rescans the file from the start, writes nothing on the machine, and starts no daemon. The UI
renders an assistant reply with the light markdown subset in `ui/agent/ChatMarkdown.kt` (bold, inline code, fenced code
and list lines, via `AnnotatedString`); the rest of the surface is plain text, without markdown interpretation.

The foreground PID comes from the core's optional `foreground` object (`terminal.list`, the snapshot, `created` and the
observed `foreground` event). It is never obtained with an `hc get` subprocess or a targeted metadata poll. Codex uses
the same object's `cwd`, `argv` (for `codex resume <uuid>`) and `pid` (for the Linux open-descriptor hint).

### Codex

`app/src/main/assets/chat/codex-transcript.sh` is one fixed POSIX `sh` body with two positional modes. `locate` scans
`${CODEX_HOME:-$HOME/.codex}/sessions` for `YYYY/MM/DD/rollout-*.jsonl` files and returns up to 16 candidates with an
`@open` flag, mtime, size and base64 first line. It first checks `/proc/<pid>/fd` on Linux for a rollout held open by
the terminal's foreground PID. The bounded scan collapses JSON whitespace before matching the JSON-escaped exact cwd,
so compact and spaced forms match alike; it skips first lines carrying `parent_thread_id` or an object `source`, so a
fan-out of children cannot fill the window and hide the parent, emits the exact-cwd rollouts first, keeps other
`cwd`-bearing files as a fallback after them, and sets `@more 1` when the window ended before every exact-cwd rollout.
`read` returns one byte window of a validated relative rollout path and always includes the first line (`@session`),
not only on a tail read, so an increment or a backward page can prove the bytes still belong to the same conversation.
The script uses `find`, `sort`, `head`, `tail`, `wc`, `grep`, `sed`, `date`, `base64` and Linux `readlink`; it does not
need Python or `jq`.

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

## Tilde and relative folders in spaces

The `whistl` document stores the folder exactly as typed (`~`, `~/code/web-app`, an absolute path).
herdr-core does not expand `~`, so the app resolves it once per machine: it starts a throwaway
terminal with `cwd` set to the folder and `argv = ["pwd"]`, reads the absolute path from its
output, and removes the terminal. The resolved path is cached locally, never written to the
document, and is what agent `cwd`s are matched against. A folder that cannot be resolved shows as
an error on that space row instead of silently landing under "No space".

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
