package com.englishcoach.app

import com.englishcoach.app.core.audio.CloudTtsCacheKey
import com.englishcoach.app.core.audio.CoachTtsSpeaker
import com.englishcoach.app.core.audio.ELEVENLABS_TTS_MODEL
import com.englishcoach.app.core.audio.InstalledVoiceOption
import com.englishcoach.app.core.audio.VoiceCatalog
import com.englishcoach.app.core.data.BackupManager
import com.englishcoach.app.core.data.BackupRestoreMode
import com.englishcoach.app.core.data.InMemoryTransactionalCoachStore
import com.englishcoach.app.core.data.SeedData
import com.englishcoach.app.core.domain.RoleplayEngine
import com.englishcoach.app.core.domain.RoleplayTurnValidator
import com.englishcoach.app.core.llm.FakeLlmProvider
import com.englishcoach.app.core.llm.LlmRequestExecutor
import com.englishcoach.app.core.llm.LlmResult
import com.englishcoach.app.core.llm.LlmUsage
import com.englishcoach.app.core.model.*
import com.englishcoach.app.core.security.AppPreferencesState
import com.englishcoach.app.ui.exam.speakExamPromptAtFixedSpeed
import com.englishcoach.app.ui.review.speakFlashcardTarget
import com.englishcoach.app.ui.roleplay.speakWithPersonaSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Plan0006VoiceAndSpeedTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun backupJson_legacyWithoutVoiceFieldsUsesDefaults_andNewRoundTripPreservesFields() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val backup = BackupManager(store, tmpDir.root, FakeJobScheduler(), clock)

        val legacyJson = """
            {
              "schemaVersion": 1,
              "includesAudioFiles": false,
              "exportedAtEpochMs": 1000,
              "personas": [
                {
                  "uuid": "legacy-p1",
                  "title": "Legacy Hero",
                  "universeOrScene": "Tavern",
                  "userRole": "Traveler",
                  "aiRole": "Innkeeper",
                  "loreContext": "Quiet night",
                  "aiPersonality": "Friendly",
                  "openingLine": "Evening!",
                  "missions": [{"id": "m1", "descriptionZh": "Order dinner"}],
                  "speechStyle": "PURE_MODERN",
                  "ttsProvider": "ANDROID_NATIVE",
                  "cloudVoiceId": "",
                  "nativeAccentTag": "en-US",
                  "isBuiltIn": false,
                  "updatedAtEpochMs": 1000
                }
              ],
              "chatSessions": [],
              "chatMessages": [],
              "examSessions": [],
              "examTurns": [],
              "mistakeCards": [],
              "mistakeReviewEvents": []
            }
        """.trimIndent()

        val (_, legacyPayload) = backup.parseAndValidate(legacyJson)
        backup.importValidated(legacyPayload, BackupRestoreMode.REPLACE)
        val importedLegacy = store.getPersona("legacy-p1")!!
        assertEquals(VoiceGender.NEUTRAL, importedLegacy.voiceGender)
        assertEquals(VoiceAge.ADULT, importedLegacy.voiceAge)

        val custom = importedLegacy.copy(
            uuid = "new-p2",
            voiceGender = VoiceGender.FEMALE,
            voiceAge = VoiceAge.YOUNG
        )
        store.upsertPersona(custom)
        val exported = backup.exportPureJson()
        val (_, reParsed) = backup.parseAndValidate(exported)
        backup.importValidated(reParsed, BackupRestoreMode.REPLACE)
        val reloaded = store.getPersona("new-p2")!!
        assertEquals(VoiceGender.FEMALE, reloaded.voiceGender)
        assertEquals(VoiceAge.YOUNG, reloaded.voiceAge)
    }

    @Test
    fun voiceCatalog_mapsAllGenderAgeCombosAndFallsBackToAdultAndChangesCacheKey() {
        for (provider in listOf(TtsProvider.ELEVENLABS, TtsProvider.FISH_AUDIO)) {
            for (gender in VoiceGender.entries) {
                for (age in VoiceAge.entries) {
                    val voiceId = VoiceCatalog.resolveCloudVoiceId(provider, "", gender, age)
                    assertTrue("Missing $provider $gender $age", voiceId.isNotBlank())
                }
            }
        }
        // CHILD on ElevenLabs MALE has no dedicated child voice -> falls back to MALE ADULT (George)
        assertEquals(
            VoiceCatalog.resolveCloudVoiceId(TtsProvider.ELEVENLABS, "", VoiceGender.MALE, VoiceAge.ADULT),
            VoiceCatalog.resolveCloudVoiceId(TtsProvider.ELEVENLABS, "", VoiceGender.MALE, VoiceAge.CHILD)
        )
        // ELDER on Fish Audio FEMALE falls back to FEMALE ADULT (Laura)
        assertEquals(
            VoiceCatalog.resolveCloudVoiceId(TtsProvider.FISH_AUDIO, "", VoiceGender.FEMALE, VoiceAge.ADULT),
            VoiceCatalog.resolveCloudVoiceId(TtsProvider.FISH_AUDIO, "", VoiceGender.FEMALE, VoiceAge.ELDER)
        )
        // Different resolved voiceId yields distinct CloudTtsCacheKey hash
        val bilboKey = CloudTtsCacheKey(
            provider = TtsProvider.ELEVENLABS,
            modelId = ELEVENLABS_TTS_MODEL,
            voiceId = VoiceCatalog.resolveCloudVoiceId(TtsProvider.ELEVENLABS, "", VoiceGender.MALE, VoiceAge.ELDER),
            language = "en-GB",
            speed = 1.0f,
            synthesisParams = "default",
            text = "Good morning!"
        )
        val alexKey = bilboKey.copy(
            voiceId = VoiceCatalog.resolveCloudVoiceId(TtsProvider.ELEVENLABS, "", VoiceGender.FEMALE, VoiceAge.YOUNG)
        )
        assertNotEquals(bilboKey.sha256Hex(), alexKey.sha256Hex())
    }

    @Test
    fun selectAndroidNativeVoiceName_selectsOfflineMaleVoiceAndReturnsNullWhenAbsent() {
        val mixedVoices = listOf(
            InstalledVoiceOption("en-us-x-iog-local", "en-US", requiresNetwork = false),
            InstalledVoiceOption("en-us-x-iom-network", "en-US", requiresNetwork = true),
            InstalledVoiceOption("en-us-x-iom-local", "en-US", requiresNetwork = false),
            InstalledVoiceOption("en-gb-x-gba-local", "en-GB", requiresNetwork = false)
        )
        assertEquals(
            "en-us-x-iom-local",
            VoiceCatalog.selectAndroidNativeVoiceName(mixedVoices, "en-US", VoiceGender.MALE)
        )

        val femaleOnlyUs = listOf(
            InstalledVoiceOption("en-us-x-iog-local", "en-US", requiresNetwork = false),
            InstalledVoiceOption("en-us-x-tpf-local", "en-US", requiresNetwork = false)
        )
        assertNull(VoiceCatalog.selectAndroidNativeVoiceName(femaleOnlyUs, "en-US", VoiceGender.MALE))
        assertNull(VoiceCatalog.selectAndroidNativeVoiceName(mixedVoices, "en-US", VoiceGender.NEUTRAL))
    }

    @Test
    fun voiceCatalog_explicitCloudVoiceIdBypassesCatalogTable() {
        assertEquals(
            "custom-user-el-voice",
            VoiceCatalog.resolveCloudVoiceId(TtsProvider.ELEVENLABS, "  custom-user-el-voice  ", VoiceGender.MALE, VoiceAge.ELDER)
        )
        assertEquals(
            "custom-user-fish-ref",
            VoiceCatalog.resolveCloudVoiceId(TtsProvider.FISH_AUDIO, "custom-user-fish-ref", VoiceGender.FEMALE, VoiceAge.YOUNG)
        )
    }

    @Test
    fun ttsSpeed_appliesConfigured08InRoleplayAndFlashcardWhileExamRemains10() = runTest {
        data class SpokenCall(val speed: Float, val gender: VoiceGender, val age: VoiceAge)
        val calls = mutableListOf<SpokenCall>()
        val fakeSpeaker = object : CoachTtsSpeaker {
            override suspend fun speak(
                text: String,
                ttsProvider: TtsProvider,
                voiceId: String,
                nativeAccentTag: String,
                speed: Float,
                voiceGender: VoiceGender,
                voiceAge: VoiceAge,
                onFallbackNotice: (String) -> Unit
            ) {
                calls += SpokenCall(speed, voiceGender, voiceAge)
            }
        }

        val prefs = AppPreferencesState(defaultTtsSpeed = 0.8f)
        val bilbo = SeedData.builtInPersonas(1000L).first { it.uuid == "persona-lotr-bag-end" }

        speakWithPersonaSettings(fakeSpeaker, bilbo, prefs, "Tea is ready.")
        speakFlashcardTarget(fakeSpeaker, prefs, "The shop is cash only.")
        speakExamPromptAtFixedSpeed(fakeSpeaker, "Describe your favorite book.", prefs)

        assertEquals(3, calls.size)
        assertEquals(0.8f, calls[0].speed, 0.001f)
        assertEquals(VoiceGender.MALE, calls[0].gender)
        assertEquals(VoiceAge.ELDER, calls[0].age)

        assertEquals(0.8f, calls[1].speed, 0.001f)
        assertEquals(1.0f, calls[2].speed, 0.001f)
    }

    @Test
    fun aiPersonaGeneration_handlesInvalidVoiceEnumsGracefully() = runTest {
        val store = InMemoryTransactionalCoachStore()
        val clock = FakeClock()
        val engine = RoleplayEngine(store, LlmRequestExecutor(store, clock), RoleplayTurnValidator(), clock)
        val fake = FakeLlmProvider().apply {
            scriptedStructuredResults.addLast(
                LlmResult.Ok(
                    """
                        {
                          "title": "Café Barista",
                          "universeOrScene": "Coffee shop",
                          "loreContext": "Friendly local café",
                          "aiPersonality": "Cheerful",
                          "openingLine": "Hi! What can I get for you?",
                          "missions": [{"id":"m1","descriptionZh":"點咖啡"}],
                          "nativeAccentTag": "en-US",
                          "voiceGender": "INVALID_GENDER",
                          "voiceAge": "YOUNG"
                        }
                    """.trimIndent(),
                    "raw",
                    LlmUsage(10, 0, 10),
                    "id1"
                )
            )
        }
        val res = engine.generatePersonaCardWithAi(
            universeOrScene = "Coffee shop",
            userRole = "Customer",
            aiRole = "Young waitress",
            extraHint = "",
            speechStyle = AiSpeechStyle.PURE_MODERN,
            provider = fake,
            modelId = "gemini-2.5-flash",
            apiKey = "k"
        )
        assertTrue(res is LlmResult.Ok)
        val card = (res as LlmResult.Ok).value
        assertEquals(VoiceGender.NEUTRAL, card.voiceGender)
        assertEquals(VoiceAge.YOUNG, card.voiceAge)
    }
}
