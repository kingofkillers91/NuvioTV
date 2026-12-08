package com.nuvio.tv.core.streams

import com.google.re2j.Pattern
import java.util.Locale
import java.util.regex.Pattern as NativePattern
import kotlinx.serialization.Serializable

/** A versioned native profile. It contains data, never executable scripts or remote dependencies. */
@Serializable
data class StreamRankingProfile(
    val version: Int = 1,
    val name: String = "My profile",
    val tiers: List<StreamRankingTier> = emptyList(),
    val sort: List<StreamRankingSort> = listOf(
        StreamRankingSort(StreamRankingKey.SIZE_PREFERENCE),
        StreamRankingSort(StreamRankingKey.TIER),
        StreamRankingSort(StreamRankingKey.SCORE),
        StreamRankingSort(StreamRankingKey.LANGUAGE),
        StreamRankingSort(StreamRankingKey.SIZE, descending = false)
    ),
    val preferredLanguages: List<String> = emptyList(),
    val preferredMovieSizeGb: Double = 0.0,
    val preferredEpisodeSizeGb: Double = 0.0,
    /** Soft diversity limit: extra releases follow the first N from each resolution/quality bucket. */
    val topPerBucket: Int = 3,
    val rules: List<StreamRankingRule> = emptyList()
) {
    /** The first tier [facts] belong to, by position; -1 when none. */
    fun tierOf(facts: StreamRankingFacts): Int = tiers.indexOfFirst {
        (it.resolutions.isEmpty() || facts.resolution in it.resolutions) &&
            (it.qualities.isEmpty() || facts.quality in it.qualities)
    }

    fun validate() {
        require(version == 1) { "Unsupported profile version" }
        require(name.isNotBlank() && name.length <= 80) { "Profile name must contain 1–80 characters" }
        require(tiers.size <= 24) { "Use at most 24 quality tiers" }
        tiers.forEach {
            require(it.name.isNotBlank() && it.name.length <= 80) { "Each tier needs a short name" }
            require(it.resolutions.size <= 10 && it.resolutions.all { r -> r in listOf(0, 360, 480, 576, 720, 1080, 1440, 2160) }) {
                "Invalid tier resolution"
            }
            require(it.qualities.distinct().size == it.qualities.size) { "A quality appears twice in a tier" }
        }
        require(sort.isNotEmpty() && sort.size <= StreamRankingKey.entries.size && sort.map { it.key }.distinct().size == sort.size) {
            "Choose distinct sorting priorities"
        }
        require(preferredLanguages.size <= 24 && preferredLanguages.all { it.matches(Regex("[a-z]{2,8}")) }) {
            "Languages must use lowercase codes such as en, ja or multi"
        }
        require(preferredMovieSizeGb.isFinite() && preferredMovieSizeGb in 0.0..1000.0 &&
            preferredEpisodeSizeGb.isFinite() && preferredEpisodeSizeGb in 0.0..1000.0) { "Preferred sizes must be between 0 and 1000 GB" }
        require(topPerBucket in 0..20) { "Results per category must be between 0 and 20; 0 disables the limit" }
        require(rules.size <= 80) { "Use at most 80 rules" }
        rules.forEachIndexed { index, rule ->
            try { rule.validate() } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Rule ${index + 1} (${rule.name.take(80)}): ${e.message}", e)
            }
        }
    }
}

@Serializable data class StreamRankingTier(
    val name: String,
    val resolutions: List<Int> = emptyList(),
    val qualities: List<StreamReleaseQuality> = emptyList()
)
@Serializable data class StreamRankingSort(val key: StreamRankingKey, val descending: Boolean = true)
@Serializable enum class StreamRankingKey { TIER, SCORE, LANGUAGE, RESOLUTION, QUALITY, SIZE, AGE, INDEXER, SIZE_PREFERENCE }
@Serializable enum class StreamReleaseQuality { REMUX, BLURAY, WEB_DL, WEBRIP, HDTV, DVD, CAM, UNKNOWN }
@Serializable enum class StreamRankingField { TITLE, GROUP, QUALITY, RESOLUTION, CODEC, VISUAL, AUDIO, LANGUAGE, INDEXER, SIZE_GB, AGE_DAYS, MEDIA_TYPE }
@Serializable enum class StreamRankingOperator { IS, IS_NOT, CONTAINS, MATCHES, AT_LEAST, AT_MOST }
@Serializable enum class StreamRankingAction { BOOST, EXCLUDE, REQUIRE }

