package com.nuvio.tv.core.streams

import android.content.Context
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.provider.Settings
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioCapabilities
import java.util.Locale

/**
 * The stream audio tags this feature reasons about, normalized to one vocabulary.
 * Atmos is deliberately absent: it is metadata carried on DD+ (E-AC3 JOC) or TrueHD,
 * so it never decides playability on its own.
 */
object DeviceAudioFormats {
    const val AC3 = "AC3"
    const val EAC3 = "EAC3"
    const val DTS = "DTS"
    const val DTS_HD = "DTS_HD"
    const val DTS_UHD = "DTS_UHD"
    const val TRUEHD = "TRUEHD"
    const val AAC = "AAC"
    const val FLAC = "FLAC"

    val KNOWN_NON_ATMOS: Set<String> = setOf(AC3, EAC3, DTS, DTS_HD, DTS_UHD, TRUEHD)

    /**
     * Formats Nuvio's bundled mpv/ffmpeg decodes in software. This matters where hardware
     * has neither passthrough nor a decoder — e.g. a Fire TV (no DTS/TrueHD codec at all)
     * feeding a soundbar with no DTS: mpv still decodes DTS/TrueHD to PCM, so the stream
     * is not silent. Software decoding is part of the app, not the device platform.
     */
    val FFMPEG_SOFTWARE_DECODABLE: Set<String> = setOf(AC3, EAC3, DTS, DTS_HD, DTS_UHD, TRUEHD, AAC, FLAC)

    /** The known non-Atmos format [format] names, or null for Atmos and anything unknown. */
    fun normalize(format: String): String? = when (
        format.trim().uppercase(Locale.ROOT)
            .replace('-', '_').replace(' ', '_').replace('.', '_').replace(':', '_')
            .replace("+", "_PLUS")
    ) {
        AC3, "DD", "AC_3", "DOLBY_DIGITAL" -> AC3
        EAC3, "E_AC3", "EAC_3", "E_AC_3", "DDP", "DD_PLUS", "DDPLUS", "DOLBY_DIGITAL_PLUS" -> EAC3
        DTS -> DTS
        DTS_HD, "DTSHD", "DTS_HD_MA", "DTS_X" -> DTS_HD
        DTS_UHD, "DTSUHD" -> DTS_UHD
        TRUEHD, "TRUE_HD", "DOLBY_TRUEHD" -> TRUEHD
        AAC -> AAC
        FLAC -> FLAC
        else -> null
    }

    fun normalizeAll(formats: Iterable<String>): Set<String> = formats.mapNotNull(::normalize).toSet()
}

/**
 * Which audio encodings this device can actually output, as named in release titles.
 * A format is playable when hardware passthrough handles it OR a decoder exists for it:
 * Nuvio plays through mpv with its own ffmpeg, so either path produces sound.
 * Pure data; [AndroidDeviceAudioCapabilities] fills it on a real device.
 * The per-format flags mean hardware passthrough or a platform codec; [softwareDecodableFormats]
 * is the bundled mpv/ffmpeg path. A format is playable if either route works — silent only
 * when neither passthrough nor any decoder (hardware codec or ffmpeg) exists.
 */
data class DeviceAudioCapabilities(
    val ac3: Boolean = false,
    val eac3: Boolean = false,
    val dts: Boolean = false,
    val dtsHd: Boolean = false,
    val dtsUhd: Boolean = false,
    val trueHd: Boolean = false,
    val aac: Boolean = false,
    val flac: Boolean = false,
    /** Formats the bundled mpv/ffmpeg decodes in software, even with no hardware support. */
    val softwareDecodableFormats: Set<String> = emptySet()
) {
    fun isPlayable(format: String): Boolean {
        val normalized = DeviceAudioFormats.normalize(format) ?: return true
        if (normalized in DeviceAudioFormats.normalizeAll(softwareDecodableFormats)) return true
        return when (normalized) {
            DeviceAudioFormats.AC3 -> ac3
            DeviceAudioFormats.EAC3 -> eac3
            DeviceAudioFormats.DTS -> dts
            DeviceAudioFormats.DTS_HD -> dtsHd
            DeviceAudioFormats.DTS_UHD -> dtsUhd
            DeviceAudioFormats.TRUEHD -> trueHd
            DeviceAudioFormats.AAC -> aac
            DeviceAudioFormats.FLAC -> flac
            else -> true // Atmos alone and unknown tags never block playback here.
        }
    }

    /** Known non-Atmos formats the device can neither pass through nor decode. */
    fun undecodableFormats(): Set<String> = DeviceAudioFormats.KNOWN_NON_ATMOS.filterNot(::isPlayable).toSet()
}

