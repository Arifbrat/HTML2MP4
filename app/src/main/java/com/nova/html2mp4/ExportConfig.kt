package com.nova.html2mp4

import android.content.Intent
import android.net.Uri
import java.io.File
import kotlin.math.roundToLong

enum class ThemeMode { ARCTIC, ADAPTIVE }
enum class VideoFormatMode { PORTRAIT_916, LANDSCAPE_169 }
enum class ExportResolution { HD_720, FHD_1080 }

internal fun trimAndValidateText(value: String, maxLength: Int, label: String): String {
    val trimmed = value.replace(Regex("[\\u0000-\\u001F\\u007F]"), " ").trim()
    require(trimmed.length <= maxLength) { "$label $maxLength simvoldan uzun ola bilməz." }
    return trimmed
}

internal fun isAllowedMediaUriScheme(scheme: String?): Boolean = scheme == "content" || scheme == "file"

internal fun isValidExportClipStartSec(value: Double): Boolean =
    value.isFinite() && value in 0.0..36_000.0

internal fun defaultExportTitle(value: String): String =
    value.ifEmpty { "Midnight Echoes" }

internal fun isCanonicalFileWithinRoot(candidate: File, root: File): Boolean = runCatching {
    val canonicalRoot = root.canonicalFile.toPath()
    val canonicalCandidate = candidate.canonicalFile.toPath()
    canonicalCandidate != canonicalRoot &&
        canonicalCandidate.startsWith(canonicalRoot) &&
        canonicalCandidate.toFile().isFile
}.getOrDefault(false)

internal data class SanitizedClipTiming(
    val clipStartSec: Double,
    val clipDurationSec: Double
)

internal fun sanitizeClipTiming(clipStartSec: Double, clipDurationSec: Double): SanitizedClipTiming =
    SanitizedClipTiming(
        clipStartSec = clipStartSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
        clipDurationSec = clipDurationSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
    )

