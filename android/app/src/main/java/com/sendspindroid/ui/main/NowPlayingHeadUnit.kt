package com.sendspindroid.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sendspindroid.R
import com.sendspindroid.ui.adaptive.AdaptiveDefaults
import com.sendspindroid.ui.adaptive.FormFactor
import com.sendspindroid.sendspin.protocol.StreamFormat
import com.sendspindroid.ui.main.components.AlbumArtCard
import com.sendspindroid.ui.main.components.GroupAndFormatLine
import com.sendspindroid.ui.main.components.PlayModes
import com.sendspindroid.ui.main.components.RepeatButton
import com.sendspindroid.ui.main.components.ShuffleButton
import com.sendspindroid.ui.main.components.TvTrackProgressBar

/**
 * Head unit Now Playing layout for large portrait car touchscreens.
 *
 * Vertical layout optimized for glanceable car use:
 * - Large album art at top
 * - Track info + visual progress bar with time labels
 * - Single row of oversized controls: shuffle, prev, play, next, repeat, switch group
 */
@Composable
fun NowPlayingHeadUnit(
    metadata: TrackMetadata,
    groupName: String,
    streamFormat: StreamFormat? = null,
    artworkSource: ArtworkSource?,
    isBuffering: Boolean,
    isPlaying: Boolean,
    controlsEnabled: Boolean,
    accentColor: Color?,
    positionMs: Long,
    durationMs: Long,
    positionUpdatedAt: Long = 0L,
    playbackSpeed: Int = 1000,
    onPreviousClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onSwitchGroupClick: () -> Unit,
    modes: PlayModes = PlayModes(),
    modifier: Modifier = Modifier
) {
    val formFactor = FormFactor.HEADUNIT

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = AdaptiveDefaults.screenPadding(formFactor)),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        // Album Art - large, centered
        AlbumArtCard(
            artworkSource = artworkSource,
            isBuffering = isBuffering,
            maxWidth = AdaptiveDefaults.albumArtMaxSize(formFactor),
            modifier = Modifier.fillMaxWidth(0.65f)
        )

        Spacer(modifier = Modifier.height(20.dp))

        // Track Title
        Text(
            text = metadata.title.ifEmpty { stringResource(R.string.not_playing) },
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            fontSize = AdaptiveDefaults.titleTextSize(formFactor),
            letterSpacing = (-0.02).sp,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Artist / Album
        val metadataText = buildHeadUnitMetadata(metadata.artist, metadata.album)
        if (metadataText.isNotEmpty()) {
            Text(
                text = metadataText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = AdaptiveDefaults.bodyTextSize(formFactor),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Group Name and the stream's format
        if (groupName.isNotEmpty() || streamFormat != null) {
            Spacer(modifier = Modifier.height(6.dp))
            GroupAndFormatLine(
                groupName = groupName,
                streamFormat = streamFormat,
                groupStyle = MaterialTheme.typography.labelLarge,
                formatStyle = MaterialTheme.typography.labelMedium
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Visual progress bar with time labels
        TvTrackProgressBar(
            positionMs = positionMs,
            durationMs = durationMs,
            playbackSpeed = playbackSpeed,
            accentColor = accentColor,
            positionUpdatedAt = positionUpdatedAt,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Playback Controls -- single row: shuffle, prev, PLAY, next, repeat, switch group
        HeadUnitControls(
            isPlaying = isPlaying,
            controlsEnabled = controlsEnabled,
            accentColor = accentColor,
            modes = modes,
            onSwitchGroupClick = onSwitchGroupClick,
            onPreviousClick = onPreviousClick,
            onPlayPauseClick = onPlayPauseClick,
            onNextClick = onNextClick
        )

        Spacer(modifier = Modifier.height(16.dp))
    }
}

/**
 * Head unit control row: shuffle - prev - PLAY - next - repeat - switch group
 * All in a single row with oversized touch targets. Where the screen is too
 * narrow for that, shuffle, switch group and repeat get a row of their own.
 */
@Composable
private fun HeadUnitControls(
    isPlaying: Boolean,
    controlsEnabled: Boolean,
    accentColor: Color?,
    modes: PlayModes,
    onSwitchGroupClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val playSize = 80.dp
    val transportSize = 64.dp
    val secondarySize = 54.dp
    val playIconSize = 36.dp
    val transportIconSize = 30.dp
    val secondaryIconSize = 24.dp
    val buttonAccent = accentColor ?: MaterialTheme.colorScheme.primary

    val gap = 10.dp

    val switchGroup: @Composable () -> Unit = {
        IconButton(
            onClick = onSwitchGroupClick,
            enabled = controlsEnabled,
            modifier = Modifier.size(secondarySize)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_speaker_group),
                contentDescription = stringResource(R.string.accessibility_switch_group_button),
                modifier = Modifier.size(secondaryIconSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    val shuffle: @Composable () -> Unit = {
        ShuffleButton(
            modes, controlsEnabled,
            size = secondarySize, iconSize = secondaryIconSize, accent = buttonAccent
        )
    }
    val repeat: @Composable () -> Unit = {
        RepeatButton(
            modes, controlsEnabled,
            size = secondarySize, iconSize = secondaryIconSize, accent = buttonAccent
        )
    }
    val transport: @Composable () -> Unit = {
        // Previous
        IconButton(
            onClick = onPreviousClick,
            enabled = controlsEnabled,
            modifier = Modifier.size(transportSize)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_skip_previous),
                contentDescription = stringResource(R.string.accessibility_previous_button),
                modifier = Modifier.size(transportIconSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Play/Pause - accent colored, largest button
        FilledIconButton(
            onClick = onPlayPauseClick,
            enabled = controlsEnabled,
            modifier = Modifier.size(playSize),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = buttonAccent,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            Icon(
                painter = painterResource(
                    if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                ),
                contentDescription = stringResource(R.string.accessibility_play_button),
                modifier = Modifier.size(playIconSize)
            )
        }

        // Next
        IconButton(
            onClick = onNextClick,
            enabled = controlsEnabled,
            modifier = Modifier.size(transportSize)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_skip_next),
                contentDescription = stringResource(R.string.accessibility_next_button),
                modifier = Modifier.size(transportIconSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val singleRowWidth = playSize + transportSize * 2 + gap * 2 +
            (secondarySize + gap) * (modes.count + 1)
        val singleRow = singleRowWidth <= maxWidth

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (singleRow) shuffle()
                transport()
                if (singleRow) {
                    repeat()
                    switchGroup()
                }
            }
            if (!singleRow) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    shuffle()
                    switchGroup()
                    repeat()
                }
            }
        }
    }
}

private fun buildHeadUnitMetadata(artist: String, album: String): String {
    return buildString {
        if (artist.isNotEmpty()) append(artist)
        if (album.isNotEmpty()) {
            if (isNotEmpty()) append(" -- ")
            append(album)
        }
    }
}
