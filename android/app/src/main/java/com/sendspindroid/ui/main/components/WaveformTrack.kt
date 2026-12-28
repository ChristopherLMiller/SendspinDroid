package com.sendspindroid.ui.main.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sendspindroid.UserSettings
import com.sendspindroid.playback.PlaybackService
import com.sendspindroid.playback.WaveformRecorder

private val BAR_WIDTH = 2.dp
private val BAR_GAP = 1.dp

/** Height of a part that is silent or was not heard yet. */
private val MIN_BAR_HEIGHT = 2.dp

private const val UNPLAYED_ALPHA = 0.3f

/** The current track's waveform when Settings has it as the progress bar, or null for the plain bar. */
@Composable
internal fun rememberProgressWaveform(): ByteArray? {
    val changes = remember { UserSettings.changes(UserSettings.KEY_WAVEFORM_PROGRESS) { UserSettings.waveformProgress } }
    val enabled by changes.collectAsStateWithLifecycle(initialValue = UserSettings.waveformProgress)
    val waveform by PlaybackService.waveform.collectAsStateWithLifecycle()
    return if (enabled) waveform else null
}

/**
 * A track's waveform as bars, those before [progress] (0 to 1) in full color.
 * What was not heard yet is a thin line.
 */
@Composable
internal fun WaveformTrack(
    waveform: ByteArray,
    progress: () -> Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val barWidth = BAR_WIDTH.toPx()
        val pitch = barWidth + BAR_GAP.toPx()
        val levels = waveformBars(waveform, (size.width / pitch).toInt())
        val minHeight = MIN_BAR_HEIGHT.toPx()
        val playedTo = progress() * size.width
        levels.forEachIndexed { i, level ->
            val height = (level * size.height).coerceAtLeast(minHeight)
            val x = i * pitch
            drawRoundRect(
                color = if (x < playedTo) color else color.copy(alpha = color.alpha * UNPLAYED_ALPHA),
                topLeft = Offset(x, (size.height - height) / 2),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2),
            )
        }
    }
}

/** Height of the quietest music, apart from what is silent or not heard yet. */
private const val QUIET_HEIGHT = 0.12f

/**
 * [count] bar heights, 0 to 1, from a [WaveformRecorder] waveform.
 *
 * Most music is mastered to stay near one level, which drawn to scale is a
 * row of equal bars. So the heights run between the track's own quiet and
 * loud parts instead: the tenth of the bars below the one, and the few above
 * the other, are what they are measured against.
 */
internal fun waveformBars(waveform: ByteArray, count: Int): FloatArray {
    if (count <= 0 || waveform.isEmpty()) return FloatArray(0)
    val levels = List(count) { i ->
        val from = i * waveform.size / count
        val to = maxOf(from + 1, (i + 1) * waveform.size / count)
        val known = (from until to).mapNotNull { WaveformRecorder.level(waveform[it]) }
        if (known.isEmpty()) null else known.average().toFloat()
    }
    val sorted = levels.filterNotNull().filter { it > 0f }.sorted()
    if (sorted.isEmpty()) return FloatArray(count)
    val loud = sorted[sorted.size - 1 - sorted.size * 3 / 100]
    // At most this near to loud, so that a steady track still looks steady
    val quiet = minOf(sorted[(sorted.size - 1) / 10], loud * 0.7f)
    return FloatArray(count) { i ->
        val level = levels[i] ?: 0f
        if (level <= quiet) {
            QUIET_HEIGHT * level / quiet
        } else {
            (QUIET_HEIGHT + (1 - QUIET_HEIGHT) * (level - quiet) / (loud - quiet)).coerceAtMost(1f)
        }
    }
}