@Serializable data class StreamRankingCondition(
    val field: StreamRankingField = StreamRankingField.TITLE,
    val operator: StreamRankingOperator = StreamRankingOperator.CONTAINS,
    val value: String = ""
) {
    fun validate() {
        require(value.isNotBlank() && value.length <= 512) { "Conditions need a value of at most 512 characters" }
        val numeric = field in setOf(StreamRankingField.SIZE_GB, StreamRankingField.AGE_DAYS, StreamRankingField.RESOLUTION)
        require(if (numeric) operator in setOf(StreamRankingOperator.IS, StreamRankingOperator.IS_NOT,
            StreamRankingOperator.AT_LEAST, StreamRankingOperator.AT_MOST)
        else operator !in setOf(StreamRankingOperator.AT_LEAST, StreamRankingOperator.AT_MOST)) { "Operator is not supported for this field" }
        if (numeric) require(value.toDoubleOrNull()?.let { it.isFinite() && it >= 0 } == true) { "Enter a positive number or zero" }
        if (operator == StreamRankingOperator.MATCHES) {
            require(value.length <= 256) { "Regex patterns may contain at most 256 characters" }
            require(runCatching { Pattern.compile(value, Pattern.CASE_INSENSITIVE) }.isSuccess) {
                "Invalid regex. Use regular expressions without lookaround or backreferences"
            }
        }
    }
}

@Serializable data class StreamRankingRule(
    val name: String = "New rule",
    val enabled: Boolean = true,
    val action: StreamRankingAction = StreamRankingAction.BOOST,
    val score: Int = 100,
    val matchAny: Boolean = false,
    val conditions: List<StreamRankingCondition> = emptyList(),
    /** Filters are only applied if this many candidates would remain; 0 means a strict filter. */
    val minimumRemaining: Int = 0,
    /**
     * Matches by device audio capability instead of [conditions]: a candidate matches when every
     * non-Atmos audio format it names is undecodable on this device. Needs no conditions.
     */
    val unplayableAudio: Boolean = false
) {
    fun validate() {
        require(name.isNotBlank() && name.length <= 80) { "Each rule needs a name of at most 80 characters" }
        require(score in -10000..10000) { "Rule scores must be between -10000 and 10000" }
        // An unplayable-audio rule matches by device capability instead of conditions
        // (see Rule.matches); conditions on one were silently ignored, so they are
        // rejected here rather than accepted and dropped.
        require(if (unplayableAudio) conditions.isEmpty() else conditions.size in 1..8) {
            if (unplayableAudio) "Unplayable-audio rules match by device capability and need no conditions"
            else "Each rule needs 1–8 conditions"
        }
        require(minimumRemaining in 0..200) { "Minimum remaining results must be between 0 and 200" }
        conditions.forEach { it.validate() }
    }
}

/** Facts are independent of preferences and parsed once for each incoming release. */
data class StreamRankingFacts(
    val title: String,
    val resolution: Int,
    val quality: StreamReleaseQuality,
    val codec: String,
    val visual: Set<String>,
    val audio: Set<String>,
    val knownLanguages: Set<String>? = null,
    val group: String,
    val sizeBytes: Long? = null,
    val publishedAt: Long? = null,
    val indexer: String = "",
    val mediaType: String = "movie"
) {
    val languages: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        knownLanguages ?: StreamReleaseParser.languages(title)
    }
    companion object {
        fun parse(title: String): StreamRankingFacts = StreamReleaseParser.parse(title)
        /** The languages [text] names, as codes such as en, ja or multi. */
        fun languagesOf(text: String): Set<String> = StreamReleaseParser.languages(text)
    }
}

/**
 * Its own fixed patterns run on java.util.regex, native on Android and about twice as fast as RE2J
 * for them; they stay linear in the bounded title, since none nests or leaves open a quantifier.
 * Patterns that users write in profiles stay on RE2J. `\z` ends the text as `$` does in RE2J
 * (java.util.regex's `$` also matches before a final line break).
 */
