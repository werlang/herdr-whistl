package io.github.werlang.whistl.support

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A synthetic Antigravity `conversation_summaries.db` under one temporary `HOME` (SPEC §2.5).
 *
 * The rows are written by a Python helper with the real column names the locator queries: `conversation_id`,
 * `parent_conversation_id`, `workspace_uris` and `last_modified_time`. No real Antigravity store is read or copied.
 *
 * @param home the temporary home whose `.gemini/antigravity-cli/conversation_summaries.db` is the store.
 */
class AntigravityStore(private val home: File) {
    /** The synthetic summaries database. */
    val database: File = File(home, ".gemini/antigravity-cli/conversation_summaries.db")

    /**
     * Replaces the store with [rows].
     *
     * @param rows the root and child conversations to write.
     */
    fun create(vararg rows: Row) {
        database.parentFile?.mkdirs()
        database.delete()
        File(database.path + "-wal").delete()
        File(database.path + "-shm").delete()
        val payload = File.createTempFile("antigravity-summaries-", ".json", home)
        try {
            payload.writeText(
                buildJsonArray {
                    for (row in rows) {
                        add(
                            buildJsonObject {
                                put("id", row.id)
                                put("parent", row.parent)
                                put("modified", row.modified)
                                put(
                                    "uris",
                                    buildJsonArray { row.workspaceUris.forEach { add(JsonPrimitive(it)) } },
                                )
                            },
                        )
                    }
                }.toString(),
            )
            val code = """
                import json, sqlite3, sys
                rows = json.load(open(sys.argv[1], encoding="utf-8"))
                connection = sqlite3.connect(sys.argv[2])
                connection.execute(
                    "create table conversation_summaries ("
                    "conversation_id text, parent_conversation_id text not null default '', "
                    "workspace_uris text not null, last_modified_time text not null)"
                )
                for row in rows:
                    connection.execute(
                        "insert into conversation_summaries values (?, ?, ?, ?)",
                        (row["id"], row["parent"], json.dumps(row["uris"]), str(row["modified"])),
                    )
                connection.commit()
                connection.close()
            """.trimIndent()
            val result = python(code, payload.absolutePath, database.absolutePath)
            check(result.first == 0) { "the synthetic summaries store was not created: ${result.second}" }
        } finally {
            payload.delete()
        }
    }

    /** One synthetic conversation summary. */
    data class Row(
        val id: String,
        val workspaceUris: List<String>,
        val parent: String = "",
        val modified: Long = 0L,
    )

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