/** Probes the device once per process and caches the result; capabilities do not change at runtime. */
object AndroidDeviceAudioCapabilities {
    @Volatile private var cached: DeviceAudioCapabilities? = null

    fun capture(context: Context): DeviceAudioCapabilities {
        cached?.let { return it }
        return synchronized(this) { cached ?: probe(context).also { cached = it } }
    }

    private fun probe(context: Context): DeviceAudioCapabilities {
        // Fire OS evidence: on sets like the AFTANNA0, encoded_surround_output=0 and
        // firetv_hdmi_dolby_passthrough_available=0 mean nothing is bitstreamed to the
        // soundbar; the TV decodes to PCM instead. Explicit evidence from either flag
        // that encoded output is off drops passthrough claims below. Absent keys
        // (non-Fire devices) leave the probed passthrough untouched.
        val fireOs = FireOsAudioSettingsReader.read(context)
        val passthrough = if (fireOs.encodedSurroundOutput == false || fireOs.dolbyPassthroughAvailable == false) emptySet() else passthroughEncodings(context)
        fun playable(encoding: Int, mime: String) =
            encoding in passthrough || hasDecoder(mime)

        return DeviceAudioCapabilities(
            ac3 = playable(C.ENCODING_AC3, MIME_AC3),
            eac3 = playable(C.ENCODING_E_AC3, MIME_EAC3),
            dts = playable(C.ENCODING_DTS, MIME_DTS),
            dtsHd = playable(C.ENCODING_DTS_HD, MIME_DTS_HD),
            dtsUhd = C.ENCODING_DTS_UHD_P2 in passthrough,
            trueHd = playable(C.ENCODING_DOLBY_TRUEHD, MIME_TRUEHD),
            aac = hasDecoder("audio/mp4a-latm") || hasDecoder("audio/aac"),
            flac = hasDecoder("audio/flac"),
            // No software decoding here: mpv/ffmpeg only decodes when mpv is the active
            // player engine, and the default engine is ExoPlayer (mpv is opt-in, or AUTO
            // for anime). This probe does not know the engine, so claiming ffmpeg
            // decoding unconditionally made every format "playable", undecodableFormats()
            // always empty, and the "Prefer playable audio" demotion dead in production.
            // Callers that know mpv is in use can set softwareDecodableFormats explicitly.
            softwareDecodableFormats = emptySet()
        )
    }

    /** Encodings the output path accepts, from Media3 and from AudioManager direct profiles. */
    private fun passthroughEncodings(context: Context): Set<Int> {
        val encodings = mutableSetOf<Int>()
        runCatching {
            val capabilities = AudioCapabilities.getCapabilities(context, Media3AudioAttributes.DEFAULT, null)
            val sdk = Build.VERSION.SDK_INT
            if (sdk >= Build.VERSION_CODES.M && capabilities.supportsEncoding(C.ENCODING_AC3)) encodings += C.ENCODING_AC3
            if (sdk >= Build.VERSION_CODES.M && capabilities.supportsEncoding(C.ENCODING_E_AC3)) encodings += C.ENCODING_E_AC3
            if (sdk >= Build.VERSION_CODES.Q && capabilities.supportsEncoding(C.ENCODING_DTS)) encodings += C.ENCODING_DTS
            if (sdk >= Build.VERSION_CODES.Q && capabilities.supportsEncoding(C.ENCODING_DTS_HD)) encodings += C.ENCODING_DTS_HD
            if (sdk >= Build.VERSION_CODES.S && capabilities.supportsEncoding(C.ENCODING_DTS_UHD_P2)) encodings += C.ENCODING_DTS_UHD_P2
            if (sdk >= Build.VERSION_CODES.Q && capabilities.supportsEncoding(C.ENCODING_DOLBY_TRUEHD)) encodings += C.ENCODING_DOLBY_TRUEHD
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching
                val attributes = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
                audioManager.getDirectProfilesForAttributes(attributes).forEach { encodings += it.format }
            }
        }
        return encodings
    }

    internal fun hasDecoder(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .findDecoderForFormat(MediaFormat.createAudioFormat(mime, 48_000, 2)) != null
    }.getOrDefault(false)

    private const val MIME_AC3 = "audio/ac3"
    private const val MIME_EAC3 = "audio/eac3"
    private const val MIME_DTS = "audio/vnd.dts"
    private const val MIME_DTS_HD = "audio/vnd.dts.hd"
    private const val MIME_TRUEHD = "audio/true-hd"
}

