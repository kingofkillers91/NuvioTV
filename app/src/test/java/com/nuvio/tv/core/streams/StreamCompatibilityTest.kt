package com.nuvio.tv.core.streams

import org.junit.Assert.*
import org.junit.Test

class StreamCompatibilityTest {
    private fun caps(
        audio: DeviceAudioCapabilities = DeviceAudioCapabilities(aac = true, eac3 = true, dts = true, trueHd = true),
        maxHeight: Int = 1080,
        currentHeight: Int = 1080,
        hdrTypes: Set<String> = emptySet(),
        av1: Boolean = false,
        hevc: Boolean = true,
        avc: Boolean = true
    ) = DeviceCapabilities(
        audio = audio,
        display = DeviceDisplayInfo(maxHeightPixels = maxHeight, currentHeightPixels = currentHeight, hdrTypes = hdrTypes),
        av1Decoder = av1, hevcDecoder = hevc, avcDecoder = avc)

    private fun facts(title: String) = StreamRankingFacts.parse(title)

    @Test fun `1080p AAC x264 on a 1080p SDR panel with AAC decoder is compatible`() {
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.AAC-GRP"), caps()))
    }

    @Test fun `4K DV on a 1080p panel is not compatible even with DV`() {
        val caps = caps(maxHeight = 1080, hdrTypes = setOf(DeviceHdrTypes.DOLBY_VISION, DeviceHdrTypes.HDR10))
        assertFalse(isFullyCompatible(facts("Film.2024.2160p.WEB-DL.DV.HDR10+.HEVC.DDP-GRP"), caps))
    }

    @Test fun `2160p on a 4K panel currently outputting 1080p is compatible`() {
        // Panel capability, not the current override: max mode 2160p, current mode 1080p.
        val caps = caps(maxHeight = 2160, currentHeight = 1080)
        assertTrue(isFullyCompatible(facts("Film.2024.2160p.WEB-DL.HEVC.AAC-GRP"), caps))
    }

    @Test fun `DTS-only stream with no DTS decoder is not compatible`() {
        val caps = caps(audio = DeviceAudioCapabilities(aac = true))
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.DTS-GRP"), caps))
        val withDts = caps.copy(audio = DeviceAudioCapabilities(aac = true, dts = true))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.DTS-GRP"), withDts))
    }

    @Test fun `DTS with only a software decoder still badges when video passes`() {
        val softwareOnly = caps(audio = DeviceAudioCapabilities(softwareDecodableFormats = setOf("DTS")))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.DTS-GRP"), softwareOnly))
    }

    @Test fun `HDR10+ on an HDR10-only panel is not compatible`() {
        val hdr10Only = caps(hdrTypes = setOf(DeviceHdrTypes.HDR10))
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HDR10+.HEVC.AAC-GRP"), hdr10Only))
        val hdr10Plus = caps(hdrTypes = setOf(DeviceHdrTypes.HDR10, DeviceHdrTypes.HDR10_PLUS))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HDR10+.HEVC.AAC-GRP"), hdr10Plus))
    }

    @Test fun `HLG needs an HLG panel, not just any HDR panel`() {
        val hlgOnly = caps(hdrTypes = setOf(DeviceHdrTypes.HLG))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HLG.HEVC.AAC-GRP"), hlgOnly))
        val hdr10Only = caps(hdrTypes = setOf(DeviceHdrTypes.HDR10))
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HLG.HEVC.AAC-GRP"), hdr10Only))
        // And HDR10 needs HDR10, not HLG alone.
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HDR10.HEVC.AAC-GRP"), hlgOnly))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HDR10.HEVC.AAC-GRP"), hdr10Only))
        // A bare HDR label passes on an HLG-only panel, but not on an SDR panel.
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HDR.HEVC.AAC-GRP"), hlgOnly))
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.HDR.HEVC.AAC-GRP"), caps()))
    }

    @Test fun `unknown and blank facts are never compatible`() {
        assertFalse(isFullyCompatible(facts(""), caps()))
        assertFalse(isFullyCompatible(facts("Unlabelled release"), caps()))
        assertFalse(isFullyCompatible(facts("Film.1080p.AAC-GRP"), caps())) // codec unknown
        assertFalse(isFullyCompatible(
            StreamRankingFacts(title = "", resolution = 0, quality = StreamReleaseQuality.UNKNOWN,
                codec = "UNKNOWN", visual = emptySet(), audio = emptySet(), group = ""), caps()))
    }

    @Test fun `Dolby Vision profile 7 never badges`() {
        val dvPanel = caps(hdrTypes = setOf(DeviceHdrTypes.DOLBY_VISION, DeviceHdrTypes.HDR10))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.DV.HEVC.AAC-GRP"), dvPanel))
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.DV7.HEVC.AAC-GRP"), dvPanel))
    }

    @Test fun `AV1 needs an AV1 decoder and Atmos is judged by its carrier`() {
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.AV1.AAC-GRP"), caps(av1 = false)))
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.AV1.AAC-GRP"), caps(av1 = true)))
        // Atmos + DD+ with DD+ decodable passes; Atmos + DD+ without it does not.
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.DDP.Atmos-GRP"), caps()))
        val noCarrier = caps(audio = DeviceAudioCapabilities(aac = true))
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.DDP.Atmos-GRP"), noCarrier))
        // Atmos alone does not disqualify.
        assertTrue(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.Atmos-GRP"), noCarrier))
    }

    @Test fun `missing panel info is not compatible`() {
        assertFalse(isFullyCompatible(facts("Film.2024.1080p.WEB-DL.x264.AAC-GRP"),
            caps(maxHeight = 0, currentHeight = 0)))
    }
}
