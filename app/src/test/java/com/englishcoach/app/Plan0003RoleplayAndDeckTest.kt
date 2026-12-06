package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.domain.RoleplayValidationResult
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.*
import com.englishcoach.app.ui.roleplay.MAX_PERSONAS
import com.englishcoach.app.ui.roleplay.buildRoleplaySummaryFromStore
import com.englishcoach.app.ui.roleplay.canCreateMorePersonas
import com.englishcoach.app.ui.roleplay.deletePersonaCascade
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class Plan0003RoleplayAndDeckTest {

    private fun testPersona(uuid: String = "p-test"): PersonaCard = PersonaCard(
        uuid = uuid,
        title = "Bag End Tea",
        universeOrScene = "Shire",
        userRole = "Gandalf",
        aiRole = "Bilbo",
        loreContext = "Quiet afternoon tea",
        aiPersonality = "Polite hobbit",
        openingLine = "Welcome, Gandalf!",
        missions = listOf(
            MissionDef("m1", "Ask for tea"),
            MissionDef("m2", "Mention the ring")
        ),
        speechStyle = AiSpeechStyle.MODERN_LIGHT_FLAVOR
    )

    @Test
    fun validator_matchesNormalizedContractionsAndRejectsUnrelatedEvidence() {
        val validator = RoleplayTurnValidator()
        val okJson = """
            {
              "roleplayReply": "Right away, Wizard!",
              "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "I'd like some tea, please."}],
              "evaluation": {
                "status": "NATURAL",
                "intendedMeaningZh": "我想要些茶",
                "correctedText": "",
                "learningPointKey": "",
                "issues": [],
                "alternatives": [],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val valid = validator.validate(
            rawJson = okJson,
            userOriginalText = "i would like some tea please",
            activeScenarioMissionIds = setOf("m1", "m2")
        )
        assertTrue(valid is RoleplayValidationResult.Valid)
        assertEquals(listOf("m1"), (valid as RoleplayValidationResult.Valid).verifiedMissionIds)

        val badJson = """
            {
              "roleplayReply": "Right away!",
              "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "fly a dragon across Mordor"}],
              "evaluation": {
                "status": "NATURAL",
                "intendedMeaningZh": "問候",
                "correctedText": "",
                "learningPointKey": "",
                "issues": [],
                "alternatives": [],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val rejected = validator.validate(
            rawJson = badJson,
            userOriginalText = "i would like some tea please",
            activeScenarioMissionIds = setOf("m1", "m2")
        )
        assertTrue(rejected is RoleplayValidationResult.Valid)
        assertTrue((rejected as RoleplayValidationResult.Valid).verifiedMissionIds.isEmpty())
    }

    @Test
    fun validator_acceptsMissionEvidenceFromEarlierTurnsWithinWindow() {
        val validator = RoleplayTurnValidator()
        val jsonClaimingM1 = """
            {
              "roleplayReply": "Indeed, we should be careful.",
              "completedMissions": [{"missionId": "m1", "missionEvidenceSpan": "could we have green tea"}],
              "evaluation": {
                "status": "NATURAL",
                "intendedMeaningZh": "談論旅程",
                "correctedText": "",
                "learningPointKey": "",
                "issues": [],
                "alternatives": [],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()

        val res = validator.validate(
            rawJson = jsonClaimingM1,
            userOriginalText = "Let's check the map before nightfall.",
            activeScenarioMissionIds = setOf("m1", "m2"),
            recentUserUtterances = listOf(
                "Good afternoon Bilbo, could we have green tea first?",
                "How have the Shire borders been lately?",
                "Let's check the map before nightfall."
            )
        )
        assertTrue(res is RoleplayValidationResult.Valid)
        assertEquals(listOf("m1"), (res as RoleplayValidationResult.Valid).verifiedMissionIds)
    }

    @Test
    fun deletePersonaCascade_deletesPersonaSessionsAndMessagesWhileKeepingMistakeCards() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val p1 = testPersona("p1")
        val p2 = testPersona("p2")
        store.upsertPersona(p1)
        store.upsertPersona(p2)

        val s1 = ChatSession(uuid = "s1", personaUuid = "p1", title = "P1 Chat")
        val s2 = ChatSession(uuid = "s2", personaUuid = "p2", title = "P2 Chat")
        store.upsertChatSession(s1)
        store.upsertChatSession(s2)

        store.upsertChatMessage(ChatMessage(uuid = "m1", sessionUuid = "s1", isUser = false, text = "Hi", createdAtEpochMs = 1L))
        store.upsertChatMessage(ChatMessage(uuid = "m2", sessionUuid = "s1", isUser = true, text = "Tea", createdAtEpochMs = 2L))
        store.upsertChatMessage(ChatMessage(uuid = "m3", sessionUuid = "s2", isUser = true, text = "Coffee", createdAtEpochMs = 3L))

        val card = MistakeCard(
            uuid = "card1",
            learningPointKey = "cash_only",
            issueType = IssueType.COLLOCATION,
            contextScenario = p1.title,
            intendedMeaningZh = "只收現金",
            originalMistakeEvidence = "only cash",
            correctedText = "cash only",
            targetExpressions = listOf("cash only"),
            explanationZh = "用法說明",
            dueAtEpochMs = 100L,
            updatedAtEpochMs = 100L
        )
        store.upsertMistakeCard(card)

        deletePersonaCascade(store, "p1")

        assertNull(store.getPersona("p1"))
        assertNotNull(store.getPersona("p2"))
        assertNull(store.getChatSession("s1"))
        assertNotNull(store.getChatSession("s2"))
        assertTrue(store.listChatMessages("s1").isEmpty())
        assertEquals(1, store.listChatMessages("s2").size)
        assertEquals(1, store.listMistakeCards().size)
    }

    @Test
    fun maxPersonasLimit_blocksAddingEighthPersona() = runTest {
        val store = InMemoryTransactionalCoachStore()
        for (i in 1..MAX_PERSONAS) {
            store.upsertPersona(testPersona("p-$i"))
        }
        assertEquals(MAX_PERSONAS, store.listPersonas().size)
        assertFalse(canCreateMorePersonas(store))

        deletePersonaCascade(store, "p-7")
        assertTrue(canCreateMorePersonas(store))
    }

    @Test
    fun summaryReport_readsExactTurnsFromDatabaseAfterThreeUserTurns() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val executor = LlmRequestExecutor(store, clock)
        val engine = RoleplayEngine(store, executor, RoleplayTurnValidator(), clock)
        val persona = testPersona("p-sum")
        store.upsertPersona(persona)
        val session = ChatSession(uuid = "s-sum", personaUuid = persona.uuid, title = persona.title)
        store.upsertChatSession(session)
        store.upsertChatMessage(
            ChatMessage(uuid = "open", sessionUuid = session.uuid, isUser = false, text = persona.openingLine, createdAtEpochMs = 1L)
        )

        val validNaturalPayload = { reply: String ->
            """
                {
                  "roleplayReply": "$reply",
                  "completedMissions": [],
                  "evaluation": {
                    "status": "NATURAL",
                    "intendedMeaningZh": "對話",
                    "correctedText": "",
                    "learningPointKey": "",
                    "issues": [],
                    "alternatives": [],
                    "modernEquivalentForCharacter": ""
                  }
                }
            """.trimIndent()
        }
        val fakeLlm = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(LlmResult.Ok(validNaturalPayload("Reply 1"), "raw", LlmUsage(10, 0, 10), "r1"))
            scriptedStructuredResults.addLast(LlmResult.Ok(validNaturalPayload("Reply 2"), "raw", LlmUsage(10, 0, 10), "r2"))
            scriptedStructuredResults.addLast(LlmResult.Ok(validNaturalPayload("Reply 3"), "raw", LlmUsage(10, 0, 10), "r3"))
        }

        var curSession = session
        for (idx in 1..3) {
            val res = engine.submitUserTurn(
                session = curSession,
                persona = persona,
                userText = "Hello turn $idx",
                inputSource = InputSource.KEYBOARD,
                userEditedTranscript = false,
                provider = fakeLlm,
                modelId = "gemini-2.5-flash",
                apiKey = "test-key"
            )
            assertTrue(res is RoleplaySubmitResult.Success)
            curSession = store.getChatSession(session.uuid) ?: curSession
        }

        assertEquals(7, store.listChatMessages(session.uuid).size)
        val (_, summary) = buildRoleplaySummaryFromStore(store, persona, session)
        assertEquals(3, summary.totalUserTurns)
        assertEquals(3, summary.naturalCount)
        assertEquals(persona.missions.size, summary.uncompletedMissionNames.size)

        // Empty session reports 0 turns
        val emptySess = ChatSession(uuid = "s-empty", personaUuid = persona.uuid, title = persona.title)
        store.upsertChatSession(emptySess)
        val (_, emptySummary) = buildRoleplaySummaryFromStore(store, persona, emptySess)
        assertEquals(0, emptySummary.totalUserTurns)
    }
}
