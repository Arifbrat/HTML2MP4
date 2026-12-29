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
            "[offset:-100]\n[00:01.20][00:02.30]Salam dünya".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(2, parsed.size)
        assertEquals(1.10, parsed[0].timeSec, 0.000001)
        assertEquals("Salam dünya", parsed[0].text)
        assertEquals(2.20, parsed[1].timeSec, 0.000001)
    }

    @Test
    fun lrcParserSupportsCommaFractionAndInlineTimestamps() {
        val parsed = MediaParsers.parseLrc(
            "[00:01,25]Birinci <00:01,75>ikinci\\n[00:02,5]Üçüncü".toByteArray(StandardCharsets.UTF_8)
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
    fun layoutScaleMatchesReferenceDimensions() {
        assertEquals(2f, PlayerLayout.cssScale(720, 1280), 0.0001f)
        assertEquals(2f, PlayerLayout.cssScale(1280, 720), 0.0001f)
        assertEquals(3f, PlayerLayout.cssScale(1080, 1920), 0.0001f)
        assertEquals(3f, PlayerLayout.cssScale(1920, 1080), 0.0001f)
    }
}
