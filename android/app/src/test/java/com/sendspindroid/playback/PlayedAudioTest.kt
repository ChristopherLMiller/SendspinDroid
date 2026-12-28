package com.sendspindroid.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlayedAudioTest {

    private var heardUs: Long? = 0L
    private val audio = PlayedAudio { heardUs }

    /** [ms] of stereo at a steady [left] and [right] (-1 to 1), in [bits]-bit samples. */
    private fun pcm(ms: Int, left: Double, right: Double, rate: Int = 48_000, bits: Int = 16): ByteArray {
        val bytes = bits / 8
        val frames = rate * ms / 1000
        val out = ByteArray(frames * 2 * bytes)
        val full = (1L shl (bits - 1)) - 1
        for (frame in 0 until frames) {
            for ((channel, value) in listOf(left, right).withIndex()) {
                val sample = (value * full).toLong()
                for (b in 0 until bytes) {
                    out[(frame * 2 + channel) * bytes + b] = (sample shr (8 * b)).toByte()
                }
            }
        }
        return out
    }

    private fun queue(startMs: Long, ms: Int, level: Double, rate: Int = 48_000, bits: Int = 16) =
        audio.onQueued(startMs * 1000, pcm(ms, level, -level, rate, bits), rate, 2, bits)

    private fun unsigned(b: Byte) = b.toInt() and 0xFF

    @Test
    fun `nothing is kept until it is wanted`() {
        queue(0, 100, 0.5)
        heardUs = 50_000
        assertNull(audio.samplesHeard())
        assertNull(audio.levelHeard(100))
    }

    @Test
    fun `the samples are those being heard, not the ones queued last`() {
        audio.keepSamples = true
        queue(0, 100, 0.5)
        queue(100, 100, 0.0)

        heardUs = 60_000
        val heard = audio.samplesHeard()!!
        assertEquals(PlayedAudio.SAMPLES * 2, heard.size)
        assertEquals(191, unsigned(heard[500]))
        assertEquals(64, unsigned(heard[PlayedAudio.SAMPLES + 500]))

        heardUs = 160_000
        assertEquals(128, unsigned(audio.samplesHeard()!![500]))
    }

    @Test
    fun `every depth and rate reads the same`() {
        audio.keepSamples = true
        audio.keepLevels = true
        for (bits in listOf(16, 24, 32)) for (rate in listOf(44_100, 48_000, 192_000)) {
            audio.clear()
            queue(0, 100, 0.5, rate, bits)
            heardUs = 60_000
            assertEquals("$bits bit, $rate Hz", 191.0, unsigned(audio.samplesHeard()!![500]).toDouble(), 1.0)
            assertEquals("$bits bit, $rate Hz", 0.5f, audio.levelHeard(20)!!, 0.01f)
        }
    }

    @Test
    fun `audio queued after a seek replaces what was queued past it`() {
        audio.keepLevels = true
        queue(0, 100, 0.1)
        queue(100, 100, 0.1)
        queue(50, 100, 0.8)

        heardUs = 140_000
        assertEquals(0.8f, audio.levelHeard(20)!!, 0.01f)
        heardUs = 190_000
        assertNull(audio.levelHeard(20))
    }

    @Test
    fun `without a clock nothing is heard`() {
        audio.keepSamples = true
        audio.keepLevels = true
        queue(0, 100, 0.5)
        heardUs = null
        assertNull(audio.samplesHeard())
        assertNull(audio.levelHeard(100))
    }

    @Test
    fun `turning one off keeps the audio for the other`() {
        audio.keepSamples = true
        audio.keepLevels = true
        queue(0, 100, 0.5)
        heardUs = 50_000
        audio.keepSamples = false
        assertNotNull(audio.levelHeard(20))
        audio.keepLevels = false
        assertNull(audio.levelHeard(20))
    }
}
