#!/bin/sh
# Fixed, read-only Codex CLI transcript locator and reader for machine.exec.
#
# Every value arrives as a positional parameter; nothing is interpolated into this body. Three modes:
#   locate <cwd> <created_ms> <resume_id> <pid> <max_candidates> <meta_max>
#   read <relative rollout path> <offset> <max_bytes> <end_offset> <meta_max>
#   index <relative rollout path> <offset> <max_bytes> <block_bytes> <meta_max>
#
# Codex keeps one JSONL rollout per conversation under ${CODEX_HOME:-$HOME/.codex}/sessions as
# YYYY/MM/DD/rollout-<timestamp>-<thread id>.jsonl. The locate mode returns the newest rollout files whose first
# session_meta line names the terminal's exact cwd in any JSON whitespace style. Spawned-agent rollouts and
# non-interactive `codex exec` rollouts (source "exec") are skipped by that scan so they cannot fill the window; the
# descriptor and resume branches still list an exec rollout. The Kotlin side parses the first line,
# rejects children, and excludes exec rollouts from its time/cwd fallback and from ambiguous matches.
# The read mode returns one byte window of one rollout, always with the first line so Kotlin can confirm that the bytes
# still belong to the same conversation before applying them. The index mode answers like read, but @data carries the
# prompt candidates found in the next block_bytes (see index_block) instead of the bytes themselves.
#
# Output is ASCII sections:
#   @whistl-codex 1
#   @candidate <relative path>   (locate, repeated)
#   @open 1 | @open 0            (locate; 1 = the PID holds this rollout open)
#   @mtime <milliseconds>        (locate)
#   @size <N>                    (locate; read when a file was used)
#   @meta                        (locate; followed by the first line as base64)
#   @more 1 | @more 0            (locate; 1 = the window stopped before every exact-cwd rollout)
#   @file missing | @file direct (read)
#   @start <S>                   (read, when a file was used)
#   @session                     (read; followed by the first line as base64)
#   @data                        (read, when a file was used)
#   <base64>                     (when the window is non-empty)
#   @end
#   @error nohome | @error nobase64 | @error badpath | @error badmode
#
# The command never writes on the machine and starts no daemon. It needs only sh builtins plus find, sort, head, tail,
# wc, grep, sed, date, base64, dd and awk for the index and, for the optional descriptor hint, readlink on Linux
# (/proc) or lsof where /proc is absent.

mode=$1

home=${HOME:-}
codex_home=${CODEX_HOME:-}
if [ -z "$codex_home" ]; then
    if [ -z "$home" ]; then
        printf '@error nohome\n'
        exit 3
    fi
    codex_home="$home/.codex"
fi
root="$codex_home/sessions"

if ! command -v base64 >/dev/null 2>&1; then
    printf '@error nobase64\n'
    exit 3
fi

printf '@whistl-codex 1\n'

# Scans $4 bytes of $1 from the line start $3 for prompts and prints the candidates: "<offset> <line start>" each, then
# "@next <offset> <1 when the file goes on>". Only whole lines count: the scan stops before an unfinished last line and
# before anything written after the file had $2 bytes, and a line that crosses the end of the block is read to its newline.
# The output stays under $5 bytes. The fields a harness writes after the text are checked here, on the whole line, because
# only its first 2 KiB are sent; a quote inside a JSON string is escaped, so a pattern with bare quotes matches keys only.
# dd starts at a 64 KiB boundary and awk skips to $3, because the tail of macOS copies byte by byte.
index_block() {
    dd if="$1" bs=65536 skip=$(($3 / 65536)) 2>/dev/null |
        LC_ALL=C awk -v pos=$(($3 / 65536 * 65536)) -v from="$3" -v size="$2" -v stop=$(($3 + $4)) -v cap="$5" '
        function wanted() { return $0 ~ /"type" *: *"UserMessage"/ }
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

case $mode in
locate)
    cwd=$2
    created=$3
    resume=$4
    pid=$5
    limit=$6
    meta_max=$7

    case $created in ''|*[!0-9]*) created=0 ;; esac
    case $pid in ''|*[!0-9]*) pid= ;; esac
    case $limit in ''|*[!0-9]*) limit=16 ;; esac
    case $meta_max in ''|*[!0-9]*) meta_max=65536 ;; esac
    [ "$limit" -gt 0 ] || limit=16
    [ "$meta_max" -gt 0 ] || meta_max=65536

    count=0
    more=0
    seen="
