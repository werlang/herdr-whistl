package io.github.werlang.whistl.support

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A synthetic OpenCode SQLite store under one temporary `HOME` (SPEC §2.5). The fixture is JSON with one record per
 * row; a Python helper creates the real `session_v2`/`session_message`/`session_part` schema and inserts it. No real
 * OpenCode store is read or copied.
 *
 * @param home the temporary home whose `.local/share/opencode/opencode.db` is the store.
 */
class OpenCodeStore(private val home: File) {
    /** The synthetic database. */
    val database: File = File(home, ".local/share/opencode/opencode.db")

    /** Creates the store from the repository fixture, replacing any previous one. */
    fun create() {
        create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session.json"))
    }

    /**
     * Creates the store from [fixture].
     *
     * @param fixture a JSON document with `sessions`, `messages`, and optional `parts`.
     */
    fun create(fixture: File) {
        database.parentFile?.mkdirs()
        database.delete()
        File(database.path + "-wal").delete()
        File(database.path + "-shm").delete()
        val helper = File(Fixtures.repoRoot(), "app/src/test/resources/opencode/create-store.py")
        val result = python(helper.readText(), fixture.absolutePath, database.absolutePath)
        check(result.first == 0) { "the synthetic store was not created: ${result.second}" }
    }

    /**
     * Replaces one row's payload and update time.
     *
     * @param seq the row sequence.
     * @param dataJson the new JSON payload.
     * @param updatedMs the new update time.
     */
    fun update(seq: Long, dataJson: String, updatedMs: Long) {
        val code = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            connection.execute(
                "update session_message set data=?, time_updated=? where seq=?",
                (sys.argv[2], int(sys.argv[3]), int(sys.argv[4])),
            )
            connection.commit()
            connection.close()
        """.trimIndent()
        val result = python(code, database.absolutePath, dataJson, updatedMs.toString(), seq.toString())
        check(result.first == 0) { "the synthetic row was not updated: ${result.second}" }
    }

    /**
     * Appends one row with a distinct id.
     *
     * @param seq the row sequence.
     * @param type the row type.
     * @param dataJson the JSON payload.
     * @param updatedMs the row's times.
     */
    fun append(seq: Long, type: String, dataJson: String, updatedMs: Long) {
        // A large payload exceeds the kernel's per-argument limit; the helper reads it from a scratch file instead.
        val payload = File.createTempFile("opencode-row-", ".json", home)
        try {
            payload.writeText(dataJson)
            val code = """
                import sqlite3, sys
                connection = sqlite3.connect(sys.argv[1])
                connection.execute(
                    "insert into session_message values (?,?,?,?,?,?,?)",
                    (sys.argv[2], "ses_main", sys.argv[3], int(sys.argv[4]), int(sys.argv[5]), int(sys.argv[5]), open(sys.argv[6], encoding="utf-8").read()),
                )
                connection.commit()
                connection.close()
            """.trimIndent()
            val result = python(
                code,
                database.absolutePath,
                "m-$seq",
                type,
                seq.toString(),
                updatedMs.toString(),
                payload.absolutePath,
            )
            check(result.first == 0) { "the synthetic row was not appended: ${result.second}" }
        } finally {
            payload.delete()
        }
    }

    /**
     * Appends one row whose raw payload is not necessarily JSON, for the mapper's corrupt-row path.
     *
     * @param seq the row sequence.
     * @param type the row type.
     * @param raw the exact `session_message.data` text.
     * @param updatedMs the row's times.
     */
    fun appendRaw(seq: Long, type: String, raw: String, updatedMs: Long) {
        val payload = File.createTempFile("opencode-raw-", ".txt", home)
        try {
            payload.writeText(raw)
            val code = """
                import sqlite3, sys
                connection = sqlite3.connect(sys.argv[1])
                connection.execute(
                    "insert into session_message values (?,?,?,?,?,?,?)",
                    (sys.argv[2], "ses_main", sys.argv[3], int(sys.argv[4]), int(sys.argv[5]), int(sys.argv[5]), open(sys.argv[6], encoding="utf-8").read()),
                )
                connection.commit()
                connection.close()
            """.trimIndent()
            val result = python(
                code,
                database.absolutePath,
                "m-$seq",
                type,
                seq.toString(),
                updatedMs.toString(),
                payload.absolutePath,
            )
            check(result.first == 0) { "the synthetic raw row was not appended: ${result.second}" }
        } finally {
            payload.delete()
        }
    }

    /**
     * Inserts one `session_part` row for an assistant message.
     *
     * @param messageId the owning `session_message.id`.
     * @param sessionId the owning `session_v2.id`.
     * @param ordinal the zero-based part index inside the message.
     * @param type the part type (`reasoning`, `text`, `tool`).
     * @param dataJson the JSON payload of the part.
     * @param updatedMs the part's creation and update timestamp.
     * @param callId optional tool call identifier.
     */
    fun insertPart(
        messageId: String,
        sessionId: String,
        ordinal: Int,
        type: String,
        dataJson: String,
        updatedMs: Long,
        callId: String? = null,
    ) {
        val code = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            call_id = sys.argv[6] or None
            connection.execute(
                "insert into session_part values (?,?,?,?,?,?,?,?)",
                (sys.argv[2], sys.argv[3], int(sys.argv[4]), sys.argv[5], call_id, int(sys.argv[7]), int(sys.argv[7]), sys.argv[8]),
            )
            connection.commit()
            connection.close()
        """.trimIndent()
        val result = python(
            code,
            database.absolutePath,
            messageId,
            sessionId,
            ordinal.toString(),
            type,
            callId.orEmpty(),
            updatedMs.toString(),
            dataJson,
        )
        check(result.first == 0) { "the synthetic part was not inserted: ${result.second}" }
    }

