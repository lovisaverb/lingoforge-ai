package com.englishcoach.app

import com.englishcoach.app.core.domain.PromptBuilder
import com.englishcoach.app.core.llm.SchemaKind
import com.englishcoach.app.core.llm.buildJsonSchemaObject
import com.englishcoach.app.core.model.ExamTaskKind
import com.englishcoach.app.feature.exam.ToeicRubric
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Plan0023ScoreOrderTest {

    @Test
    fun toeicSchema_propertiesAndRequiredEndWithScore() {
        val expectedOrder = listOf("reasonZh", "nextLevelZh", "citedEvidence", "improvedSample", "score")
        val schema = buildJsonSchemaObject(SchemaKind.TOEIC_TURN_EVAL)

        val propertyKeys = schema["properties"]!!.jsonObject.keys.toList()
        val requiredKeys = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }

        assertEquals(expectedOrder, propertyKeys)
        assertEquals(expectedOrder, requiredKeys)
        assertEquals("score", requiredKeys.last())
    }

    @Test
    fun examPrompts_scoreAppearsAfterReasonZh() {
        val prompts = listOf(
            PromptBuilder.toeicEvaluationSystemPolicy(ExamTaskKind.TOEIC_INFO_RESPOND),
            PromptBuilder.toeflInterviewEvaluationSystemPolicy(ExamTaskKind.TOEFL_INTERVIEW),
            PromptBuilder.toeflListenRepeatEvaluationSystemPolicy(ExamTaskKind.TOEFL_LISTEN_REPEAT)
        )

        for (prompt in prompts) {
            val jsonLine = prompt.lineSequence()
                .dropWhile { !it.startsWith("Return JSON only:") }
                .drop(1)
                .first()
            val reasonIdx = jsonLine.indexOf("\"reasonZh\"")
            val scoreIdx = jsonLine.indexOf("\"score\": integer")
            assertTrue("Expected \"reasonZh\" in JSON line: $jsonLine", reasonIdx >= 0)
            assertTrue("Expected \"score\": integer in JSON line: $jsonLine", scoreIdx >= 0)
            assertTrue("Expected \"score\" after \"reasonZh\" in JSON line: $jsonLine", scoreIdx > reasonIdx)
            assertTrue("Expected JSON line to end with \"score\": integer}: $jsonLine", jsonLine.trimEnd().endsWith("\"score\": integer}"))
        }
    }

    @Test
    fun parseAndValidateToeicEval_handlesScoreLastAndScoreFirst() {
        val transcript = "The session is in Room 204 at 9 a.m."
        val scoreLastJson = """{"reasonZh":"地點正確，但時間錯誤。","nextLevelZh":"請再核對開始時間。","citedEvidence":["Room 204"],"improvedSample":"The session is in Room 204 at 10 a.m.","score":2}"""
        val scoreFirstJson = """{"score":2,"reasonZh":"地點正確，但時間錯誤。","nextLevelZh":"請再核對開始時間。","citedEvidence":["Room 204"],"improvedSample":"The session is in Room 204 at 10 a.m."}"""

        val scoreLastResult = ToeicRubric.parseAndValidateToeicEval(
            rawJson = scoreLastJson,
            taskKind = ExamTaskKind.TOEIC_INFO_RESPOND,
            transcript = transcript
        )
        val scoreFirstResult = ToeicRubric.parseAndValidateToeicEval(
            rawJson = scoreFirstJson,
            taskKind = ExamTaskKind.TOEIC_INFO_RESPOND,
            transcript = transcript
        )

        assertTrue(scoreLastResult.isSuccess)
        assertTrue(scoreFirstResult.isSuccess)
        assertEquals(scoreFirstResult.getOrThrow(), scoreLastResult.getOrThrow())
        assertEquals(2, scoreLastResult.getOrThrow().score)
    }

    @Test
    fun ieltsSchemaAndPrompt_remainUnchanged() {
        val expectedOrder = listOf(
            "coherence", "lexical", "grammar",
            "reasonZh", "nextLevelZh", "citedEvidence", "improvedSample"
        )
        val schema = buildJsonSchemaObject(SchemaKind.IELTS_TURN_EVAL)
        val propertyKeys = schema["properties"]!!.jsonObject.keys.toList()
        val requiredKeys = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }

        assertEquals(expectedOrder, propertyKeys)
        assertEquals(expectedOrder, requiredKeys)

        val ieltsPrompt = PromptBuilder.ieltsEvaluationSystemPolicy(ExamTaskKind.IELTS_PART1)
        val jsonLine = ieltsPrompt.lineSequence()
            .dropWhile { !it.startsWith("Return JSON only:") }
            .drop(1)
            .first()
        val coherenceIdx = jsonLine.indexOf("\"coherence\": integer")
        val reasonIdx = jsonLine.indexOf("\"reasonZh\"")
        assertTrue("Expected coherence before reasonZh in IELTS prompt: $jsonLine", coherenceIdx in 0 until reasonIdx)
    }
}
