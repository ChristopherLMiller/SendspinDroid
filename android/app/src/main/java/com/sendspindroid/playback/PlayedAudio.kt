package com.sendspindroid.playback

import java.util.TreeMap
import kotlin.math.sqrt

/**
 * The audio queued for playback, kept by the server time it plays at, so
 * that what is drawn from it matches what is heard: chunks are queued many
 * seconds ahead. For the MilkDrop visualizer ([samplesHeard]) and the waveform
 * progress bar ([levelHeard]).
 *
 * Keeps nothing while neither is wanted. Thread-safe.
 *
 * @param heardAtUs the server time of the audio being heard now, or null
 *   while the clock is not known
 */
class PlayedAudio(private val heardAtUs: () -> Long?) {

    /** Whether to keep samples, for the visualizer. */
    @Volatile
    var keepSamples = false
        set(value) {
            field = value
            if (!value) dropUnwanted()
        }

    /** Whether to keep levels, for the waveform. */
    @Volatile
    var keepLevels = false
        set(value) {
            field = value
            if (!value) dropUnwanted()
        }

    /** One queued chunk. [left] and [right] are unsigned 8-bit, null when samples are not kept. */
    private class Chunk(
        val endUs: Long,
        val level: Float,
        val left: ByteArray?,
        val right: ByteArray?,
    )

    // By start time. Guarded by this.
    private val chunks = TreeMap<Long, Chunk>()

    /** Little-endian signed [pcm] was queued to play from server time [startUs]. */
    fun onQueued(startUs: Long, pcm: ByteArray, sampleRate: Int, channels: Int, bitDepth: Int) {
        val withSamples = keepSamples
        if (!withSamples && !keepLevels) return
        val sampleBytes = bitDepth / 8
        if (sampleBytes < 2 || channels < 1 || sampleRate <= 0) return
        val frameBytes = sampleBytes * channels
        val frames = pcm.size / frameBytes
        if (frames == 0) return

        // MilkDrop expects about 44.1kHz: a higher rate is averaged down
        val step = (sampleRate / MAX_SAMPLE_RATE).coerceAtLeast(1)
        val kept = (frames + step - 1) / step
        val left = if (withSamples) ByteArray(kept) else null
        val right = if (withSamples) ByteArray(kept) else null
        val rightAt = if (channels > 1) sampleBytes else 0
        var energy = 0.0
        for (i in 0 until kept) {
            var l = 0
            var r = 0
            val first = i * step
            val last = minOf(first + step, frames)
            for (frame in first until last) {
                l += top16(pcm, frame * frameBytes, sampleBytes)
                r += top16(pcm, frame * frameBytes + rightAt, sampleBytes)
            }
            l /= last - first
            r /= last - first
            energy += (l.toDouble() * l + r.toDouble() * r) / 2
            if (left != null && right != null) {
                left[i] = ((l shr 8) + 128).toByte()
                right[i] = ((r shr 8) + 128).toByte()
            }
        }
        val level = (sqrt(energy / kept) / FULL_SCALE).toFloat()
        val endUs = startUs + frames * 1_000_000L / sampleRate
        val heard = heardAtUs()

        synchronized(this) {
            // Audio is queued in order, so anything from here on is from
            // before a seek or a new track and will not be heard.
            chunks.tailMap(startUs, true).clear()
            if (heard != null) forgetBefore(heard - KEEP_BEHIND_US)
            chunks[startUs] = Chunk(endUs, level, left, right)
        }
    }

    /**
     * The [SAMPLES] samples up to the one being heard, unsigned 8-bit: the
     * left channel, then the right. Null when there is no audio there.
     */
    fun samplesHeard(): ByteArray? {
        val heard = heardAtUs() ?: return null
        val fromUs = heard - SAMPLES * 1_000_000L / DRAWN_SAMPLE_RATE
        val out = ByteArray(SAMPLES * 2) { SILENCE }
        var any = false
        synchronized(this) {
            var startUs = chunks.floorKey(fromUs) ?: chunks.ceilingKey(fromUs) ?: return null
            var chunk = chunks.getValue(startUs)
            for (i in 0 until SAMPLES) {
                val atUs = fromUs + i * 1_000_000L / DRAWN_SAMPLE_RATE
                while (atUs >= chunk.endUs) {
                    val next = chunks.higherEntry(startUs) ?: break
                    startUs = next.key
                    chunk = next.value
                }
                if (atUs < startUs || atUs >= chunk.endUs) continue
                val left = chunk.left ?: continue
                val right = chunk.right ?: continue
                val at = ((atUs - startUs) * left.size / (chunk.endUs - startUs)).toInt()
                out[i] = left[at]
                out[SAMPLES + i] = right[at]
                any = true
            }
        }
        return if (any) out else null
    }

    /**
     * The RMS level, 0 to 1, of the last [lastMs] of what was heard. Null when
     * there is no audio there.
     */
    fun levelHeard(lastMs: Long): Float? {
        val heard = heardAtUs() ?: return null
        val fromUs = heard - lastMs * 1000
        synchronized(this) {
            val first = chunks.floorKey(fromUs) ?: fromUs
            if (first > heard) return null
            val levels = chunks.subMap(first, true, heard, true).values
                .filter { it.endUs > fromUs }
                .map { it.level }
            if (levels.isEmpty()) return null
            return sqrt(levels.sumOf { it.toDouble() * it } / levels.size).toFloat()
        }
    }

    fun clear() = synchronized(this) { chunks.clear() }

    private fun dropUnwanted() {
        if (!keepSamples && !keepLevels) clear()
    }

    private fun forgetBefore(us: Long) {
        while (true) {
            val oldest = chunks.firstEntry() ?: return
            if (oldest.value.endUs >= us) return
            chunks.pollFirstEntry()
        }
    }

    /** The top 16 bits of the sample at [at], which hold its sign at any depth. */
    private fun top16(pcm: ByteArray, at: Int, sampleBytes: Int): Int {
        val high = at + sampleBytes - 1
        return (pcm[high].toInt() shl 8) or (pcm[high - 1].toInt() and 0xFF)
    }

    companion object {
        /** Samples of one channel that MilkDrop draws a frame from. */
        const val SAMPLES = 1024

        private const val DRAWN_SAMPLE_RATE = 44_100
        private const val MAX_SAMPLE_RATE = 44_100
        private const val FULL_SCALE = 32_768.0
        private const val SILENCE: Byte = -128 // 128 unsigned
        private const val KEEP_BEHIND_US = 1_000_000L
    }
}
