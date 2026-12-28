package com.sendspindroid.playback

import android.util.Log
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Draws a track's waveform as it is listened to, and keeps it for the next
 * time. The protocol carries no waveform of the whole track, so a part not
 * heard yet is unknown (0).
 *
 * A crossfade hides both ends of a track: the server reports the next one
 * only once the mix is over, already some seconds in. Those seconds were
 * heard, as the mix, and stand in for the start until it is heard by itself;
 * the end of the last track fades out.
 *
 * Not thread-safe: one caller at a time. [track] and [save] read and write
 * files.
 */
class WaveformRecorder(private val store: WaveformStore) {

    private var key: String? = null
    private var durationMs = 0L
    private var bins = ByteArray(BINS)
    private var unsaved = false

    // The waveform as it was when the track came on
    private var binsBefore = bins

    private var lastPositionMs = NOWHERE
    private var lastHeardAtMs = NOWHERE

    // The bin being heard, and the energy heard in it so far
    private var bin = -1
    private var energy = 0.0
    private var heardInBin = 0

    /** When, on the caller's clock, and how loud: what was last heard without a break. */
    private class Heard(val atMs: Long, val level: Float)
    private val recent = ArrayDeque<Heard>()

    /** The waveform so far: see [level] for reading a bin. */
    fun snapshot(): ByteArray = bins.copyOf()

    /**
     * Turns to the track of [newKey], or to none, which is at [positionMs] now
     * ([nowMs]). True when that is another track.
     */
    fun track(newKey: String?, newDurationMs: Long, positionMs: Long, nowMs: Long): Boolean {
        if (newKey == key) return false
        val ranOn = key != null && nowMs - lastHeardAtMs in 0..MAX_BREAK_MS &&
            durationMs - lastPositionMs <= MAX_CROSSFADE_MS
        // A crossfade when the new track is past its start already
        val mixedMs = positionMs.takeIf { ranOn && it in MIN_CROSSFADE_MS..MAX_CROSSFADE_MS } ?: 0L
        if (ranOn) finishTrack(mixedMs)
        save()

        key = newKey
        durationMs = newDurationMs
        bins = newKey?.let(store::load) ?: ByteArray(BINS)
        binsBefore = bins.copyOf()
        lastPositionMs = NOWHERE
        bin = -1
        if (newKey != null && mixedMs > 0 && newDurationMs > 0) startFromMix(mixedMs, nowMs)
        return true
    }

    /** The audio at [positionMs] is heard at [nowMs], at RMS [level], 0 to 1. True when the waveform changed. */
    fun heard(positionMs: Long, level: Float, nowMs: Long): Boolean {
        // The position stands still at the end when the audio runs on
        if (key == null || positionMs !in 0 until durationMs) return false
        if (nowMs - lastHeardAtMs !in 0..MAX_BREAK_MS) recent.clear()
        recent.addLast(Heard(nowMs, level))
        while (nowMs - recent.first().atMs > MAX_CROSSFADE_MS) recent.removeFirst()
        lastHeardAtMs = nowMs

        val now = binAt(positionMs)
        // On a short track the position passes several bins between two calls
        val from = if (positionMs - lastPositionMs in 0..MAX_BREAK_MS) minOf(binAt(lastPositionMs) + 1, now) else now
        lastPositionMs = positionMs
        if (now != bin) {
            bin = now
            energy = 0.0
            heardInBin = 0
        }
        energy += level.toDouble() * level
        heardInBin++
        val value = valueOf(sqrt(energy / heardInBin).toFloat())
        var changed = false
        for (i in from..now) {
            if (bins[i] != value) {
                bins[i] = value
                changed = true
            }
        }
        unsaved = unsaved || changed
        return changed
    }

    /** The track is over, the last [mixedMs] of it mixed with the next one. */
    private fun finishTrack(mixedMs: Long) {
        val last = binAt(lastPositionMs)
        // What an earlier play heard there may be the track alone
        if (mixedMs > 0) {
            for (i in binAt((lastPositionMs - mixedMs).coerceAtLeast(0))..last) {
                if (binsBefore[i] != UNKNOWN) bins[i] = binsBefore[i]
            }
        }
        val level = level(bins[last]) ?: return
        val left = BINS - last
        for (i in last + 1 until BINS) {
            if (bins[i] == UNKNOWN) bins[i] = valueOf(level * (BINS - i) / left)
        }
        unsaved = true
    }

    /** The first [mixedMs] of the track were heard just now, under the end of the last one. */
    private fun startFromMix(mixedMs: Long, nowMs: Long) {
        for (i in 0 until binAt(mixedMs)) {
            if (bins[i] != UNKNOWN) continue
            val heardAtMs = nowMs - mixedMs + durationMs * i / BINS
            val heard = recent.minByOrNull { abs(it.atMs - heardAtMs) } ?: return
            if (abs(heard.atMs - heardAtMs) > MAX_BREAK_MS) continue
            bins[i] = valueOf(heard.level)
            unsaved = true
        }
    }

    fun save() {
        val current = key ?: return
        if (!unsaved) return
        store.save(current, bins)
        unsaved = false
    }

    private fun binAt(positionMs: Long): Int =
        (positionMs * BINS / durationMs).toInt().coerceIn(0, BINS - 1)

    companion object {
        /** Parts a track is divided in. */
        const val BINS = 400

        private const val MAX_VALUE = 254
        private const val UNKNOWN: Byte = 0

        /** A longer time between two calls, or step in the position, is a pause or a seek. */
        private const val MAX_BREAK_MS = 1_000L

        private const val MIN_CROSSFADE_MS = 1_000L

        /** Music Assistant mixes up to 45 seconds. */
        private const val MAX_CROSSFADE_MS = 60_000L

        private const val NOWHERE = -1_000_000_000L

        /** The square root leaves more steps for quiet music. */
        private fun valueOf(level: Float): Byte =
            (1 + (sqrt(level.coerceIn(0f, 1f)) * MAX_VALUE).roundToInt()).toByte()

        /** The level a bin holds, 0 to 1, or null for a part not heard yet. */
        fun level(bin: Byte): Float? {
            val value = bin.toInt() and 0xFF
            if (value == 0) return null
            val root = (value - 1f) / MAX_VALUE
            return root * root
        }

        /** What tells one track from another, or null when there is not enough to. */
        fun keyOf(title: String?, artist: String?, album: String?, durationMs: Long): String? =
            if (title.isNullOrEmpty() || durationMs <= 0) {
                null
            } else {
                // In seconds: servers do not always repeat the exact milliseconds
                listOf(title, artist.orEmpty(), album.orEmpty(), durationMs / 1000).joinToString("\n")
            }
    }
}

/** Waveforms on disk, one small file a track, the least recently heard dropped first. */
class WaveformStore(private val dir: File, private val maxTracks: Int = 2_000) {

    fun load(key: String): ByteArray? = try {
        file(key).takeIf { it.length() == WaveformRecorder.BINS.toLong() }?.readBytes()
    } catch (e: Exception) {
        Log.w(TAG, "Could not read a waveform", e)
        null
    }

    fun save(key: String, bins: ByteArray) {
        try {
            dir.mkdirs()
            file(key).writeBytes(bins)
            val files = dir.listFiles().orEmpty()
            if (files.size > maxTracks) {
                files.sortedBy { it.lastModified() }.take(files.size - maxTracks).forEach { it.delete() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not save a waveform", e)
        }
    }

    private fun file(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(dir, hash.joinToString("") { "%02x".format(it) })
    }

    private companion object {
        const val TAG = "WaveformStore"
    }
}
