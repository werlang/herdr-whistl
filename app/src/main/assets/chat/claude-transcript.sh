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
# The command never writes on the machine and starts no daemon. It needs only sh builtins plus head, tail, wc and base64.
# $1 pid, $2 relative JSONL path or empty, $3 offset (-1 tail or >= 0), $4 max bytes, $5 scan session id or empty,
# $6 exclusive end offset for a backward page, or empty for "to the end".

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
