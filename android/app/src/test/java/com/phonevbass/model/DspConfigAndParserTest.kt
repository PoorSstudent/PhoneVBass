package com.phonevbass.model

import com.phonevbass.audio.AudioDumpExtractor
import com.phonevbass.audio.AudioLoopMath
import com.phonevbass.audio.SessionMuter
import java.io.BufferedReader
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DspConfigAndParserTest {

    @Test
    fun dspConfigDefaultsAndClamping() {
        assertEquals(50f, DspConfig().bassPct, 0f)
        assertEquals(60f, DspConfig().isoAdptPct, 0f)
        assertEquals(-5.0f, DspConfig().protectDb, 0f)
        assertFalse(DspConfig().oemCompatMode)
        assertEquals(-1.0f, DspConfig().ceilingDb, 0f)
        assertTrue(DspConfig(oemCompatMode = true).oemCompatMode)
        assertEquals(-3.0f, DspConfig(oemCompatMode = true).ceilingDb, 0f)

        val bassHigh = DspConfig(bassPct = 150f, isoAdptPct = 150f).clamped()
        val bassLow = DspConfig(bassPct = -10f, isoAdptPct = -5f).clamped()
        val bassNan = DspConfig(bassPct = Float.NaN, isoAdptPct = Float.NaN).clamped()
        assertEquals(100f, bassHigh.bassPct, 0f)
        assertEquals(0f, bassLow.bassPct, 0f)
        assertEquals(50f, bassNan.bassPct, 0f)
        assertEquals(100f, bassHigh.isoAdptPct, 0f)
        assertEquals(0f, bassLow.isoAdptPct, 0f)
        assertEquals(60f, bassNan.isoAdptPct, 0f)

        val raw = DspConfig(
            bassPct = 999f,
            toneBassDb = -10f,
            toneMidDb = Float.NaN,
            toneTrebleDb = 9f,
            cutoffHz = 50f,
            boxF0Hz = 2000f,
            warmthPct = -5f,
            isoAdptPct = 150f,
            protectDb = 3f,
            oemCompatMode = true,
            asymMode = 9,
            asymHpfHz = 500f,
            eqPreampDb = -20f,
            eqBandsDb = listOf(20f, -20f, Float.POSITIVE_INFINITY)
        ).clamped()

        assertEquals(100f, raw.bassPct, 0f)
        assertEquals(-4f, raw.toneBassDb, 0f)
        assertEquals(0f, raw.toneMidDb, 0f)
        assertEquals(4f, raw.toneTrebleDb, 0f)
        assertEquals(80f, raw.cutoffHz, 0f)
        assertEquals(1000f, raw.boxF0Hz, 0f)
        assertEquals(0f, raw.warmthPct, 0f)
        assertEquals(100f, raw.isoAdptPct, 0f)
        assertEquals(0f, raw.protectDb, 0f)
        assertEquals(-3.0f, raw.ceilingDb, 0f)
        assertEquals(2, raw.asymMode)
        assertEquals(240f, raw.asymHpfHz, 0f)
        assertEquals(-12f, raw.eqPreampDb, 0f)
        assertEquals(15, raw.eqBandsDb.size)
        assertEquals(15f, raw.eqBandsDb[0], 0f)
        assertEquals(-15f, raw.eqBandsDb[1], 0f)
        assertEquals(0f, raw.eqBandsDb[2], 0f)
        assertEquals(0f, raw.eqBandsDb[14], 0f)
    }

    @Test
    fun parseDumpsysAudioHandlesAndroid17MultichannelAndPausedPreAttach() {
        val sampleDump = """
            AudioPlaybackConfiguration piid:10839 type:android.media.AudioTrack u/pid:10318/13748 state:paused attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:10289 FormatInfo{isSpatialized=false, channelMask=0x2d63f, sampleRate=48000}
            AudioPlaybackConfiguration piid:168 type:android.media.SoundPool u/pid:1000/900 state:idle attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION content=CONTENT_TYPE_SONIFICATION sessionId:202
            AudioPlaybackConfiguration piid:170 type:AAudio uid/pid:10222/4100 state:started attr:AudioAttributes: usage=USAGE_GAME, content=CONTENT_TYPE_MUSIC, sessionId:315 FormatInfo{isSpatialized=false, channelMask=0x3, sampleRate=48000}
            AudioPlaybackConfiguration piid:171 type:android.media.MediaPlayer u/pid:10318/13748 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:10289 FormatInfo{isSpatialized=false, channelMask=0x2d63f, sampleRate=48000}
            AudioPlaybackConfiguration piid:172 type:android.media.AudioTrack u/pid:10300/5000 state:stopped attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:400
            AudioPlaybackConfiguration piid:173 type:android.media.AudioTrack u/pid:10301/5001 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:0
        """.trimIndent()

        val parsed = SessionMuter.parseDumpsysAudio(sampleDump)
        // Session 10289 (12-ch 0x2d63f), Session 202 (idle, preAttach=true, isStarted=false), Session 315 (2-ch started).
        // Stopped (400) and sessionId:0 are ignored.
        assertEquals(3, parsed.size)

        val multi = parsed.first { it.sessionId == 10289 }
        assertEquals(10318, multi.uid)
        assertEquals(12, multi.channelCount)
        assertTrue(multi.isStarted)
        assertTrue(multi.preAttach)

        val idle = parsed.first { it.sessionId == 202 }
        assertFalse(idle.isStarted)
        assertTrue(idle.preAttach)

        val game = parsed.first { it.sessionId == 315 }
        assertEquals(10222, game.uid)
        assertEquals(2, game.channelCount)
        assertTrue(game.isStarted)
        assertTrue(game.preAttach)

        assertEquals(12, SessionMuter.channelCountFromMask(0x2d63f))
    }

    @Test
    fun pausedMediaSessionIsPreAttachedBeforeResume() {
        val pausedDump = """
            AudioPlaybackConfiguration piid:55 type:android.media.AudioTrack u/pid:10500/7777 state:paused attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:888 FormatInfo{isSpatialized=false, channelMask=0x3f, sampleRate=48000}
        """.trimIndent()

        val parsed = SessionMuter.parseDumpsysAudio(pausedDump)
        assertEquals(1, parsed.size)
        assertEquals(888, parsed[0].sessionId)
        assertEquals(6, parsed[0].channelCount)
        assertFalse(parsed[0].isStarted)
        assertTrue(parsed[0].preAttach)
    }

    @Test
    fun anonymizedReflectionFallsBackToDumpsysAudio() {
        // Android anonymizes non-system AudioPlaybackConfiguration uid/sessionId/channelMask to 0.
        assertFalse(SessionMuter.isReflectedSessionUsable(uid = 0, sessionId = 0, state = 2, channelMask = 0x3))
        assertFalse(SessionMuter.isReflectedSessionUsable(uid = 10363, sessionId = 0, state = 2, channelMask = 0x3))
        assertFalse(SessionMuter.isReflectedSessionUsable(uid = 10363, sessionId = 10657, state = -1, channelMask = 0x3))
        assertFalse(SessionMuter.isReflectedSessionUsable(uid = 10363, sessionId = 10657, state = 2, channelMask = 0))
        assertTrue(SessionMuter.isReflectedSessionUsable(uid = 10363, sessionId = 10657, state = 2, channelMask = 0x3))
        // Stopped/released players may carry anonymized zeros without forcing a dumpsys shell call.
        assertTrue(SessionMuter.isReflectedSessionUsable(uid = 0, sessionId = 0, state = 4, channelMask = 0))

        var dumpCalled = false
        val fallbackSessions = SessionMuter.resolveSessionsWithFallback(reflected = null) {
            dumpCalled = true
            """
                AudioPlaybackConfiguration piid:99 type:android.media.AudioTrack u/pid:10363/9911 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:10657 FormatInfo{isSpatialized=false, channelMask=0x3, sampleRate=48000}
            """.trimIndent()
        }
        assertTrue(dumpCalled)
        assertEquals(1, fallbackSessions.size)
        assertEquals(10363, fallbackSessions[0].uid)
        assertEquals(10657, fallbackSessions[0].sessionId)
        assertTrue(fallbackSessions[0].isStarted)
        assertTrue(fallbackSessions[0].preAttach)
    }

    @Test
    fun capturePrefillWriteLoopAndFadeInGuards() {
        assertEquals(1536, AudioLoopMath.computePrefillFrames(trackBufferFrames = 4096, blockFrames = 512))
        assertEquals(512, AudioLoopMath.computePrefillFrames(trackBufferFrames = 1024, blockFrames = 512))

        val chunks = intArrayOf(1024, 1536, 1536)
        var step = 0
        val total = AudioLoopMath.writeAllBytes(4096) { remaining ->
            val n = minOf(remaining, chunks[step++])
            n
        }
        assertEquals(4096, total)
        assertEquals(3, step)

        val errTotal = AudioLoopMath.writeAllBytes(4096) { -3 }
        assertEquals(-3, errTotal)

        val buf = ByteBuffer.allocateDirect(96 * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until 96 * 2) buf.put(i, 1.0f)
        AudioLoopMath.applyFadeIn(buf, frames = 96, fadeFrames = 96)
        assertEquals(0.0f, buf.get(0), 1e-6f)
        assertEquals(0.0f, buf.get(1), 1e-6f)
        assertEquals(0.5f, buf.get(48 * 2), 1e-5f)
        assertEquals(0.5f, buf.get(48 * 2 + 1), 1e-5f)
        assertEquals(95f / 96f, buf.get(95 * 2), 1e-5f)
    }

    @Test
    fun idlePreAttachAndStreamingSectionExtractorMatchFullDump() {
        val fullDump = """
            AudioService dump:
            PlaybackActivityMonitor dump time: 22:00:01
              players:
              AudioPlaybackConfiguration piid:201 type:android.media.AudioTrack u/pid:10401/8001 state:idle attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE sessionId:501 FormatInfo{isSpatialized=false, channelMask=0x3, sampleRate=48000}
              AudioPlaybackConfiguration piid:202 type:android.media.AudioTrack u/pid:10401/8002 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE sessionId:502 FormatInfo{isSpatialized=false, channelMask=0x3f, sampleRate=48000}
              ducked players piids:
              faded out players piids:
            Audio event log: playback activity as reported through PlayerBase
            12-30 22:00:00:001 new player piid:999
            RecordActivityMonitor dump time: 22:00:01
            Spatializer:
              mState: 1
            Stream volumes (device: speaker)
        """.trimIndent()

        val extracted = AudioDumpExtractor.readPlaybackConfigLines(BufferedReader(StringReader(fullDump)))
        val fromFull = SessionMuter.parseDumpsysAudio(fullDump)
        val fromStream = SessionMuter.parseDumpsysAudio(extracted)
        assertEquals(fromFull, fromStream)
        assertEquals(2, fromStream.size)

        val idle = fromStream.first { it.sessionId == 501 }
        assertFalse(idle.isStarted)
        assertTrue(idle.preAttach)
        assertEquals(2, idle.channelCount)

        val active = fromStream.first { it.sessionId == 502 }
        assertTrue(active.isStarted)
        assertTrue(active.preAttach)
        assertEquals(6, active.channelCount)
    }

    @Test
    fun presetStoreJsonRoundTripMatchesAcrossBinderIpc() {
        val original = DspConfig(
            masterEnabled = true,
            vbassEnabled = false,
            bassPct = 72.5f,
            toneBassDb = 2.0f,
            toneMidDb = -1.5f,
            toneTrebleDb = 3.25f,
            cutoffHz = 185f,
            boxF0Hz = 480f,
            warmthPct = 65f,
            isoAdptPct = 40f,
            protectDb = -6.5f,
            oemCompatMode = true,
            asymMode = 2,
            asymHpfHz = 220f,
            eqEnabled = true,
            eqPreampDb = -2.5f,
            eqBandsDb = List(15) { i -> (i - 7) * 1.5f },
            excludedPackages = setOf("com.example.game", "com.example.call"),
            englishUi = true
        )

        val json = PresetStore.toJsonString(original)
        val decoded = PresetStore.fromJsonString(json)
        assertEquals(original, decoded)

        // Malformed or empty JSON safely falls back to defaults.
        assertEquals(DspConfig(), PresetStore.fromJsonString(""))
        assertEquals(DspConfig(), PresetStore.fromJsonString("not-json"))
    }
}
