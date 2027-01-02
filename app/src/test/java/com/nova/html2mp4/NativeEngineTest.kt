package com.nova.html2mp4


import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeEngineTest {
    @Test
    fun renderTargetDimensionsOverrideStaleFormatWithoutChangingSquareTargets() {
        val stalePortrait = ExportConfig(formatMode = VideoFormatMode.PORTRAIT_916)
        val landscape = stalePortrait.forRenderTarget(1280, 720)
        assertEquals(VideoFormatMode.LANDSCAPE_169, landscape.formatMode)
        assertEquals(1280, landscape.outputWidth)
        assertEquals(720, landscape.outputHeight)

        val staleLandscape = ExportConfig(formatMode = VideoFormatMode.LANDSCAPE_169)
        val portrait = staleLandscape.forRenderTarget(720, 1280)
        assertEquals(VideoFormatMode.PORTRAIT_916, portrait.formatMode)
        assertEquals(720, portrait.outputWidth)
        assertEquals(1280, portrait.outputHeight)

        assertEquals(VideoFormatMode.PORTRAIT_916, stalePortrait.forRenderTarget(720, 720).formatMode)
    }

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
    fun hourFormattingUsesHmsAndInvalidMultiColonInputIsRejected() {
        assertEquals("1:00:00.00", TimeFormat.formatCentiseconds(3600.0))
        assertEquals("2:03:04.56", TimeFormat.formatCentiseconds(7384.56))
        assertTrue(TimeFormat.parse("1:2:3:4").isNaN())
        assertTrue(TimeFormat.parse("1:60:00").isNaN())
        assertTrue(TimeFormat.parse("0:00:60").isNaN())
        assertTrue(TimeFormat.parse("-0:10").isNaN())
        assertTrue(TimeFormat.parse("1:61:03").isNaN())
        assertTrue(TimeFormat.parse("1:60.00").isNaN())
        assertTrue(TimeFormat.parse("-1:00").isNaN())
    }

    @Test
    fun lrcAnimationStartsOnTheLrcCueAndKeepsReferenceHtmlDurations() {
        val lines = listOf(
            LyricLine(104.30, "birinci misra"),
            LyricLine(111.94, "ikinci misra")
        )
        assertEquals(-1, lrcActiveLineIndexAt(lines, 104.299))
        assertEquals(0, lrcActiveLineIndexAt(lines, 104.30))
        assertEquals(0.0, lrcElapsedSinceTimestamp(104.30, lines[0].timeSec), 0.000001)
        assertEquals(0.001, lrcElapsedSinceTimestamp(104.301, lines[0].timeSec), 0.000001)
        assertEquals(1, lrcActiveLineIndexAt(lines, 111.94))

        assertEquals(0.21, LrcAnimationStyle.LINE_EXIT_DURATION_SEC, 0.000001)
        assertEquals(0.62, LrcAnimationStyle.LINE_ENTER_DURATION_SEC, 0.000001)
        assertEquals(0.58, LrcAnimationStyle.WORD_REVEAL_DURATION_SEC, 0.000001)
    }

    @Test
    fun lrcFlipAndWordDepthProgressUseReferenceHtmlBezierCurves() {
        assertEquals(0.0, lrcLineExitProgressAt(0.0), 0.000001)
        assertEquals(1.0, lrcLineExitProgressAt(0.21), 0.000001)
        assertEquals(0.0, lrcLineEnterProgressAt(0.0), 0.000001)
        assertEquals(1.0, lrcLineEnterProgressAt(0.62), 0.000001)

        assertEquals(24, lrcWordStaggerMillis(1.2, 21))
        assertEquals(85, lrcWordStaggerMillis(3.6, 1))
        assertEquals(0.0, lrcWordRevealProgressAt(0.0, 0, 24), 0.000001)
        assertEquals(0.0, lrcWordRevealProgressAt(0.024, 1, 24), 0.000001)
        assertEquals(1.0, lrcWordRevealProgressAt(0.58, 0, 24), 0.000001)
        assertEquals(1.0, lrcWordRevealProgressAt(0.604, 1, 24), 0.000001)
    }

    @Test
    fun lrcLineSwitchesAtItsExactTimestampWithoutIntroOrTransitionDelay() {
        val lines = listOf(
            LyricLine(104.30, "son misra"),
            LyricLine(111.94, "növbəti misra")
        )
        assertEquals(-1, lrcActiveLineIndexAt(lines, 104.299))
        assertEquals(0, lrcActiveLineIndexAt(lines, 104.30))
        assertEquals(0, lrcActiveLineIndexAt(lines, 111.939))
        assertEquals(1, lrcActiveLineIndexAt(lines, 111.94))
        assertEquals(1, lrcActiveLineIndexAt(lines, 112.0))
    }

    @Test
    fun lrcProjectionKeepsBlockCenterForLandscapeAndPortraitAtBothDepths() {
        val cases = listOf(
            intArrayOf(1920, 1080) to Pair(936f, 562f),
            intArrayOf(1080, 1920) to Pair(548f, 1236f)
        )
        for ((size, center) in cases) {
            val camera = createLrcPerspectiveCamera(size[0], size[1], center.first, center.second, 1840f, 2f)
            for (z in listOf(0f, -260f)) {
                val projected = camera.projectToPixel(camera.x0, camera.y0, z, size[0], size[1])
                assertEquals(center.first, projected.first, 0.0001f)
                assertEquals(center.second, projected.second, 0.0001f)
            }
        }
    }

    @Test
    fun lrcWordShadowGeometryMatchesReferenceCssValues() {
        assertEquals(26f, LrcTextShadowStyle.ACCENT_GLOW_BLUR_CSS_PX, 0.0001f)
        assertEquals(0.20f, LrcTextShadowStyle.ACCENT_GLOW_ALPHA, 0.0001f)
        assertEquals(34f, LrcTextShadowStyle.DEPTH_BLUR_CSS_PX, 0.0001f)
        assertEquals(0.48f, LrcTextShadowStyle.DEPTH_ALPHA, 0.0001f)
        assertEquals(6f, LrcTextShadowStyle.DEPTH_OFFSET_Y_CSS_PX, 0.0001f)
        assertEquals(171, lrcGlyphTexturePaddingPx(3f))
        assertTrue(lrcGlyphTexturePaddingPx(3f) <= 180)
    }

    @Test
    fun transportColourTransitionStartsAndEndsAtExactEndpoints() {
        val start = 0xFF101820.toInt()
        val end = 0xFFE0F0FF.toInt()
        assertEquals(start, interpolateArgb(start, end, 0f))
        assertEquals(end, interpolateArgb(start, end, 1f))
        assertTrue(interpolateArgb(start, end, 0.5f) != start)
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
    fun lrcParserRejectsOverlongLyricLinesBeforeRendererAllocation() {
        val text = "[00:01.00]" + "x".repeat(4_096)
        val error = try {
            MediaParsers.parseLrc(text.toByteArray(StandardCharsets.UTF_8))
            null
        } catch (caught: IllegalArgumentException) {
            caught
        }
        assertNotNull(error)
        assertTrue(error?.message.orEmpty().contains("sətrin uzunluğu"))
    }

    @Test
    fun lrcParserBoundsTimestampFanOutFromOneLine() {
        val text = buildString {
            repeat(101) { append("[00:01.00]") }
            append("Repeated lyric")
        }
        val error = try {
            MediaParsers.parseLrc(text.toByteArray(StandardCharsets.UTF_8))
            null
        } catch (caught: IllegalArgumentException) {
            caught
        }
        assertNotNull(error)
        assertTrue(error?.message.orEmpty().contains("timestamp sayı"))
    }

    @Test
    fun lrcParserBoundsTotalLyricEntries() {
        val text = buildString {
            repeat(20_001) { index ->
                append("[00:")
                append((index % 60).toString().padStart(2, '0'))
                append(".00]Line")
                append(index)
                append('\n')
            }
        }
        val error = try {
            MediaParsers.parseLrc(text.toByteArray(StandardCharsets.UTF_8))
            null
        } catch (caught: IllegalArgumentException) {
            caught
        }
        assertNotNull(error)
        assertTrue(error?.message.orEmpty().contains("lyric entry sayı"))
    }

    @Test
    fun lrcParserBoundsPhysicalLineCount() {
        val text = buildString {
            repeat(50_001) { append("[ar:x]\n") }
        }
        val error = try {
            MediaParsers.parseLrc(text.toByteArray(StandardCharsets.UTF_8))
            null
        } catch (caught: IllegalArgumentException) {
            caught
        }
        assertNotNull(error)
        assertTrue(error?.message.orEmpty().contains("sətir sayı"))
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
    fun selectedMediaPathCheckRejectsTraversalSiblingAndSymlinkEscape() {
        val tempRoot = Files.createTempDirectory("html2mp4-selected-media").toFile()
        try {
            val selectedRoot = File(tempRoot, "selected-media").apply { mkdirs() }
            val valid = File(selectedRoot, "inside.mp3").apply { writeText("audio") }
            val outside = File(tempRoot, "outside.mp3").apply { writeText("outside") }
            val sibling = File(tempRoot, "selected-media-evil.mp3").apply { writeText("sibling") }

            assertTrue(isCanonicalFileWithinRoot(valid, selectedRoot))
            assertTrue(!isCanonicalFileWithinRoot(outside, selectedRoot))
            assertTrue(!isCanonicalFileWithinRoot(sibling, selectedRoot))
            assertTrue(!isCanonicalFileWithinRoot(selectedRoot, selectedRoot))

            val escapedLink = File(selectedRoot, "escape.mp3")
            runCatching { Files.createSymbolicLink(escapedLink.toPath(), outside.toPath()) }
                .onSuccess { assertTrue(!isCanonicalFileWithinRoot(escapedLink, selectedRoot)) }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun fxTypingScheduleIsMonotonicAndUsesUnicodeCodePoints() {
        val times = fxTypingTimes("@zo🔥n")
        assertEquals(5, times.size)
        assertTrue(times.zipWithNext().all { (a, b) -> b > a })
        assertEquals(1.30, times.last(), 0.000001)
        assertTrue(fxTypingTimes("").isEmpty())
    }

    @Test
    fun shortClipOutroClockMatchesHtmlWhileOverlayWaitsForIntro() {
        val short = ExactTimeline(
            ExportConfig(clipDurationSec = 1.8, fxIntroEnabled = true, fxOutroEnabled = true),
            1.8
        )
        assertEquals(0.0, short.outroStartAt, 0.000001)
        assertEquals(ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR, short.outroVisibleStartAt, 0.000001)
        assertEquals(0.0, short.outroActiveDurationSec, 0.000001)
        assertTrue(!short.isOutroFrame(1.79))

        val medium = ExactTimeline(
            ExportConfig(clipDurationSec = 2.5, fxIntroEnabled = true, fxOutroEnabled = true),
            2.5
        )
        assertEquals(0.0, medium.outroStartAt, 0.000001)
        assertEquals(ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR, medium.outroVisibleStartAt, 0.000001)
        assertEquals(0.09, medium.outroActiveDurationSec, 0.000001)
        assertTrue(!medium.isOutroFrame(2.40))
        assertTrue(medium.isOutroFrame(2.41))
        assertEquals(2.41, medium.outroLocalTime(2.41), 0.000001)

        val long = ExactTimeline(
            ExportConfig(clipDurationSec = 10.0, fxIntroEnabled = true, fxOutroEnabled = true),
            10.0
        )
        assertEquals(6.25, long.outroStartAt, 0.000001)
        assertEquals(6.25, long.outroVisibleStartAt, 0.000001)
        assertEquals(3.75, long.outroActiveDurationSec, 0.000001)
        assertEquals(0.0, long.outroLocalTime(6.25), 0.000001)

        val fallbackIntro = ExactTimeline(
            ExportConfig(clipDurationSec = 1.8, fxIntroEnabled = false, fxOutroEnabled = true),
            1.8
        )
        assertEquals(0.0, fallbackIntro.outroStartAt, 0.000001)
        assertEquals(ExactTimeline.FALLBACK_INTRO_DUR, fallbackIntro.outroVisibleStartAt, 0.000001)
        assertEquals(0.95, fallbackIntro.outroActiveDurationSec, 0.000001)
        assertEquals(0.85, fallbackIntro.outroLocalTime(0.85), 0.000001)
    }

    @Test
    fun shortClipOutroVisibilityIsStableAtThe616SecondCrossover() {
        val before = ExactTimeline(
            ExportConfig(clipDurationSec = 6.15, fxIntroEnabled = true, fxOutroEnabled = true),
            6.15
        )
        val crossover = ExactTimeline(
            ExportConfig(clipDurationSec = 6.16, fxIntroEnabled = true, fxOutroEnabled = true),
            6.16
        )
        assertEquals(2.41, before.outroVisibleStartAt, 0.000001)
        assertEquals(3.74, before.outroActiveDurationSec, 0.000001)
        assertEquals(2.41, crossover.outroVisibleStartAt, 0.000001)
        assertEquals(3.75, crossover.outroActiveDurationSec, 0.000001)
    }

    @Test
    fun backgroundVideoFrameSlotsFollowTheSixtyFpsExportClock() {
        assertEquals(0L, backgroundVideoFrameSlotUs(0.0, 12.0))
        assertEquals(16_666L, backgroundVideoFrameSlotUs(1.0 / 60.0, 12.0))
        assertEquals(33_333L, backgroundVideoFrameSlotUs(1.0 / 30.0, 12.0))
        assertEquals(33_333L, backgroundVideoFrameSlotUs(2.0 / 60.0, 12.0))
        assertEquals(0L, backgroundVideoFrameSlotUs(12.0, 12.0))
        assertEquals(16_666L, backgroundVideoFrameSlotUs(12.0 + 1.0 / 60.0, 12.0))
    }

    @Test
    fun introDissolveOpacityIsMonotonicAndEndsAtZero() {
        val timeline = ExactTimeline(ExportConfig(clipDurationSec = 5.0), 5.0)
        val values = (0..26).map { index ->
            timeline.introOpacity(ExactTimeline.INTRO_DUR + index * ExactTimeline.INTRO_DISSOLVE_DUR / 26.0)
        }
        assertTrue(values.zipWithNext().all { (a, b) -> b <= a + 0.000001f })
        assertEquals(1f, values.first(), 0.000001f)
        assertEquals(0f, values.last(), 0.000001f)
    }

    @Test
    fun id3v24AppliesUnsyncAndDataLengthIndicatorAndSkipsUnsupportedFrames() {
        fun synchsafe(value: Int): ByteArray = byteArrayOf(
            ((value ushr 21) and 0x7F).toByte(),
            ((value ushr 14) and 0x7F).toByte(),
            ((value ushr 7) and 0x7F).toByte(),
            (value and 0x7F).toByte()
        )
        fun frame(id: String, flags: Int, payload: ByteArray): ByteArray {
            val result = ByteArray(10 + payload.size)
            id.toByteArray(StandardCharsets.ISO_8859_1).copyInto(result, 0)
            synchsafe(payload.size).copyInto(result, 4)
            result[8] = (flags ushr 8).toByte()
            result[9] = flags.toByte()
            payload.copyInto(result, 10)
            return result
        }
        val invalidText = byteArrayOf(0) + "Wrong".toByteArray(StandardCharsets.ISO_8859_1)
        val compressed = frame("TIT2", 0x0008, invalidText)
        val encrypted = frame("TIT2", 0x0004, invalidText)
        val textAfterUnsync = byteArrayOf(0, 0xFF.toByte(), 0, 0xE0.toByte(), 0x42)
        val dliPayload = synchsafe(4) + textAfterUnsync
        val valid = frame("TIT2", 0x0003, dliPayload)
        val body = compressed + encrypted + valid
        val tag = ByteArray(10 + body.size)
        tag[0] = 'I'.code.toByte()
        tag[1] = 'D'.code.toByte()
        tag[2] = '3'.code.toByte()
        tag[3] = 4
        synchsafe(body.size).copyInto(tag, 6)
        body.copyInto(tag, 10)

        assertEquals("ÿàB", MediaParsers.parseId3(tag).title)
    }

    @Test
    fun audioClipStartSeekIsSkippedWhenTimelineStartsAtZero() {
        assertFalse(shouldSeekAudioClipStart(0L))
        assertTrue(shouldSeekAudioClipStart(1L))
        assertTrue(shouldSeekAudioClipStart(500_000L))
    }

    @Test
    fun muxSampleAllocationRejectsNegativeAndOversizedSamples() {
        assertTrue(isMuxSampleSizeSafe(8L * 1024L * 1024L))
        assertTrue(isMuxSampleSizeSafe(MAX_MUX_SAMPLE_BYTES))
        assertFalse(isMuxSampleSizeSafe(MAX_MUX_SAMPLE_BYTES + 1L))
        assertFalse(isMuxSampleSizeSafe(-1L))
        assertTrue(isMuxSampleEndOfTrack(-1L))
        assertTrue(isMuxSampleEndOfTrack(-4L))
        assertFalse(isMuxSampleEndOfTrack(0L))
    }

    @Test
    fun lrcPreviousLineIsNotSelectedAtClipStart() {
        assertTrue(!shouldUsePreviousLrcLine(1, 0.0, 0.0, 0.05, 0.0, 2.15, 0.21))
        assertTrue(shouldUsePreviousLrcLine(1, 3.8, 4.0, 4.05, 0.0, 2.15, 0.21))
        assertTrue(shouldUsePreviousLrcLine(1, 9.8, 10.2, 10.5, 10.0, 2.15, 0.21))
        assertFalse(shouldUsePreviousLrcLine(1, 3.8, 4.0, 4.0, 4.0, 2.15, 0.21))
        assertFalse(shouldUsePreviousLrcLine(1, 3.8, 4.0, 6.35, 4.0, 2.15, 0.21))
        assertTrue(!shouldUsePreviousLrcLine(1, 3.8, 4.0, 6.37, 4.0, 2.15, 0.21))
        assertTrue(!shouldUsePreviousLrcLine(0, 0.0, 0.0, 0.05, 0.0, 2.15, 0.21))
    }

    @Test
    fun hdrDecoderNegotiationPrefersSdrAndFallsBackToGlesToneMapping() {
        assertTrue(HdrToneMapping.isHdrTransfer(HdrToneMapping.TRANSFER_PQ))
        assertTrue(HdrToneMapping.isHdrTransfer(HdrToneMapping.TRANSFER_HLG))
        assertTrue(!HdrToneMapping.isHdrTransfer(HdrToneMapping.TRANSFER_SDR))
        assertTrue(HdrToneMapping.shouldRequestSdr(31, HdrToneMapping.TRANSFER_PQ))
        assertTrue(!HdrToneMapping.shouldRequestSdr(30, HdrToneMapping.TRANSFER_HLG))
        assertTrue(!HdrToneMapping.shouldToneMap(6, 3, false))
        assertTrue(!HdrToneMapping.shouldToneMap(7, null, true))
        assertTrue(HdrToneMapping.shouldToneMap(6, null, false))
        assertTrue(HdrToneMapping.shouldToneMap(7, 7, true))
    }

    @Test
    fun hdrTransferFunctionsAreFiniteMonotonicAndToneMappedToSdrRange() {
        val values = listOf(0.0, 0.1, 0.25, 0.5, 0.75, 1.0)
        val pq = values.map(HdrToneMapping::pqEotfNits)
        val hlg = values.map(HdrToneMapping::hlgEotfNits)
        assertTrue(pq.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(hlg.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(0.0, pq.first(), 1e-9)
        assertEquals(10_000.0, pq.last(), 0.1)
        assertEquals(0.0, hlg.first(), 1e-9)
        assertTrue(hlg.last() in 990.0..1_010.0)
        val mapped = listOf(0.0, 25.0, 100.0, 400.0, 1_000.0, 10_000.0)
            .map(HdrToneMapping::mapNitsToSdrLinear)
        assertTrue(mapped.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(mapped.all { it in 0.0..1.0 })
        assertEquals(0.0, mapped.first(), 1e-9)
    }

    @Test
    fun hlgOotfUsesBt2100LuminanceAndSystemGammaLikeGlesShader() {
        val neutral = 0.25
        val neutralNits = HdrToneMapping.hlgOotfRgbNits(neutral, neutral, neutral, 6)
        val expectedNeutral = HdrToneMapping.hlgOotfLuminanceNits(neutral)
        assertEquals(expectedNeutral, neutralNits[0], 1e-8)
        assertEquals(expectedNeutral, neutralNits[1], 1e-8)
        assertEquals(expectedNeutral, neutralNits[2], 1e-8)

        val red = 0.72
        val green = 0.31
        val blue = 0.12
        val rec2020Luma = red * HdrToneMapping.REC2020_LUMA_R +
            green * HdrToneMapping.REC2020_LUMA_G + blue * HdrToneMapping.REC2020_LUMA_B
        val expectedGain = rec2020Luma.pow(0.2) * 1_000.0
        val rec2020 = HdrToneMapping.hlgOotfRgbNits(red, green, blue, 6)
        assertEquals(red * expectedGain, rec2020[0], 1e-8)
        assertEquals(green * expectedGain, rec2020[1], 1e-8)
        assertEquals(blue * expectedGain, rec2020[2], 1e-8)

        val rec709Luma = red * HdrToneMapping.REC709_LUMA_R +
            green * HdrToneMapping.REC709_LUMA_G + blue * HdrToneMapping.REC709_LUMA_B
        val rec709 = HdrToneMapping.hlgOotfRgbNits(red, green, blue, 1)
        assertEquals(red * rec709Luma.pow(0.2) * 1_000.0, rec709[0], 1e-8)
    }

    @Test
    fun hdrToneMappingPreservesColorAboveReferenceWhite() {
        val mapped = HdrToneMapping.mapRgbNitsToSdrLinear(600.0, 360.0, 200.0)
        assertTrue(mapped.all { it in 0.0..1.0 })
        assertTrue("HDR red channel must remain above green", mapped[0] > mapped[1])
        assertTrue("HDR green channel must remain above blue", mapped[1] > mapped[2])
        assertTrue("HDR mapping must not collapse chroma to gray", mapped[0] - mapped[2] > 0.05)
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
    fun decoderCursorDoesNotAccumulateTruncated44100HzAacPtsDrift() {
        val rate = 44_100
        val framesPerBuffer = 1_024
        var decodedFrames = 0L
        var cursorUs = Double.NaN
        repeat(240) {
            val ptsUs = (decodedFrames.toDouble() * 1_000_000.0 / rate).toLong()
            val startUs = AudioPcmMath.adjustBufferStartUs(ptsUs, cursorUs, rate)
            val endUs = startUs + framesPerBuffer.toDouble() * 1_000_000.0 / rate
            cursorUs = AudioPcmMath.advanceCursorUs(cursorUs, endUs)
            decodedFrames += framesPerBuffer
        }
        val expectedUs = decodedFrames.toDouble() * 1_000_000.0 / rate
        assertEquals(expectedUs, cursorUs, 2.0)
    }

    @Test
    fun sevenPointOneFoldDownHasHeadroomForAllActiveChannelWeights() {
        val leftDivisor = AudioPcmMath.foldDownDivisor(8, right = false)
        val rightDivisor = AudioPcmMath.foldDownDivisor(8, right = true)
        val activePeak = 1f + 0.70710678f + 2f * 0.70710678f
        assertEquals(activePeak, leftDivisor, 0.0001f)
        assertEquals(activePeak, rightDivisor, 0.0001f)
        assertTrue(activePeak / leftDivisor <= 1f)
        assertTrue(activePeak / rightDivisor <= 1f)
    }

    @Test
    fun previewClipStartLimitMatchesTheValidatedExportLimit() {
        assertEquals(36_000.0, MAX_PREVIEW_CLIP_START_SEC, 0.0)
        assertTrue(isValidExportClipStartSec(MAX_PREVIEW_CLIP_START_SEC))
        assertFalse(isValidExportClipStartSec(MAX_PREVIEW_CLIP_START_SEC + 0.01))
    }

    @Test
    fun exportMetadataTrimsControlsRejectsLongClipStartAndRestoresDefaultTitle() {
        assertEquals("Title", trimAndValidateText("   Title   ", 5, "Musiqi adı"))
        assertTrue(runCatching {
            trimAndValidateText(" 123456 ", 5, "Musiqi adı")
        }.isFailure)
        assertEquals("A B C", trimAndValidateText("A\u0000B\nC", 10, "Sənətçi adı"))

        assertEquals("Midnight Echoes", defaultExportTitle(""))
        assertTrue(isValidExportClipStartSec(36_000.0))
        assertFalse(isValidExportClipStartSec(36_000.01))
    }

    @Test
    fun accentExtractionUsesSaturatedHueBinsAndRejectsNeutralPixels() {
        val warmRed = IntArray(48 * 48) { 0xFFDC3C32.toInt() }
        val palette = MediaParsers.extractAccentFromPixels(warmRed)
        assertNotNull(palette)
        assertTrue(palette!!.ar[0] > palette.ar[1])
        assertTrue(palette.ar[0] > palette.ar[2])
        assertEquals(3, palette.vec.size)

        val neutral = IntArray(48 * 48) { 0xFF777777.toInt() }
        assertNull(MediaParsers.extractAccentFromPixels(neutral))
    }

    @Test
    fun defaultCoverUsesHtmlVignetteFocusAndAddsRgbFilmGrain() {
        val geometry = defaultCoverVignetteGeometry(100)
        assertEquals(50f, geometry[0], 0.0f)
        assertEquals(44f, geometry[1], 0.0f)
        assertEquals(14f, geometry[2], 0.0f)
        assertEquals(50f, geometry[3], 0.0f)
        assertEquals(50f, geometry[4], 0.0f)
        assertEquals(76f, geometry[5], 0.0f)

        val pixels = intArrayOf(0xFF646464.toInt(), 0x80646464.toInt())
        var calls = 0
        applyDefaultCoverFilmGrain(pixels) {
            calls++
            if (calls % 2 == 1) 0.9 else 0.1
        }
        assertEquals(0xFF686868.toInt(), pixels[0])
        assertEquals(0x80606060.toInt(), pixels[1])
    }

    @Test
    fun fallbackIntroUsesTenCssPixelsForPortraitLrcAndTwelveForClassic() {
        assertEquals(10.0, fallbackIntroOffsetYCss(VideoFormatMode.PORTRAIT_916, hasLrc = true), 0.0)
        assertEquals(12.0, fallbackIntroOffsetYCss(VideoFormatMode.PORTRAIT_916, hasLrc = false), 0.0)
        assertEquals(10.0, fallbackIntroOffsetYCss(VideoFormatMode.LANDSCAPE_169, hasLrc = false), 0.0)
        val lrcTransform = fallbackIntroStageTransformAt(0.0, VideoFormatMode.PORTRAIT_916, hasLrc = true)
        val classicTransform = fallbackIntroStageTransformAt(0.0, VideoFormatMode.PORTRAIT_916, hasLrc = false)
        assertEquals(10f, lrcTransform.offsetYCss, 0.0001f)
        assertEquals(12f, classicTransform.offsetYCss, 0.0001f)
    }

    @Test
    fun introKeepsFirstLyricVisibleWhenMultipleLinesOccurDuringIntro() {
        val lines = listOf(
            LyricLine(0.0, "first"),
            LyricLine(0.7, "second"),
            LyricLine(1.4, "third"),
            LyricLine(3.0, "fourth"),
            LyricLine(4.2, "fifth")
        )
        assertEquals(0, lrcPreviousLineIndex(lines, 2, 1.5, 0.0, 2.15))
        assertEquals(0, lrcPreviousLineIndex(lines, 3, 3.05, 0.0, 2.15))
        assertTrue(shouldUsePreviousLrcLine(3, lines[0].timeSec, lines[3].timeSec, 3.05, 0.0, 2.15, 0.21))
        assertFalse(shouldUsePreviousLrcLine(3, lines[0].timeSec, lines[3].timeSec, 3.22, 0.0, 2.15, 0.21))
        assertEquals(3, lrcPreviousLineIndex(lines, 4, 4.2, 0.0, 2.15))
    }

    @Test
    fun lrcPreviousLineIndexReturnsNullWhenFirstLyricStartsAfterClipStart() {
        val lines = listOf(
            LyricLine(2.0, "intro-hidden first"),
            LyricLine(3.0, "active")
        )
        assertNull(lrcPreviousLineIndex(lines, 1, 3.05, 1.0, 2.15))
    }

    @Test
    fun lrcPreviousLineIndexReturnsLatestLineVisibleAtClipStartAfterIntroHiddenRows() {
        val lines = listOf(
            LyricLine(0.0, "visible first"),
            LyricLine(0.6, "visible second"),
            LyricLine(1.5, "hidden during intro"),
            LyricLine(3.2, "active post-intro"),
            LyricLine(4.5, "next")
        )
        assertEquals(1, lrcPreviousLineIndex(lines, 3, 3.25, 1.0, 2.15))
    }

    @Test
    fun lrcGlyphBoundsOffsetScalesWithWordEntranceProgress() {
        assertEquals(5.4f, scaleLrcGlyphOffset(10f, 0.54f), 0.0001f)
        assertEquals(10f, scaleLrcGlyphOffset(10f, 1f), 0.0001f)
    }

    @Test
    fun defaultCoverVignetteUsesTwoCircleGradientEndpoints() {
        val stops = defaultCoverVignetteStopPositions()
        assertEquals(2, stops.size)
        assertEquals(0f, stops[0], 0f)
        assertEquals(1f, stops[1], 0f)
        val geometry = defaultCoverVignetteGeometry(1000)
        assertEquals(140f, geometry[2], 0.0001f)
        assertEquals(760f, geometry[5], 0.0001f)
    }

    @Test
    fun lrcParserPositiveAndNegativeOffsetsClampAtZeroLikeReference() {
        val positive = MediaParsers.parseLrc(
            "[offset:+250]\n[00:01.25]Positive".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(1.50, positive.single().timeSec, 0.000001)

        val negative = MediaParsers.parseLrc(
            "[offset:-2500]\n[00:01.25]Negative".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(0.0, negative.single().timeSec, 0.000001)
    }

    @Test
    fun backgroundVideoMagicBytesUseFtypBrandsAndRejectImageContainers() {
        fun ftyp(major: String, compatible: List<String> = emptyList()): ByteArray {
            require(major.length == 4 && compatible.all { it.length == 4 })
            require(compatible.size <= 12)
            val header = ByteArray(64)
            header[3] = 64
            "ftyp".toByteArray(StandardCharsets.US_ASCII).copyInto(header, 4)
            major.toByteArray(StandardCharsets.US_ASCII).copyInto(header, 8)
            byteArrayOf(0, 0, 0, 0).copyInto(header, 12)
            compatible.joinToString("").toByteArray(StandardCharsets.US_ASCII).copyInto(header, 16)
            return header
        }
        listOf("avif", "avis", "heic", "heix", "hevc", "hevx", "mif1", "msf1", "heif")
            .forEach { assertFalse("$it is an image format", isVideoMagicBytes(ftyp(it))) }
        assertTrue(isVideoMagicBytes(ftyp("isom", listOf("mp42"))))
        assertTrue(isVideoMagicBytes(ftyp("qt  ")))
        assertTrue(isVideoMagicBytes(ftyp("M4V ")))
        assertTrue(isVideoMagicBytes(ftyp("isom", List(11) { "xxxx" } + "mp42")))
        assertFalse(isVideoMagicBytes(ftyp("isom", listOf("avif", "mp42"))))
        assertFalse(isVideoMagicBytes(ftyp("mif1", listOf("isom", "mp42"))))
        val avifOutsideFtyp = ftyp("xxxx", listOf("avif")).apply { this[3] = 16 }
        val mif1OutsideFtyp = ftyp("xxxx", listOf("mif1")).apply { this[3] = 16 }
        val videoOutsideFtyp = ftyp("xxxx", listOf("mp42")).apply { this[3] = 16 }
        assertFalse(isVideoMagicBytes(avifOutsideFtyp))
        assertFalse(isVideoMagicBytes(mif1OutsideFtyp))
        assertFalse(isVideoMagicBytes(videoOutsideFtyp))
        assertTrue(isVideoMagicBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())))
        assertTrue(isVideoMagicBytes(byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0, 0, 0, 0, 'A'.code.toByte(), 'V'.code.toByte(), 'I'.code.toByte(), ' '.code.toByte()
        )))
        assertFalse(isVideoMagicBytes(byteArrayOf(0, 0, 0, 0, 1, 2, 3, 4)))
    }

    @Test
    fun referenceBackdropBlurUsesQuarterResolutionAt1080pWithThreeSigmaCoverage() {
        assertEquals(4, referenceBackdropDownsampleFactor(1920, 1080))
        assertEquals(4, referenceBackdropDownsampleFactor(1080, 1920))
        assertEquals(2, referenceBackdropDownsampleFactor(1280, 720))
        val sigma = gaussianBlurSigmaInTargetPixels(14f, 3f, 4)
        val step = gaussianBlurTapStep(sigma)
        assertEquals(10.5f, sigma, 0.0001f)
        assertEquals(0.75f, step, 0.0001f)
        val tapRadius = kotlin.math.ceil(3.0 * sigma / step).toInt()
        assertEquals(42, tapRadius)
        assertTrue(tapRadius <= 144)
        assertTrue(tapRadius * step >= 3f * sigma)
        assertEquals(12f, gaussianBlurSigmaInTargetPixels(12f, 1f, 1), 0.0001f)
        assertEquals(14f, gaussianBlurSigmaInTargetPixels(14f, 1f, 1), 0.0001f)
        assertEquals(28f, gaussianBlurSigmaInTargetPixels(28f, 1f, 1), 0.0001f)
        assertEquals(6f, gaussianShadowSigmaInTargetPixels(12f, 1f, 1), 0.0001f)
        assertEquals(7f, gaussianShadowSigmaInTargetPixels(14f, 1f, 1), 0.0001f)
    }

    @Test
    fun fallbackIntroUsesUnifiedFboOnlyDuringFallbackWindow() {
        assertFalse(isUnifiedFallbackIntro(true, 0.2))
        assertFalse(isUnifiedFallbackIntro(false, -0.01))
        assertTrue(isUnifiedFallbackIntro(false, 0.0))
        assertTrue(isUnifiedFallbackIntro(false, 0.8499))
        assertFalse(isUnifiedFallbackIntro(false, ExactTimeline.FALLBACK_INTRO_DUR))
    }

    @Test
    fun highResolutionLrcShadowUsesHalfResolutionRasterLayer() {
        assertEquals(1f, lrcShadowRasterScale(2.99f), 0.0001f)
        assertEquals(0.5f, lrcShadowRasterScale(3f), 0.0001f)
        assertEquals(0.5f, lrcShadowRasterScale(6f), 0.0001f)
        assertTrue(lrcGlyphTexturePaddingPx(3f) >= 100)
    }

    @Test
    fun vbrDecodedDurationOverridesMetadataOnlyWhenDifferenceIsMaterial() {
        assertEquals(0.12, audioDurationToleranceSec(100.0), 0.000001)
        assertEquals(0.5, audioDurationToleranceSec(3_600.0), 0.000001)
        assertFalse(shouldReconcileDecodedAudioDuration(0.0, 100.0, 100.1))
        assertTrue(shouldReconcileDecodedAudioDuration(0.0, 100.0, 101.0))
        assertFalse(shouldReconcileDecodedAudioDuration(30.0, 100.0, 101.0))
        assertFalse(shouldReconcileDecodedAudioDuration(0.0, Double.NaN, 101.0))
        assertFalse(shouldReconcileDecodedAudioDuration(0.0, 100.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun gaussianBlurPairedTapStepRetainsThreeSigmaWithinOneTargetPixel() {
        for (sigma in listOf(0.5f, 4f, 12f, 21f, 36f, 48f)) {
            val step = gaussianBlurTapStep(sigma)
            assertTrue("step must be <= 1 target px for sigma=$sigma", step <= 1f)
            assertTrue("144 taps must span at least 3 sigma for sigma=$sigma", step * 144f + 0.0001f >= 3f * sigma)
        }
    }

    @Test
    fun lrcZoomProgressIsPurelyDerivedFromTimeAndAvailableMusic() {
        assertEquals(0f, lrcZoomProgressAt(0.0, 20.0), 0.0001f)
        assertEquals(1f, lrcZoomProgressAt(1.1, 20.0), 0.0001f)
        assertEquals(1f, lrcZoomProgressAt(10.0, 20.0), 0.0001f)
        assertTrue(lrcZoomProgressAt(20.26, 20.0) > 0f)
        assertEquals(0f, lrcZoomProgressAt(21.1, 20.0), 0.0001f)
        assertEquals(0f, lrcZoomProgressAt(5.0, 0.0), 0.0001f)
        assertEquals(
            ExactTimeline.cubicBezier(0.5 / 1.1, 0.2, 0.75, 0.2, 1.0).toFloat(),
            lrcZoomProgressAt(0.5, 0.5),
            0.0001f
        )
        assertTrue(lrcZoomProgressAt(0.76, 0.5) > 0f)
        assertEquals(0f, lrcZoomProgressAt(1.6, 0.5), 0.0001f)
    }

    @Test
    fun lrcLongSingleWordBreaksToMultipleMeasuredChunks() {
        val chunks = breakLongLrcWord("supercalifragilistic", 40f) { it.length * 10f }
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length * 10f <= 40f })
        assertEquals("supercalifragilistic", chunks.joinToString(separator = ""))
    }

    @Test
    fun exactTimelineNormalizesNaNAndInfinityInputsToFiniteValues() {
        val timeline = ExactTimeline(
            ExportConfig(
                clipStartSec = Double.NaN,
                clipDurationSec = Double.POSITIVE_INFINITY
            ),
            Double.NEGATIVE_INFINITY
        )
        assertEquals(0.0, timeline.config.clipStartSec, 0.0)
        assertEquals(0.0, timeline.config.clipDurationSec, 0.0)
        assertEquals(0.0, timeline.trackDurationSec, 0.0)
        assertTrue(timeline.safeClipStartSec.isFinite())
        assertTrue(timeline.availableMusicSec.isFinite())
        assertTrue(timeline.sequenceDurationSec.isFinite())
    }

    @Test
    fun referenceFontWeightsUseAndroidChromeSystemUiFamiliesAndBoundedCache() {
        assertEquals(AndroidSystemFontSpec("sans-serif-light", 300), androidSystemFontSpec(300))
        assertEquals(AndroidSystemFontSpec("sans-serif", 400), androidSystemFontSpec(400))
        assertEquals(AndroidSystemFontSpec("sans-serif-medium", 500), androidSystemFontSpec(500))
        assertEquals(AndroidSystemFontSpec("sans-serif-medium", 600), androidSystemFontSpec(600))
        assertEquals(AndroidSystemFontSpec("sans-serif", 700), androidSystemFontSpec(700))
        assertEquals(AndroidSystemFontSpec("sans-serif", 900), androidSystemFontSpec(1200))

        val boundedCache = ReferenceTypefaceLruCache<String>(2)
        assertEquals("one", boundedCache.getOrPut(1) { "one" })
        assertEquals("two", boundedCache.getOrPut(2) { "two" })
        assertEquals("one", boundedCache.getOrPut(1) { "unused" })
        boundedCache.getOrPut(3) { "three" }
        assertEquals(2, boundedCache.size())
        assertEquals("one", boundedCache.getOrPut(1) { "unused" })
        assertEquals("three", boundedCache.getOrPut(3) { "unused" })

        val sharedCache = ReferenceTypefaceLruCache<Any>(1)
        var created = 0
        val first = sharedCache.getOrPut(0) {
            created++
            Any()
        }
        val second = sharedCache.getOrPut(0) {
            created++
            Any()
        }
        assertSame(first, second)
        assertEquals(1, created)
        assertEquals(1, sharedCache.size())
    }

    @Test
    fun cfrTimestampValidationAcceptsConstantOffsetButRejectsStepJitter() {
        val cfrWithOffset = LongArray(120) { it * 1_000_000L / 60L + 8_000_000L }
        assertTrue(validateCfrFrameTimestampSteps(cfrWithOffset, cfrWithOffset.size))
        val jittered = cfrWithOffset.copyOf()
        jittered[60] += 8_000L
        assertFalse(validateCfrFrameTimestampSteps(jittered, jittered.size))
        assertFalse(validateCfrFrameTimestampSteps(longArrayOf(0L, 16_667L, 16_667L), 3))
    }

    @Test
    fun transportGlyphMorphReversesSmoothlyAcrossSilentTail() {
        val atTailStart = TransportGlyphTransition.playOpacity(
            5.0, 0.8f, true, 0.0
        )
        val afterTail = TransportGlyphTransition.playOpacity(
            5.2, 0.8f, true, 0.20
        )
        val scaleStart = TransportGlyphTransition.playScale(
            5.0, 0.8f, true, 0.0
        )
        val scaleEnd = TransportGlyphTransition.playScale(
            5.26, 0.8f, true, 0.26
        )
        assertEquals(1f, atTailStart, 0.001f)
        assertEquals(0f, afterTail, 0.001f)
        assertEquals(1f, scaleStart, 0.001f)
        assertEquals(0f, scaleEnd, 0.001f)
        val silentProgress = 0.13 / 0.26
        val silentBezier = ExactTimeline.cubicBezier(
            silentProgress, 0.22, 1.35, 0.36, 1.0, coerceY = false
        ).toFloat()
        assertEquals(
            1f - silentBezier,
            TransportGlyphTransition.playScale(5.0, 0.8f, true, 0.13),
            0.0001f
        )
    }

    @Test
    fun rippleOutOpacityMatchesCssFadeInAndFadeOutWaypoints() {
        assertEquals(0f, rippleOutAlpha(0.0), 0.0001f)
        assertEquals(0.66f, rippleOutAlpha(0.12), 0.0001f)
        val halfwayFade = ExactTimeline.cubicBezier((0.50 - 0.12) / 0.88, 0.0, 0.0, 0.58, 1.0)
        assertEquals((0.66 * (1.0 - halfwayFade)).toFloat(), rippleOutAlpha(0.50), 0.0001f)
        assertEquals(0f, rippleOutAlpha(1.0), 0.0001f)
    }

    @Test
    fun pcmBuffersBeforeClipStillCaptureHistoryAndTimestampGapsAreInactive() {
        assertTrue(shouldSkipPcmBufferBeforeClip(100_000.0, 200_000L))
        assertFalse(shouldSkipPcmBufferBeforeClip(250_000.0, 200_000L))

        val history = PcmSampleHistory()
        val bufferEndsBeforeClip = shouldSkipPcmBufferBeforeClip(100_000.0, 200_000L)
        if (bufferEndsBeforeClip) {
            history.capture(10) { frame, _ -> (frame + 1).toFloat() }
        }
        assertEquals((3..10).map { it.toFloat() }, history.samplesForChannel(0).toList())

        assertFalse(isPcmSampleActive(timestampGap = true, silentTail = false))
        assertFalse(isPcmSampleActive(timestampGap = false, silentTail = true))
        assertTrue(isPcmSampleActive(timestampGap = false, silentTail = false))
    }

    @Test
    fun stereoFoldDownSupportsQuadAndSurroundLayouts() {
        fun folded(channels: List<Float>, right: Boolean): Float =
            AudioPcmMath.foldDownStereo(channels.size, right) { channels[it] }

        val quad = listOf(1f, 2f, 3f, 4f)
        val quadDivisor = 1f + 0.70710678f
        assertEquals((1f + 3f * 0.70710678f) / quadDivisor, folded(quad, false), 0.00001f)
        assertEquals((2f + 4f * 0.70710678f) / quadDivisor, folded(quad, true), 0.00001f)

        val three = listOf(1f, 2f, 3f)
        assertEquals(
            (1f + 3f * 0.70710678f) / AudioPcmMath.foldDownDivisor(3, false),
            folded(three, false), 0.00001f
        )
        val five = listOf(1f, 2f, 3f, 4f, 5f)
        val six = five + 6f
        val seven = six + 7f
        val eight = seven + 8f
        assertEquals(
            (1f + 3f * 0.70710678f + 4f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(5, false),
            folded(five, false), 0.00001f
        )
        assertEquals(
            (2f + 3f * 0.70710678f + 5f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(5, true),
            folded(five, true), 0.00001f
        )
        assertEquals(
            (1f + 3f * 0.70710678f + 5f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(6, false),
            folded(six, false), 0.00001f
        )
        assertEquals(
            (2f + 3f * 0.70710678f + 6f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(6, true),
            folded(six, true), 0.00001f
        )
        assertEquals(
            (1f + 3f * 0.70710678f + 5f * 0.5f + 6f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(7, false),
            folded(seven, false), 0.00001f
        )
        assertEquals(
            (2f + 3f * 0.70710678f + 5f * 0.5f + 7f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(7, true),
            folded(seven, true), 0.00001f
        )
        assertEquals(
            (1f + 3f * 0.70710678f + 5f * 0.70710678f + 7f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(8, false),
            folded(eight, false), 0.00001f
        )
        assertEquals(
            (2f + 3f * 0.70710678f + 6f * 0.70710678f + 8f * 0.70710678f) /
                AudioPcmMath.foldDownDivisor(8, true),
            folded(eight, true), 0.00001f
        )
    }

    @Test
    fun pcmHistoryRetainsEightSamplesAndShiftsShortBuffersWithoutLosingOldFrames() {
        val history = PcmSampleHistory()
        history.capture(10) { frame, channel -> (frame + channel * 100).toFloat() }
        assertEquals((2..9).map { it.toFloat() }, history.samplesForChannel(0).toList())
        assertEquals((102..109).map { it.toFloat() }, history.samplesForChannel(1).toList())
        history.capture(3) { frame, channel -> (200 + frame + channel * 100).toFloat() }
        assertEquals(listOf(5f, 6f, 7f, 8f, 9f, 200f, 201f, 202f), history.samplesForChannel(0).toList())
        assertEquals(listOf(105f, 106f, 107f, 108f, 109f, 300f, 301f, 302f), history.samplesForChannel(1).toList())
    }

    @Test
    fun cubicResamplingUsesFourPreviousSamplesAcrossDecoderBufferBoundary() {
        val history = PcmSampleHistory()
        history.capture(4) { frame, _ -> (frame + 1).toFloat() }
        val nextBuffer = floatArrayOf(5f, 6f, 7f, 8f)
        val actual = AudioPcmMath.resample(
            0.25, nextBuffer.size, 48_000, history.samplesForChannel(0)
        ) { nextBuffer[it] }
        val expected = AudioPcmMath.cubicHermite(4f, 5f, 6f, 7f, 0.25f)
        assertEquals(expected, actual, 0.000001f)
    }

    @Test
    fun lrcAdjacentLinesHiddenDuringIntroDoNotCreatePhantomExit() {
        assertFalse(shouldUsePreviousLrcLine(1, 0.40, 1.25, 2.15, 0.0, 2.15, 0.21))
        assertTrue(shouldUsePreviousLrcLine(1, 0.0, 2.30, 2.35, 0.0, 2.15, 0.21))
    }

    @Test
    fun lrcTextureCacheEvictsByBytesAndPreservesAccessOrder() {
        val cache = ByteBoundedLruCache<String, Int>(10L) { it.toLong() }
        cache.put("a", 4)
        cache.put("b", 4)
        assertEquals(4, cache.get("a"))
        val evicted = cache.put("c", 5)
        assertEquals(listOf(4), evicted)
        assertEquals(2, cache.size)
        assertEquals(9L, cache.currentBytes)
        assertEquals(null, cache.get("b"))
        assertEquals(5, cache.get("c"))
    }

    @Test
    fun lrcTextureCacheReturnsOversizedGlyphWithoutEvictingExistingEntries() {
        val cache = ByteBoundedLruCache<String, Int>(4L) { it.toLong() }
        cache.put("kept", 3)
        val discarded = cache.put("too-large", 5)
        assertEquals(listOf(5), discarded)
        assertEquals(3, cache.get("kept"))
        assertEquals(null, cache.get("too-large"))
        assertEquals(3L, cache.currentBytes)
        assertEquals(1, cache.size)
    }

    @Test
    fun lrcTexturePaddingTracksScaledGaussianShadowExtent() {
        assertTrue(lrcGlyphTexturePaddingPx(1f) >= 8)
        assertTrue(lrcGlyphTexturePaddingPx(3f) > lrcGlyphTexturePaddingPx(1f))
    }

    @Test
    fun lrcFallbackIntroBoundsIncludeArtworkMetadataAndVisibleLyricZone() {
        val bounds = lrcFallbackIntroBounds(
            artLeft = 10f, artTop = 20f, artRight = 110f, artBottom = 120f,
            metaLeft = 15f, metaTop = 125f, metaRight = 105f, metaBottom = 160f,
            lyricLeft = 4f, lyricTop = 165f, lyricRight = 116f, lyricBottom = 210f
        )
        assertEquals(4f, bounds.left, 0f)
        assertEquals(20f, bounds.top, 0f)
        assertEquals(116f, bounds.right, 0f)
        assertEquals(210f, bounds.bottom, 0f)
    }

    @Test
    fun hardwareVideoBackgroundStaysUprightWhileBitmapsAreFlipped() {
        assertEquals(0f, backgroundTextureFlipY(isHardwareVideo = true), 0f)
        assertEquals(1f, backgroundTextureFlipY(isHardwareVideo = false), 0f)
    }

    @Test
    fun muxVideoPresentationTimesAreRebasedToFirstVideoSample() {
        assertEquals(0L, rebaseMuxVideoPtsToOrigin(1_500_000L, 1_500_000L))
        assertEquals(133_333L, rebaseMuxVideoPtsToOrigin(1_633_333L, 1_500_000L))
        assertEquals(0L, rebaseMuxVideoPtsToOrigin(0L, 1_500_000L))
    }

    @Test
    fun emptyVideoEosBufferIsIdentifiedWithoutHoldingAnOutputIndex() {
        assertTrue(isEmptyVideoEosBuffer(0, true))
        assertFalse(isEmptyVideoEosBuffer(0, false))
        assertFalse(isEmptyVideoEosBuffer(12, true))
    }

    @Test
    fun audioDecodeTimeoutScalesForLongExportsAndKeepsBounds() {
        assertEquals(180_000L, audioDecodeTotalTimeoutMs(0.0))
        assertEquals(180_000L, audioDecodeTotalTimeoutMs(60.0))
        assertEquals(2_700_000L, audioDecodeTotalTimeoutMs(1_800.0))
        assertEquals(5_400_000L, audioDecodeTotalTimeoutMs(3_600.0))
        assertEquals(5_400_000L, audioDecodeTotalTimeoutMs(10_000.0))
    }

    @Test
    fun zeroDurationPreviewAnalysisUsesTrackAwareTenMinuteCap() {
        assertEquals(600.0, effectivePreviewAnalysisDurationSec(0.0, 1_800.0, 30.0), 0.0001)
        assertEquals(300.0, effectivePreviewAnalysisDurationSec(0.0, 320.0, 20.0), 0.0001)
        assertEquals(90.0, effectivePreviewAnalysisDurationSec(90.0, 320.0, 20.0), 0.0001)
        assertEquals(0.0, effectivePreviewAnalysisDurationSec(0.0, 0.0, 0.0), 0.0001)
        assertEquals(0.0, effectivePreviewAnalysisDurationSec(0.0, 0.0, 30.0), 0.0001)
        assertFalse(shouldPadPreviewAfterDecoderEos(0.0))
        assertFalse(shouldPadPreviewAfterDecoderEos(Double.NaN))
        assertTrue(shouldPadPreviewAfterDecoderEos(1.0))
        assertEquals(600L * ExactTimeline.AUDIO_SAMPLE_RATE, previewAnalysisMaxSamples())
        assertEquals(previewAnalysisMaxSamples(), previewAnalysisMaxSamples())
    }

    @Test
    fun manualVideoRotationIsNotAppliedTwiceWhenSurfaceTransformContainsIt() {
        assertEquals(0f, resolveManualVideoRotation(90, true), 0f)
        assertEquals(90f, resolveManualVideoRotation(450, false), 0f)
        assertEquals(180f, resolveManualVideoRotation(-180, false), 0f)
        assertEquals(270f, resolveManualVideoRotation(270, false), 0f)
    }

    @Test
    fun manual180DegreeSurfaceTransformDoesNotApplyRotationTwice() {
        val transform = floatArrayOf(-1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 1f)
        assertEquals(0f, resolveManualVideoRotation(180, transform), 0f)
    }

    @Test
    fun manualQuarterTurnsRespectSurfaceTextureRotationAndYFlip() {
        assertEquals(90f, resolveManualVideoRotation(90, false), 0f)
        assertEquals(180f, resolveManualVideoRotation(180, false), 0f)
        assertEquals(270f, resolveManualVideoRotation(270, false), 0f)

        val surfaceYFlip = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 1f
        )
        assertEquals(90f, resolveManualVideoRotation(90, surfaceYFlip), 0f)
        assertEquals(270f, resolveManualVideoRotation(270, surfaceYFlip), 0f)

        val surface90WithYFlip = floatArrayOf(
            0f, 1f, 0f, 0f,
            1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 1f
        )
        val surface270WithYFlip = floatArrayOf(
            0f, -1f, 0f, 0f,
            -1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f, 0f, 0f, 1f
        )
        assertEquals(0f, resolveManualVideoRotation(90, surface90WithYFlip), 0f)
        assertEquals(0f, resolveManualVideoRotation(270, surface270WithYFlip), 0f)
    }

    @Test
    fun hdrMissingOutputTransferDoesNotTreatAnEchoedRequestAsConfirmedSdr() {
        assertEquals(
            6,
            HdrToneMapping.resolveOutputTransfer(6, null)
        )
        assertEquals(3, HdrToneMapping.resolveOutputTransfer(6, 3))
    }

    @Test
    fun transportGlyphPlayShrinksAndPauseGrows() {
        assertEquals(1f, TransportGlyphScale.play(0f), 0.0001f)
        assertEquals(0.65f, TransportGlyphScale.play(1f), 0.0001f)
        assertEquals(0.65f, TransportGlyphScale.pause(0f), 0.0001f)
        assertEquals(1f, TransportGlyphScale.pause(1f), 0.0001f)
        assertEquals(0.5275f, TransportGlyphScale.play(1.35f), 0.0001f)
        assertEquals(1.1225f, TransportGlyphScale.pause(1.35f), 0.0001f)
    }

    @Test
    fun glyphTransitionsMatchCssTimingAndKeepScaleOvershoot() {
        assertEquals(1f, TransportGlyphTransition.playOpacity(0.20, 1f, false), 0.0001f)
        assertTrue(TransportGlyphTransition.playScale(0.13, 1f, false) > 1f)
    }

    @Test
    fun glyphTransitionsStayHiddenOnPausedSeekFrames() {
        val pausedTimeSec = 5.0
        val playingSmooth = 0f
        assertEquals(0f, TransportGlyphTransition.playOpacity(pausedTimeSec, playingSmooth, false), 0f)
        assertEquals(0f, TransportGlyphTransition.playScale(pausedTimeSec, playingSmooth, false), 0f)
        assertEquals(0f, TransportGlyphTransition.primaryFillGlow(pausedTimeSec, playingSmooth, false), 0f)
        assertEquals(0f, TransportGlyphTransition.primaryBorder(pausedTimeSec, playingSmooth, false), 0f)
    }

    @Test
    fun fxShortThreeSecondClipUsesTimelineOutroStartRatherThanRecomputing() {
        val timeline = ExactTimeline(
            ExportConfig(clipDurationSec = 3.0, fxIntroEnabled = true, fxOutroEnabled = true),
            3.0
        )
        assertEquals(
            timeline.outroStartAt,
            resolveOutroStartAt(3.0, timeline.outroStartAt),
            0.000001
        )
    }

    @Test
    fun nonFiniteClipValuesAreSanitizedBeforePreviewConfigCreation() {
        val nan = sanitizeClipTiming(Double.NaN, Double.NaN)
        assertEquals(0.0, nan.clipStartSec, 0.0)
        assertEquals(0.0, nan.clipDurationSec, 0.0)
        val infinite = sanitizeClipTiming(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        assertEquals(0.0, infinite.clipStartSec, 0.0)
        assertEquals(0.0, infinite.clipDurationSec, 0.0)
        val finite = sanitizeClipTiming(-5.0, 30.0)
        assertEquals(0.0, finite.clipStartSec, 0.0)
        assertEquals(30.0, finite.clipDurationSec, 0.0)
    }

    @Test
    fun backgroundVideoMaxEdgeKeepsExportQualityAndOptionalHtmlParitySize() {
        assertEquals(768, BackgroundVideoDecodeConfig.resolveOfflineMaxEdge(false, true))
        assertEquals(768, BackgroundVideoDecodeConfig.resolveOfflineMaxEdge(true, false))
        assertEquals(384, BackgroundVideoDecodeConfig.resolveOfflineMaxEdge(true, true))
    }

    @Test
    fun lrcShadowRasterCanBeForcedToFullResolutionForParityCapture() {
        assertEquals(0.5f, lrcShadowRasterScale(3f), 0f)
        assertEquals(1f, lrcShadowRasterScale(3f, parityCaptureFullResolution = true), 0f)
        assertEquals(1f, lrcShadowRasterScale(2f, parityCaptureFullResolution = true), 0f)
    }

    @Test
    fun sharedPcmDecodeGuardDetectsInactivityAndTotalTimeout() {
        val guard = PcmDecodeTimeoutGuard(
            totalTimeoutMs = 20_000L,
            inactivityTimeoutMs = 5_000L,
            startedAtMs = 1_000L
        )
        assertEquals(null, guard.failureMessage(2_000L))
        assertTrue(guard.failureMessage(6_001L)?.contains("no progress") == true)
        guard.markProgress(6_001L)
        assertEquals(null, guard.failureMessage(6_002L))
        assertTrue(guard.failureMessage(21_001L)?.contains("total processing time") == true)
    }

    @Test
    fun playerLayoutComputesClassicAndLrcForAllRequiredOutputDimensions() {
        val outputs = listOf(
            Triple(720, 1280, VideoFormatMode.PORTRAIT_916) to 28.52912f,
            Triple(1080, 1920, VideoFormatMode.PORTRAIT_916) to 42.79368f,
            Triple(1280, 720, VideoFormatMode.LANDSCAPE_169) to 25.8784f,
            Triple(1920, 1080, VideoFormatMode.LANDSCAPE_169) to 38.8176f
        )
        for ((output, expectedPadX) in outputs) {
            val (width, height, mode) = output
            val classic = PlayerLayout.computeClassic(width, height, mode)
            assertEquals("$width x $height volume padding", expectedPadX, classic.volPadX, 0.005f)
            assertTrue(classic.cssScale > 0f)
            assertTrue(classic.volPadX > 0f)
            val cssWidth = width / classic.cssScale
            val cssHeight = height / classic.cssScale
            if (mode == VideoFormatMode.PORTRAIT_916) {
                val stageWidth = minOf(cssWidth, cssHeight * 9f / 16f)
                val stageInnerWidth = stageWidth * 0.89f
                val cardWidth = classicPortraitCardWidth(stageInnerWidth)
                val artSize = classicPortraitArtSize(cardWidth)
                assertEquals(
                    "$width x $height portrait art aspect (height=${artSize.height}, width=${artSize.width})",
                    0.90f,
                    artSize.height / artSize.width,
                    0.0001f
                )
                assertEquals(minOf(stageInnerWidth * 0.90f, 440f), cardWidth, 0.001f)
            } else {
                val stageWidth = minOf(cssWidth, cssHeight * 16f / 9f)
                val stageInnerWidth = stageWidth * 0.91f
                val cardWidth = minOf(stageInnerWidth, minOf(1420f, (cssHeight - 24f) * 2.08f))
                val cardHeight = classicLandscapeCardHeight(cardWidth)
                assertEquals(2.08f, cardWidth / cardHeight, 0.0001f)
            }
            val lrc = PlayerLayout.computeLrc(width, height, mode, lyricRowCount = 4)
            assertTrue(lrc.lyricZoneWidth > 0f)
            assertTrue(lrc.lyricLineHeight > 0f)
            assertTrue(lrc.eqPillW > 0f)
        }
    }

    @Test
    fun svgSkipArcSweepFlagsProduceConvexOuterCorners() {
        fun midpointCross(startX: Float, startY: Float, endX: Float, endY: Float, arc: SvgArcGeometry): Float {
            val angle = Math.toRadians((arc.startDegrees + arc.sweepDegrees * 0.5f).toDouble())
            val midX = arc.centerX + kotlin.math.cos(angle).toFloat() * arc.radius
            val midY = arc.centerY + kotlin.math.sin(angle).toFloat() * arc.radius
            val dx = endX - startX
            val dy = endY - startY
            return dx * (midY - startY) - dy * (midX - startX)
        }
        val previousTop = svgArcGeometry(18.2f, 6.1f, 19.7f, 6.95f, 1f, sweepClockwise = true)
        val nextTop = svgArcGeometry(5.8f, 6.1f, 4.3f, 6.95f, 1f, sweepClockwise = false)
        val previousBottom = svgArcGeometry(19.7f, 17.05f, 18.2f, 17.9f, 1f, sweepClockwise = true)
        val nextBottom = svgArcGeometry(4.3f, 17.05f, 5.8f, 17.9f, 1f, sweepClockwise = false)
        assertTrue(previousTop.sweepDegrees > 0f)
        assertTrue(previousBottom.sweepDegrees > 0f)
        assertTrue(nextTop.sweepDegrees < 0f)
        assertTrue(nextBottom.sweepDegrees < 0f)
        assertTrue(midpointCross(18.2f, 6.1f, 19.7f, 6.95f, previousTop) < 0f)
        assertTrue(midpointCross(5.8f, 6.1f, 4.3f, 6.95f, nextTop) > 0f)
    }

    @Test
    fun muxInterleaveUsesRebasedVideoTimeRatherThanVendorAbsoluteOffset() {
        val videoOrigin = 720_000L
        val video = longArrayOf(720_000L, 736_666L, 753_333L)
        val audio = longArrayOf(0L, 12_000L, 24_000L, 36_000L)
        val ordered = buildList {
            var v = 0
            var a = 0
            while (v < video.size || a < audio.size) {
                val vTime = if (v < video.size) rebaseMuxVideoPtsToOrigin(video[v], videoOrigin) else Long.MAX_VALUE
                val aTime = if (a < audio.size) audio[a] else Long.MAX_VALUE
                if (vTime <= aTime) add("v" to vTime).also { v++ }
                else add("a" to aTime).also { a++ }
            }
        }
        assertEquals(listOf("v", "a", "a", "v", "a", "v", "a"), ordered.map { it.first })
        assertEquals(0L, ordered.first().second)
    }

    @Test
    fun fullVbrDurationPassDoesNotSeekPastInitialDecodedPcmFrames() {
        assertFalse(shouldSeekAudioClipStart(15_000_000L, skipInitialSeek = true))
        assertTrue(shouldSeekAudioClipStart(15_000_000L, skipInitialSeek = false))
        assertFalse(shouldSeekAudioClipStart(0L, skipInitialSeek = false))
    }

    @Test
    fun muxStreamsTreatsNegativeSampleSizeAsEndOfTrackWithoutReadingPayload() {
        val sampleSize = -1L
        val videoDone = isMuxSampleEndOfTrack(sampleSize)
        val audioDone = false
        assertTrue(videoDone)
        assertFalse(audioDone)
        assertFalse(isMuxSampleSizeSafe(sampleSize))
    }

    @Test
    fun decodedPcmDurationAccumulatesAcrossSampleRateChanges() {
        val first = accumulateDecodedPcmDuration(0.0, 4_800, 48_000)
        val total = accumulateDecodedPcmDuration(first, 9_600, 96_000)
        assertEquals(0.1, first, 0.000001)
        assertEquals(0.2, total, 0.000001)
        assertTrue(shouldRewindAudioSeek(10_000_000L, 1_000_000L))
        assertTrue(shouldRewindAudioSeek(10_000_000L, -1L))
        assertFalse(shouldRewindAudioSeek(10_000_000L, 9_000_000L))
        assertFalse(shouldRewindAudioSeek(0L, 0L))
    }

    @Test
    fun explicitMp3ClipDecodesFromZeroButStopsAtRequestedPcmDuration() {
        val policy = resolveAudioDecodePolicy(15.0, "audio/mpeg")

        // MP3 must not seek into a VBR stream: clipStart=10s still decodes from 0:00.
        assertTrue(policy.skipInitialSeek)
        assertFalse(policy.measureFullTrackDuration)
        assertFalse(shouldSeekAudioClipStart(10_000_000L, policy.skipInitialSeek))

        val requestedSamples = 15L * ExactTimeline.AUDIO_SAMPLE_RATE
        assertFalse(shouldStopAudioDecodeForClip(requestedSamples - 1L, requestedSamples, policy.measureFullTrackDuration))
        assertTrue(shouldStopAudioDecodeForClip(requestedSamples, requestedSamples, policy.measureFullTrackDuration))
        assertTrue(shouldStopAudioDecodeForClip(requestedSamples + 1L, requestedSamples, policy.measureFullTrackDuration))

        val unknownDurationPolicy = resolveAudioDecodePolicy(0.0, "audio/mpeg")
        assertTrue(unknownDurationPolicy.skipInitialSeek)
        assertTrue(unknownDurationPolicy.measureFullTrackDuration)
        assertFalse(shouldStopAudioDecodeForClip(requestedSamples, requestedSamples, unknownDurationPolicy.measureFullTrackDuration))
    }

    @Test
    fun motionMathSharedEasingsPreserveEndpointsAndMidpoints() {
        assertEquals(0.0, MotionMath.easeOutCubic(0.0), 0.0)
        assertEquals(1.0, MotionMath.easeOutCubic(1.0), 0.0)
        assertEquals(0.875, MotionMath.easeOutCubic(0.5), 0.000001)
        assertEquals(0.125, MotionMath.easeInCubic(0.5), 0.000001)
        assertEquals(0.5, MotionMath.easeInOutCubic(0.5), 0.000001)
    }

    @Test
    fun layoutScaleMatchesReferenceDimensions() {
        assertEquals(2f, PlayerLayout.cssScale(720, 1280), 0.0001f)
        assertEquals(2f, PlayerLayout.cssScale(1280, 720), 0.0001f)
        assertEquals(3f, PlayerLayout.cssScale(1080, 1920), 0.0001f)
        assertEquals(3f, PlayerLayout.cssScale(1920, 1080), 0.0001f)
    }
    @Test
    fun lrcDocumentPreservesEmptyTimestampWithoutCreatingLyricRows() {
        val document = MediaParsers.parseLrcDocument(
            "[00:00.00]Birinci cümlə\n[00:06.40]\n[00:10.50]İkinci cümlə".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(listOf(0.0, 10.5), document.lyrics.map { it.timeSec })
        assertEquals(listOf(6.4), document.blankMarkers)
        assertTrue(document.musicNoteMarkers.isEmpty())
        assertEquals(document.lyrics, MediaParsers.parseLrc(
            "[00:00.00]Birinci cümlə\n[00:06.40]\n[00:10.50]İkinci cümlə".toByteArray(StandardCharsets.UTF_8)
        ))
    }

    @Test
    fun lrcMusicNoteRowIsStoredAsInstrumentalMarkerNotVisibleLyric() {
        val document = MediaParsers.parseLrcDocument(
            "[01:44.300]son misra\n[01:51.940]♪\n[02:10.940]növbəti misra"
                .toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(listOf("son misra", "növbəti misra"), document.lyrics.map { it.text })
        assertTrue(document.blankMarkers.isEmpty())
        assertEquals(listOf(111.94), document.musicNoteMarkers)
    }

    @Test
    fun onlyTheExactMusicNoteGlyphIsTreatedAsAnAnimationTrigger() {
        val document = MediaParsers.parseLrcDocument(
            "[00:04.00]♫".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(listOf("♫"), document.lyrics.map { it.text })
        assertTrue(document.musicNoteMarkers.isEmpty())
    }

    @Test
    fun a11OnlyDisplaysForExplicitMusicNoteAtItsLrcTimeAndEndsAtNextLyric() {
        val lines = listOf(
            LyricLine(104.30, "son misra"),
            LyricLine(130.94, "növbəti misra")
        )
        assertNull(findActiveA11MarkerWindow(lines, listOf(111.94), 111.939))
        val active = findActiveA11MarkerWindow(lines, listOf(111.94), 111.94)
        assertNotNull(active)
        assertEquals(111.94, active!!.startSec, 0.000001)
        assertEquals(130.94, active.endSec, 0.000001)
        assertNull(findActiveA11MarkerWindow(lines, listOf(111.94), 130.94))
    }

    @Test
    fun a11DoesNotRunForBlankLrcRowsOrUnmarkedSilence() {
        val lines = listOf(LyricLine(0.0, "bir"), LyricLine(20.0, "iki"))
        assertNull(findActiveA11MarkerWindow(lines, emptyList(), 10.0))
        assertNull(findActiveA11MarkerWindow(lines, emptyList(), 19.0))
    }

    @Test
    fun a11UsesTheLatestExplicitMarkerInsteadOfChoosingAnAutomaticGap() {
        val lines = listOf(
            LyricLine(0.0, "bir"),
            LyricLine(20.0, "iki"),
            LyricLine(35.0, "üç")
        )
        val active = findActiveA11MarkerWindow(lines, listOf(4.0, 30.0), 32.0)
        assertNotNull(active)
        assertEquals(30.0, active!!.startSec, 0.000001)
        assertEquals(35.0, active.endSec, 0.000001)
    }

    @Test
    fun a11MarkerEnvelopeFadesFromNoteMarkerToNextLyric() {
        assertEquals(0.0, a11MarkerEnvelope(0.0, 4.0), 0.0)
        assertTrue(a11MarkerEnvelope(0.12, 3.88) > 0.0)
        assertEquals(1.0, a11MarkerEnvelope(1.0, 3.0), 0.000001)
        assertEquals(1.0, a11MarkerEnvelope(1.0, Double.POSITIVE_INFINITY), 0.000001)
        assertEquals(0.0, a11MarkerEnvelope(1.0, 0.0), 0.0)
        assertTrue(a11MarkerEnvelope(1.0, 0.12) > 0.0)
    }

    @Test
    fun a11TransitionProgressHasStableEndpoints() {
        assertEquals(0.0, a11TransitionProgress(0.0), 0.0)
        assertEquals(0.5, a11TransitionProgress(A11_TRANSITION_SECONDS * 0.5), 0.000001)
        assertEquals(1.0, a11TransitionProgress(A11_TRANSITION_SECONDS), 0.0)
    }

}
