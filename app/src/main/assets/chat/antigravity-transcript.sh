#!/bin/sh
# Fixed, read-only Antigravity CLI transcript locator and reader for machine.exec.
#
# Every value arrives as a positional parameter; nothing is interpolated into this body. Three modes:
#   locate <cwd> <created_ms> <session_hint> <pid> <max_candidates> <current_rel_path> <hint_priority>
#   read <relative transcript path> <offset> <max_bytes> <end_offset>
#   index <relative transcript path> <offset> <max_bytes> <block_bytes>
#
# The index mode answers like read, but @data carries the prompt candidates found in the next block_bytes (see
# index_block) instead of the bytes themselves.
#
# <hint_priority> is 1 for a strong resume hint and 0 for a caller that knows only a weak initial-argv reading; an
# omitted value is read as 0. The reader sends 1: a valid hint whose transcript is not written yet waits for its UUID,
# while a descriptor or loaded conversation still wins by order.
#
# Antigravity keeps one conversation per UUID under ~/.gemini/antigravity-cli/brain/<uuid>/. Its transcript is
# .system_generated/logs/transcript_full.jsonl when the CLI wrote the uncompressed file, else transcript.jsonl. The
# locate mode emits, in the order the Kotlin side prefers them: a file the foreground PID holds open (a presence lock
# outranks a conversation database, which outranks a brain file), the conversation already being read, a resume hint
# only when nothing stronger is present, then root conversations whose conversation_summaries.db workspace metadata
# names the terminal's exact cwd. It never reads transcript text to locate a conversation, never looks at a terminal's
# display name and never writes on the machine.
#
# The cwd fallback decodes each workspace_uris file URI and compares the local path by equality; it keeps only root
# conversations (empty parent_conversation_id) and requires the transcript birth time to be compatible with the
# terminal. It runs through python3 only when python3 exists and opens the SQLite database with mode=ro&immutable=1,
# so it creates neither a WAL nor any journal/sidecar. immutable=1 ignores a live WAL, so the helper waits briefly
# while -wal has bytes or -journal exists, then compares the database identity, size and high-resolution times before
# and after the query and emits only when both agree. Without python3 the hint, descriptor and read paths still work.
#
# Output is ASCII sections:
#   @whistl-antigravity 1
#   @candidate <relative path>  (repeated)
#   @open 1 | @open 0           (1 = the PID holds this conversation open)
#   @hint 1 | @hint 0           (1 = the explicit resume hint named it)
#   @created <milliseconds>     (birth time, or 0 when the file system does not report one)
#   @mtime <milliseconds>
#   @size <N>
#   @cwd 1 | @cwd 0             (1 = root workspace metadata names the terminal's exact cwd)
#   @more 1 | @more 0           (1 = the scan stopped at the candidate cap)
#   @file missing | @file direct
#   @fileid <device:inode>      (read, when available; detects a replaced file)
#   @start <S>
#   @data
#   <base64>
#   @end
#   @error nohome | @error nobase64 | @error badpath | @error badmode
#
# The command needs only sh builtins plus head, tail, wc, stat, base64, sleep, dd and awk for the index and, on Linux,
# readlink; lsof is used only when /proc is absent and the program is installed. python3 is optional and only used for the
# metadata fallback.

mode=$1

home=${HOME:-}
if [ -z "$home" ]; then
    printf '@error nohome\n'
    exit 3
fi
root="$home/.gemini/antigravity-cli"
brain="$root/brain"

if ! command -v base64 >/dev/null 2>&1; then
    printf '@error nobase64\n'
    exit 3
fi

printf '@whistl-antigravity 1\n'