    /**
     * Updates one `session_part` row's payload and timestamp without touching `session_message`.
     *
     * @param messageId the owning `session_message.id`.
     * @param ordinal the zero-based part index inside the message.
     * @param dataJson the new JSON payload.
     * @param updatedMs the new update timestamp.
     */
    fun updatePart(messageId: String, ordinal: Int, dataJson: String, updatedMs: Long) {
        val code = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            connection.execute(
                "update session_part set data=?, time_updated=? where message_id=? and ordinal=?",
                (sys.argv[2], int(sys.argv[3]), sys.argv[4], int(sys.argv[5])),
            )
            connection.commit()
            connection.close()
        """.trimIndent()
        val result = python(code, database.absolutePath, dataJson, updatedMs.toString(), messageId, ordinal.toString())
        check(result.first == 0) { "the synthetic part was not updated: ${result.second}" }
    }

    /** Drops `session_part` to simulate a pre-v2.4.4 OpenCode store. */
    fun dropPartsTable() {
        val code = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            connection.execute("drop table if exists session_part")
            connection.commit()
            connection.close()
        """.trimIndent()
        val result = python(code, database.absolutePath)
        check(result.first == 0) { "the synthetic session_part table was not dropped: ${result.second}" }
    }

    /** Switches the store to WAL mode without opening a writer. */
    fun setWal() {
        val code = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            connection.execute("pragma journal_mode=wal")
            connection.commit()
            connection.close()
        """.trimIndent()
        val result = python(code, database.absolutePath)
        check(result.first == 0) { "the synthetic store was not switched to WAL: ${result.second}" }
    }

    /** Runs a Python snippet with the synthetic home, returning the exit code and combined output. */
    fun python(code: String, vararg arguments: String): Pair<Int, String> {
        val command = listOf("python3", "-I", "-c", code) + arguments
        val process = try {
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .apply { environment()["HOME"] = home.absolutePath }
                .start()
        } catch (e: Exception) {
            return 127 to ""
        }
        val output = process.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        val finished = process.waitFor(30, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        return (if (finished) process.exitValue() else 124) to output
    }

    companion object {
        /** Whether the host has the interpreter and the standard sqlite3 module the synthetic store needs. */
        fun available(): Boolean = try {
            val process = ProcessBuilder("python3", "-I", "-c", "import sqlite3")
                .redirectErrorStream(true)
                .start()
            process.inputStream.readBytes()
            process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
        } catch (e: Exception) {
            false
        }
    }
}
