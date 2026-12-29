# Fixed, read-only OpenCode transcript reader for machine.exec.
#
# The body is constant and is run by the fixed `sh` trampoline in
# OpenCodeTranscriptCommand: the trampoline checks for `python3` and then
# `exec`s `python3 -I -c` with this body and every value in its own argv
# position. A missing interpreter is therefore a real exit 127 instead of a
# core `spawn_failed` before any result exists. Nothing is interpolated into
# SQL: every value is bound with `?`.
#
#   poll:    <db> poll    <title> <cwd> <sinceTime> <sinceSeq> <limit> <knownSessionId> <minCreatedMs> [<untitled> [<strictTitle>]]
#   earlier: <db> earlier <sessionId> <beforeSeq> <limit>
#   from:    <db> from    <sessionId> <firstSeq> <limit>
#   index:   <db> index   <sessionId> <afterSeq> <limit>
#
# `from` returns the rows from <firstSeq> on, oldest first; `more` says whether newer rows remain. `index` returns only
# the prompts after <afterSeq>, with their text cut short, and continues at `since_seq`; a session that no longer reaches
# <afterSeq> answers with `since_seq` 0, so the caller starts over.
#
# <untitled> is "1" when the terminal shows OpenCode's placeholder title (its home screen, or a session whose title is
# still NULL). It cannot identify a session, so the poll waits. "0", or no value at all,
# is the ordinary titled read. A strict title requires one title match without cwd/time fallback.
#
# It never writes on the machine. `mode=ro` is opened through an escaped file
# URI, SQLite temporaries stay in memory, and a WAL database whose -wal/-shm
# sidecars are absent is reported as a recoverable state instead of letting
# SQLite create them. The command needs only the Python standard library: no
# sqlite3 CLI, driver install, export or daemon.

import hashlib
import json
import os
import re
import sqlite3
import sys
from urllib.parse import quote

MAX_BYTES = 256 * 1024
DEFAULT_LIMIT = 20
MAX_LIMIT = 200
DEFAULT_DB = "~/.local/share/opencode/opencode.db"
FIELD_CAPS = (4000, 1024, 256, 64, 16, 0)
MIN_ROW_BYTES = 512
TAIL_RESERVE = 256
TYPE_CAP = 64
TITLE_CAP = 256
DIRECTORY_CAP = 1024
PROMPT_CAP = 2048
# The context blocks the app hides; cutting the text inside one would leave it without the closing tag.
HARNESS_BLOCK = re.compile(
    r"<(system-reminder|local-command-[a-z]+|task-notification|user_info|context|"
    r"ADDITIONAL_METADATA|USER_SETTINGS_CHANGE|EXTREMELY_IMPORTANT)\b[^>]*>[\s\S]*?</\1>",
    re.I,
)
SESSION_COLUMNS = "id, title, directory, time_updated"
MESSAGE_COLUMNS = "id, seq, type, time_updated, data"
EFFECTIVE_UPDATED_EXPR = (
    "MAX(m.time_updated, COALESCE("
    "(SELECT MAX(p.time_updated) FROM session_part p "
    "WHERE p.session_id = m.session_id AND p.message_id = m.id), 0))"
)