# Scans $4 bytes of $1 from the line start $3 for prompts and prints the candidates: "<offset> <line start>" each, then
# "@next <offset> <1 when the file goes on>". Only whole lines count: the scan stops before an unfinished last line and
# before anything written after the file had $2 bytes, and a line that crosses the end of the block is read to its newline.
# The output stays under $5 bytes. The fields a harness writes after the text are checked here, on the whole line, because
# only its first 2 KiB are sent; a quote inside a JSON string is escaped, so a pattern with bare quotes matches keys only.
# dd starts at a 64 KiB boundary and awk skips to $3, because the tail of macOS copies byte by byte.
index_block() {
    dd if="$1" bs=65536 skip=$(($3 / 65536)) 2>/dev/null |
        LC_ALL=C awk -v pos=$(($3 / 65536 * 65536)) -v from="$3" -v size="$2" -v stop=$(($3 + $4)) -v cap="$5" '
        function wanted() { return $0 ~ /"type" *: *"USER_INPUT"/ }
        # Drops the context blocks the app hides, which could fill the kept start and leave the prompt out of it.
        function visible(line,   kept, rest, end_tag, at) {
            while (match(line, /<(system-reminder|local-command-[a-z]+|task-notification|ADDITIONAL_METADATA|USER_SETTINGS_CHANGE|EXTREMELY_IMPORTANT|user_info|context)[ >]/)) {
                rest = substr(line, RSTART)
                end_tag = "</" substr(rest, 2, RLENGTH - 2) ">"
                at = index(rest, end_tag)
                if (at) {
                    kept = kept substr(line, 1, RSTART - 1)
                    line = substr(rest, at + length(end_tag))
                } else {
                    kept = kept substr(line, 1, RSTART + RLENGTH - 1)
                    line = substr(rest, RLENGTH + 1)
                }
            }
            return kept line
        }
        function emit(line) {
            if (length(line) > 2048) {
                # An image before the text would push it out of the kept start.
                gsub(/"(data|image_url)":"[^"\\]*"/, "\"data\":\"\"", line)
                line = substr(visible(line), 1, 2048)
            }
            line = sprintf("%.0f ", pos) line
            if (used + length(line) + 1 > cap) return 0
            used += length(line) + 1
            print line
            return 1
        }
        {
            after = pos + length($0) + 1
            if (pos < from) { pos = after; next }
            if (after > size) { more = 0; exit }
            if (wanted() && !emit($0)) { more = 1; exit }
            pos = after
            if (pos >= stop) { more = pos < size; exit }
        }
        END { printf "@next %.0f %d\n", pos, more }'
}

is_uuid() {
    case $1 in
        ''|*[!0-9a-fA-F-]*) return 1 ;;
        ????????-????-????-????-????????????) return 0 ;;
        *) return 1 ;;
    esac
}

strip_deleted() {
    case $1 in
        *" (deleted)") printf '%s\n' "${1% (deleted)}" ;;
        *) printf '%s\n' "$1" ;;
    esac
}