private object StreamReleaseParser {
    private fun pattern(value: String) = NativePattern.compile(value, NativePattern.CASE_INSENSITIVE)
    private fun token(value: String) = pattern("(?:^|[^a-z0-9])(?:$value)(?:\\z|[^a-z0-9])")
    /**
     * Like [token], but a channel count may follow the codec without a separator, as in
     * DDP5.1, DTS5.1, TrueHD7.1 or AAC2.0 — the commonest WEB-DL spelling. Without this
     * the trailing digit looks like part of the next word and the codec is missed entirely.
     * The suffix is a single channel count ([1-9], optionally ".0"/".1"/".2"); a longer
     * number (a year, "2024") does not match, so the codec still needs its boundary.
     */
    private fun audioToken(value: String) =
        pattern("(?:^|[^a-z0-9])(?:$value)(?:[ ._-]?[1-9](?:\\.[0-9])?)?(?:\\z|[^a-z0-9])")
    private val resolution = pattern("(?:^|[^0-9])(2160|1440|1080|720|576|480|360)p?(?:\\z|[^0-9])")
    private val uhd = token("4k|uhd")
    private val remux = token("remux")
    private val bluray = token("blu[ ._-]?ray|b[dr]rip|bdremux|b[dr]mv")
    private val webDl = token("web[ ._-]?dl|webdl")
    private val web = token("web")
    private val webRip = token("web[ ._-]?rip")
    private val hdtv = token("hdtv")
    private val dvd = token("dvd|dvdrip|dvdremux")
    private val cam = token("cam|hdcam|telesync|telecine|hdts|ts|tc|scr|dvdscr")
    private val hevc = token("hevc|[xh][ ._-]?265|h265")
    private val avc = token("avc|[xh][ ._-]?264|h264")
    private val av1 = token("av1")
    private val dv = token("dv|dovi|dolby[ ._-]?vision")
    private val dv7 = token("dv7|dv[ ._-]?profile[ ._-]?7")
    private val hdr = token("hdr|hdr10|hdr10plus|hdr10\\+|hlg")
    private val hdr10 = token("hdr10|hdr10plus|hdr10\\+")
    private val hlg = token("hlg")
    private val hdrPlus = token("hdr10plus|hdr10\\+")
    private val sdr = token("sdr")
    private val atmos = audioToken("atmos")
    private val trueHd = audioToken("true[ ._-]?hd")
    private val dtsHd = audioToken("dts[ ._-]?(?:hd|x)")
    private val dtsUhd = audioToken("dts[ ._-]?uhd")
    private val dts = audioToken("dts")
    private val ddp = audioToken("ddp|e[ ._-]?ac3|dd\\+|dolby[ ._-]?digital[ ._-]?plus")
    private val aac = audioToken("aac")
    private val flac = audioToken("flac")
    private val group = pattern("-((?:D-Z0N3)|[a-z0-9][a-z0-9._]{1,31})\\z")
    private val animeGroup = pattern("^\\[([a-z][a-z0-9 _-]{1,30})\\]")
    private val extension = pattern("\\.(?:mkv|mp4|m2ts|ts|nzb)\\z")
    private val languagePatterns = linkedMapOf(
        "en" to token("english|eng|en"), "ja" to token("japanese|jpn|ja"), "de" to token("german|ger|deu|de"),
        "fr" to token("french|fre|fra|vff|vfq|truefrench|fr"), "nl" to token("dutch|nld|nederlands|nl"),
        "es" to token("spanish|spa|castellano|es"), "it" to token("italian|ita|it"), "pt" to token("portuguese|por|ptbr|pt"),
        "ko" to token("korean|kor|ko"), "zh" to token("chinese|chi|zho|mandarin|zh"), "hi" to token("hindi|hin|hi"),
        "ru" to token("russian|rus|ru"), "uk" to token("ukrainian|ukr"), "ar" to token("arabic|ara"), "he" to token("hebrew|heb"),
        "pl" to token("polish|pol"), "tr" to token("turkish|tur"), "multi" to token("multi|multi[ ._-]?audio"),
        "dual" to token("dual|dual[ ._-]?audio")
    )
    private fun NativePattern.has(text: String) = matcher(text).find()
    /**
     * A standalone AC3 track: "AC3" or "Dolby Digital", with an optional channel suffix,
     * but not the "AC3" inside "E-AC3"/"EAC3" (that is E-AC3/DDP) and not "Dolby Digital"
     * when it is followed by "Plus" (that is DDP). The old `else if` dropped a real AC3
     * track whenever DDP was also named, e.g. "DDP.Atmos.AC3".
     */
    private val standaloneAc3Pattern =
        pattern("(?:^|[^a-z0-9])(ac3|dolby[ ._-]?digital(?![ ._-]?plus))(?:[ ._-]?[1-9](?:\\.[0-9])?)?(?:\\z|[^a-z0-9])")
    private fun hasStandaloneAc3(text: String): Boolean {
        val matcher = standaloneAc3Pattern.matcher(text)
        while (matcher.find()) {
            if (!matcher.group(1).equals("ac3", ignoreCase = true)) return true
            // Skip the "AC3" in E-AC3 / EAC3 / "E AC3": it is the DDP codec, not a second track.
            val before = text.substring(0, matcher.start(1))
            val eAc3 = before.endsWith("e", ignoreCase = true) ||
                (before.length >= 2 && before[before.length - 2].equals('e', ignoreCase = true) &&
                    before.last() in " ._-")
            if (!eAc3) return true
        }
        return false
    }
    fun languages(title: String): Set<String> = languagePatterns.filterValues { it.has(title) }.keys.toSet()
    fun parse(title: String): StreamRankingFacts {
        // Bound custom/indexer input before applying even linear-time matchers.
        val text = extension.matcher(title.take(2048)).replaceFirst("")
        val match = resolution.matcher(text)
        val pixels = if (match.find()) match.group(1).toInt() else if (uhd.has(text)) 2160 else 0
        val quality = when {
            cam.has(text) -> StreamReleaseQuality.CAM
            remux.has(text) -> StreamReleaseQuality.REMUX
            bluray.has(text) -> StreamReleaseQuality.BLURAY
            webRip.has(text) -> StreamReleaseQuality.WEBRIP
            webDl.has(text) -> StreamReleaseQuality.WEB_DL
            hdtv.has(text) -> StreamReleaseQuality.HDTV
            dvd.has(text) -> StreamReleaseQuality.DVD
            web.has(text) -> StreamReleaseQuality.WEB_DL
            else -> StreamReleaseQuality.UNKNOWN
        }
        val hasDv = dv.has(text)
        val hasHdr = hdr.has(text)
        val visual = buildSet {
            if (dv7.has(text)) add("DV7")
            if (hasDv) add(if (hasHdr) "HDR_DV" else "DV_ONLY")
            if (hasDv) add("DV")
            if (hasHdr) add("HDR")
            if (hdr10.has(text)) add("HDR10")
            if (hlg.has(text)) add("HLG")
            if (hdrPlus.has(text)) add("HDR10_PLUS")
            if (sdr.has(text)) add("SDR")
            if (!hasDv && !hasHdr) add("NO_HDR_LABEL")
        }
        val audio = buildSet {
            if (atmos.has(text)) add("ATMOS")
            if (trueHd.has(text)) add("TRUEHD")
            when {
                dtsUhd.has(text) -> add("DTS_UHD")
                dtsHd.has(text) -> add("DTS_HD")
                dts.has(text) -> add("DTS")
            }
            if (ddp.has(text)) add("DDP")
            if (hasStandaloneAc3(text)) add("AC3")
            if (aac.has(text)) add("AAC")
            if (flac.has(text)) add("FLAC")
        }
        val suffix = group.matcher(text)
        val prefix = animeGroup.matcher(text)
        val releaseGroup = when {
            suffix.find() -> suffix.group(1)
            prefix.find() -> prefix.group(1)
            else -> ""
        }
        return StreamRankingFacts(title = title.take(2048), resolution = pixels, quality = quality,
            codec = when { hevc.has(text) -> "HEVC"; av1.has(text) -> "AV1"; avc.has(text) -> "AVC"; else -> "UNKNOWN" },
            visual = visual, audio = audio, group = releaseGroup)
    }
}

