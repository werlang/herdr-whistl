#!/bin/sh
# Fixed, read-only Claude Code transcript reader for machine.exec.
#
# Every value arrives as a positional parameter; nothing is interpolated into this body. Output is ASCII sections:
#   @whistl-chat 1
#   @meta | @nometa
#   @file missing | @file direct | @file found <dir>
#   @size <N>                    (only when a file was used)
#   @start <S>                   (only when a file was used)
#   @data
#   <base64>                     (only when S < N)
#   @end
#
# The command never writes on the machine and starts no daemon. It needs only sh builtins plus head, tail, wc, base64 and,
# for the prompt index, dd and awk.
# $1 pid, $2 relative JSONL path or empty, $3 offset (-1 tail or >= 0), $4 max bytes, $5 scan session id or empty,
# $6 exclusive end offset for a backward page, or empty for "to the end".
# $7 "index" for the prompt index: @data then carries the prompt candidates found in the $6 bytes after $3 (see
# index_block) instead of the bytes themselves, and $4 caps them.

printf '@whistl-chat 1\n'

home=${HOME:-}
if [ -z "$home" ]; then
    printf '@error nohome\n'
    exit 3
fi

if ! command -v base64 >/dev/null 2>&1; then
    printf '@error nobase64\n'
    exit 3
fi

pid=$1
rel=$2
offset=$3
max=$4
scan_sid=$5
end=$6
mode=$7

# Scans $4 bytes of $1 from the line start $3 for prompts and prints the candidates: "<offset> <line start>" each, then
# "@next <offset> <1 when the file goes on>". Only whole lines count: the scan stops before an unfinished last line and
# before anything written after the file had $2 bytes, and a line that crosses the end of the block is read to its newline.
# The output stays under $5 bytes. The fields a harness writes after the text are checked here, on the whole line, because
# only its first 2 KiB are sent; a quote inside a JSON string is escaped, so a pattern with bare quotes matches keys only.
# dd starts at a 64 KiB boundary and awk skips to $3, because the tail of macOS copies byte by byte.
index_block() {
    dd if="$1" bs=65536 skip=$(($3 / 65536)) 2>/dev/null |
        LC_ALL=C awk -v pos=$(($3 / 65536 * 65536)) -v from="$3" -v size="$2" -v stop=$(($3 + $4)) -v cap="$5" '
        function wanted() {
            # Most lines are neither, so this test runs first.
            if ($0 !~ /"type" *: *"(user|queued_command)"/ || $0 ~ /"isSidechain" *: *true/) return 0
            if ($0 ~ /"type" *: *"queued_command"/) return $0 ~ /"origin" *: *\{[^{}]*"kind" *: *"human"/
            if ($0 ~ /"(isMeta|isCompactSummary)" *: *true/ || $0 ~ /"promptSource" *: *"system"/) return 0
            if ($0 ~ /"origin" *: *\{[^{}]*"kind" *: *"/) {
                if ($0 ~ /"origin" *: *\{[^{}]*"kind" *: *"(task[-_]notification|auto[-_]continuation|peer)"/) return 0
            } else if ($0 ~ /"turnOrigin" *: *\{[^{}]*"kind" *: *"(task[-_]notification|auto[-_]continuation|peer)"/) return 0
            if ($0 ~ /"tool_result"/) {
                # Tool results are most of the file: only one with a text part of its own beside it can hold a prompt.
                if ($0 !~ /\} *, *\{ *"(type" *: *"text"|text" *:)/ &&
                    $0 !~ /"message" *: *\{[^[]*"content" *: *\[ *\{ *"type" *: *"text"/) return 0
                gsub(/"content":"([^"\\]|\\.)*"/, "\"content\":\"\"")
            }
            return 1
        }
        function emit(line) {
            if (length(line) > 2048) {
                # An image before the text would push it out of the kept start.
                gsub(/"(data|image_url)":"[^"\\]*"/, "\"data\":\"\"", line)
                line = substr(line, 1, 2048)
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

meta="$home/.claude/sessions/$pid.json"
if [ -f "$meta" ]; then
    printf '@meta\n'
    head -c 65536 "$meta" | base64
else
    printf '@nometa\n'
fi

file=
file_header=
if [ -n "$rel" ]; then
    direct="$home/.claude/projects/$rel"
    if [ -f "$direct" ]; then
        file=$direct
        file_header='@file direct'
    fi
fi
if [ -z "$file" ] && [ -n "$scan_sid" ]; then
    for candidate in "$home"/.claude/projects/*/"$scan_sid".jsonl; do
        if [ -f "$candidate" ]; then
            file=$candidate
            dir=${candidate%/*}
            dir=${dir##*/}
            file_header="@file found $dir"
            break
        fi
    done
fi

if [ -z "$file" ]; then
    printf '@file missing\n'
    printf '@end\n'
    exit 0
fi

printf '%s\n' "$file_header"
# macOS `wc -c` pads its answer with spaces; normalise before it reaches arithmetic or the frame.
size=$(wc -c < "$file")
size=$((size + 0))
printf '@size %s\n' "$size"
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
        # The byte before a 0-based start is read with `tail -c +start` (1-based). When it is a newline the window
        # begins exactly at a line start; move the window back one byte so the reader's partial-line drop keeps that
        # first complete line. One extra byte keeps the last line of the file inside the same window.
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
