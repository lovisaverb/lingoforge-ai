package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.domain.FlashcardGrader
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplaySubmitResult
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.domain.Sm2Scheduler
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.*
import com.englishcoach.app.ui.review.DeckCollection
import com.englishcoach.app.ui.review.MistakeDeckSessionManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Plan0011FlashcardAndHeaderTest {

    private fun makeCard(
        uuid: String,
        issueType: IssueType,
        dueAtMs: Long,
        pointKey: String = "pt_$uuid",
        corrected: String = "The shop is cash only.",
        reps: Int = 0,
        intervalDays: Int = 0,
        ef: Double = 2.5
    ): MistakeCard = MistakeCard(
        uuid = uuid,
        learningPointKey = pointKey,
        issueType = issueType,
        contextScenario = "咖啡廳結帳 ($uuid)",
        intendedMeaningZh = "意思 ($uuid)",
        originalMistakeEvidence = "original mistake $uuid",
        correctedText = corrected,
        targetExpressions = listOf(corrected),
        explanationZh = "中文解說 $uuid",
        sm2Repetitions = reps,
        sm2IntervalDays = intervalDays,
        sm2EaseFactor = ef,
        dueAtEpochMs = dueAtMs,
        updatedAtEpochMs = dueAtMs - 1000L
    )

    @Test
    fun collectionOptions_ordersByCountDescThenChineseLabelMapsUnknownEnumAndFallsBackOnLastDelete() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val now = 10_000_000L
        val clock = FakeClock(epoch = now)
        val executor = LlmRequestExecutor(store, clock)
        val manager = MistakeDeckSessionManager(store, FlashcardGrader(store, executor, clock), clock)

        // Seed 6 cards: COLLOCATION x3 (1 due), UNKNOWN_ENUM x1 (future), TENSE x1 (future), WORD_CHOICE x1 (future)
        listOf(
            makeCard("c1", IssueType.COLLOCATION, now - 5_000L),
            makeCard("c2", IssueType.COLLOCATION, now + Sm2Scheduler.DAY_MS),
            makeCard("c3", IssueType.COLLOCATION, now + 2 * Sm2Scheduler.DAY_MS),
            makeCard("c4", IssueType.WORD_CHOICE, now + 3 * Sm2Scheduler.DAY_MS),
            makeCard("c5", IssueType.TENSE, now + 4 * Sm2Scheduler.DAY_MS),
            makeCard("c6", IssueType.UNKNOWN_ENUM, now + 5 * Sm2Scheduler.DAY_MS)
        ).forEach { store.upsertMistakeCard(it) }

        manager.refreshDeck()
        val ui1 = manager.ui.value
        assertEquals(DeckCollection.DueToday, ui1.selectedCollection)
        assertEquals(1, ui1.dueTodayCount)
        assertEquals(6, ui1.allCardsCount)
        assertEquals(
            listOf(
                "今日待複習（1 張）",
                "全部卡片（6 張）",
                "搭配詞（3 張）",
                "其他（1 張）",
                "時態（1 張）",
                "用字（1 張）"
            ),
            ui1.collectionOptions.map { it.labelZh }
        )
        assertEquals("其他", IssueType.UNKNOWN_ENUM.labelZh())
        assertTrue(ui1.collectionOptions.none { it.collection == DeckCollection.ByIssueType(IssueType.ARTICLE) })

        // Select TENSE and confirm selection survives refreshDeck()
        manager.selectCollection(DeckCollection.ByIssueType(IssueType.TENSE))
        assertEquals(listOf("c5"), manager.ui.value.activeQueue.map { it.uuid })
        manager.refreshDeck()
        assertEquals(DeckCollection.ByIssueType(IssueType.TENSE), manager.ui.value.selectedCollection)

        // Delete the only TENSE card -> auto-switches to AllCards immediately (Step 5)
        manager.requestDeleteCurrentCard()
        assertEquals(DeckCollection.AllCards, manager.ui.value.selectedCollection)
        assertEquals(5, manager.ui.value.allCardsCount)
        assertFalse(manager.ui.value.collectionOptions.any { it.collection == DeckCollection.ByIssueType(IssueType.TENSE) })

        // Undo restores TENSE collection & card
        manager.undoPendingDelete()
        assertEquals(DeckCollection.ByIssueType(IssueType.TENSE), manager.ui.value.selectedCollection)
        assertEquals(6, manager.ui.value.allCardsCount)
        assertEquals(listOf("c5"), manager.ui.value.activeQueue.map { it.uuid })

        // Delete & confirm permanently -> stays on AllCards and DB has 5 cards
        manager.requestDeleteCurrentCard()
        manager.confirmPendingDelete()
        assertEquals(DeckCollection.AllCards, manager.ui.value.selectedCollection)
        assertEquals(5, store.listMistakeCards().size)
    }

    @Test
    fun freePracticeVsDueCard_preservesScheduleForFutureCardAndAdvancesOrResetsDueCard() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val now = 20_000_000L
        val clock = FakeClock(epoch = now)
        val executor = LlmRequestExecutor(store, clock)
        val grader = FlashcardGrader(store, executor, clock)

        val futureDue = now + 5 * Sm2Scheduler.DAY_MS
        val futureCard = makeCard(
            uuid = "future-1",
            issueType = IssueType.TENSE,
            dueAtMs = futureDue,
            corrected = "I went there yesterday.",
            reps = 2,
            intervalDays = 6,
            ef = 2.6
        )
        val dueCard = makeCard(
            uuid = "due-1",
            issueType = IssueType.COLLOCATION,
            dueAtMs = now - 2_000L,
            corrected = "The shop is cash only.",
            reps = 1,
            intervalDays = 1,
            ef = 2.5
        )
        store.upsertMistakeCard(futureCard)
        store.upsertMistakeCard(dueCard)

        val fakeLlm = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(
                LlmResult.Ok("""{"outcome":"INCORRECT","feedbackZh":"動詞時態需用過去式 went。"}""", "raw1", LlmUsage(10, 0, 10), "r1")
            )
            scriptedStructuredResults.addLast(
                LlmResult.Ok("""{"outcome":"INCORRECT","feedbackZh":"請用 cash only。"}""", "raw2", LlmUsage(10, 0, 10), "r2")
            )
        }

        // 1. Future card answered RIGHT -> free practice, SM-2 untouched, review event recorded
        val freePass = grader.gradeAndRecord(futureCard, "I went there yesterday!", fakeLlm, "gemini-3.5-flash", "k")
        assertTrue(freePass.isFreePractice)
        assertEquals(FlashcardOutcome.TARGET_MASTERED, freePass.outcome)
        val afterFuturePass = store.getMistakeCard("future-1")!!
        assertEquals(2, afterFuturePass.sm2Repetitions)
        assertEquals(6, afterFuturePass.sm2IntervalDays)
        assertEquals(2.6, afterFuturePass.sm2EaseFactor, 1e-6)
        assertEquals(futureDue, afterFuturePass.dueAtEpochMs)
        assertEquals(futureCard.updatedAtEpochMs, afterFuturePass.updatedAtEpochMs)
        assertEquals(1, store.listReviewEvents("future-1").size)

        // 2. Future card answered WRONG -> still free practice, SM-2 untouched, review event recorded (+1)
        val freeWrong = grader.gradeAndRecord(futureCard, "I go there yesterday.", fakeLlm, "gemini-3.5-flash", "k")
        assertTrue(freeWrong.isFreePractice)
        assertEquals(FlashcardOutcome.INCORRECT, freeWrong.outcome)
        val afterFutureWrong = store.getMistakeCard("future-1")!!
        assertEquals(2, afterFutureWrong.sm2Repetitions)
        assertEquals(6, afterFutureWrong.sm2IntervalDays)
        assertEquals(2.6, afterFutureWrong.sm2EaseFactor, 1e-6)
        assertEquals(futureDue, afterFutureWrong.dueAtEpochMs)
        assertEquals(2, store.listReviewEvents("future-1").size)

        // 3. Due card answered WRONG -> SM-2 resets reps to 0, pushes dueAt +1 day, records event
        val dueWrong = grader.gradeAndRecord(dueCard, "Wrong answer.", fakeLlm, "gemini-3.5-flash", "k")
        assertFalse(dueWrong.isFreePractice)
        assertEquals(FlashcardOutcome.INCORRECT, dueWrong.outcome)
        val afterDueWrong = store.getMistakeCard("due-1")!!
        assertEquals(0, afterDueWrong.sm2Repetitions)
        assertEquals(1, afterDueWrong.sm2IntervalDays)
        assertEquals(now + Sm2Scheduler.DAY_MS, afterDueWrong.dueAtEpochMs)
        assertEquals(1, store.listReviewEvents("due-1").size)

        // 4. Due card answered RIGHT -> SM-2 advances reps to 1, records event (+1)
        val duePass = grader.gradeAndRecord(dueCard, "The shop is cash only.", fakeLlm, "gemini-3.5-flash", "k")
        assertFalse(duePass.isFreePractice)
        assertEquals(FlashcardOutcome.TARGET_MASTERED, duePass.outcome)
        val afterDuePass = store.getMistakeCard("due-1")!!
        assertEquals(2, afterDuePass.sm2Repetitions)
        assertEquals(6, afterDuePass.sm2IntervalDays)
        assertEquals(2, store.listReviewEvents("due-1").size)
    }

    @Test
    fun roundCompletion_allCardsHasNo15CapShowsRestart_whileDueTodayCaps15AndRefreshes() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val now = 30_000_000L
        val clock = FakeClock(epoch = now)
        val executor = LlmRequestExecutor(store, clock)
        val manager = MistakeDeckSessionManager(store, FlashcardGrader(store, executor, clock), clock)

        // Seed 17 due cards (different due times) + 1 future card = 18 cards total
        for (i in 1..17) {
            store.upsertMistakeCard(makeCard("due-$i", IssueType.COLLOCATION, now - (20 - i) * 1000L))
        }
        store.upsertMistakeCard(makeCard("fut-1", IssueType.TENSE, now + Sm2Scheduler.DAY_MS))

        manager.refreshDeck()
        assertEquals(15, manager.ui.value.dueTodayCount)
        assertEquals(15, manager.ui.value.activeQueue.size)

        manager.selectCollection(DeckCollection.AllCards)
        assertEquals(18, manager.ui.value.activeQueue.size)
        // Sorted by earliest due first -> last item is fut-1
        assertEquals("fut-1", manager.ui.value.activeQueue.last().uuid)

        manager.selectCollection(DeckCollection.ByIssueType(IssueType.TENSE))
        assertEquals(1, manager.ui.value.activeQueue.size)
        manager.nextCard()
        assertTrue(manager.ui.value.roundCompleted)
        assertNull(manager.ui.value.currentCard)

        manager.restartCollectionRound()
        assertFalse(manager.ui.value.roundCompleted)
        assertNotNull(manager.ui.value.currentCard)
        assertEquals("fut-1", manager.ui.value.currentCard?.uuid)
    }

    @Test
    fun deleteCard_undoKeepsCardAndEvents_confirmDeletesThem_andRoleplayReAdmitsFreshCard() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val now = 40_000_000L
        val clock = FakeClock(epoch = now)
        val executor = LlmRequestExecutor(store, clock)
        val manager = MistakeDeckSessionManager(store, FlashcardGrader(store, executor, clock), clock)

        val card = makeCard(
            uuid = "del-1",
            issueType = IssueType.GRAMMAR,
            dueAtMs = now - 1000L,
            pointKey = "want_to_eat_cake",
            corrected = "I want to eat some cake."
        )
        store.upsertMistakeCard(card)
        store.insertReviewEventIfAbsent(
            MistakeReviewEvent("ev-1", card.uuid, now - 500L, "I want eat cake.", FlashcardOutcome.INCORRECT)
        )

        manager.refreshDeck()
        // Delete & undo -> card and review event remain in DB
        manager.requestDeleteCurrentCard()
        assertEquals(0, manager.ui.value.allCardsCount)
        assertNotNull(store.getMistakeCard(card.uuid))
        assertEquals(1, store.listReviewEvents(card.uuid).size)

        manager.undoPendingDelete()
        assertEquals(1, manager.ui.value.allCardsCount)
        assertEquals(card.uuid, manager.ui.value.currentCard?.uuid)
        assertNotNull(store.getMistakeCard(card.uuid))
        assertEquals(1, store.listReviewEvents(card.uuid).size)

        // Delete & confirm -> card and review event both removed
        manager.requestDeleteCurrentCard()
        manager.confirmPendingDelete()
        assertEquals(0, store.listMistakeCards().size)
        assertEquals(0, store.listReviewEvents(card.uuid).size)

        // Making the same mistake again in roleplay creates a brand new MistakeCard
        val persona = PersonaCard(
            uuid = "p-readmit",
            title = "袋底洞茶敘",
            universeOrScene = "Bag End",
            userRole = "Gandalf",
            aiRole = "Bilbo",
            loreContext = "Tea time",
            aiPersonality = "Friendly",
            openingLine = "Welcome!",
            missions = listOf(MissionDef("m1", "Ask for cake"))
        )
        val session = ChatSession(uuid = "s-readmit", personaUuid = persona.uuid, title = persona.title)
        store.upsertPersona(persona)
        store.upsertChatSession(session)

        val turnJson = """
            {
              "roleplayReply": "Here is some cake!",
              "completedMissions": [],
              "evaluation": {
                "status": "GRAMMAR_ERROR",
                "intendedMeaningZh": "我想吃蛋糕",
                "correctedText": "I want to eat some cake.",
                "learningPointKey": "want_to_eat_cake",
                "issues": [
                  {
                    "span": "want eat",
                    "type": "GRAMMAR",
                    "severity": 2,
                    "fix": "want to eat",
                    "whyZh": "want 後接動詞要加 to。"
                  }
                ],
                "alternatives": ["I'd love some cake."],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()
        val fake = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(LlmResult.Ok(turnJson, turnJson, LlmUsage(30, 0, 30), "rp-re"))
        }
        val engine = RoleplayEngine(store, executor, RoleplayTurnValidator(), clock)
        val res = engine.submitUserTurn(
            session, persona, "I want eat some cake.", InputSource.KEYBOARD, false, fake, "gemini-3.5-flash", "k"
        )
        assertTrue(res is RoleplaySubmitResult.Success)
        val freshCards = store.listMistakeCards()
        assertEquals(1, freshCards.size)
        assertEquals("want_to_eat_cake", freshCards.first().learningPointKey)
        assertTrue(freshCards.first().uuid != card.uuid)
    }
}
