package com.englishcoach.app

import com.englishcoach.app.core.audio.VoiceCatalog
import com.englishcoach.app.core.model.ExamType
import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender
import com.englishcoach.app.feature.exam.ExamConfigLoader
import com.englishcoach.app.ui.exam.computeExamSelectionState
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Plan0007LayoutAndDropdownTest {

    private fun loadConfigText(fileName: String): String {
        val dir = File("src/main/assets/exam_configs").takeIf { it.exists() }
            ?: File("app/src/main/assets/exam_configs")
        return File(dir, fileName).readText()
    }

    @Test
    fun examSelectionState_initialAndSwitchedTypesAlwaysSelectInConfigTargetLevels() {
        val files = mapOf(
            ExamType.TOEFL_2026 to "toefl_2026_v1.json",
            ExamType.IELTS to "ielts_v1.json",
            ExamType.TOEIC to "toeic_v1.json"
        )
        val toeflCfg = ExamConfigLoader.decodeFromJson(loadConfigText("toefl_2026_v1.json"))
        val (toeflLevels, initialLevel) = computeExamSelectionState(toeflCfg)
        assertTrue("Band 6.0 must exist in TOEFL targetLevels", "Band 6.0" in toeflLevels)
        assertEquals("Band 4.5", initialLevel)
        assertTrue(initialLevel in toeflCfg.targetLevels)

        files.forEach { (type, file) ->
            val cfg = ExamConfigLoader.decodeFromJson(loadConfigText(file))
            assertEquals(type, cfg.examType)
            val (levels, chosen) = computeExamSelectionState(cfg)
            assertEquals(cfg.targetLevels, levels)
            assertTrue("Chosen '$chosen' must be in $type targetLevels", chosen in cfg.targetLevels)
        }
    }

    @Test
    fun fishAudioNeutral_fallsBackToFishOfficialLauraInsteadOfCommunitySlax() {
        val neutralId = VoiceCatalog.resolveCloudVoiceId(
            provider = TtsProvider.FISH_AUDIO,
            explicitVoiceId = "",
            gender = VoiceGender.NEUTRAL,
            age = VoiceAge.ADULT
        )
        assertNotEquals("c5f56a6cc2ec4fa8920cb4c5889a3fb7", neutralId)
        assertEquals("e3cd384158934cc9a01029cd7d278634", neutralId)
    }
}