data class ExportConfig(
    val audioUri: Uri? = null,
    val title: String = "Midnight Echoes",
    val artist: String = "Luna Ray",
    val coverUri: Uri? = null,
    val bgUri: Uri? = null,
    val bgIsVideo: Boolean = false,
    val lrcUri: Uri? = null,
    val themeMode: ThemeMode = ThemeMode.ARCTIC,
    val formatMode: VideoFormatMode = VideoFormatMode.PORTRAIT_916,
    val resolution: ExportResolution = ExportResolution.HD_720,
    val clipStartSec: Double = 0.0,
    val clipDurationSec: Double = 30.0,
    val fxIntroEnabled: Boolean = true,
    val fxOutroEnabled: Boolean = true,
    val outroHandle: String = "@midnight.vibes",
    val outroBtn: String = "İzlə",
    val outroDoneBtn: String = "İzlənildi",
    val outroCta: String = "Yeni musiqilər üçün izləmədə qal",
    val volume: Float = 0.72f
) {
    val outputWidth: Int
        get() = when (resolution) {
            ExportResolution.HD_720 -> if (formatMode == VideoFormatMode.PORTRAIT_916) 720 else 1280
            ExportResolution.FHD_1080 -> if (formatMode == VideoFormatMode.PORTRAIT_916) 1080 else 1920
        }

    val outputHeight: Int
        get() = when (resolution) {
            ExportResolution.HD_720 -> if (formatMode == VideoFormatMode.PORTRAIT_916) 1280 else 720
            ExportResolution.FHD_1080 -> if (formatMode == VideoFormatMode.PORTRAIT_916) 1920 else 1080
        }

    fun validated(filesDir: File? = null): ExportConfig {
        val cleanTitle = trimAndValidateText(title, 100, "Musiqi adı")
        val cleanArtist = trimAndValidateText(artist, 80, "Sənətçi adı")
        val cleanHandle = trimAndValidateText(outroHandle, 30, "Səhifə adı")
        val cleanButton = trimAndValidateText(outroBtn, 16, "Düymə mətni")
        val cleanDoneButton = trimAndValidateText(outroDoneBtn, 18, "Düymə mətni")
        val cleanCta = trimAndValidateText(outroCta, 80, "Alt yazı")
        listOfNotNull(audioUri, coverUri, bgUri, lrcUri).forEach { uri ->
            require(isAllowedMediaUriScheme(uri.scheme)) {
                "Yalnız content:// və tətbiqin selected-media file:// URI-ləri qəbul edilir."
            }
            if (filesDir != null && uri.scheme == "file") {
                val selectedRoot = File(filesDir, "selected-media")
                val selectedFile = File(uri.path ?: throw IllegalArgumentException("Seçilmiş media yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// media URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
            }
        }
        require(audioUri != null) { "Tam ixrac üçün musiqi faylı seçilməlidir." }
        require(isValidExportClipStartSec(clipStartSec)) {
            "Başlanğıc vaxtı 0–36000 saniyə aralığında olmalıdır."
        }
        require(clipDurationSec.isFinite() && clipDurationSec in 0.0..3600.0) { "Video müddəti 0–3600 saniyə aralığında olmalıdır." }
        require(volume.isFinite() && volume in 0f..1f) { "Səs səviyyəsi 0–100% aralığında olmalıdır." }
        return copy(
            title = defaultExportTitle(cleanTitle),
            artist = cleanArtist.ifEmpty { "Luna Ray" },
            clipStartSec = (clipStartSec * 100.0).roundToLong().coerceAtLeast(0L) / 100.0,
            outroHandle = cleanHandle.ifEmpty { "@midnight.vibes" },
            outroBtn = cleanButton.ifEmpty { "İzlə" },
            outroDoneBtn = cleanDoneButton.ifEmpty { "İzlənildi" },
            outroCta = cleanCta
        )
    }

    fun putInto(intent: Intent): Intent = intent.apply {
        putExtra(EXTRA_AUDIO_URI, audioUri?.toString())
        putExtra(EXTRA_TITLE, title)
        putExtra(EXTRA_ARTIST, artist)
        putExtra(EXTRA_COVER_URI, coverUri?.toString())
        putExtra(EXTRA_BG_URI, bgUri?.toString())
        putExtra(EXTRA_BG_VIDEO, bgIsVideo)
        putExtra(EXTRA_LRC_URI, lrcUri?.toString())
        putExtra(EXTRA_THEME, themeMode.name)
        putExtra(EXTRA_FORMAT, formatMode.name)
        putExtra(EXTRA_RESOLUTION, resolution.name)
        putExtra(EXTRA_CLIP_START, clipStartSec)
        putExtra(EXTRA_CLIP_DURATION, clipDurationSec)
        putExtra(EXTRA_INTRO, fxIntroEnabled)
        putExtra(EXTRA_OUTRO, fxOutroEnabled)
        putExtra(EXTRA_HANDLE, outroHandle)
        putExtra(EXTRA_BUTTON, outroBtn)
        putExtra(EXTRA_DONE_BUTTON, outroDoneBtn)
        putExtra(EXTRA_CTA, outroCta)
        putExtra(EXTRA_VOLUME, volume)
    }

    companion object {
        const val EXTRA_AUDIO_URI = "export.audio_uri"
        const val EXTRA_TITLE = "export.title"
        const val EXTRA_ARTIST = "export.artist"
        const val EXTRA_COVER_URI = "export.cover_uri"
        const val EXTRA_BG_URI = "export.bg_uri"
        const val EXTRA_BG_VIDEO = "export.bg_video"
        const val EXTRA_LRC_URI = "export.lrc_uri"
        const val EXTRA_THEME = "export.theme"
        const val EXTRA_FORMAT = "export.format"
        const val EXTRA_RESOLUTION = "export.resolution"
        const val EXTRA_CLIP_START = "export.clip_start"
        const val EXTRA_CLIP_DURATION = "export.clip_duration"
        const val EXTRA_INTRO = "export.intro"
        const val EXTRA_OUTRO = "export.outro"
        const val EXTRA_HANDLE = "export.handle"
        const val EXTRA_BUTTON = "export.button"
        const val EXTRA_DONE_BUTTON = "export.done_button"
        const val EXTRA_CTA = "export.cta"
        const val EXTRA_VOLUME = "export.volume"

        fun fromIntent(intent: Intent, filesDir: File): ExportConfig {
            fun validatedUri(extra: String): Uri? {
                val uri = intent.getStringExtra(extra)?.let(Uri::parse) ?: return null
                require(isAllowedMediaUriScheme(uri.scheme)) {
                    "Yalnız content:// və tətbiqin selected-media file:// URI-ləri qəbul edilir."
                }
                if (uri.scheme == "file") {
                    val selectedRoot = File(filesDir, "selected-media")
                    val selectedFile = File(uri.path ?: throw IllegalArgumentException("Media faylının yolu boşdur."))
                    require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                        "file:// media URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                    }
                }
                return uri
            }
            return ExportConfig(
            audioUri = validatedUri(EXTRA_AUDIO_URI),
            title = intent.getStringExtra(EXTRA_TITLE) ?: "Midnight Echoes",
            artist = intent.getStringExtra(EXTRA_ARTIST) ?: "Luna Ray",
            coverUri = validatedUri(EXTRA_COVER_URI),
            bgUri = validatedUri(EXTRA_BG_URI),
            bgIsVideo = intent.getBooleanExtra(EXTRA_BG_VIDEO, false),
            lrcUri = validatedUri(EXTRA_LRC_URI),
            themeMode = runCatching { ThemeMode.valueOf(intent.getStringExtra(EXTRA_THEME) ?: "ARCTIC") }.getOrDefault(ThemeMode.ARCTIC),
            formatMode = runCatching { VideoFormatMode.valueOf(intent.getStringExtra(EXTRA_FORMAT) ?: "PORTRAIT_916") }.getOrDefault(VideoFormatMode.PORTRAIT_916),
            resolution = runCatching { ExportResolution.valueOf(intent.getStringExtra(EXTRA_RESOLUTION) ?: "HD_720") }.getOrDefault(ExportResolution.HD_720),
            clipStartSec = intent.getDoubleExtra(EXTRA_CLIP_START, 0.0),
            clipDurationSec = intent.getDoubleExtra(EXTRA_CLIP_DURATION, 30.0),
            fxIntroEnabled = intent.getBooleanExtra(EXTRA_INTRO, true),
            fxOutroEnabled = intent.getBooleanExtra(EXTRA_OUTRO, true),
            outroHandle = intent.getStringExtra(EXTRA_HANDLE) ?: "@midnight.vibes",
            outroBtn = intent.getStringExtra(EXTRA_BUTTON) ?: "İzlə",
            outroDoneBtn = intent.getStringExtra(EXTRA_DONE_BUTTON) ?: "İzlənildi",
            outroCta = intent.getStringExtra(EXTRA_CTA) ?: "Yeni musiqilər üçün izləmədə qal",
            volume = intent.getFloatExtra(EXTRA_VOLUME, 0.72f)
            )
        }
    }
}
