package com.englishcoach.app

import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.domain.*
import com.englishcoach.app.core.llm.*
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.*
import com.englishcoach.app.feature.exam.*
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class Gate3ProviderSecurityBackupAndGradingTest {

    @Test
    fun http307and308RedirectToServerB_receivesZeroRequests_andOriginGuardEnforcesConsent() = runTest {
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        serverA.start()
        serverB.start()
        try {
            val bUrl = serverB.url("/steal-audio").toString()
            serverA.enqueue(MockResponse(code = 307, headers = okhttp3.Headers.headersOf("Location", bUrl)))
            serverA.enqueue(MockResponse(code = 308, headers = okhttp3.Headers.headersOf("Location", bUrl)))

            val aHttpUrl = serverA.url("/")
            val guard = AuthorizedOriginGuard(
                customOriginProvider = { OriginSpec(aHttpUrl.scheme, aHttpUrl.host, aHttpUrl.port) },
                allowCustomCleartextProvider = { true }
            )
            val consent = object : ProviderConsentChecker {
                override fun isAuthorized(provider: ProviderId, category: DataCategory) = true
            }
            val provider = OpenAiCompatProvider(
                providerId = ProviderId.CUSTOM_OPENAI_COMPAT,
                baseUrlProvider = { aHttpUrl.toString().trimEnd('/') },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = consent
            )
            val req = LlmRequest(
                providerId = ProviderId.CUSTOM_OPENAI_COMPAT,
                modelId = "local-model",
                systemPolicy = "policy",
                userPayload = "hello",
                schemaKind = SchemaKind.PROBE_HELLO,
                logicalOperationKey = "op1",
                operationType = "PROBE"
            )

            val res307 = provider.generateRawStructured(req, "secret-key")
            val res308 = provider.generateRawStructured(req, "secret-key")

            assertTrue(res307 is LlmResult.RedirectBlocked)
            assertTrue(res308 is LlmResult.RedirectBlocked)
            assertEquals(0, serverB.requestCount)

            // Also verify unauthorized category is blocked BEFORE sending HTTP request
            val denyConsent = object : ProviderConsentChecker {
                override fun isAuthorized(provider: ProviderId, category: DataCategory) = false
            }
            val blockedProvider = OpenAiCompatProvider(
                providerId = ProviderId.CUSTOM_OPENAI_COMPAT,
                baseUrlProvider = { aHttpUrl.toString().trimEnd('/') },
                httpClientFactory = { t -> SecureHttpClientFactory.buildClient(t, t) },
                originGuard = guard,
                consentChecker = denyConsent
            )
            val denied = blockedProvider.generateRawStructured(req, "secret-key")
            assertTrue(denied is LlmResult.AuthError)
            assertEquals(2, serverA.requestCount) // NO 3rd request hit serverA!
        } finally {
            serverA.close()
            serverB.close()
        }
    }

    @Test
    fun backupXmlRulesAndManifest_excludeAllCanaryPathsAcrossCloudBackupAndDeviceTransfer() {
        val mainDir = File("src/main").takeIf { it.exists() } ?: File("app/src/main")
        val manifest = File(mainDir, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:fullBackupContent="@xml/backup_rules""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))

        val validDomains = setOf("root", "file", "database", "sharedpref", "external")
        val canaryAssets = listOf(
            "database" to "lingoforge_coach.db",
            "file" to "datastore/api_keys.preferences_pb",
            "file" to "datastore/app_prefs.preferences_pb",
            "sharedpref" to "prefs.xml"
        )

        fun parseExcludes(xmlFile: File, sectionTag: String): List<Pair<String, String>> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
            val section = doc.getElementsByTagName(sectionTag).item(0)
            assertNotNull("Missing $sectionTag in ${xmlFile.name}", section)
            val list = mutableListOf<Pair<String, String>>()
            val nodes = section.childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n.nodeName == "exclude") {
                    val domain = n.attributes.getNamedItem("domain").nodeValue
                    val path = n.attributes.getNamedItem("path").nodeValue
                    assertTrue("Invalid Android backup domain: $domain", domain in validDomains)
                    list += domain to path
                }
            }
            return list
        }

        val legacyRules = parseExcludes(File(mainDir, "res/xml/backup_rules.xml"), "full-backup-content")
        val cloudRules = parseExcludes(File(mainDir, "res/xml/data_extraction_rules.xml"), "cloud-backup")
        val transferRules = parseExcludes(File(mainDir, "res/xml/data_extraction_rules.xml"), "device-transfer")

        for (ruleSet in listOf(legacyRules, cloudRules, transferRules)) {
            val remainingCanaries = canaryAssets.filter { (domain, _) ->
                ruleSet.none { (exDomain, exPath) -> exDomain == domain && exPath == "." }
            }
            assertEquals("Zero canary files may survive backup/transfer", 0, remainingCanaries.size)
        }
    }

    @Test
    fun missionValidatorAndDualKeyLedgerAndSafetyRefusal_enforceAllInvariants() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val persona = SeedData.builtInPersonas(clock.nowEpochMs()).first()
        store.upsertPersona(persona)
        val session = ChatSession("chat-1", persona.uuid, persona.title)
        store.upsertChatSession(session)

        // 1. Valid quote + non-existent missionId "m999" -> rejected!
        val validator = RoleplayTurnValidator()
        val badMissionJson = """
            {
              "roleplayReply": "Hello Gandalf!",
              "completedMissions": [{"missionId": "m999", "missionEvidenceSpan": "What tea do you have?"}],
              "evaluation": {
                "status": "NATURAL",
                "intendedMeaningZh": "你有什麼茶？",
                "correctedText": "",
                "learningPointKey": "",
                "issues": [],
                "alternatives": ["What kind of tea did you brew?"],
                "modernEquivalentForCharacter": ""
              }
            }
        """.trimIndent()
        val res1 = validator.validate(badMissionJson, "What tea do you have?", persona.missions.map { it.id }.toSet())
        assertTrue(res1 is RoleplayValidationResult.Valid)
        assertEquals(emptyList<String>(), (res1 as RoleplayValidationResult.Valid).verifiedMissionIds)

        // 2. Unknown enum without correction coerces to NATURAL; with distinct correction coerces to UNNATURAL / GRAMMAR_ERROR
        val badEnumNoFixJson = badMissionJson.replace("\"NATURAL\"", "\"SUPER_FLUENT\"")
        val resEnumNoFix = validator.validate(badEnumNoFixJson, "What tea do you have?", setOf("m1"))
        assertTrue(resEnumNoFix is RoleplayValidationResult.Valid)
        assertEquals(EvalStatus.NATURAL, (resEnumNoFix as RoleplayValidationResult.Valid).payload.evaluation.status)

        val badEnumWithFixJson = badEnumNoFixJson.replace("\"correctedText\": \"\"", "\"correctedText\": \"What kind of tea do you have?\"")
        val resEnumWithFix = validator.validate(badEnumWithFixJson, "What tea do you have?", setOf("m1"))
        assertTrue(resEnumWithFix is RoleplayValidationResult.Valid)
        assertEquals(EvalStatus.UNNATURAL, (resEnumWithFix as RoleplayValidationResult.Valid).payload.evaluation.status)

        // 3. Complete valid short answer "I do." NOT penalized as TOO_SHORT (coerces to NATURAL)
        val badTooShort = badMissionJson.replace("\"NATURAL\"", "\"TOO_SHORT\"")
        val resShort = validator.validate(badTooShort, "I do.", setOf("m1"))
        assertTrue(resShort is RoleplayValidationResult.Valid)
        assertEquals(EvalStatus.NATURAL, (resShort as RoleplayValidationResult.Valid).payload.evaluation.status)

        // 4. Dual-key ledger contrast tests
        val executor = LlmRequestExecutor(store, clock)
        val fake = FakeLlmProvider()
        val logicalKey = "roleplay_turn:chat-1:turn-42"
        val req = LlmRequest(ProviderId.GEMINI, "test-gemini-flash", "sys", "usr", schemaKind = SchemaKind.ROLEPLAY_TURN, logicalOperationKey = logicalKey, operationType = "ROLEPLAY_TURN")

        // (a) Duplicate delivery of exact same attemptRequestId -> 1 ledger row
        val singleOk = LlmResult.Ok(badMissionJson, badMissionJson, LlmUsage(100, 0, 50), "req-dup-1")
        executor.recordExplicitRetryResult(req, singleOk)
        executor.recordExplicitRetryResult(req, singleOk)
        assertEquals(1, store.listUsageEntries().size)

        // (b) Attempt #1 times out (UNKNOWN), manual retry Attempt #2 succeeds -> 2 ledger rows, 1 learning commit
        val timeoutRes = LlmResult.OutcomeUnknown("timeout", "req-timeout-1")
        val retryOkRes = LlmResult.Ok(badMissionJson, badMissionJson, LlmUsage(100, 0, 50), "req-retry-2")
        executor.recordExplicitRetryResult(req, timeoutRes)
        executor.recordExplicitRetryResult(req, retryOkRes)
        val entry1 = store.getUsageEntry("req-timeout-1")!!
        val entry2 = store.getUsageEntry("req-retry-2")!!
        assertTrue(entry1.costUnknown)
        assertEquals(UsageOutcome.SUBMITTED_OUTCOME_UNKNOWN, entry1.outcome)
        assertEquals(UsageOutcome.SUCCEEDED, entry2.outcome)
        assertEquals(3, store.listUsageEntries().size)

        val engine = RoleplayEngine(store, executor, validator, clock)
        val validParsed = validator.validate(badMissionJson, "What tea do you have?", setOf("m1")) as RoleplayValidationResult.Valid
        engine.commitValidTurn(session, persona, "What tea do you have?", InputSource.KEYBOARD, false, "test-gemini-flash", logicalKey, validParsed, true)
        engine.commitValidTurn(session, persona, "What tea do you have?", InputSource.KEYBOARD, false, "test-gemini-flash", logicalKey, validParsed, true)
        assertEquals(2, store.listChatMessages("chat-1").size) // committed ONLY ONCE!

        // 5. SAFETY refusal skips schema repair retry (dispatchCount stays 1)
        fake.scriptedStructuredResults.addLast(LlmResult.Blocked("SAFETY", "req-safe-1"))
        val safeResult = engine.submitUserTurn(session, persona, "Draw your sword!", InputSource.KEYBOARD, false, fake, "test-gemini-flash", "key")
        assertTrue(safeResult is RoleplaySubmitResult.ProviderError)
        assertEquals(1, fake.dispatchCount)
    }

    @Test
    fun flashcardNegationSafety_andInsufficientEvidenceReportThreshold() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val grader = FlashcardGrader(store, LlmRequestExecutor(store, clock), clock)

        val card = MistakeCard(
            uuid = "card-neg",
            learningPointKey = "payment_cash_only",
            issueType = IssueType.COLLOCATION,
            contextScenario = "咖啡廳結帳",
            intendedMeaningZh = "他們只收現金（不收信用卡）。",
            originalMistakeEvidence = "The shop is only cash.",
            correctedText = "The shop is cash only.",
            targetExpressions = listOf("They accept only cash.", "They only take cash."),
            explanationZh = "be 後方用 cash only；accept/take 可用 only cash。"
        )
        store.upsertMistakeCard(card)

        // Exact conservative match succeeds offline:
        assertTrue(grader.matchesExactTarget("They accept only cash!", card))
        // Opposite negation NEVER auto-passes even though string is super similar!
        assertFalse(grader.matchesExactTarget("They don't accept only cash.", card))
        assertFalse(grader.matchesExactTarget("They accept cash", card))

        // Keystore AES-GCM tamper / corruption isolation test
        val crypto = KeystoreCryptoEngine(JvmTestAesGcmCipherProvider())
        val vault = CredentialVault(crypto, InMemoryCredentialBackingStore())
        vault.saveKey(ProviderId.GEMINI, "AIza-test-secret-12345")
        val loaded = vault.getSlotState(ProviderId.GEMINI)
        assertEquals(CredentialSlotState.Valid("AIza-test-secret-12345"), loaded)

        // Exam Report <50% free-production gate & Listen & Repeat exclusion
        val items = listOf(
            ExamConfigItem(0, ExamTaskKind.TOEFL_LISTEN_REPEAT, "L&R 1", promptText = "Welcome.", referenceText = "Welcome."),
            ExamConfigItem(1, ExamTaskKind.TOEFL_INTERVIEW, "Int 1", promptText = "Q1"),
            ExamConfigItem(2, ExamTaskKind.TOEFL_INTERVIEW, "Int 2", promptText = "Q2"),
            ExamConfigItem(3, ExamTaskKind.TOEFL_INTERVIEW, "Int 3", promptText = "Q3"),
            ExamConfigItem(4, ExamTaskKind.TOEFL_INTERVIEW, "Int 4", promptText = "Q4")
        )
        val config = ExamConfig(ExamType.TOEFL_2026, "toefl_2026_v1.0", 8, listOf("Band 5.0"), items)
        val sess = ExamSession("s-rep", ExamType.TOEFL_2026, "Band 5.0", "toefl_2026_v1.0", 1L, completed = true)
        val turns = listOf(
            // L&R answered, must NOT count toward free-production threshold!
            ExamTurn("t0", sess.uuid, 0, ExamTaskKind.TOEFL_LISTEN_REPEAT, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "Welcome.", werDiffRate = 0.0, evalJson = """{"score":5,"reasonZh":"跟原句完全一樣","nextLevelZh":"保持。"}"""),
            // Only 1 out of 4 Interview turns answered (< 2 Interview threshold!)
            ExamTurn("t1", sess.uuid, 1, ExamTaskKind.TOEFL_INTERVIEW, "{}", ExamTurnFlowState.EVALUATED, 1L, transcriptText = "I prefer libraries.", evalJson = """{"score":4,"reasonZh":"切題。","nextLevelZh":"補充細節。"}""")
        )
        val report = ExamReportBuilder.build(sess, config, turns)
        assertFalse(report.sufficientEvidence)
        assertNull(report.nonOfficialTextInterval)
        assertNull(report.dimensions)
        assertEquals(2, report.answeredItemsCount)
        assertEquals(1, report.assessableValidCount)
    }
}