/**
 * The device playability rule, pure so it is unit-testable without Android: a stream is demoted
 * when it names at least one known non-Atmos audio format and every such format is undecodable
 * on this device. Atmos alone never triggers it (Atmos rides on DD+ or TrueHD), and a stream
 * naming no known format, or only unknown ones, is always kept.
 */
fun shouldDemoteUnplayableAudio(audioFormats: Set<String>, undecodableFormats: Set<String>): Boolean {
    val named = DeviceAudioFormats.normalizeAll(audioFormats)
    if (named.isEmpty()) return false
    val undecodable = DeviceAudioFormats.normalizeAll(undecodableFormats)
    return named.all { it in undecodable }
}

/** [indexerOrder] is the indexer's priority, lowest first; indexers of equal priority tie. */
data class StreamRankingCandidate<T>(val value: T, val facts: StreamRankingFacts, val key: String,
    val reliability: Int = 1, val indexerOrder: Int = 0)
data class StreamRankingResult<T>(val candidate: StreamRankingCandidate<T>, val score: Int,
    val tier: String?, val matches: List<String>, val overflow: Boolean = false)

/** Compiled once per settings snapshot, never inside a comparison or on a video player's tick. */
class StreamRankingEngine(val profile: StreamRankingProfile) {
    private class Condition(val source: StreamRankingCondition) {
        private val regex = if (source.operator == StreamRankingOperator.MATCHES) Pattern.compile(source.value, Pattern.CASE_INSENSITIVE) else null
        private val values = source.value.split(',').map { it.trim().lowercase(Locale.ROOT) }.toSet()
        fun matches(facts: StreamRankingFacts, now: Long): Boolean {
            val numeric = when (source.field) {
                StreamRankingField.RESOLUTION -> facts.resolution.toDouble()
                StreamRankingField.SIZE_GB -> facts.sizeBytes?.toDouble()?.div(GIB)
                StreamRankingField.AGE_DAYS -> facts.publishedAt?.let { (now - it).coerceAtLeast(0).toDouble() / 86_400_000 }
                else -> null
            }
            if (source.field in NUMERIC_FIELDS) {
                if (numeric == null) return false
                val requested = source.value.toDouble()
                return when (source.operator) {
                    StreamRankingOperator.IS -> numeric == requested
                    StreamRankingOperator.IS_NOT -> numeric != requested
                    StreamRankingOperator.AT_LEAST -> numeric >= requested
                    StreamRankingOperator.AT_MOST -> numeric <= requested
                    else -> false
                }
            }
            val actual = when (source.field) {
                StreamRankingField.TITLE -> listOf(facts.title)
                StreamRankingField.GROUP -> listOf(facts.group).filter { it.isNotEmpty() }
                StreamRankingField.QUALITY -> listOf(facts.quality.name)
                StreamRankingField.CODEC -> listOf(facts.codec)
                StreamRankingField.VISUAL -> facts.visual
                StreamRankingField.AUDIO -> facts.audio
                StreamRankingField.LANGUAGE -> facts.languages
                StreamRankingField.INDEXER -> listOf(facts.indexer).filter { it.isNotEmpty() }
                StreamRankingField.MEDIA_TYPE -> listOf(facts.mediaType)
                else -> emptyList()
            }
            if (actual.isEmpty()) return false
            return when (source.operator) {
                StreamRankingOperator.IS -> actual.any { it.lowercase(Locale.ROOT) in values }
                StreamRankingOperator.IS_NOT -> actual.none { it.lowercase(Locale.ROOT) in values }
                StreamRankingOperator.CONTAINS -> actual.any { it.contains(source.value, ignoreCase = true) }
                StreamRankingOperator.MATCHES -> actual.any { regex!!.matcher(it).find() }
                else -> false
            }
        }
    }
    private class Rule(val source: StreamRankingRule) {
        private val conditions = source.conditions.map(::Condition)
        fun matches(facts: StreamRankingFacts, now: Long, undecodableAudioFormats: Set<String> = emptySet()) =
            if (source.unplayableAudio) shouldDemoteUnplayableAudio(facts.audio, undecodableAudioFormats)
            else if (source.matchAny) conditions.any { it.matches(facts, now) }
            else conditions.all { it.matches(facts, now) }
    }
    init { profile.validate() }
    private val rules = profile.rules.filter { it.enabled }.map(::Rule)
    private val scoring = rules.filter { it.source.action == StreamRankingAction.BOOST }
    private val filtering = rules.filter { it.source.action != StreamRankingAction.BOOST }

