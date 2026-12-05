import json
import sqlite3
import sys

fixture = json.load(open(sys.argv[1], encoding="utf-8"))
database = sys.argv[2]
connection = sqlite3.connect(database)
connection.executescript(
    """
    create table session_v2 (
      id text primary key,
      parent_id text,
      directory text not null,
      title text,
      model text,
      time_created integer not null,
      time_updated integer not null
    );
    create table session_message (
      id text primary key,
      session_id text not null,
      type text not null,
      seq integer not null,
      time_created integer not null,
      time_updated integer not null,
      data text not null
    );
    """
)
if not fixture.get("omitPartsTable", False):
    connection.executescript(
        """
        create table session_part (
          message_id text not null,
          session_id text not null,
          ordinal integer not null,
          type text not null,
          call_id text,
          time_created integer not null,
          time_updated integer not null,
          data text not null,
          primary key (message_id, ordinal)
        );
        create index session_part_session_message_idx on session_part (session_id, message_id, ordinal);
        """
    )
for session in fixture["sessions"]:
    connection.execute(
        "insert into session_v2 values (?,?,?,?,?,?,?)",
        (
            session["id"],
            session.get("parentId"),
            session["directory"],
            session.get("title"),
            session.get("model"),
            session["timeCreated"],
            session["timeUpdated"],
        ),
    )
for message in fixture["messages"]:
    raw = message.get("rawData")
    if raw is None:
        raw = json.dumps(message["data"], ensure_ascii=False, separators=(",", ":"))
    connection.execute(
        "insert into session_message values (?,?,?,?,?,?,?)",
        (
            message["id"],
            message["sessionId"],
            message["type"],
            message["seq"],
            message["timeCreated"],
            message["timeUpdated"],
            raw,
        ),
    )
for part in fixture.get("parts", []):
    raw = part.get("rawData")
    if raw is None:
        raw = json.dumps(part["data"], ensure_ascii=False, separators=(",", ":"))
    connection.execute(
        "insert into session_part values (?,?,?,?,?,?,?,?)",
        (
            part["messageId"],
            part["sessionId"],
            part["ordinal"],
            part["type"],
            part.get("callId"),
            part["timeCreated"],
            part["timeUpdated"],
            raw,
        ),
    )
connection.commit()
connection.close()
