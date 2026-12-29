package io.github.werlang.whistl.core.chat

import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The most bytes kept from the start of a transcript line larger than one read. */
internal const val CLIP_HEAD_BYTES: Int = 56 * 1024

/** The most bytes kept from its end, where harnesses write flags such as `isMeta` or `exit_code`. */
internal const val CLIP_TAIL_BYTES: Int = 8 * 1024

/**
 * Closes a JSON document that was cut at any byte, so its start can still be mapped.
 *
 * The cut moves back to the last point where the document can end: after a complete value, after an opening bracket, or
 * after a complete character of a string value (never inside an escape, a UTF-8 sequence or a surrogate pair). The open
 * string, arrays and objects are then closed. A key without its value and an unfinished number or literal are dropped.
 *
 * @param bytes the document's first bytes, or all of them.
 * @return valid JSON, or `null` when no value starts before the cut or the brackets do not match.
 */
internal fun closeTruncatedJson(bytes: ByteArray): ByteArray? {
    val cut = scanTruncatedJson(bytes) ?: return null
    val out = ByteArrayOutputStream(cut.keep + cut.closers.size + 1)
    out.write(bytes, 0, cut.keep)
    if (cut.inString) out.write(QUOTE.toInt())
    for (index in cut.closers.indices.reversed()) out.write(cut.closers[index].toInt())
    return out.toByteArray()
}

/**
 * The bounded form of a line larger than one read: its first and last bytes joined as one JSON document when both sides
 * fall inside string values (the usual case: one huge base64 or output string), which keeps the fields written after the
 * huge value; otherwise its start alone, closed by [closeTruncatedJson].
 *
 * @param head the line's first bytes, at most [CLIP_HEAD_BYTES].
 * @param tail the line's last bytes, or empty while its end was not read yet.
 * @return valid JSON, or empty bytes when the line is not JSON.
 */
internal fun clipTranscriptLine(head: ByteArray, tail: ByteArray): ByteArray {
    val cut = scanTruncatedJson(head) ?: return ByteArray(0)
    if (cut.inString && tail.isNotEmpty()) {
        // Start at a byte that is neither inside a character nor part of an escape begun before the kept tail.
        val from = (1 until tail.size).firstOrNull { index ->
            tail[index - 1] != BACKSLASH && tail[index] != BACKSLASH && (tail[index].toInt() and 0xC0) != 0x80
        }
        if (from != null) {
            val joined = head.copyOf(cut.keep) + tail.copyOfRange(from, tail.size)
            if (isJsonObject(joined)) return joined
        }
    }
    return closeTruncatedJson(head) ?: ByteArray(0)
}

private fun isJsonObject(bytes: ByteArray): Boolean = try {
    Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) is JsonObject
} catch (e: Exception) {
    false
}

/**
 * Where a cut document can end.
 *
 * @property keep how many bytes stay.
 * @property inString whether they end inside a string value.
 * @property closers the brackets still open, outermost first.
 */
private class JsonCut(val keep: Int, val inString: Boolean, val closers: ByteArray)

private fun scanTruncatedJson(bytes: ByteArray): JsonCut? {
    val open = ArrayList<Byte>()
    var keep = -1
    var expectKey = false
    var index = 0
    fun cut(inString: Boolean): JsonCut? = if (keep < 0) null else JsonCut(keep, inString, open.toByteArray())
    while (index < bytes.size) {
        when (val byte = bytes[index]) {
            QUOTE -> {
                val isKey = expectKey
                var at = index + 1
                if (!isKey) keep = at
                while (at < bytes.size && bytes[at] != QUOTE) {
                    val next = characterEnd(bytes, at)
                    if (next < 0) return cut(inString = !isKey)
                    at = next
                    if (!isKey) keep = at
                }
                if (at >= bytes.size) return cut(inString = !isKey)
                if (isKey) expectKey = false else keep = at + 1
                if (open.isEmpty()) return cut(inString = false)
                index = at
            }

            OPEN_OBJECT, OPEN_ARRAY -> {
                open += if (byte == OPEN_OBJECT) CLOSE_OBJECT else CLOSE_ARRAY
                expectKey = byte == OPEN_OBJECT
                keep = index + 1
            }

            CLOSE_OBJECT, CLOSE_ARRAY -> {
                if (open.isEmpty() || open.removeAt(open.lastIndex) != byte) return null
                expectKey = false
                keep = index + 1
                if (open.isEmpty()) return cut(inString = false)
            }

            COMMA -> {
                if (open.isEmpty()) return null
                expectKey = open.last() == CLOSE_OBJECT
                keep = index
            }
        }
        index++
    }
    return cut(inString = false)
}

/** The index after the string character at [at], or `-1` when the bytes end inside it. */
private fun characterEnd(bytes: ByteArray, at: Int): Int {
    val byte = bytes[at].toInt() and 0xFF
    if (byte != BACKSLASH.toInt()) {
        val length = when {
            byte < 0xC0 -> 1
            byte < 0xE0 -> 2
            byte < 0xF0 -> 3
            else -> 4
        }
        return if (at + length <= bytes.size) at + length else -1
    }
    if (at + 1 >= bytes.size) return -1
    if (bytes[at + 1] != UNICODE_ESCAPE) return at + 2
    val end = at + 6
    if (end > bytes.size) return -1
    if (!isSurrogateEscape(bytes, at, "89ABab")) return end
    // A high surrogate only counts together with the low one that follows it.
    if (end >= bytes.size) return -1
    if (bytes[end] != BACKSLASH) return end
    if (end + 1 >= bytes.size) return -1
    if (bytes[end + 1] != UNICODE_ESCAPE) return end
    if (end + 6 > bytes.size) return -1
    return if (isSurrogateEscape(bytes, end, "CDEFcdef")) end + 6 else end
}

/** Whether the `\uXXXX` escape at [at] is `\uD` followed by one of [second]. */
private fun isSurrogateEscape(bytes: ByteArray, at: Int, second: String): Boolean =
    bytes[at + 2].toInt().toChar() in "Dd" && bytes[at + 3].toInt().toChar() in second

private const val QUOTE: Byte = '"'.code.toByte()
private const val BACKSLASH: Byte = '\\'.code.toByte()
private const val UNICODE_ESCAPE: Byte = 'u'.code.toByte()
private const val OPEN_OBJECT: Byte = '{'.code.toByte()
private const val CLOSE_OBJECT: Byte = '}'.code.toByte()
private const val OPEN_ARRAY: Byte = '['.code.toByte()
private const val CLOSE_ARRAY: Byte = ']'.code.toByte()
private const val COMMA: Byte = ','.code.toByte()
