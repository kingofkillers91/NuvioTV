package com.nuvio.tv.core.streams

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DeviceAudioCapabilitiesTest {
    private fun candidate(title: String) = StreamRankingCandidate(title, StreamRankingFacts.parse(title), title)

    @Test fun `stream naming only undecodable DTS is demoted`() {
        assertTrue(shouldDemoteUnplayableAudio(setOf("DTS"), setOf("DTS")))
        assertTrue(shouldDemoteUnplayableAudio(StreamRankingFacts.parse("Film.1080p.WEB-DL.DTS-GRP").audio, setOf("DTS")))
    }

    @Test fun `Atmos with decodable DD+ is kept`() {
        val audio = StreamRankingFacts.parse("Film.2160p.WEB-DL.DDP.Atmos-GRP").audio
        assertTrue(audio.containsAll(listOf("ATMOS", "DDP")))
        assertFalse(shouldDemoteUnplayableAudio(audio, setOf("DTS", "DTS_HD", "TRUEHD")))
        assertFalse(shouldDemoteUnplayableAudio(setOf("ATMOS", "DDP"), setOf("DTS")))
    }

    @Test fun `Atmos alone is kept even when everything is undecodable`() {
        assertFalse(shouldDemoteUnplayableAudio(setOf("ATMOS"), DeviceAudioFormats.KNOWN_NON_ATMOS))
        assertFalse(shouldDemoteUnplayableAudio(
            StreamRankingFacts.parse("Film.2160p.WEB-DL.Atmos-GRP").audio, DeviceAudioFormats.KNOWN_NON_ATMOS))
    }

    @Test fun `empty and unknown formats are kept`() {
        assertFalse(shouldDemoteUnplayableAudio(emptySet(), DeviceAudioFormats.KNOWN_NON_ATMOS))
        assertFalse(shouldDemoteUnplayableAudio(setOf("AAC"), DeviceAudioFormats.KNOWN_NON_ATMOS))
        assertFalse(shouldDemoteUnplayableAudio(setOf("SOMETHING_ELSE"), setOf("SOMETHING_ELSE")))
        assertFalse(shouldDemoteUnplayableAudio(StreamRankingFacts.parse("Film.1080p.WEB-DL-GRP").audio, setOf("DTS")))
    }

    @Test fun `all named formats must be undecodable to demote`() {
        assertTrue(shouldDemoteUnplayableAudio(setOf("DTS", "TRUEHD"), setOf("DTS", "TRUEHD")))
        assertFalse(shouldDemoteUnplayableAudio(setOf("DTS", "TRUEHD"), setOf("DTS")))
        // Aliases normalize on both sides.
        assertTrue(shouldDemoteUnplayableAudio(setOf("DDP"), setOf("E-AC3")))
        assertTrue(shouldDemoteUnplayableAudio(setOf("dts-hd"), setOf("DTS_HD")))
    }

    @Test fun `DTS with no hardware decoder but a software decoder is not silent`() {
        val caps = DeviceAudioCapabilities(softwareDecodableFormats = setOf("DTS"))
        assertFalse(caps.dts)
        assertTrue(caps.isPlayable("DTS"))
        assertFalse(shouldDemoteUnplayableAudio(setOf("DTS"), caps.undecodableFormats()))
    }

    @Test fun `TrueHD with no passthrough and no software decoder is silent`() {
        val caps = DeviceAudioCapabilities()
        assertFalse(caps.isPlayable("TRUEHD"))
        assertTrue(shouldDemoteUnplayableAudio(setOf("TRUEHD"), caps.undecodableFormats()))
    }

    @Test fun `capabilities report undecodable formats and never block Atmos`() {
        val caps = DeviceAudioCapabilities(eac3 = true, dts = true)
        assertEquals(setOf("AC3", "DTS_HD", "DTS_UHD", "TRUEHD"), caps.undecodableFormats())
        assertTrue(caps.isPlayable("ATMOS"))
        assertTrue(caps.isPlayable("EAC3"))
        assertFalse(caps.isPlayable("TRUEHD"))
        assertTrue(caps.isPlayable("UNKNOWN_TAG"))
    }

    @Test fun `parser names plain DTS AC3 and DTS-UHD without losing specific tags`() {
        assertEquals(setOf("DTS"), StreamRankingFacts.parse("Film.1080p.WEB-DL.DTS-GRP").audio)
        assertTrue("AC3" in StreamRankingFacts.parse("Film.1080p.WEB-DL.AC3-GRP").audio)
        assertEquals(setOf("DTS_HD"), StreamRankingFacts.parse("Film.2160p.BluRay.DTS-HD.MA-GRP").audio)
        assertTrue("DTS_UHD" in StreamRankingFacts.parse("Film.2160p.BluRay.DTS-UHD-GRP").audio)
    }

    @Test fun `engine demotes only with the undecodable set and only when the toggle produced the rule`() {
        val dts = candidate("Film.1080p.WEB-DL.DTS-GRP")
        val aac = candidate("Film.1080p.WEB-DL.AAC-GRP")
        val settings = StreamRankingSettings(StreamRankingPreset.BALANCED)
        assertTrue(settings.preferPlayableAudio)
        val profile = settings.profile()!!.copy(topPerBucket = 0,
            sort = listOf(StreamRankingSort(StreamRankingKey.SCORE)))
        assertTrue(profile.rules.any { it.name == "Prefer playable audio" && it.unplayableAudio })

        val withoutCaps = StreamRankingEngine(profile).rank(listOf(dts, aac))
        assertFalse(withoutCaps.single { it.candidate == dts }.matches.contains("Prefer playable audio"))

        val withCaps = StreamRankingEngine(profile).rank(listOf(dts, aac), undecodableAudioFormats = setOf("DTS"))
        assertEquals(aac, withCaps.first().candidate)
        assertTrue(withCaps.single { it.candidate == dts }.matches.contains("Prefer playable audio"))
        assertEquals(-1000, withCaps.single { it.candidate == dts }.score)

        val toggledOff = settings.copy(preferPlayableAudio = false).profile()!!
        assertFalse(toggledOff.rules.any { it.unplayableAudio })
    }

    @Test fun `settings toggle defaults on and survives JSON roundtrip`() {
        val settings = StreamRankingSettings(StreamRankingPreset.BALANCED, preferPlayableAudio = false)
        assertEquals(settings, Json.decodeFromString<StreamRankingSettings>(Json.encodeToString(settings)))
        assertTrue(StreamRankingSettings().preferPlayableAudio)
        // Profiles saved before this field existed still decode, with the toggle on.
        val legacy = Json.decodeFromString<StreamRankingSettings>("""{"preset":"BALANCED"}""")
        assertTrue(legacy.preferPlayableAudio)
    }

    @Test fun `channel-suffixed audio is parsed, not missed`() {
        assertEquals(setOf("DDP"), StreamRankingFacts.parse("Film.1080p.WEB-DL.DDP5.1.x265-GRP").audio)
        assertEquals(setOf("DTS"), StreamRankingFacts.parse("Film.1080p.WEB-DL.DTS5.1.x264-GRP").audio)
        assertEquals(setOf("TRUEHD"), StreamRankingFacts.parse("Film.2160p.BluRay.TrueHD7.1-GRP").audio)
        assertEquals(setOf("AC3"), StreamRankingFacts.parse("Film.1080p.WEB-DL.AC35.1.x264-GRP").audio)
        assertEquals(setOf("AAC"), StreamRankingFacts.parse("Film.1080p.WEB-DL.AAC2.0.x264-GRP").audio)
        assertTrue("ATMOS" in StreamRankingFacts.parse("Film.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR10.H.265-NTb").audio)
        // A channel count is not a year: DDP5.1 still parses, and a bare year does not fake audio.
        assertEquals(setOf("DDP"), StreamRankingFacts.parse("Film.2024.1080p.WEB-DL.DDP5.1-GRP").audio)
    }

    @Test fun `channel-suffixed DDP is demoted when E-AC3 is undecodable`() {
        val audio = StreamRankingFacts.parse("Film.1080p.WEB-DL.DDP5.1.x265-GRP").audio
        assertTrue(shouldDemoteUnplayableAudio(audio, setOf("EAC3")))
        assertFalse(shouldDemoteUnplayableAudio(audio, setOf("DTS")))
    }

    @Test fun `DDP and a standalone AC3 track are both recorded`() {
        assertEquals(setOf("DDP", "ATMOS", "AC3"),
            StreamRankingFacts.parse("Film.1080p.WEB-DL.DDP.Atmos.AC3-GRP").audio)
        // E-AC3 alone is DDP, not a second AC3 track.
        assertEquals(setOf("DDP"), StreamRankingFacts.parse("Film.1080p.WEB-DL.E-AC3-GRP").audio)
        assertEquals(setOf("DDP"), StreamRankingFacts.parse("Film.1080p.WEB-DL.Dolby.Digital.Plus-GRP").audio)
        // Plain Dolby Digital is AC3.
        assertEquals(setOf("AC3"), StreamRankingFacts.parse("Film.1080p.WEB-DL.Dolby.Digital-GRP").audio)
    }

    @Test fun `normalize handles the common release spellings`() {
        assertEquals("EAC3", DeviceAudioFormats.normalize("DD+"))
        assertEquals("EAC3", DeviceAudioFormats.normalize("DDPLUS"))
        assertEquals("EAC3", DeviceAudioFormats.normalize("EAC-3"))
        assertEquals("EAC3", DeviceAudioFormats.normalize("E-AC-3"))
        assertEquals("AC3", DeviceAudioFormats.normalize("AC-3"))
        assertEquals("DTS_HD", DeviceAudioFormats.normalize("DTS:X"))
        assertEquals("DTS_HD", DeviceAudioFormats.normalize("DTS-HD.MA"))
        assertFalse(DeviceAudioCapabilities().isPlayable("DD+"))
        assertTrue(shouldDemoteUnplayableAudio(setOf("DD+"), setOf("EAC3")))
    }

    @Test fun `HLG and HDR10 get their own visual tokens`() {
        val hlg = StreamRankingFacts.parse("Film.2160p.BluRay.HLG.HEVC.AAC-GRP").visual
        assertTrue("HLG" in hlg)
        assertFalse("HDR10" in hlg)
        val hdr10 = StreamRankingFacts.parse("Film.2160p.BluRay.HDR10.HEVC.AAC-GRP").visual
        assertTrue("HDR10" in hdr10)
        assertFalse("HLG" in hdr10)
    }

    @Test fun `unplayable-audio rules with conditions are rejected, not silently ignored`() {
        val rule = StreamRankingRule("Prefer playable audio", unplayableAudio = true,
            conditions = listOf(StreamRankingCondition(StreamRankingField.RESOLUTION,
                StreamRankingOperator.AT_LEAST, "2160")))
        assertThrows(IllegalArgumentException::class.java) { rule.validate() }
        assertThrows(IllegalArgumentException::class.java) {
            StreamRankingProfile(rules = listOf(rule)).validate()
        }
    }

    @Test fun `ranking preview demotes with the undecodable set`() {
        val request = com.nuvio.tv.core.server.RankingPreviewRequest(
            StreamRankingSettings(StreamRankingPreset.BALANCED),
            listOf(com.nuvio.tv.core.server.RankingPreviewSample("Film.2160p.BluRay.DTS-GRP")))
        val original = com.nuvio.tv.core.server.UsenetRankingPhone.original(
            com.nuvio.tv.core.usenet.UsenetSort.QUALITY)
        val withoutCaps = com.nuvio.tv.core.server.UsenetRankingPhone.preview(request, original)
        assertFalse(withoutCaps.results.single().matches.contains("Prefer playable audio"))
        val withCaps = com.nuvio.tv.core.server.UsenetRankingPhone.preview(
            request, original, undecodableAudioFormats = setOf("DTS"))
        assertEquals(-1000, withCaps.results.single().score)
        assertTrue(withCaps.results.single().matches.contains("Prefer playable audio"))
    }
}