extract_cid() {
    value=$1
    case $value in
        "$root"/presence/*.lock)
            name=${value##*/}
            name=${name%.lock}
            is_uuid "$name" && { printf '%s\n' "$name"; return 0; }
            ;;
        "$root"/conversations/*.db|"$root"/conversations/*.db-wal|"$root"/conversations/*.db-shm)
            name=${value##*/}
            name=${name%.db-wal}
            name=${name%.db-shm}
            name=${name%.db}
            is_uuid "$name" && { printf '%s\n' "$name"; return 0; }
            ;;
        "$root"/brain/*/*)
            rest=${value#"$root"/brain/}
            name=${rest%%/*}
            is_uuid "$name" && { printf '%s\n' "$name"; return 0; }
            ;;
    esac
    return 1
}

fd_rank() {
    case $1 in
        "$root"/presence/*) printf '3\n' ;;
        "$root"/conversations/*) printf '2\n' ;;
        "$root"/brain/*) printf '1\n' ;;
        *) return 1 ;;
    esac
}

append_unique() {
    list=$1
    item=$2
    case "
$list
" in
        *"
$item
"*) printf '%s' "$list" ;;
        *)
            if [ -z "$list" ]; then
                printf '%s' "$item"
            else
                printf '%s\n%s' "$list" "$item"
            fi
            ;;
    esac
}

resolve_log() {
    logs="$brain/$1/.system_generated/logs"
    if [ -f "$logs/transcript_full.jsonl" ]; then
        printf '%s\n' "$logs/transcript_full.jsonl"
        return 0
    fi
    if [ -f "$logs/transcript.jsonl" ]; then
        printf '%s\n' "$logs/transcript.jsonl"
        return 0
    fi
    return 1
}

file_size() {
    # A pending candidate's transcript may not exist yet. Check before the `< "$1"` redirection, whose own failure
    # message is emitted before `2>/dev/null` can apply and would otherwise corrupt the ASCII frame.
    if [ ! -f "$1" ]; then
        printf '0\n'
        return 0
    fi
    size=$(wc -c < "$1" 2>/dev/null) || size=0
    size=${size##* }
    case $size in ''|*[!0-9]*) size=0 ;; esac
    printf '%s\n' "$size"
}

file_mtime_ms() {
    seconds=$(stat -c %Y "$1" 2>/dev/null) || seconds=""
    case $seconds in
        ''|*[!0-9]*) seconds=$(stat -f %m "$1" 2>/dev/null) || seconds=0 ;;
    esac
    case $seconds in ''|*[!0-9]*) seconds=0 ;; esac
    printf '%s\n' $((seconds * 1000))
}

file_created_ms() {
    seconds=$(stat -c %W "$1" 2>/dev/null) || seconds=""
    case $seconds in
        ''|*[!0-9]*) seconds=$(stat -f %B "$1" 2>/dev/null) || seconds=0 ;;
    esac
    case $seconds in ''|*[!0-9]*) seconds=0 ;; esac
    printf '%s\n' $((seconds * 1000))
}

file_id() {
    id=$(stat -c '%d:%i' "$1" 2>/dev/null) || id=""
    case $id in
        *:*) ;;
        *) id=$(stat -f '%d:%i' "$1" 2>/dev/null) || id="" ;;
    esac
    case $id in *[!0-9A-Fa-f:.-]*) id="" ;; esac
    printf '%s\n' "$id"
}

metadata_cids() {
    command -v python3 >/dev/null 2>&1 || return 1
    db="$root/conversation_summaries.db"
    [ -f "$db" ] || return 1
    attempt=0
    while [ "$attempt" -lt 3 ]; do
        attempt=$((attempt + 1))
        python3 - "$db" "$cwd" 2>/dev/null <<'PY'
import json
import os
import re
import sqlite3
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

db_path, cwd = sys.argv[1], sys.argv[2]
db = Path(db_path)
wal = Path(str(db) + "-wal")
journal = Path(str(db) + "-journal")
want = os.path.normpath(cwd)
uuid = re.compile(
    r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
)


def sidecar_active():
    # A non-empty WAL or a rollback journal means the main file is stale or partial. immutable=1 never reads the
    # sidecar, so there is nothing safe to emit until the writer checkpoints or commits.
    try:
        if wal.exists() and wal.stat().st_size > 0:
            return True
        return journal.exists()
    except OSError:
        return True


def signature():
    # Identity, size and nanosecond times expose a checkpoint or an in-place rewrite, even one that keeps the size.
    status = db.stat()
    return status.st_dev, status.st_ino, status.st_size, status.st_mtime_ns, status.st_ctime_ns


def local_path(value):
    text = value.strip()
    if not text:
        return None
    if text.startswith("file:"):
        parts = urlsplit(text)
        if parts.netloc not in ("", "localhost"):
            return None
        return unquote(parts.path)
    if text.startswith("/"):
        return unquote(text)
    return None


if sidecar_active():
    sys.exit(2)
try:
    before = signature()
except OSError:
    sys.exit(1)

try:
    uri = db.as_uri() + "?mode=ro&immutable=1"
    connection = sqlite3.connect(uri, uri=True)
    connection.execute("PRAGMA query_only=1")
    rows = connection.execute(
        "SELECT conversation_id, workspace_uris FROM conversation_summaries "
        "WHERE COALESCE(parent_conversation_id, '') = '' "
        "ORDER BY last_modified_time DESC"
    ).fetchall()
    connection.close()
except Exception:
    sys.exit(1)

# emit only after confirming that the checkpoint did not move under the immutable read
try:
    if sidecar_active() or signature() != before:
        sys.exit(2)
except OSError:
    sys.exit(2)

for conversation_id, workspace_uris in rows:
    if not isinstance(conversation_id, str) or not uuid.fullmatch(conversation_id):
        continue
    try:
        values = json.loads(workspace_uris) if isinstance(workspace_uris, str) else []
    except Exception:
        continue
    if not isinstance(values, list):
        continue
    for value in values:
        if not isinstance(value, str):
            continue
        path = local_path(value)
        if path is not None and os.path.normpath(path) == want:
            print(conversation_id.lower())
            break
PY
        status=$?
        if [ "$status" -eq 0 ]; then
            return 0
        fi
        # 2 means the main file is behind a live WAL or rollback journal. Give the writer a brief chance to
        # checkpoint; any other failure, or a sidecar that survives the wait, leaves the fallback unavailable.
        [ "$status" -eq 2 ] || return 1
        [ "$attempt" -lt 3 ] || break
        if ! sleep 0.1 2>/dev/null; then
            sleep 1 2>/dev/null || break
        fi
    done
    return 1
}

seen_rel="
"
count=0
more=0

emit_candidate() {
    file=$1
    open=$2
    hint=$3
    proven=$4
    rel=${file#"$brain"/}
    case "$seen_rel" in
        *"
$rel
"*) return 0 ;;
    esac
    seen_rel="$seen_rel$rel
"
    printf '@candidate %s\n' "$rel"
    printf '@open %s\n' "$open"
    printf '@hint %s\n' "$hint"
    printf '@created %s\n' "$(file_created_ms "$file")"
    printf '@mtime %s\n' "$(file_mtime_ms "$file")"
    printf '@size %s\n' "$(file_size "$file")"
    printf '@cwd %s\n' "$proven"
    count=$((count + 1))
}

emit_cid() {
    cid=$1
    open=$2
    hint=$3
    if found=$(resolve_log "$cid"); then
        emit_candidate "$found" "$open" "$hint" 0
    else
        # A strong hint or a descriptor may name a conversation whose transcript has not been written yet. The
        # candidate still carries the UUID so the reader waits for that session instead of adopting another cwd.
        emit_candidate "$brain/$cid/.system_generated/logs/transcript_full.jsonl" "$open" "$hint" 0
    fi
}

collect_fd() {
    target=$(strip_deleted "$1")
    rank=$(fd_rank "$target") || return 0
    cid=$(extract_cid "$target") || return 0
    is_uuid "$cid" || return 0
    case $rank in
        3) presence_cids=$(append_unique "$presence_cids" "$cid") ;;
        2) db_cids=$(append_unique "$db_cids" "$cid") ;;
        1) brain_cids=$(append_unique "$brain_cids" "$cid") ;;
    esac
}

case $mode in
locate)
    cwd=$2
    created=$3
    hint=$4
    pid=$5
    limit=$6
    current=$7
    # 1 is a foreground-argv hint; 0 is an initial-argv hint (the weaker reading). An omitted value is 0.
    hint_priority=${8:-0}

    case $created in ''|*[!0-9]*) created=0 ;; esac
    case $pid in ''|*[!0-9]*) pid= ;; esac
    case $limit in ''|*[!0-9]*) limit=16 ;; esac
    [ "$limit" -gt 0 ] || limit=16
    case $hint_priority in 1) hint_priority=1 ;; *) hint_priority=0 ;; esac

    # 1. Collect the descriptors the foreground PID holds. Only paths inside the effective Antigravity store count,
    #    and a presence lock is stronger evidence than a conversation database or a brain file. Every descriptor in
    #    the strongest non-empty group is kept, so two equally strong sessions become visible to the ambiguity check
    #    instead of the first glob or the last write silently winning.
    presence_cids=""
    db_cids=""
    brain_cids=""
    if [ -n "$pid" ] && [ -d "/proc/$pid/fd" ]; then
        for fd in "/proc/$pid/fd/"*; do
            target=$(readlink "$fd" 2>/dev/null) || continue
            collect_fd "$target"
        done
    elif [ -n "$pid" ] && command -v lsof >/dev/null 2>&1; then
        while IFS= read -r line; do
            case $line in
                n*) collect_fd "${line#n}" ;;
            esac
        done <<EOF
$(lsof -a -p "$pid" -Fn 2>/dev/null)
EOF
    fi
    has_open=0
    [ -n "$presence_cids$db_cids$brain_cids" ] && has_open=1

    hint_id=""
    is_uuid "$hint" && hint_id=$hint

    # 2. A conversation the foreground PID holds open names what the process is writing now, so it outranks a resume
    #    argument from process start. When the strongest group names a session whose transcript does not exist yet,
    #    emit the pending candidate and stop: a descriptor is a strong identity and must not hand the terminal to
    #    another conversation through the cwd fallback.
    if [ "$has_open" = 1 ]; then
        for rank in 3 2 1; do
            case $rank in
                3) group=$presence_cids ;;
                2) group=$db_cids ;;
                1) group=$brain_cids ;;
            esac
            [ -n "$group" ] || continue
            old_ifs=$IFS
            IFS='
'
            for cid in $group; do
                if [ "$count" -ge "$limit" ]; then
                    more=1
                    break
                fi
                emit_cid "$cid" 1 0
            done
            IFS=$old_ifs
            break
        done
        printf '@more %s\n' "$more"
        printf '@end\n'
        exit 0
    fi

    # 3. The conversation already loaded, with the full transcript preferred if it appeared since the last poll. It
    #    outranks every hint, so an old or conflicting process-start argument cannot pull the reader back while the
    #    loaded file still exists. This is also the compact -> full upgrade path when the terminal reports no cwd, hint
    #    or descriptor.
    if [ -n "$current" ]; then
        case $current in
            *..*|/*|*//*) ;;
            *)
                current_cid=${current%%/*}
                if is_uuid "$current_cid" && [ "$count" -lt "$limit" ]; then
                    emit_cid "$current_cid" 0 0
                fi
                ;;
        esac
    fi

    # 4. A strong resume hint applies only when there is no descriptor and nothing loaded; the loaded conversation
    #    already returned above, so a static resume argument cannot pull the reader back. A missing strong hint waits
    #    for its UUID instead of falling through to a cwd candidate.
    if [ -n "$hint_id" ] && [ "$count" -eq 0 ] && [ "$hint_priority" = 1 ]; then
        emit_cid "$hint_id" 0 1
        printf '@more 0\n@end\n'
        exit 0
    fi

    # 5. An initial-argv hint is weaker still: it is used only when nothing is loaded and a descriptor does not exist.
    #    A missing weak hint falls through to the metadata proof instead of blocking it.
    if [ -n "$hint_id" ] && [ "$count" -eq 0 ]; then
        if found=$(resolve_log "$hint_id"); then
            emit_candidate "$found" 0 1 0
            printf '@more 0\n@end\n'
            exit 0
        fi
    fi

    # 6. The structured metadata fallback. Only a root conversation whose workspace_uris carry the terminal's exact
    #    decoded local path is eligible; the transcript's birth time must be compatible with the terminal. Transcript
    #    text is never searched, so a prompt that mentions a directory cannot claim another conversation.
    if [ "$count" -lt "$limit" ] && [ -n "$cwd" ] && [ "$cwd" != "/" ]; then
        metadata=$(metadata_cids) || metadata=""
        old_ifs=$IFS
        IFS='
'
        for cid in $metadata; do
            if [ "$count" -ge "$limit" ]; then
                more=1
                break
            fi
            is_uuid "$cid" || continue
            found=$(resolve_log "$cid") || continue
            file_created=$(file_created_ms "$found")
            if [ "$created" -gt 0 ]; then
                [ "$file_created" -gt 0 ] || continue
                [ "$file_created" -ge $((created - 5000)) ] || continue
            fi
            emit_candidate "$found" 0 0 1
        done
        IFS=$old_ifs
    fi
    printf '@more %s\n' "$more"
    printf '@end\n'
    ;;
read|index)
    rel=$2
    offset=$3
    max=$4
    end=$5

    case $rel in
        *..*|/*|*//*)
            printf '@error badpath\n'
            exit 4
            ;;
    esac
    case $rel in
        */.system_generated/logs/transcript.jsonl|*/.system_generated/logs/transcript_full.jsonl) ;;
        *)
            printf '@error badpath\n'
            exit 4
            ;;
    esac
    read_cid=${rel%%/*}
    if ! is_uuid "$read_cid"; then
        printf '@error badpath\n'
        exit 4
    fi
    case $offset in ''|*[!0-9-]*) offset=-1 ;; esac
    case $max in ''|*[!0-9]*) max=0 ;; esac

    file="$brain/$rel"
    if [ ! -f "$file" ]; then
        printf '@file missing\n'
        printf '@end\n'
        exit 0
    fi
    printf '@file direct\n'
    size=$(file_size "$file")
    printf '@size %s\n' "$size"
    id=$(file_id "$file")
    [ -n "$id" ] && printf '@fileid %s\n' "$id"

    if [ "$mode" = index ]; then
        printf '@start %s\n' "$offset"
        printf '@data\n'
        if [ "$offset" -le "$size" ]; then
            index_block "$file" "$size" "$offset" "$end" "$max" | base64
        fi
        printf '@end\n'
        exit 0
    fi
    if [ "$offset" = "-1" ]; then
        start=$((size - max))
        length=$max
        if [ "$start" -lt 0 ]; then
            start=0
        elif [ "$start" -gt 0 ]; then
            # A window that starts exactly at a line start moves back one byte so the shared splitter keeps that line.
            prev_newline=$(tail -c +"$start" "$file" | head -c 1 | wc -l)
            prev_newline=$((prev_newline + 0))
            if [ "$prev_newline" -gt 0 ]; then
                start=$((start - 1))
                length=$((length + 1))
            fi
        fi
    else
        start=$offset
        if [ -n "$end" ] && [ "$end" -lt "$size" ]; then
            size=$end
        fi
        length=$((size - start))
        if [ "$length" -gt "$max" ]; then
            length=$max
        fi
    fi
    if [ "$length" -lt 0 ]; then
        length=0
    fi
    printf '@start %s\n' "$start"
    printf '@data\n'
    if [ "$start" -lt "$size" ] && [ "$length" -gt 0 ]; then
        tail -c +$((start + 1)) "$file" | head -c "$length" | base64
    fi
    printf '@end\n'
    ;;
*)
    printf '@error badmode\n'
    exit 4
    ;;
esac