/**
 * Optional Fire OS surround evidence from Settings.Global. Absent/unparseable keys stay
 * null (plain Android TVs have none of these), so callers must treat null as "unknown"
 * and fall back to the standard probes — never crash, never block on missing keys.
 * On the AFTANNA0 these read passthrough unavailable=0, encoded_surround_output=0,
 * external_surround_sound_enabled=1: the bar gets PCM, and mpv decodes the rest.
 */
data class FireOsAudioSettings(
    val dolbyPassthroughAvailable: Boolean? = null,
    val encodedSurroundOutput: Boolean? = null,
    val externalSurroundEnabled: Boolean? = null,
    val surroundSoundSupported: Boolean? = null
)

object FireOsAudioSettingsReader {
    fun read(context: Context): FireOsAudioSettings {
        fun flag(key: String): Boolean? = runCatching {
            when (Settings.Global.getString(context.contentResolver, key)?.trim()?.lowercase(Locale.ROOT)) {
                "1", "true" -> true
                "0", "false" -> false
                else -> null
            }
        }.getOrNull()
        return FireOsAudioSettings(
            dolbyPassthroughAvailable = flag(KEY_DOLBY_PASSTHROUGH_AVAILABLE),
            encodedSurroundOutput = flag(KEY_ENCODED_SURROUND_OUTPUT),
            externalSurroundEnabled = flag(KEY_EXTERNAL_SURROUND_ENABLED),
            surroundSoundSupported = flag(KEY_SURROUND_SOUND_SUPPORTED)
        )
    }

    const val KEY_DOLBY_PASSTHROUGH_AVAILABLE = "firetv_hdmi_dolby_passthrough_available"
    const val KEY_ENCODED_SURROUND_OUTPUT = "encoded_surround_output"
    const val KEY_EXTERNAL_SURROUND_ENABLED = "external_surround_sound_enabled"
    const val KEY_SURROUND_SOUND_SUPPORTED = "surround_sound_supported"
}

/** Full device probe for [isFullyCompatible]: audio (cached), display panel, video decoders. */
object AndroidDeviceCapabilities {
    @Volatile private var cached: DeviceCapabilities? = null

    fun capture(context: Context): DeviceCapabilities {
        cached?.let { return it }
        return synchronized(this) { cached ?: probe(context).also { cached = it } }
    }

    private fun probe(context: Context): DeviceCapabilities {
        // Resolution is judged against panel CAPABILITY: the largest supported mode. The
        // current mode may sit at a lower override (e.g. a 4K panel outputting 1080p);
        // 4K streams still play there, downscaled. DisplayInfo/current mode would
        // wrongly refuse every 4K badge on such a TV.
        val display = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.display
            else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay
            }
        }.getOrNull()
        val modes = runCatching { display?.supportedModes?.toList().orEmpty() }.getOrDefault(emptyList())
        val currentHeight = runCatching { display?.mode?.physicalHeight ?: 0 }.getOrDefault(0)
        val maxHeight = modes.maxOfOrNull { it.physicalHeight } ?: currentHeight
        // getHdrCapabilities reports what the panel advertises, independent of the
        // current mode or resolution override, so it is safe to judge HDR against it.
        val hdrTypes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                display?.hdrCapabilities?.supportedHdrTypes?.toList()?.mapNotNull { type ->
                    when (type) {
                        android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> DeviceHdrTypes.DOLBY_VISION
                        android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 -> DeviceHdrTypes.HDR10
                        android.view.Display.HdrCapabilities.HDR_TYPE_HLG -> DeviceHdrTypes.HLG
                        android.view.Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> DeviceHdrTypes.HDR10_PLUS
                        else -> null
                    }
                }?.toSet().orEmpty()
            }.getOrDefault(emptySet())
        } else emptySet()
        return DeviceCapabilities(
            audio = AndroidDeviceAudioCapabilities.capture(context),
            display = DeviceDisplayInfo(maxHeightPixels = maxHeight, currentHeightPixels = currentHeight, hdrTypes = hdrTypes),
            av1Decoder = hasVideoDecoder("video/av01") || hasVideoDecoder("video/av1"),
            hevcDecoder = hasVideoDecoder("video/hevc"),
            avcDecoder = hasVideoDecoder("video/avc")
        )
    }

    private fun hasVideoDecoder(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .findDecoderForFormat(MediaFormat.createVideoFormat(mime, 1920, 1080)) != null
    }.getOrDefault(false)
}
