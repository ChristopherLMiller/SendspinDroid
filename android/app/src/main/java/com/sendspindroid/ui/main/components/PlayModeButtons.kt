package com.sendspindroid.ui.main.components

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sendspindroid.R
import com.sendspindroid.playback.ModeButtons
import com.sendspindroid.sendspin.protocol.ControllerState
import com.sendspindroid.ui.adaptive.tvFocusRing

/**
 * Shuffle and repeat as Now Playing shows them: the modes the server reports.
 *
 * @param shuffle Whether shuffle is on, or null to show no button
 * @param repeat "off", "all" or "one", or null to show no button
 */
data class PlayModes(
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val onShuffleClick: () -> Unit = {},
    val onRepeatClick: () -> Unit = {},
) {
    /** How many buttons there are. */
    val count: Int get() = listOfNotNull(shuffle, repeat).size

    companion object {
        /** A mode whose command the server does not take gets no button, as in [ModeButtons]. */
        fun of(state: ControllerState?, onShuffleClick: () -> Unit, onRepeatClick: () -> Unit) = PlayModes(
            shuffle = ModeButtons.nextShuffle(state)?.let { state?.shuffle == true },
            repeat = ModeButtons.nextRepeat(state)?.let { state?.repeat ?: "off" },
            onShuffleClick = onShuffleClick,
            onRepeatClick = onRepeatClick,
        )
    }
}

/** Filled with [accent] while shuffle is on. Nothing while the server offers no shuffle. */
@Composable
fun ShuffleButton(
    modes: PlayModes,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 20.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val on = modes.shuffle ?: return
    ModeButton(
        icon = R.drawable.ic_shuffle,
        label = if (on) R.string.shuffle_on else R.string.shuffle_off,
        on = on,
        onClick = modes.onShuffleClick,
        enabled = enabled,
        size = size,
        iconSize = iconSize,
        accent = accent,
        modifier = modifier,
    )
}

/** Filled with [accent] while repeat is on, with a 1 in the icon for repeat one. */
@Composable
fun RepeatButton(
    modes: PlayModes,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 20.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val repeat = modes.repeat ?: return
    ModeButton(
        icon = if (repeat == "one") R.drawable.ic_repeat_one else R.drawable.ic_repeat,
        label = when (repeat) {
            "all" -> R.string.repeat_all
            "one" -> R.string.repeat_one
            else -> R.string.repeat_off
        },
        on = repeat == "all" || repeat == "one",
        onClick = modes.onRepeatClick,
        enabled = enabled,
        size = size,
        iconSize = iconSize,
        accent = accent,
        modifier = modifier,
    )
}

@Composable
private fun ModeButton(
    icon: Int,
    label: Int,
    on: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
    size: Dp,
    iconSize: Dp,
    accent: Color,
    modifier: Modifier,
) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(size)
            .tvFocusRing(shape = CircleShape),
        colors = if (on) {
            IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = accent,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        } else {
            IconButtonDefaults.filledTonalIconButtonColors()
        }
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = stringResource(label),
            modifier = Modifier.size(iconSize)
        )
    }
}
