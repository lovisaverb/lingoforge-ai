package com.englishcoach.app.core.audio

import com.englishcoach.app.core.model.TtsProvider
import com.englishcoach.app.core.model.VoiceAge
import com.englishcoach.app.core.model.VoiceGender

data class CloudVoiceEntry(
    val voiceId: String,
    val displayName: String,
    val sourceUrl: String
)

object VoiceCatalog {

    val elevenLabsVoices: Map<Pair<VoiceGender, VoiceAge>, CloudVoiceEntry> = mapOf(
        (VoiceGender.MALE to VoiceAge.YOUNG) to CloudVoiceEntry(
            voiceId = "TX3LPaxmHKxFdv7VOQHJ",
            displayName = "Liam",
            sourceUrl = "https://elevenlabs.io/docs/models"
        ),
        (VoiceGender.MALE to VoiceAge.ADULT) to CloudVoiceEntry(
            voiceId = "JBFqnCBsd6RMkjVDRZzb",
            displayName = "George",
            sourceUrl = "https://elevenlabs.io/docs/models"
        ),
        (VoiceGender.MALE to VoiceAge.ELDER) to CloudVoiceEntry(
            voiceId = "pqHfZKP75CvOlQylNhV4",
            displayName = "Bill",
            sourceUrl = "https://elevenlabs.io/docs/models"
        ),
        (VoiceGender.FEMALE to VoiceAge.YOUNG) to CloudVoiceEntry(
            voiceId = "cgSgspJ2msm6clMCkdW9",
            displayName = "Jessica",
            sourceUrl = "https://elevenlabs.io/docs/models"
        ),
        (VoiceGender.FEMALE to VoiceAge.ADULT) to CloudVoiceEntry(
            voiceId = "XrExE9yKIg1WjnnlVkGX",
            displayName = "Matilda",
            sourceUrl = "https://elevenlabs.io/docs/models"
        ),
        (VoiceGender.NEUTRAL to VoiceAge.ADULT) to CloudVoiceEntry(
            voiceId = "SAz9YHcvj6GT2YYXdXww",
            displayName = "River",
            sourceUrl = "https://elevenlabs.io/docs/models"
        )
    )

    val fishAudioVoices: Map<Pair<VoiceGender, VoiceAge>, CloudVoiceEntry> = mapOf(
        (VoiceGender.MALE to VoiceAge.CHILD) to CloudVoiceEntry(
            voiceId = "a3d56467a193409984ce245f8f371c9a",
            displayName = "Noah",
            sourceUrl = "https://fish.audio/m/a3d56467a193409984ce245f8f371c9a"
        ),
        (VoiceGender.MALE to VoiceAge.YOUNG) to CloudVoiceEntry(
            voiceId = "f983ef416c87413f986e1a5a000c385e",
            displayName = "Miles",
            sourceUrl = "https://fish.audio/m/f983ef416c87413f986e1a5a000c385e"
        ),
        (VoiceGender.MALE to VoiceAge.ADULT) to CloudVoiceEntry(
            voiceId = "274434b3256f4e4cb35f8fc9fd54c1b8",
            displayName = "Caleb",
            sourceUrl = "https://fish.audio/m/274434b3256f4e4cb35f8fc9fd54c1b8"
        ),
        (VoiceGender.MALE to VoiceAge.ELDER) to CloudVoiceEntry(
            voiceId = "43ef9f00cf0242c1acc011fdc80a902e",
            displayName = "Stanley",
            sourceUrl = "https://fish.audio/m/43ef9f00cf0242c1acc011fdc80a902e"
        ),
        (VoiceGender.FEMALE to VoiceAge.CHILD) to CloudVoiceEntry(
            voiceId = "029f407da0914eab9469a0edbc23efa8",
            displayName = "Aubrey",
            sourceUrl = "https://fish.audio/m/029f407da0914eab9469a0edbc23efa8"
        ),
        (VoiceGender.FEMALE to VoiceAge.YOUNG) to CloudVoiceEntry(
            voiceId = "933563129e564b19a115bedd57b7406a",
            displayName = "Sarah",
            sourceUrl = "https://fish.audio/m/933563129e564b19a115bedd57b7406a"
        ),
        (VoiceGender.FEMALE to VoiceAge.ADULT) to CloudVoiceEntry(
            voiceId = "e3cd384158934cc9a01029cd7d278634",
            displayName = "Laura",
            sourceUrl = "https://fish.audio/m/e3cd384158934cc9a01029cd7d278634"
        )
    )

    private val nativeGenderTokens: Map<Pair<String, VoiceGender>, List<String>> = mapOf(
        ("en-US" to VoiceGender.MALE) to listOf("iol", "iom", "tpd"),
        ("en-US" to VoiceGender.FEMALE) to listOf("iob", "iog", "sfg", "tpc", "tpf"),
        ("en-GB" to VoiceGender.MALE) to listOf("gbb", "gbd", "rjs"),
        ("en-GB" to VoiceGender.FEMALE) to listOf("gba", "gbc", "gbg"),
        ("en-AU" to VoiceGender.MALE) to listOf("aub", "aud"),
        ("en-AU" to VoiceGender.FEMALE) to listOf("aua", "auc")
    )

    fun resolveCloudEntry(
        provider: TtsProvider,
        gender: VoiceGender,
        age: VoiceAge
    ): CloudVoiceEntry? {
        val table = when (provider) {
            TtsProvider.ELEVENLABS -> elevenLabsVoices
            TtsProvider.FISH_AUDIO -> fishAudioVoices
            TtsProvider.ANDROID_NATIVE -> return null
        }
        return table[gender to age]
            ?: table[gender to VoiceAge.ADULT]
            ?: table[VoiceGender.NEUTRAL to VoiceAge.ADULT]
            ?: table[VoiceGender.FEMALE to VoiceAge.ADULT]
    }

    fun resolveCloudVoiceId(
        provider: TtsProvider,
        explicitVoiceId: String,
        gender: VoiceGender,
        age: VoiceAge
    ): String {
        val trimmed = explicitVoiceId.trim()
        if (trimmed.isNotBlank()) return trimmed
        return resolveCloudEntry(provider, gender, age)?.voiceId.orEmpty()
    }

    fun selectAndroidNativeVoiceName(
        voices: List<InstalledVoiceOption>,
        accentTag: String,
        gender: VoiceGender
    ): String? {
        if (gender == VoiceGender.NEUTRAL) return null
        val normalizedAccent = when (accentTag.replace('_', '-').lowercase()) {
            "en-gb" -> "en-GB"
            "en-au" -> "en-AU"
            else -> "en-US"
        }
        val tokens = nativeGenderTokens[normalizedAccent to gender].orEmpty()
        if (tokens.isEmpty()) return null

        val localeMatches = voices.filter { v ->
            v.localeTag.replace('_', '-').equals(normalizedAccent, ignoreCase = true)
        }
        val genderMatches = localeMatches.filter { voice ->
            val lowerName = voice.name.lowercase()
            tokens.any { token ->
                Regex("(^|[-_.])$token($|[-_.])").containsMatchIn(lowerName)
            }
        }
        if (genderMatches.isEmpty()) return null
        return genderMatches.sortedWith(
            compareBy<InstalledVoiceOption> { it.requiresNetwork }
                .thenBy { v ->
                    val lower = v.name.lowercase()
                    tokens.indexOfFirst { tok -> Regex("(^|[-_.])$tok($|[-_.])").containsMatchIn(lower) }
                        .let { if (it < 0) Int.MAX_VALUE else it }
                }
        ).first().name
    }
}
