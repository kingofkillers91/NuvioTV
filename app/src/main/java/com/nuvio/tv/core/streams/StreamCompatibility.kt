package com.nuvio.tv.core.streams

import java.util.Locale

/** HDR types as [DeviceDisplayInfo.hdrTypes] strings, mirroring Display.HdrCapabilities constants. */
object DeviceHdrTypes {
    const val DOLBY_VISION = "DOLBY_VISION"
    const val HDR10 = "HDR10"
    const val HDR10_PLUS = "HDR10_PLUS"
    const val HLG = "HLG"
}

/**
 * Plain display facts. [maxHeightPixels] is the largest supported mode's height — panel
 * capability, not the current output mode, which may sit at a lower override (e.g. a 4K
 * panel running a 1080p UI still plays 4K streams, downscaled).
 */
data class DeviceDisplayInfo(
    val maxHeightPixels: Int = 0,
    val currentHeightPixels: Int = 0,
    val hdrTypes: Set<String> = emptySet()
)

/** Everything [isFullyCompatible] needs from the device, as plain data for JVM tests. */
data class DeviceCapabilities(
    val audio: DeviceAudioCapabilities = DeviceAudioCapabilities(),
    val display: DeviceDisplayInfo = DeviceDisplayInfo(),
    val av1Decoder: Boolean = false,
    val hevcDecoder: Boolean = false,
    val avcDecoder: Boolean = false
)

/** Internal name of the built-in compatibility badge; shown localized as "Plays here". */
const val PLAYS_HERE_LABEL = "PLAYS HERE"

/** The green affirmative badge for a stream [isFullyCompatible] proved playable on this device. */
fun playsHereBadge() = com.nuvio.tv.domain.model.StreamBadge(
    name = PLAYS_HERE_LABEL, tagColor = "#198754", textColor = "#FFFFFF",
    tagStyle = com.nuvio.tv.domain.model.StreamBadge.STYLE_LABEL
)

/**
 * Conservative "provably playable here" predicate for the green compatibility label.
 * Every check must positively pass: any missing or unparseable input (no panel height,
 * unknown codec, unknown audio tag) means no badge. False negatives are fine.
 * The container is not judged: a URL extension often cannot be known at row time.
 */
fun isFullyCompatible(facts: StreamRankingFacts, caps: DeviceCapabilities): Boolean {
    // Resolution: judge against the panel's largest supported mode, not the current
    // mode/override. A 4K stream downscales fine on a panel currently outputting 1080p.
    val panelHeight = if (caps.display.maxHeightPixels > 0) caps.display.maxHeightPixels
        else caps.display.currentHeightPixels
    if (facts.resolution <= 0 || panelHeight <= 0 || facts.resolution > panelHeight) return false

    // Audio: every named format must be decodable (passthrough, platform codec, or the
    // bundled mpv/ffmpeg software decoder — on a Fire TV feeding a DTS-less soundbar,
    // DTS/TrueHD still sound via software, so audio rarely disqualifies). Atmos rides
    // on its DD+/TrueHD carrier, so Atmos alone never disqualifies; unknown tags do.
    // In practice the video checks below are what decide the badge.
    val audioOk = facts.audio.all { token ->
        token.equals("ATMOS", ignoreCase = true) ||
            (DeviceAudioFormats.normalize(token) != null && caps.audio.isPlayable(token))
    }
    if (!audioOk) return false

    // Dynamic range. Dolby Vision profile 7 (dual layer) never gets the badge.
    if (facts.visual.isEmpty()) return false
    val titleUpper = facts.title.uppercase(Locale.ROOT)
    if ("DV7" in facts.visual || "DV7" in titleUpper) return false
    val hdr = caps.display.hdrTypes
    val namesDv = facts.visual.any { it in setOf("DV", "HDR_DV", "DV_ONLY") }
    if (namesDv && DeviceHdrTypes.DOLBY_VISION !in hdr) return false
    if ("HDR10_PLUS" in facts.visual && DeviceHdrTypes.HDR10_PLUS !in hdr) return false
    // HLG and HDR10 are distinct formats: HLG was folded into generic "HDR" by the
    // parser, so an HLG-only panel was refused the badge while an HDR10-only panel
    // wrongly got it. Each named format needs its own panel support.
    if ("HLG" in facts.visual && DeviceHdrTypes.HLG !in hdr) return false
    if ("HDR10" in facts.visual && hdr.none { it == DeviceHdrTypes.HDR10 || it == DeviceHdrTypes.HDR10_PLUS }) return false
    if ("HDR" in facts.visual && !namesDv && "HDR10_PLUS" !in facts.visual &&
        "HLG" !in facts.visual && "HDR10" !in facts.visual &&
        hdr.none { it == DeviceHdrTypes.HDR10 || it == DeviceHdrTypes.HDR10_PLUS || it == DeviceHdrTypes.HLG }) return false

    // Video codec: a stated codec needs a decoder; unknown codec never badges.
    return when (facts.codec.uppercase(Locale.ROOT)) {
        "AV1" -> caps.av1Decoder
        "HEVC" -> caps.hevcDecoder
        "AVC" -> caps.avcDecoder
        else -> false
    }
}
