package io.github.shaonialife.cardeck.airplay

import io.github.shaonialife.cardeck.audio.*
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import org.junit.Assert.*
import org.junit.Test

class CompatAudioNegotiationTest {
    private val pcm48 = 1L shl 15
    private val aac44 = 1L shl 22
    private val aac48 = 1L shl 23
    private val automatic = CompatAudioProfile()

    @Test fun absentOrUnusableDeclarationsLeaveTheCandidateListEmpty() {
        for (info in listOf(null, emptyMap(), mapOf("audioFormats" to listOf("unexpected")))) {
            assertTrue(client(info).audioCandidates().isEmpty())
        }
    }

    @Test fun automaticOrderUsesDeclaredMediaAacThenPcmMediaCompatibilityAndDefault() {
        val declared = candidates(
            format(100, "default", pcm48),
            format(100, "compatibility", pcm48),
            format(100, "media", pcm48),
            format(102, "media", aac48),
        )
        assertEquals(listOf(AudioCodec.AAC_LC, AudioCodec.PCM, AudioCodec.PCM, AudioCodec.PCM), declared.map { it.codec })
        assertEquals(listOf("media", "media", "compatibility", "default"), declared.map { it.audioType })
    }

    @Test fun mediaProfilesExcludeVoiceAndInputOnlyFormats() {
        val candidates = candidates(
            format(100, "telephony", pcm48), format(100, "alert", pcm48), format(102, "media", 0) + ("audioInputFormats" to aac48),
        )
        assertTrue(candidates.isEmpty())
    }

    @Test fun id9FieldCapabilitiesSupportFallbackButNeverSynthesizePcm() {
        val declared = candidates(format(100, "default", 0x30000000), format(102, "media", aac48), format(103, "media", aac48))
        val pcm = automatic.copy(mode = CompatAudioMode.PCM)
        assertTrue(ordered(pcm.copy(fallback = false), declared).isEmpty())
        val result = ordered(pcm, declared).single()
        assertEquals(AudioCodec.AAC_LC, result.codec)
        assertEquals(102L, result.streamType)
        assertEquals(48_000, result.sampleRate)
        assertTrue(ordered(pcm, declared) { false }.isEmpty())
    }

    @Test fun onlyTheSelectedVehiclePhonePairPrefersTheObservedAacRate() {
        val declared = candidates(format(102, "media", aac44 or aac48), format(100, "media", pcm48))
        val generic = automatic.order(declared, HeadUnitProfile.ID7, PhoneProfile.GT5) { true }
        assertEquals(44_100, generic.first().sampleRate)
        assertEquals(generic, automatic.order(declared, HeadUnitProfile.ID9, PhoneProfile.ONEPLUS) { true })
        assertEquals(48_000, ordered(automatic, declared).first().sampleRate)
        assertEquals(44_100, ordered(automatic, declared) { it != 48_000 }.first().sampleRate)
    }

    @Test fun manualPrefsKeepSameCodecAlternativesAndFallbackOnlyWhenChosen() {
        val declared = candidates(format(102, "media", aac44 or aac48), format(100, "media", pcm48))
        val preferPcm = automatic.copy(mode = CompatAudioMode.PCM)
        assertEquals(listOf(AudioCodec.PCM, AudioCodec.AAC_LC, AudioCodec.AAC_LC), ordered(preferPcm, declared).map { it.codec })
        assertEquals(listOf(AudioCodec.PCM), ordered(preferPcm.copy(fallback = false), declared).map { it.codec })
        val onlyAac = automatic.copy(mode = CompatAudioMode.AAC, fallback = false)
        assertEquals(listOf(44_100, 48_000), ordered(onlyAac, declared).map { it.sampleRate })
        assertEquals(listOf(44_100), ordered(onlyAac, declared) { it == 44_100 }.map { it.sampleRate })
        assertTrue(ordered(onlyAac, declared) { false }.isEmpty())
        assertEquals(listOf(AudioCodec.PCM), ordered(onlyAac.copy(fallback = true), declared) { false }.map { it.codec })
        assertEquals(AudioCodec.AAC_LC, ordered(preferPcm.copy(mode = CompatAudioMode.AUTO), declared).first().codec)
    }

    @Test fun vehiclePhoneProfilesKeepTheirOwnStorageKeysAndAllowManualIdentification() {
        val current = automatic.copy(target = "paired-A", head = HeadUnitProfile.ID9, phone = PhoneProfile.GT5)
        val keys = listOf(current, current.copy(target = "paired-B"), current.copy(phone = PhoneProfile.AUTO), current.copy(head = HeadUnitProfile.AUTO))
        assertEquals(4, keys.map { it.comboKey }.distinct().size)
        assertEquals(HeadUnitProfile.ID9, HeadUnitProfile.AUTO.resolve("BMW IDC23"))
        assertEquals(HeadUnitProfile.OTHER, HeadUnitProfile.AUTO.resolve("unrecognized"))
        assertEquals(HeadUnitProfile.ID8, HeadUnitProfile.ID8.resolve("unrecognized"))
        assertEquals(PhoneProfile.GT5, PhoneProfile.AUTO.resolve("realme", "realme GT5"))
        assertEquals(PhoneProfile.OTHER, PhoneProfile.AUTO.resolve("realme", "another model"))
    }

    private fun ordered(profile: CompatAudioProfile, candidates: List<AudioProfile>, encoder: (Int) -> Boolean = { true }) =
        profile.order(candidates, HeadUnitProfile.ID9, PhoneProfile.GT5, encoder)

    private fun format(type: Long, name: String, output: Long) =
        mapOf("type" to type, "audioType" to name, "audioOutputFormats" to output)

    private fun candidates(vararg declarations: Map<String, Any>) =
        client(mapOf("audioFormats" to declarations.toList())).audioCandidates()

    private fun client(info: Map<String, Any>?): AirPlayClient =
        AirPlayClient(
            Iap2SenderSession.CarPlayEndpoint(
                ssid = "fixture", passphrase = "fixture", channel = 0, securityType = 2, airPlayPort = 7000,
                deviceIdentifier = null, publicKey = null, sourceVersion = null, ipAddresses = listOf("192.0.2.1"),
            ),
            log = {},
        ).also {
            AirPlayClient::class.java.getDeclaredField("negotiatedInfo").apply { isAccessible = true }.set(it, info)
        }
}