def emit(document, code=0):
    """Writes one JSON document as UTF-8 bytes and exits with a fixed code."""
    text = json.dumps(document, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    # Write bytes so a remote C locale cannot re-encode (or reject) the Unicode
    # payload before the app's UTF-8 decoder sees it.
    sys.stdout.buffer.write(text.encode("utf-8"))
    sys.stdout.buffer.write(b"\n")
    sys.exit(code)


def emit_bytes(payload, code=0):
    """Writes one already-bounded UTF-8 JSON document and its LF."""
    sys.stdout.buffer.write(payload)
    sys.stdout.buffer.write(b"\n")
    sys.exit(code)


def fail(code):
    """A fixed failure, never the underlying message or a traceback."""
    emit({"state": "error", "error": code}, 1)


def expand_home(path):
    """Expands a leading ~ with the remote HOME, or returns None when unavailable."""
    if not path.startswith("~"):
        return path
    home = os.environ.get("HOME")
    if not home:
        return None
    return home + path[1:]


def wal_without_sidecars(path):
    """Whether the database is WAL and one of its sidecars is absent."""
    try:
        with open(path, "rb") as handle:
            header = handle.read(20)
    except FileNotFoundError:
        return "missing"
    except OSError:
        return "error"
    if len(header) < 20:
        return "error"
    # SQLite header bytes 18/19 are the write/read format versions; 2 is WAL.
    if header[18] != 2:
        return None
    if not os.path.exists(path + "-wal") or not os.path.exists(path + "-shm"):
        # Opening this with mode=ro would make SQLite create the missing
        # sidecars. Report a state the app can retry without that write.
        return "wal"
    return None


def title_predicate(title):
    """The fixed title predicate, mirroring the reference titleClause."""
    truncated = re.match(r"^(.*?)(?:…|\.\.\.)$", title, re.S)
    if truncated and truncated.group(1).strip():
        escaped = truncated.group(1).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "title LIKE ? ESCAPE '\\'", escaped + "%"
    return "title = ?", title


def title_matches(connection, title, cwd):
    """At most two sessions with the title, exact directory first when known."""
    predicate, value = title_predicate(title)
    sql = "SELECT " + SESSION_COLUMNS + " FROM session_v2 WHERE parent_id IS NULL AND " + predicate
    arguments = [value]
    if cwd:
        sql += " AND directory = ?"
        arguments.append(cwd)
    sql += " ORDER BY time_updated DESC LIMIT 2"
    return connection.execute(sql, arguments).fetchall()


def known_session(connection, known):
    """The already loaded session, still present and not a child."""
    if not known:
        return None
    return connection.execute(
        "SELECT " + SESSION_COLUMNS + " FROM session_v2 WHERE id = ? AND parent_id IS NULL LIMIT 1",
        (known,),
    ).fetchone()


def fallback_sessions(connection, cwd, min_created):
    """At most two parent sessions in the exact directory, never another workspace."""
    sql = "SELECT " + SESSION_COLUMNS + " FROM session_v2 WHERE parent_id IS NULL AND directory = ?"
    arguments = [cwd]
    if min_created > 0:
        sql += " AND time_created >= ?"
        arguments.append(min_created)
    sql += " ORDER BY time_updated DESC LIMIT 2"
    return connection.execute(sql, arguments).fetchall()


def select_session(connection, title, cwd, min_created, known, untitled=False, strict_title=False):
    """Resolve a unique title, or apply the ordinary known-id/cwd fallback unless strict.

    A title change under the same foreground PID is the only signal that
    /new or /resume moved the conversation, so an exact or prefix title that
    matches one session is adopted. With no title, or with several matches,
    the loaded id stays. An initial reader with no single candidate is
    ambiguous and waits instead of adopting the most recently updated sibling.
    The shared home/untitled placeholder cannot identify a foreground session.
    """
    if untitled:
        return None
    current = known_session(connection, known)
    matches = title_matches(connection, title, cwd) if title else []
    if len(matches) == 1:
        return matches[0]
    if strict_title:
        return None
    if current is not None:
        return current
    if len(matches) > 1:
        return None
    if not cwd:
        # Without a directory a time-only fallback could select another
        # workspace's conversation. Wait for metadata instead.
        return None
    fallback = fallback_sessions(connection, cwd, min_created)
    if len(fallback) == 1:
        return fallback[0]
    return None


def session_record(row):
    """Session metadata clipped at fixed caps, so no title can own the frame."""
    record = {"id": row[0]}
    if row[1] is not None:
        record["title"] = clip_text(row[1], TITLE_CAP)
    if row[2] is not None:
        record["directory"] = clip_text(row[2], DIRECTORY_CAP)
    return record


def parse_json(raw):
    """Parses one JSON text column, mapping NaN/Infinity to null and corrupt JSON to None."""
    try:
        # NaN/Infinity are not JSON; map them to null instead of failing the whole read.
        return json.loads(raw, parse_constant=lambda value: None)
    except (TypeError, ValueError):
        return None


def has_session_part(connection):
    """Whether this store has the OpenCode v2.4.4+ session_part table."""
    return (
        connection.execute(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'session_part' LIMIT 1"
        ).fetchone()
        is not None
    )


def needs_parts(kind, parsed):
    """Whether an assistant row should hydrate content from session_part.

    When a row carries both non-empty inline content and session_part rows,
    inline content wins so migrated stores neither duplicate nor lose text.
    """
    if kind != "assistant" or not isinstance(parsed, dict):
        return False
    content = parsed.get("content")
    return content is None or (isinstance(content, list) and len(content) == 0)


def load_parts(connection, session_id, message_ids):
    """Loads session_part payloads for one page in a single IN query, ordered by ordinal."""
    if not message_ids or not has_session_part(connection):
        return {}
    placeholders = ",".join("?" for _ in message_ids)
    rows = connection.execute(
        "SELECT message_id, data FROM session_part "
        "WHERE session_id = ? AND message_id IN (" + placeholders + ") "
        "ORDER BY message_id ASC, ordinal ASC",
        [session_id] + list(message_ids),
    ).fetchall()
    grouped = {}
    for message_id, raw in rows:
        part = parse_json(raw)
        if part is not None:
            grouped.setdefault(message_id, []).append(part)
    return grouped


def message_record(seq, kind, updated, raw, parsed, parts=None):
    """Builds one message record, hydrating empty assistant content from session_part."""
    hydrated = False
    if parts and isinstance(parsed, dict):
        parsed["content"] = parts
        hydrated = True
    if hydrated:
        # Fingerprint and byte size cover the hydrated payload so a part update
        # (e.g. streaming text or tool completion) replaces the row on screen.
        encoded = json_bytes(parsed)
    else:
        encoded = raw.encode("utf-8") if isinstance(raw, str) else b""
    return {
        "seq": int(seq),
        "type": str(kind or ""),
        "time_updated": int(updated),
        "data": parsed,
        "size": len(encoded),
        "h": hashlib.sha256(encoded).hexdigest()[:16],
    }


def build_records(connection, session_id, rows):
    """Parses one page of session_message rows and hydrates assistant parts in one query."""
    parsed_rows = []
    candidate_ids = []
    seen_ids = set()
    for message_id, seq, kind, updated, raw in rows:
        parsed = parse_json(raw)
        parsed_rows.append((message_id, seq, kind, updated, raw, parsed))
        if needs_parts(kind, parsed) and message_id not in seen_ids:
            seen_ids.add(message_id)
            candidate_ids.append(message_id)
    parts_by_message = load_parts(connection, session_id, candidate_ids)
    return [
        message_record(seq, kind, updated, raw, parsed, parts_by_message.get(message_id))
        for message_id, seq, kind, updated, raw, parsed in parsed_rows
    ]


def clip_text(text, cap):
    """Clips one string, never splitting a surrogate pair."""
    if not isinstance(text, str) or len(text) <= cap:
        return text
    if cap <= 0:
        return ""
    # The ellipsis counts inside the cap, so the clipped value never exceeds it.
    end = cap - 1
    if end > 0 and 0xD800 <= ord(text[end - 1]) <= 0xDBFF:
        end -= 1
    return text[:end] + "…"


def clip_value(value, cap):
    """Clips strings recursively, keeping every key, list length and JSON shape."""
    if isinstance(value, str):
        return clip_text(value, cap)
    if isinstance(value, list):
        return [clip_value(item, cap) for item in value]
    if isinstance(value, dict):
        return {key: clip_value(item, cap) for key, item in value.items()}
    return value


def json_bytes(value):
    """The exact UTF-8 bytes a value will occupy inside the frame."""
    text = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    try:
        return text.encode("utf-8")
    except UnicodeEncodeError:
        # A JSON escape can decode to a lone surrogate; ASCII escaping keeps
        # the row valid and keeps the byte measurement exact.
        return json.dumps(value, ensure_ascii=True, separators=(",", ":"), allow_nan=False).encode("ascii")


def render_row(record, allowance):
    """One row as JSON under [allowance], clipping before giving up its payload."""
    base = dict(record)
    base["type"] = clip_text(str(record["type"]), TYPE_CAP)
    for cap in FIELD_CAPS:
        candidate = dict(base)
        candidate["data"] = clip_value(record["data"], cap)
        text = json_bytes(candidate)
        if len(text) <= allowance:
            return text
    # One pathological row still exceeds its share with empty strings. Keep
    # its identity and fingerprint so the cursor can move past it.
    base["data"] = None
    return json_bytes(base)


def fit_document(session, records, has_earlier, more_hint, reverse_allocation, since, since_seq):
    """Builds one exactly bounded frame; returns (payload, sinceTime, sinceSeq).

    Complete rows are packed under `MAX_BYTES - 1` (the LF is written by the
    caller), including the clipped session metadata, the row separators and
    the cursor fields. Rows are never re-clipped after packing, so work is
    proportional to this bounded page, not to the loaded history.
    """
    session_text = b"null" if session is None else json_bytes(session_record(session))
    fitted = fit_with_metadata(session_text, records, has_earlier, more_hint,
                               reverse_allocation, since, since_seq)
    if fitted is not None:
        return fitted
    # The metadata alone cannot exceed the frame once clipped, but keep a
    # second, smaller shape so a future metadata field cannot stall the poll.
    smaller = b"null" if session is None else json_bytes({"id": session[0]})
    return fit_with_metadata(smaller, records, has_earlier,
                             more_hint, reverse_allocation, since, since_seq)


def fit_with_metadata(session_text, records, has_earlier, more_hint, reverse_allocation, since, since_seq):
    head = b'{"state":"ok","session":' + session_text + b',"messages":['
    # The tail is at most a few hundred bytes; it reserves room for two
    # 20-digit cursors plus the booleans and JSON punctuation.
    available = MAX_BYTES - 1 - len(head) - TAIL_RESERVE
    if available < MIN_ROW_BYTES:
        return None

    allocation = list(reversed(records)) if reverse_allocation else list(records)
    sent = []
    used = 0
    for index, record in enumerate(allocation):
        remaining = len(allocation) - index - 1
        # Every later slot keeps room for a minimal identity row, so one huge
        # row cannot stop the cursor from reaching the rows after it.
        reserve = MIN_ROW_BYTES * remaining
        comma = 1 if sent else 0
        room = available - used - reserve - comma
        if room < MIN_ROW_BYTES:
            break
        text = render_row(record, room)
        cost = len(text) + comma
        if used + cost + reserve > available:
            break
        sent.append((record, text))
        used += cost

    if allocation and not sent:
        return None

    dropped = len(sent) < len(allocation)
    ordered = list(reversed(sent)) if reverse_allocation else sent
    cursor = max(sent, key=lambda pair: (pair[0]["time_updated"], pair[0]["seq"])) if sent else None
    next_since = int(cursor[0]["time_updated"]) if cursor is not None else int(since)
    next_seq = int(cursor[0]["seq"]) if cursor is not None else int(since_seq)

    body = b",".join(text for _, text in ordered)
    tail = (
        b'],"has_earlier":'
        + (b"true" if has_earlier or (reverse_allocation and dropped) else b"false")
        + b',"more":'
        + (b"true" if more_hint or (not reverse_allocation and dropped) else b"false")
        + b',"since":'
        + str(next_since).encode("ascii")
        + b',"since_seq":'
        + str(next_seq).encode("ascii")
        + b"}"
    )
    payload = head + body + tail
    if len(payload) > MAX_BYTES - 1:
        return None
    return payload, next_since, next_seq


def poll(connection, title, cwd, since, since_seq, limit, known_session, min_created, untitled=False, strict_title=False):
    """Emit a poll for the resolved session, respecting the placeholder flag."""
    session = select_session(connection, title, cwd, min_created, known_session, untitled, strict_title)
    if session is None:
        emit({"state": "nosession", "since": int(since), "since_seq": int(since_seq)})
    session_id = session[0]
    rows_limit = min(max(1, limit), MAX_LIMIT)
    initial = session_id != known_session or (since <= 0 and since_seq <= 0)
    parts_table = has_session_part(connection)
    if initial:
        if parts_table:
            rows = connection.execute(
                "SELECT m.id, m.seq, m.type, " + EFFECTIVE_UPDATED_EXPR + " AS time_updated, m.data "
                "FROM session_message m WHERE m.session_id = ? "
                "ORDER BY m.seq DESC LIMIT ?",
                (session_id, rows_limit + 1),
            ).fetchall()
        else:
            rows = connection.execute(
                "SELECT " + MESSAGE_COLUMNS + " FROM session_message WHERE session_id = ? "
                "ORDER BY seq DESC LIMIT ?",
                (session_id, rows_limit + 1),
            ).fetchall()
        has_earlier = len(rows) > rows_limit
        rows = rows[:rows_limit]
        rows.reverse()
        more_hint = False
    else:
        if parts_table:
            rows = connection.execute(
                "SELECT id, seq, type, effective_updated, data FROM ("
                "SELECT m.id, m.seq, m.type, " + EFFECTIVE_UPDATED_EXPR + " AS effective_updated, m.data "
                "FROM session_message m WHERE m.session_id = ?"
                ") "
                "WHERE effective_updated > ? OR (effective_updated = ? AND seq >= ?) "
                "ORDER BY effective_updated ASC, seq ASC LIMIT ?",
                (session_id, since, since, since_seq, rows_limit + 1),
            ).fetchall()
        else:
            rows = connection.execute(
                "SELECT " + MESSAGE_COLUMNS + " FROM session_message WHERE session_id = ? "
                "AND (time_updated > ? OR (time_updated = ? AND seq >= ?)) "
                "ORDER BY time_updated ASC, seq ASC LIMIT ?",
                (session_id, since, since, since_seq, rows_limit + 1),
            ).fetchall()
        more_hint = len(rows) > rows_limit
        rows = rows[:rows_limit]
        has_earlier = False

    records = build_records(connection, session_id, rows)
    # An initial page on a different session starts a fresh cursor, even when
    # the request still carried the previous session's values.
    cursor_time = 0 if initial else since
    cursor_seq = 0 if initial else since_seq
    payload, next_since, next_seq = fit_document(
        session, records, has_earlier, more_hint, initial, cursor_time, cursor_seq,
    )
    emit_bytes(payload)


def earlier(connection, session_id, before_seq, limit):
    rows_limit = min(max(1, limit), MAX_LIMIT)
    if has_session_part(connection):
        rows = connection.execute(
            "SELECT m.id, m.seq, m.type, " + EFFECTIVE_UPDATED_EXPR + " AS time_updated, m.data "
            "FROM session_message m WHERE m.session_id = ? AND m.seq < ? "
            "ORDER BY m.seq DESC LIMIT ?",
            (session_id, before_seq, rows_limit + 1),
        ).fetchall()
    else:
        rows = connection.execute(
            "SELECT " + MESSAGE_COLUMNS + " FROM session_message WHERE session_id = ? AND seq < ? "
            "ORDER BY seq DESC LIMIT ?",
            (session_id, before_seq, rows_limit + 1),
        ).fetchall()
    has_earlier = len(rows) > rows_limit
    rows = rows[:rows_limit]
    # rows is newest first, the allocation order; the frame is oldest first.
    records = build_records(connection, session_id, list(reversed(rows)))
    payload, _, _ = fit_document(None, records, has_earlier, False, True, 0, 0)
    emit_bytes(payload)


def from_seq(connection, session_id, first_seq, limit):
    """Emit one forward page, hydrated exactly like the other pages."""
    rows_limit = min(max(1, limit), MAX_LIMIT)
    if has_session_part(connection):
        rows = connection.execute(
            "SELECT m.id, m.seq, m.type, " + EFFECTIVE_UPDATED_EXPR + " AS time_updated, m.data "
            "FROM session_message m WHERE m.session_id = ? AND m.seq >= ? "
            "ORDER BY m.seq ASC LIMIT ?",
            (session_id, first_seq, rows_limit + 1),
        ).fetchall()
    else:
        rows = connection.execute(
            "SELECT " + MESSAGE_COLUMNS + " FROM session_message WHERE session_id = ? AND seq >= ? "
            "ORDER BY seq ASC LIMIT ?",
            (session_id, first_seq, rows_limit + 1),
        ).fetchall()
    has_earlier = connection.execute(
        "SELECT 1 FROM session_message WHERE session_id = ? AND seq < ? LIMIT 1",
        (session_id, first_seq),
    ).fetchone() is not None
    more = len(rows) > rows_limit
    records = build_records(connection, session_id, rows[:rows_limit])
    payload, _, _ = fit_document(None, records, has_earlier, more, False, 0, 0)
    emit_bytes(payload)


def index(connection, session_id, after_seq, limit):
    """Emit one page of prompts. Prompts keep their text inline, so session_part is never needed here."""
    rows_limit = min(max(1, limit), MAX_LIMIT)
    newest = connection.execute(
        "SELECT MAX(seq) FROM session_message WHERE session_id = ?", (session_id,),
    ).fetchone()[0]
    if (newest or 0) < after_seq:
        payload, _, _ = fit_document(None, [], False, True, False, 0, 0)
        emit_bytes(payload)
    rows = connection.execute(
        "SELECT seq, data FROM session_message WHERE session_id = ? AND type = 'user' AND seq > ? "
        "ORDER BY seq ASC LIMIT ?",
        (session_id, after_seq, rows_limit + 1),
    ).fetchall()
    records = []
    for seq, raw in rows[:rows_limit]:
        parsed = parse_json(raw)
        prompt = None
        if isinstance(parsed, dict):
            files = parsed.get("files")
            text = parsed.get("text")
            prompt = {
                "text": clip_text(HARNESS_BLOCK.sub("", text), PROMPT_CAP) if isinstance(text, str) else None,
                "files": [None] * len(files) if isinstance(files, list) else [],
            }
        # One update time for all rows makes the frame's cursor the last seq it carries.
        records.append(message_record(seq, "user", 0, None, prompt))
    payload, _, _ = fit_document(None, records, False, len(rows) > rows_limit, False, 0, after_seq)
    emit_bytes(payload)


def parse_int(value, fallback=0):
    try:
        return int(value)
    except (TypeError, ValueError):
        return fallback


def main():
    argv = sys.argv[1:]
    if len(argv) < 3:
        emit({"state": "badargs"}, 2)
    database = expand_home(argv[0] or DEFAULT_DB)
    if database is None:
        emit({"state": "nohome"}, 2)
    mode = argv[1]
    guard = wal_without_sidecars(database)
    if guard == "missing":
        emit({"state": "missing"})
    if guard == "wal":
        emit({"state": "wal"})
    if guard == "error":
        fail("file")

    uri = "file:" + quote(os.path.abspath(database), safe="/") + "?mode=ro"
    try:
        connection = sqlite3.connect(uri, uri=True)
        # A read-only connection must not leave a temporary b-tree on disk.
        connection.execute("PRAGMA temp_store=MEMORY")
        connection.execute("PRAGMA query_only=ON")
    except sqlite3.Error:
        fail("sqlite")
        return

    try:
        if mode == "poll":
            if len(argv) < 9:
                emit({"state": "badargs"}, 2)
            poll(
                connection,
                argv[2],
                argv[3],
                max(0, parse_int(argv[4])),
                max(0, parse_int(argv[5])),
                max(0, parse_int(argv[6])),
                argv[7],
                max(0, parse_int(argv[8])),
                len(argv) > 9 and argv[9] == "1",
                len(argv) > 10 and argv[10] == "1",
            )
        elif mode == "earlier":
            if len(argv) < 5:
                emit({"state": "badargs"}, 2)
            earlier(connection, argv[2], max(1, parse_int(argv[3], 1)), max(1, parse_int(argv[4], DEFAULT_LIMIT)))
        elif mode in ("from", "index"):
            if len(argv) < 5:
                emit({"state": "badargs"}, 2)
            page = from_seq if mode == "from" else index
            page(connection, argv[2], max(0, parse_int(argv[3])), max(1, parse_int(argv[4], DEFAULT_LIMIT)))
        else:
            emit({"state": "badargs"}, 2)
    except sqlite3.Error:
        fail("sqlite")
    except (OSError, ValueError):
        fail("read")
    except Exception:
        # A fixed code, never a traceback that could name the store or its contents.
        fail("script")
    finally:
        connection.close()


if __name__ == "__main__":
    main()