    fun <T> rank(candidates: List<StreamRankingCandidate<T>>, now: Long = System.currentTimeMillis(),
        undecodableAudioFormats: Set<String> = emptySet()): List<StreamRankingResult<T>> {
        var accepted = candidates
        for (rule in filtering) {
            val filtered = accepted.filter {
                rule.matches(it.facts, now, undecodableAudioFormats) == (rule.source.action == StreamRankingAction.REQUIRE)
            }
            if (rule.source.minimumRemaining == 0 || filtered.count { it.reliability < 2 } >= rule.source.minimumRemaining) accepted = filtered
        }
        data class Ranked<T>(val result: StreamRankingResult<T>, val keys: Map<StreamRankingKey, Double?>)
        val ranked = accepted.map { candidate ->
            val facts = candidate.facts
            val matching = scoring.filter { it.matches(facts, now, undecodableAudioFormats) }
            val score = matching.sumOf { it.source.score }
            val tier = profile.tierOf(facts)
            val language = profile.preferredLanguages.indexOfFirst { it in facts.languages }
            val preferredSize = if (facts.mediaType == "series") profile.preferredEpisodeSizeGb else profile.preferredMovieSizeGb
            val keys = mapOf(
                StreamRankingKey.TIER to (if (tier < 0) 0 else profile.tiers.size - tier).toDouble(),
                StreamRankingKey.SCORE to score.toDouble(),
                StreamRankingKey.LANGUAGE to (if (language < 0) 0 else profile.preferredLanguages.size - language).toDouble(),
                StreamRankingKey.SIZE_PREFERENCE to (if (preferredSize > 0 && facts.sizeBytes != null && facts.sizeBytes > preferredSize * GIB) 0.0 else 1.0),
                StreamRankingKey.RESOLUTION to facts.resolution.takeIf { it > 0 }?.toDouble(),
                StreamRankingKey.QUALITY to QUALITY_VALUES[facts.quality]?.toDouble(),
                StreamRankingKey.SIZE to facts.sizeBytes?.let { sizeAsShown(it).toDouble() },
                StreamRankingKey.AGE to facts.publishedAt?.toDouble(),
                StreamRankingKey.INDEXER to -candidate.indexerOrder.toDouble()
            )
            Ranked(StreamRankingResult(candidate, score, profile.tiers.getOrNull(tier)?.name, matching.map { it.source.name }), keys)
        }.sortedWith { left, right ->
            var compared = left.result.candidate.reliability.compareTo(right.result.candidate.reliability)
            for (sort in profile.sort) {
                if (compared != 0) break
                val a = left.keys[sort.key]
                val b = right.keys[sort.key]
                // Missing metadata stays last in both directions, without pretending unknown means zero.
                compared = when { a == null && b == null -> 0; a == null -> 1; b == null -> -1
                    else -> a.compareTo(b) * if (sort.descending) -1 else 1 }
            }
            if (compared == 0) compared = left.result.candidate.facts.title.compareTo(right.result.candidate.facts.title, ignoreCase = true)
            if (compared == 0) compared = left.result.candidate.key.compareTo(right.result.candidate.key)
            compared
        }.map { it.result }
        if (profile.topPerBucket == 0) return ranked
        val counts = mutableMapOf<Triple<Int, Int, StreamReleaseQuality>, Int>()
        val leaders = mutableListOf<StreamRankingResult<T>>()
        val overflow = mutableListOf<StreamRankingResult<T>>()
        ranked.forEach {
            val key = Triple(it.candidate.reliability, it.candidate.facts.resolution, it.candidate.facts.quality)
            val count = counts.getOrDefault(key, 0)
            counts[key] = count + 1
            if (count < profile.topPerBucket) leaders += it else overflow += it.copy(overflow = true)
        }
        // Reliability is authoritative even when adding variety; known dead releases cannot jump the queue.
        return (leaders + overflow).sortedBy { it.candidate.reliability }
    }

    companion object {
        const val GIB = 1073741824.0

        /**
         * A size in hundredths of a GB, as results show it. Indexers report the same release a few
         * bytes apart, so sizes that look equal are ordered by the next key rather than by those bytes.
         */
        fun sizeAsShown(bytes: Long): Long = Math.round(bytes / (GIB / 100))

        private val NUMERIC_FIELDS = setOf(StreamRankingField.SIZE_GB, StreamRankingField.AGE_DAYS, StreamRankingField.RESOLUTION)
        private val QUALITY_VALUES = mapOf(StreamReleaseQuality.REMUX to 7, StreamReleaseQuality.BLURAY to 6,
            StreamReleaseQuality.WEB_DL to 5, StreamReleaseQuality.WEBRIP to 4, StreamReleaseQuality.HDTV to 3,
            StreamReleaseQuality.DVD to 2, StreamReleaseQuality.CAM to 1)
    }
}
