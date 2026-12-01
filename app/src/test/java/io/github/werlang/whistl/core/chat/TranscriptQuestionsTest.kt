package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Synthetic call and result records exercise each mapper at the same offsets before and after the result. */
class TranscriptQuestionsTest {
    @Test
    fun claudeShowsTheQuestionAndUsesTheStructuredAnswerFromItsToolResult() {
        val mapper = ClaudeTranscriptMapper()
        val call = """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"ask","name":"AskUserQuestion","input":$input}]}}"""
        val result = """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"ask","content":"The user answered."}]},"toolUseResult":{"answers":{"$prompt":"Beta"}}}"""
        val failed = """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"ask","is_error":true} ]}}"""

        assertLifecycle(question(mapper.map(lines(call))), question(mapper.map(lines(call, result))))
        assertEquals(ChatQuestionStatus.Cancelled, question(mapper.map(lines(call, failed))).status)
    }

    @Test
    fun codexPairsByCallIdAndCancelsAnInterruptedQuestion() {
        val mapper = CodexTranscriptMapper()
        val call = """{"type":"response_item","payload":{"type":"function_call","call_id":"ask","name":"REQUEST_USER_INPUT","arguments":${JsonPrimitive(input)}}}"""
        val output = JsonPrimitive("""{"answers":{"project":{"answers":["Beta"]},"other":{"answers":["Gamma"]}}}""")
        val result = """{"type":"response_item","payload":{"type":"function_call_output","call_id":"ask","output":$output}}"""
        val unrelated = result.replace("\"ask\"", "\"other\"")
        val aborted = """{"type":"event_msg","payload":{"type":"turn_aborted"}}"""

        assertLifecycle(question(mapper.map(lines(call, unrelated))), question(mapper.map(lines(call, unrelated, result))))
        assertEquals(ChatQuestionStatus.Cancelled, mapper.map(lines(call, aborted)).filterIsInstance<ChatItem.Question>().single().status)
    }

    @Test
    fun antigravityPairsItsIdlessQuestionWithTheNextGenericResult() {
        val mapper = AntigravityTranscriptMapper()
        val call = """{"type":"PLANNER_RESPONSE","tool_calls":[{"name":"ask_question","args":$input}]}"""
        val result = """{"type":"GENERIC","content":{"answers":{"project":"Beta"}}}"""
        val failed = """{"type":"GENERIC","status":"ERROR","error":"interrupted"}"""

        assertLifecycle(question(mapper.map(lines(call))), question(mapper.map(lines(call, result))))
        assertEquals(ChatQuestionStatus.Cancelled, question(mapper.map(lines(call, failed))).status)
    }

    @Test
    fun openCodeKeepsTheSameQuestionWhenItsStoredPartReceivesAnAnswer() {
        val mapper = OpenCodeTranscriptMapper()
        fun row(status: String, metadata: String = "{}"): OpenCodeMessage {
            val data = """{"content":[{"type":"tool","name":"question","state":{"status":"$status","input":$input,"metadata":$metadata}}]}"""
            return OpenCodeMessage(12, "assistant", 1, Json.parseToJsonElement(data), data.length.toLong(), status)
        }

        assertLifecycle(
            question(mapper.map(listOf(row("running")))),
            question(mapper.map(listOf(row("completed", """{"answers":[["Beta"],["Gamma"]]}""")))),
        )
        assertEquals(ChatQuestionStatus.Cancelled, question(mapper.map(listOf(row("error")))).status)
    }

    @Test
    fun openCodeFallsBackToOutputWhenMetadataIsEmpty() {
        val mapper = OpenCodeTranscriptMapper()
        val data = """{"content":[{"type":"tool","name":"question","state":{"status":"completed","input":$input,"metadata":{},"output":${JsonPrimitive("""{"answers":[["Beta"]]}""")}}}]}"""
        val row = OpenCodeMessage(12, "assistant", 1, Json.parseToJsonElement(data), data.length.toLong(), "completed")

        val mapped = question(mapper.map(listOf(row)))
        assertEquals(ChatQuestionStatus.Answered, mapped.status)
        assertEquals(listOf("Beta"), mapped.selectedLabels)
    }

    @Test
    fun titlesUseThePromptOrFirstSentenceAndRemainAvailableWithMissingQuestionArguments() {
        assertEquals(prompt, transcriptToolTitle("AskUserQuestion", Json.parseToJsonElement(input) as JsonObject))
        val args = JsonObject(mapOf("detail" to JsonPrimitive("First sentence. Second sentence.")))
        assertEquals("First sentence.", transcriptToolTitle("custom_tool", args))
        assertEquals("AskUserQuestion", transcriptToolTitle("AskUserQuestion", null))
        val call = """{"type":"assistant","message":{"content":[{"type":"tool_use","name":"AskUserQuestion"}]}}"""
        assertEquals("AskUserQuestion", question(ClaudeTranscriptMapper().map(lines(call))).prompt)
    }

    private fun assertLifecycle(running: ChatItem.Question, answered: ChatItem.Question) {
        assertEquals(ChatQuestionStatus.Running, running.status)
        assertEquals(prompt, running.prompt)
        assertEquals(
            listOf(ChatItem.Question.Option("Alpha"), ChatItem.Question.Option("Beta", "Details"), ChatItem.Question.Option("Gamma")),
            running.options,
        )
        assertEquals(running.copy(status = ChatQuestionStatus.Answered, selectedLabels = listOf("Beta")), answered)
    }

    private fun question(items: List<ChatItem>): ChatItem.Question = items.single() as ChatItem.Question

    private fun lines(vararg records: String): List<ClaudeTranscriptLine> =
        splitTranscriptLines(0, records.joinToString("\n", postfix = "\n").toByteArray(), dropLeadingPartial = false).lines

    private companion object {
        const val prompt = "Where should it go?"
        const val input = """{"questions":[{"id":"project","question":"$prompt","options":["Alpha",{"label":"Beta","description":"Details"},{"text":"Gamma"}]},{"id":"other","question":"Other?"}]}"""
    }
}
