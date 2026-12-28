package com.sendspindroid.playback

import android.util.Log
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Draws a track's waveform as it is listened to, and keeps it for the next
 * time. The protocol carries no waveform of the whole track, so a part not
 * heard yet is unknown (0).
 *
 * Not thread-safe: one caller at a time. [track] and [save] read and write
 * files.
 */
class WaveformRecorder(private val store: WaveformStore) {

    private var key: String? = null
    private var bins = ByteArray(BINS)
    private var lastPositionMs = NOWHERE
    private var unsaved = false

    /** The waveform so far: see [level] for reading a bin. */
    fun snapshot(): ByteArray = bins.copyOf()

    /** Turns to the track of [newKey], or to none. True when that is another track. */
    fun track(newKey: String?): Boolean {
        if (newKey == key) return false
        save()
        key = newKey
        bins = newKey?.let(store::load) ?: ByteArray(BINS)
        lastPositionMs = NOWHERE
        return true
    }

    /** The audio at [positionMs] is heard at RMS [level], 0 to 1. True when the waveform changed. */
    fun heard(positionMs: Long, durationMs: Long, level: Float): Boolean {
        if (key == null || durationMs <= 0 || positionMs !in 0..durationMs) return false
        val bin = binAt(positionMs, durationMs)
        // On a short track the position passes several bins between two calls
        val from = if (positionMs - lastPositionMs in 0..MAX_STEP_MS) {
            minOf(binAt(lastPositionMs, durationMs) + 1, bin)
        } else {
            bin
        }
        lastPositionMs = positionMs
        // The square root leaves more steps for quiet music
        val value = 1 + (sqrt(level.coerceIn(0f, 1f)) * MAX_VALUE).roundToInt()
        var changed = false
        for (i in from..bin) {
            if (value > bins[i].toInt() and 0xFF) {
                bins[i] = value.toByte()
                changed = true
            }
        }
        unsaved = unsaved || changed
        return changed
    }

    fun save() {
        val current = key ?: return
        if (!unsaved) return
        store.save(current, bins)
        unsaved = false
    }

    private fun binAt(positionMs: Long, durationMs: Long): Int =
        (positionMs * BINS / durationMs).toInt().coerceIn(0, BINS - 1)

    companion object {
        /** Parts a track is divided in. */
        const val BINS = 400

        private const val MAX_VALUE = 254
        private const val MAX_STEP_MS = 1_000L
        private const val NOWHERE = -1_000_000L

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
