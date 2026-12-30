package com.nova.html2mp4

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeEngineTest {
    @Test
    fun centisecondFormattingRoundsWithoutFloatingPointTruncation() {
        assertEquals("0:00.29", TimeFormat.formatCentiseconds(0.29))
        assertEquals("1:02.03", TimeFormat.formatCentiseconds(62.03))
    }

    @Test
    fun parserAcceptsHoursMinutesSecondsAndCentiseconds() {
        assertEquals(3723.45, TimeFormat.parse("1:02:03.45"), 0.000001)
        assertEquals(62.03, TimeFormat.parse("1:02.03"), 0.000001)
    }

    @Test
    fun timelineKeepsFrameRateAndSafeSilentTail() {
        val config = ExportConfig(clipStartSec = 0.0, clipDurationSec = 5.0)
        val timeline = ExactTimeline(config, 3.0)
        assertEquals(300, timeline.totalFrames)
        assertEquals(0.0, timeline.safeClipStartSec, 0.000001)
        assertTrue(timeline.isSilentTail(4.0))
        assertEquals(0L, timeline.framePresentationTimeNs(0))
        assertTrue(timeline.framePresentationTimeNs(1) > timeline.framePresentationTimeNs(0))
    }

    @Test
    fun safeClipStartLeavesAtLeastOneTenthSecond() {
        val config = ExportConfig(clipStartSec = 30.0, clipDurationSec = 10.0)
        val timeline = ExactTimeline(config, 12.0)
        assertEquals(11.9, timeline.safeClipStartSec, 0.000001)
    }

    @Test
    fun lrcParserSupportsOffsetAndMultipleTimestamps() {
        val parsed = MediaParsers.parseLrc(
            "[offset:-100]\n[offset:-500]\n[00:01.20][00:02.30]Salam dünya".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(2, parsed.size)
        assertEquals(1.10, parsed[0].timeSec, 0.000001)
        assertEquals("Salam dünya", parsed[0].text)
        assertEquals(2.20, parsed[1].timeSec, 0.000001)
    }

    @Test
    fun lrcParserSupportsCommaFractionAndInlineTimestamps() {
        val parsed = MediaParsers.parseLrc(
            "[00:01,25]Birinci <00:01,75>ikinci\n[00:02,5]Üçüncü".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(2, parsed.size)
        assertEquals(1.25, parsed[0].timeSec, 0.000001)
        assertEquals("Birinci ikinci", parsed[0].text)
        assertEquals(2.5, parsed[1].timeSec, 0.000001)
        assertEquals("Üçüncü", parsed[1].text)
    }

    @Test
    fun lrcParserSupportsUtf16AndWindows1254() {
        val utf16Text = "[00:01.00]Salam".toByteArray(StandardCharsets.UTF_16LE)
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16Text
        assertEquals("Salam", MediaParsers.parseLrc(utf16).single().text)

        val legacy = "[00:01.00]ışıq".toByteArray(Charset.forName("windows-1254"))
        assertEquals("ışıq", MediaParsers.parseLrc(legacy).single().text)
    }


    @Test
    fun cubicBezierCanPreserveCssOvershootWhenRequested() {
        val overshoot = ExactTimeline.cubicBezier(0.55, 0.22, 1.35, 0.36, 1.0, coerceY = false)
        assertTrue("CSS overshoot must remain above 1", overshoot > 1.0)
        assertTrue(ExactTimeline.cubicBezier(0.55, 0.22, 1.35, 0.36, 1.0) <= 1.0)
    }

    @Test
    fun blurRadiusScalesCssBlurBeforeSkiaCorrection() {
        assertEquals(maxOf(0.1f, (0.5f * 12f * 1f - 0.5f) / 0.57735f), cssBlurToSkiaRadius(12f, 1f), 0.0001f)
        assertEquals(maxOf(0.1f, (0.5f * 12f * 2f - 0.5f) / 0.57735f), cssBlurToSkiaRadius(12f, 2f), 0.0001f)
        assertEquals(maxOf(0.1f, (0.5f * 12f * 3f - 0.5f) / 0.57735f), cssBlurToSkiaRadius(12f, 3f), 0.0001f)
    }

    @Test
    fun fxTypewriterCountsUnicodeCodePointsNotUtf16Chars() {
        assertEquals(listOf("@", "z", "o", "n", "🔥"), fxCodePointStrings("@zon🔥"))
    }

    @Test
    fun id3ParserSkipsCompressedAndEncryptedTextFrames() {
        fun frame(id: String, flags: Int, payload: ByteArray): ByteArray {
            val result = ByteArray(10 + payload.size)
            id.toByteArray(StandardCharsets.ISO_8859_1).copyInto(result, 0)
            val size = payload.size
            result[4] = (size ushr 24).toByte()
            result[5] = (size ushr 16).toByte()
            result[6] = (size ushr 8).toByte()
            result[7] = size.toByte()
            result[8] = (flags ushr 8).toByte()
            result[9] = flags.toByte()
            payload.copyInto(result, 10)
            return result
        }
        val encrypted = frame("TIT2", 0x00C0, byteArrayOf(0) + "Encrypted".toByteArray(StandardCharsets.ISO_8859_1))
        val valid = frame("TIT2", 0, byteArrayOf(0) + "Correct title".toByteArray(StandardCharsets.ISO_8859_1))
        val body = encrypted + valid
        val tag = ByteArray(10 + body.size)
        tag[0] = 'I'.code.toByte()
        tag[1] = 'D'.code.toByte()
        tag[2] = '3'.code.toByte()
        tag[3] = 3
        tag[6] = ((body.size ushr 21) and 0x7F).toByte()
        tag[7] = ((body.size ushr 14) and 0x7F).toByte()
        tag[8] = ((body.size ushr 7) and 0x7F).toByte()
        tag[9] = (body.size and 0x7F).toByte()
        body.copyInto(tag, 10)
        assertEquals("Correct title", MediaParsers.parseId3(tag).title)
    }

    @Test
    fun lrcPreviousLineIsNotSelectedAtClipStart() {
        assertTrue(!shouldUsePreviousLrcLine(1, 0.0, 0.05, 0.0, 0.21))
        assertTrue(shouldUsePreviousLrcLine(1, 4.0, 4.05, 0.0, 0.21))
        assertTrue(!shouldUsePreviousLrcLine(0, 0.0, 0.05, 0.0, 0.21))
    }

    @Test
    fun mediaUriSchemeAllowListRejectsNetworkAndUnknownSchemes() {
        assertTrue(isAllowedMediaUriScheme("content"))
        assertTrue(isAllowedMediaUriScheme("file"))
        assertTrue(!isAllowedMediaUriScheme("http"))
        assertTrue(!isAllowedMediaUriScheme("https"))
        assertTrue(!isAllowedMediaUriScheme(null))
    }

    @Test
    fun layoutScaleMatchesReferenceDimensions() {
        assertEquals(2f, PlayerLayout.cssScale(720, 1280), 0.0001f)
        assertEquals(2f, PlayerLayout.cssScale(1280, 720), 0.0001f)
        assertEquals(3f, PlayerLayout.cssScale(1080, 1920), 0.0001f)
        assertEquals(3f, PlayerLayout.cssScale(1920, 1080), 0.0001f)
    }
}
