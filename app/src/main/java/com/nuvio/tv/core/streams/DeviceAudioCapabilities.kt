package com.nuvio.tv.core.streams

import android.content.Context
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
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

    val KNOWN_NON_ATMOS: Set<String> = setOf(AC3, EAC3, DTS, DTS_HD, DTS_UHD, TRUEHD)

    /** The known non-Atmos format [format] names, or null for Atmos and anything unknown. */
    fun normalize(format: String): String? = when (
        format.trim().uppercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
    ) {
        AC3, "DD", "DOLBY_DIGITAL" -> AC3
        EAC3, "E_AC3", "DDP", "DD_PLUS", "DOLBY_DIGITAL_PLUS" -> EAC3
        DTS -> DTS
        DTS_HD, "DTSHD", "DTS_HD_MA", "DTS_X" -> DTS_HD
        DTS_UHD, "DTSUHD" -> DTS_UHD
        TRUEHD, "TRUE_HD", "DOLBY_TRUEHD" -> TRUEHD
        else -> null
    }

    fun normalizeAll(formats: Iterable<String>): Set<String> = formats.mapNotNull(::normalize).toSet()
}

/**
 * Which audio encodings this device can actually output, as named in release titles.
 * A format is playable when hardware passthrough handles it OR a decoder exists for it:
 * Nuvio plays through mpv with its own ffmpeg, so either path produces sound.
 * Pure data; [AndroidDeviceAudioCapabilities] fills it on a real device.
 */
data class DeviceAudioCapabilities(
    val ac3: Boolean = false,
    val eac3: Boolean = false,
    val dts: Boolean = false,
    val dtsHd: Boolean = false,
    val dtsUhd: Boolean = false,
    val trueHd: Boolean = false
) {
    fun isPlayable(format: String): Boolean = when (DeviceAudioFormats.normalize(format)) {
        DeviceAudioFormats.AC3 -> ac3
        DeviceAudioFormats.EAC3 -> eac3
        DeviceAudioFormats.DTS -> dts
        DeviceAudioFormats.DTS_HD -> dtsHd
        DeviceAudioFormats.DTS_UHD -> dtsUhd
        DeviceAudioFormats.TRUEHD -> trueHd
        else -> true // Atmos alone and unknown tags never block playback here.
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
        val passthrough = passthroughEncodings(context)
        fun playable(encoding: Int, mime: String) =
            encoding in passthrough || hasDecoder(mime)

        return DeviceAudioCapabilities(
            ac3 = playable(C.ENCODING_AC3, MIME_AC3),
            eac3 = playable(C.ENCODING_E_AC3, MIME_EAC3),
            dts = playable(C.ENCODING_DTS, MIME_DTS),
            dtsHd = playable(C.ENCODING_DTS_HD, MIME_DTS_HD),
            dtsUhd = C.ENCODING_DTS_UHD_P2 in passthrough,
            trueHd = playable(C.ENCODING_DOLBY_TRUEHD, MIME_TRUEHD)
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
                audioManager.getDirectProfilesForAttributes(attributes).forEach { encodings += it.encoding }
            }
        }
        return encodings
    }

    private fun hasDecoder(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .findDecoderForFormat(MediaFormat.createAudioFormat(mime, 48_000, 2)) != null
    }.getOrDefault(false)

    private const val MIME_AC3 = "audio/ac3"
    private const val MIME_EAC3 = "audio/eac3"
    private const val MIME_DTS = "audio/vnd.dts"
    private const val MIME_DTS_HD = "audio/vnd.dts.hd"
    private const val MIME_TRUEHD = "audio/true-hd"
}