"
    # Codex writes the cwd JSON-escaped inside the first line, compact or with spaces. Escaping it the same way and
    # dropping JSON whitespace makes both styles match the exact cwd, while another workspace never matches.
    escaped_cwd=$(printf '%s' "$cwd" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/[[:space:]]//g')

    first_line() {
        head -c "$meta_max" "$1" 2>/dev/null | head -n 1
    }

    # A spawned agent's rollout never belongs to the terminal and must not consume the candidate window and hide the
    # parent (SPEC §2.5). The caller passes the JSON-whitespace-collapsed first line. Kotlin still rejects any child
    # that reaches it.
    is_child() {
        case $1 in
            *'"parent_thread_id"'*|*'"thread_source":"subagent"'*|*'"source":{'*) return 0 ;;
        esac
        return 1
    }

    # A non-interactive `codex exec` run is not the terminal's conversation by cwd or time. It is skipped only by the
    # scan phase, so a run in the same cwd cannot fill the window and hide the TUI rollout. It is deliberately not part
    # of is_child: the descriptor and resume branches still list it.
    is_exec() {
        case $1 in
            *'"source":"exec"'*) return 0 ;;
        esac
        return 1
    }

    collapse() {
        printf '%s' "$1" | sed -e 's/[[:space:]]//g'
    }

    # Whether one whitespace-collapsed first line records the terminal's exact cwd.
    matches_cwd() {
        printf '%s' "$1" | grep -F -q -- "\"cwd\":\"$escaped_cwd\""
    }

    # Emits one candidate. Open/resume hints are authoritative; a scan candidate also has to be young enough for the
    # terminal. The Kotlin side re-parses the JSON and applies the exact cwd, subagent and ambiguity rules.
    write_candidate() {
        file=$1
        open=$2
        first=$3
        [ -f "$file" ] || return 0
        [ -n "$first" ] || return 0
        mtime=$(date -r "$file" +%s 2>/dev/null) || mtime=0
        case $mtime in ''|*[!0-9]*) mtime=0 ;; esac
        mtime=$((mtime * 1000))
        if [ "$open" != 1 ] && [ -z "$resume" ] && [ "$created" -gt 0 ] && [ "$mtime" -gt 0 ]; then
            if [ "$mtime" -lt $((created - 5000)) ]; then
                return 0
            fi
        fi
        size=$(wc -c < "$file" 2>/dev/null) || return 0
        size=$((size + 0))
        rel=${file#"$root"/}
        case "$seen" in
            *"
$rel
"*) return 0 ;;
        esac
        seen="$seen$rel
"
        printf '@candidate %s\n' "$rel"
        printf '@open %s\n' "$open"
        printf '@mtime %s\n' "$mtime"
        printf '@size %s\n' "$size"
        printf '@meta\n'
        printf '%s' "$first" | base64
        count=$((count + 1))
        return 0
    }

    # Avoid rereading metadata already emitted by an authoritative hint.
    already_seen() {
        rel=${1#"$root"/}
        case "$seen" in
            *"
$rel
"*) return 0 ;;
        esac
        return 1
    }

    # Lists one path the PID holds open when it is a rollout under the sessions directory. A child rollout is skipped
    # so a fan-out cannot fill the window before the parent.
    open_candidate() {
        case $1 in
            "$root"/*/rollout-*.jsonl) ;;
            *) return 0 ;;
        esac
        already_seen "$1" && return 0
        first=$(first_line "$1")
        is_child "$(collapse "$first")" && return 0
        write_candidate "$1" 1 "$first"
    }

    # The PID's open descriptors are the strongest hint: the process itself names the rollout it is writing. Linux
    # reads /proc/<pid>/fd; where /proc is absent (macOS) `lsof` names the same descriptors when it is installed.
    # Elsewhere the exact-cwd/created-time path below is used. `-n -P` keep lsof from resolving the agent's many
    # sockets to host and service names, which costs a DNS round trip each and can stall offline.
    if [ -n "$pid" ] && [ -d "/proc/$pid/fd" ]; then
        for fd in "/proc/$pid/fd/"*; do
            [ "$count" -ge "$limit" ] && break
            target=$(readlink "$fd" 2>/dev/null) || continue
            open_candidate "$target"
        done
    elif [ -n "$pid" ] && command -v lsof >/dev/null 2>&1; then
        while IFS= read -r line; do
            [ "$count" -ge "$limit" ] && break
            case $line in
                n*) open_candidate "${line#n}" ;;
            esac
        done <<EOF
$(lsof -a -n -P -p "$pid" -Fn 2>/dev/null)
EOF
    fi

    # An explicit `codex resume <id>` is authoritative, including for an old rollout and any JSON whitespace style.
    if [ -n "$resume" ]; then
        for file in "$root"/*/*/*/rollout-*"$resume".jsonl; do
            [ "$count" -ge "$limit" ] && break
            already_seen "$file" && continue
            first=$(first_line "$file")
            [ -n "$first" ] || continue
            printf '%s' "$first" | grep -F -q -- '"cwd"' || continue
            is_child "$(collapse "$first")" && continue
            write_candidate "$file" 0 "$first"
        done
    fi

    if [ "$count" -lt "$limit" ]; then
        # Newest first by the timestamp embedded in the rollout name, so a bounded scan sees current conversations.
        # Keep a two-day guard beyond the exact cutoff: find rounds ages to days and its clock may differ slightly.
        # If the cutoff or remote clock is unavailable, retain the unfiltered bounded scan; resumes may name old files.
        age_days=
        now=$(date +%s 2>/dev/null) || now=
        case $now in ''|*[!0-9]*) now=0 ;; esac
        if [ -z "$resume" ] && [ "$created" -gt 0 ] && [ "$now" -gt 0 ]; then
            age_seconds=$((now - created / 1000 + 5))
            [ "$age_seconds" -ge 0 ] || age_seconds=0
            age_days=$((age_seconds / 86400 + 2))
        fi
        if [ -n "$age_days" ]; then
            files=$(find "$root" -type f -name 'rollout-*.jsonl' -mtime "-$age_days" 2>/dev/null | sort -r | head -n 257)
        else
            files=$(find "$root" -type f -name 'rollout-*.jsonl' 2>/dev/null | sort -r | head -n 257)
        fi
        scanned=0
        ours="
"
        others="
"
        old_ifs=$IFS
        set -f
        IFS='
'
        for file in $files; do
            scanned=$((scanned + 1))
            if [ "$scanned" -gt 256 ]; then more=1; break; fi
            already_seen "$file" && continue
            rel=${file#"$root"/}
            # Only schema-valid relative paths can be used as tab-delimited cache keys.
            case $rel in
                [0-9][0-9][0-9][0-9]/[0-9][0-9]/[0-9][0-9]/rollout-*.jsonl) ;;
                *) continue ;;
            esac
            name=${rel#??????????/rollout-}
            name=${name%.jsonl}
            case $name in ''|*[!A-Za-z0-9._:+-]*) continue ;; esac
            [ "${#name}" -le 200 ] || continue
            first=$(first_line "$file")
            [ -n "$first" ] || continue
            collapsed=$(collapse "$first")
            is_child "$collapsed" && continue
            is_exec "$collapsed" && continue
            printf '%s' "$collapsed" | grep -F -q -- '"cwd"' || continue
            entry="$rel	$first"
            if matches_cwd "$collapsed"; then
                ours="$ours$entry
"
            else
                # A valid session in another whitespace/escape style must not vanish in the pre-filter; Kotlin
                # parses the line and rejects it unless the cwd is the terminal's exact one.
                others="$others$entry
"
            fi
        done
        # Emit the exact-cwd rollouts first so other workspaces cannot crowd them out of the window, then the
        # fallback set. The first list is the only one whose truncation can hide a same-cwd pair.
        drain() {
            list=$1
            strict=$2
            for entry in $list; do
                rel=${entry%%	*}
                first=${entry#*	}
                if [ "$count" -ge "$limit" ]; then
                    [ "$strict" = 1 ] && more=1
                    break
                fi
                [ -n "$first" ] || continue
                write_candidate "$root/$rel" 0 "$first"
            done
        }
        drain "$ours" 1
        drain "$others" 0
        IFS=$old_ifs
        set +f
    fi
    printf '@more %s\n' "$more"
    printf '@end\n'
    ;;
read|index)
    rel=$2
    offset=$3
    max=$4
    end=$5
    meta_max=$6

    case $rel in
        [0-9][0-9][0-9][0-9]/[0-9][0-9]/[0-9][0-9]/rollout-*.jsonl) ;;
        *)
            printf '@error badpath\n'
            exit 4
            ;;
    esac
    case $rel in
        *..*|*//*)
            printf '@error badpath\n'
            exit 4
            ;;
    esac
    case $max in ''|*[!0-9]*) max=0 ;; esac
    case $meta_max in ''|*[!0-9]*) meta_max=65536 ;; esac

    file="$root/$rel"
    if [ ! -f "$file" ]; then
        printf '@file missing\n'
        printf '@end\n'
        exit 0
    fi
    printf '@file direct\n'
    size=$(wc -c < "$file")
    size=$((size + 0))
    printf '@size %s\n' "$size"

    # Every read carries the first line so the reader can confirm the bytes still belong to this terminal's
    # conversation. A rollout replaced in place (even with an equal or larger size) must never be appended.
    if [ "$meta_max" -gt 0 ]; then
        printf '@session\n'
        head -c "$meta_max" "$file" | head -n 1 | base64
    fi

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
            # As in the Claude reader: a window that starts exactly at a line start is moved back one byte so the
            # shared splitter keeps that first complete line.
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
