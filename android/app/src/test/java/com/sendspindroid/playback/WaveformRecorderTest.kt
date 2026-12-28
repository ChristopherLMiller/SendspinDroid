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

    @Before
    fun setUp() {
        store = WaveformStore(folder.root, maxTracks = 2)
        recorder = WaveformRecorder(store)
    }

    private fun level(bin: Int) = WaveformRecorder.level(recorder.snapshot()[bin])

    @Test
    fun `only what was heard is known`() {
        recorder.track("a")
        assertTrue(recorder.heard(10_500, durationMs, 0.25f))

        assertEquals(0.25f, level(10)!!, 0.01f)
        assertNull(level(9))
        assertNull(level(11))
    }

    @Test
    fun `silence that was heard is known`() {
        recorder.track("a")
        recorder.heard(0, durationMs, 0f)
        assertEquals(0f, level(0)!!, 0f)
    }

    @Test
    fun `a part keeps the loudest it was heard at`() {
        recorder.track("a")
        recorder.heard(1_000, durationMs, 0.5f)
        assertFalse(recorder.heard(1_100, durationMs, 0.1f))
        assertEquals(0.5f, level(1)!!, 0.01f)
    }

    @Test
    fun `a short track has no gaps, and a seek leaves one`() {
        recorder.track("a")
        // 25 ms a bin, heard every 100 ms
        recorder.heard(0, 10_000, 0.5f)
        recorder.heard(100, 10_000, 0.5f)
        assertTrue((0..4).all { level(it) != null })

        recorder.heard(5_000, 10_000, 0.5f)
        assertNull(level(100))
        assertEquals(0.5f, level(200)!!, 0.01f)
    }

    @Test
    fun `a track heard before comes back with its waveform`() {
        recorder.track("a")
        recorder.heard(10_000, durationMs, 0.5f)
        val first = recorder.snapshot()

        assertTrue(recorder.track("b"))
        assertNull(level(10))
        assertFalse(recorder.track("b"))

        val later = WaveformRecorder(store)
        later.track("a")
        assertArrayEquals(first, later.snapshot())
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
    fun `the bars stand for the loudest of their parts, against the loudest of all`() {
        recorder.track("a")
        recorder.heard(0, durationMs, 0.1f)
        recorder.heard(150_000, durationMs, 0.4f)

        val bars = waveformBars(recorder.snapshot(), 4)

        assertEquals(0.25f, bars[0], 0.03f)
        assertEquals(1f, bars[1], 0f)
        assertEquals(0f, bars[2], 0f)
        assertEquals(0, waveformBars(recorder.snapshot(), 0).size)
    }
}
