package com.sendspindroid.playback

import com.sendspindroid.ui.main.components.waveformBars
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveformRecorderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var store: WaveformStore
    private lateinit var recorder: WaveformRecorder

    // 400 bins of 1 second
    private val durationMs = 400_000L

    private var nowMs = 1_000_000L

    @Before
    fun setUp() {
        store = WaveformStore(folder.root, maxTracks = 2)
        recorder = WaveformRecorder(store)
    }

    private fun track(key: String?, durationMs: Long = this.durationMs, positionMs: Long = 0) =
        recorder.track(key, durationMs, positionMs, nowMs)

    /** Hears [positionsMs] at [level], as playback does: 100 ms apart. */
    private fun hear(positionsMs: LongRange, level: Float) {
        for (position in positionsMs step 100) {
            nowMs += 100
            recorder.heard(position, level, nowMs)
        }
    }

    private fun level(bin: Int) = WaveformRecorder.level(recorder.snapshot()[bin])

    @Test
    fun `only what was heard is known`() {
        track("a")
        assertTrue(recorder.heard(10_500, 0.25f, nowMs))

        assertEquals(0.25f, level(10)!!, 0.01f)
        assertNull(level(9))
        assertNull(level(11))
    }

    @Test
    fun `silence that was heard is known`() {
        track("a")
        recorder.heard(0, 0f, nowMs)
        assertEquals(0f, level(0)!!, 0f)
    }

    @Test
    fun `a part has its own level, not that of its loudest moment`() {
        track("a")
        hear(1_000L..1_800L, 0.1f)
        hear(1_900L..1_900L, 1f)
        assertEquals(0.33f, level(1)!!, 0.02f)
    }

    @Test
    fun `hearing a part again replaces it`() {
        track("a")
        hear(1_000L..1_900L, 0.5f)
        hear(1_000L..1_900L, 0.2f)
        // The bin was not left in between, so leave it once
        hear(5_000L..5_900L, 0.2f)
        hear(1_000L..1_900L, 0.2f)
        assertEquals(0.2f, level(1)!!, 0.01f)
    }

    @Test
    fun `a short track has no gaps, and a seek leaves one`() {
        // 25 ms a bin, heard every 100 ms
        track("a", durationMs = 10_000)
        hear(0L..100L, 0.5f)
        assertTrue((0..4).all { level(it) != null })

        hear(5_000L..5_000L, 0.5f)
        assertNull(level(100))
        assertEquals(0.5f, level(200)!!, 0.01f)
    }

    @Test
    fun `a track heard before comes back with its waveform`() {
        track("a")
        hear(10_000L..10_000L, 0.5f)
        val first = recorder.snapshot()

        assertTrue(track("b"))
        assertNull(level(10))
        assertFalse(track("b"))

        val later = WaveformRecorder(store)
        later.track("a", durationMs, 0, nowMs)
        assertArrayEquals(first, later.snapshot())
    }

    @Test
    fun `after a crossfade the start is the mix that was heard, until it is heard by itself`() {
        track("a")
        hear(380_000L..384_900L, 0.2f)
        hear(385_000L..394_900L, 0.6f)
        // The next one is reported 10 s in, once the mix is over
        track("b", positionMs = 10_000)

        assertEquals(0.6f, level(1)!!, 0.01f)
        assertEquals(0.6f, level(9)!!, 0.01f)
        assertNull(level(10))

        hear(1_000L..1_900L, 0.1f)
        assertEquals(0.1f, level(1)!!, 0.01f)
    }

    @Test
    fun `after a crossfade the last track fades out over what was not heard`() {
        track("a")
        hear(380_000L..389_900L, 0.5f)
        track("b", positionMs = 5_000)

        track("a")
        assertEquals(0.5f, level(389)!!, 0.01f)
        assertTrue(level(391)!! > level(398)!!)
        assertTrue(level(398)!! > 0f)
    }

    @Test
    fun `the mix does not replace the end of a track heard before by itself`() {
        track("a")
        hear(380_000L..399_900L, 0.2f)
        track(null)

        track("a")
        hear(380_000L..399_900L, 0.8f)
        track("b", positionMs = 10_000)

        track("a")
        assertEquals(0.8f, level(385)!!, 0.01f)
        assertEquals(0.2f, level(395)!!, 0.01f)
    }

    @Test
    fun `skipping in the middle of a track, or back into one, makes nothing up`() {
        track("a")
        hear(100_000L..120_000L, 0.5f)
        track("b", positionMs = 30_000)
        assertNull(level(5))

        track("a")
        assertNull(level(125))
    }

    @Test
    fun `the store keeps to its limit`() {
        for (key in listOf("a", "b", "c", "d")) store.save(key, ByteArray(WaveformRecorder.BINS))
        assertEquals(2, folder.root.listFiles()!!.size)
    }

    @Test
    fun `a track is told by its text and its length in seconds`() {
        val key = WaveformRecorder.keyOf("Song", "Artist", "Album", 200_100)
        assertEquals(key, WaveformRecorder.keyOf("Song", "Artist", "Album", 200_900))
        assertNotEquals(key, WaveformRecorder.keyOf("Song", "Artist", "Live", 200_100))
        assertNull(WaveformRecorder.keyOf(null, "Artist", "Album", 200_100))
        assertNull(WaveformRecorder.keyOf("Song", "Artist", "Album", 0))
    }

    @Test
    fun `the bars run between the quiet and the loud parts of the track`() {
        track("a")
        // As music is mastered: a verse at two thirds of the chorus
        hear(0L..199_900L, 0.2f)
        hear(200_000L..299_900L, 0.3f)

        val bars = waveformBars(recorder.snapshot(), 4)

        assertTrue("the verse is low: ${bars[0]}", bars[0] < 0.2f)
        assertEquals(1f, bars[2], 0.001f)
        assertEquals("not heard yet", 0f, bars[3], 0f)
        assertEquals(0, waveformBars(recorder.snapshot(), 0).size)
    }

    @Test
    fun `a steady track has steady bars`() {
        track("a")
        hear(0L..199_900L, 0.30f)
        hear(200_000L..399_900L, 0.29f)

        assertTrue(waveformBars(recorder.snapshot(), 100).all { it > 0.8f })
    }
}
