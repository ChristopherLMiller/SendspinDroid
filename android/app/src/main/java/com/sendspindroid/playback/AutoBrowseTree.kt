package com.sendspindroid.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.sendspindroid.model.UnifiedServer
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Builds the media item lists for the Android Auto / MediaLibraryService
 * browse tree.
 *
 * Extracted from PlaybackService so the list-shaping rules are unit-testable
 * without a running service. The critical invariant enforced here:
 *
 * **A browsable node must never resolve to an empty list.** Android Auto
 * renders an empty children list as a blank "unable to load content" screen,
 * which fails Google Play's automated Auto quality review (the app was
 * rejected for exactly this when no SendSpin server was reachable). Every
 * list-producing function therefore falls back to a non-interactive message
 * item that tells the user what to do next.
 */
object AutoBrowseTree {

    // Browse tree media IDs
    const val MEDIA_ID_ROOT = "root"
    const val MEDIA_ID_DISCOVERED = "discovered_servers"
    const val MEDIA_ID_SERVER_PREFIX = "server_"
    const val MEDIA_ID_SAVED_SERVER_PREFIX = "saved_server_"

    // The connected server. Tapping it plays, which takes Android Auto to its
    // Now Playing screen, and leaves the connection alone.
    const val MEDIA_ID_NOW_PLAYING = "now_playing"

    // Non-interactive informational rows (neither playable nor browsable)
    const val MEDIA_ID_MESSAGE_PREFIX = "message_"
    const val MEDIA_ID_MESSAGE_NO_SERVERS = "${MEDIA_ID_MESSAGE_PREFIX}no_servers"

    // Android Auto content style hint keys
    const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
    const val CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    const val CONTENT_STYLE_SINGLE_ITEM = "android.media.browse.CONTENT_STYLE_SINGLE_ITEM_HINT"
    const val CONTENT_STYLE_GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
    const val CONTENT_STYLE_LIST = 1
    const val CONTENT_STYLE_GRID = 2

    const val GROUP_SAVED = "Your servers"
    const val GROUP_DISCOVERED = "Found nearby"

    /**
     * The connection as the list shows it. [server] is null for a server that
     * connected to us, [title] while nothing is playing.
     */
    data class NowPlaying(
        val server: UnifiedServer?,
        val serverName: String,
        val title: String?,
        val artist: String?,
        val artworkUri: Uri?,
    )

    /**
     * Root tabs. SendSpin has no library, so the only root tab is the
     * "Servers" node used to choose or switch a server from the car.
     */
    fun rootChildren(isConnected: Boolean, iconUri: Uri? = null): List<MediaItem> {
        return listOf(
            browsableItem(
                mediaId = MEDIA_ID_DISCOVERED,
                title = "Servers",
                subtitle = if (isConnected) "Connected" else null,
                artworkUri = iconUri
            )
        )
    }

    /**
     * Children of the "Servers" node: what is playing now, if connected, then
     * the other saved servers (most recently connected first) and the
     * mDNS-discovered servers not already saved, each under its heading.
     * [artFor] gives a server its picture.
     *
     * When there is nothing to show yet, waits up to [discoveryWaitMs] for the
     * first mDNS result so the initial browse on Android Auto doesn't race
     * discovery and come back empty. If still nothing after the wait, returns
     * a "No servers found" guidance row instead of an empty list. Later
     * discoveries refresh the node via notifyChildrenChanged.
     */
    suspend fun serverListChildren(
        savedServers: List<UnifiedServer>,
        discoveredServersFlow: StateFlow<List<UnifiedServer>>,
        discoveryWaitMs: Long,
        nowPlaying: NowPlaying? = null,
        connectingServerId: String? = null,
        artFor: (UnifiedServer) -> Uri? = { null },
    ): List<MediaItem> {
        var discovered = discoveredServersFlow.value
        if (nowPlaying == null && savedServers.isEmpty() && discovered.isEmpty() && discoveryWaitMs > 0) {
            withTimeoutOrNull(discoveryWaitMs) {
                discoveredServersFlow.first { it.isNotEmpty() }
            }
            discovered = discoveredServersFlow.value
        }

        val connected = nowPlaying?.server
        val savedItems = savedServers
            .filter { it.id != connected?.id }
            .sortedByDescending { it.lastConnectedMs }
            .map { savedServerItem(it, connecting = it.id == connectingServerId, artworkUri = artFor(it)) }
        val discoveredItems = discovered.mapNotNull { server ->
            val address = server.local?.address ?: return@mapNotNull null
            if (server.id == connected?.id || address == connected?.local?.address) return@mapNotNull null
            playableServerItem(server.name, address, artFor(server))
        }

        val items = listOfNotNull(nowPlaying?.let { nowPlayingItem(it) }) + savedItems + discoveredItems
        return items.ifEmpty {
            listOf(
                messageItem(
                    mediaId = MEDIA_ID_MESSAGE_NO_SERVERS,
                    title = "No servers found",
                    subtitle = "Open SendSpin Player on your phone to add a server"
                )
            )
        }
    }

    /**
     * Guidance row for a browse request whose parentId this build no longer
     * recognizes -- e.g. a stale Android Auto subscription to a Music
     * Assistant node from a previous build (Auto restores the last-browsed
     * id). Never return an empty list here: Android Auto renders that as a
     * blank "unable to load content" screen (see the class-level invariant).
     */
    fun unknownParentItem(parentId: String): MediaItem {
        return messageItem(
            mediaId = "$MEDIA_ID_MESSAGE_PREFIX$parentId",
            title = "Nothing to show"
        )
    }

    /** A browsable (folder) node. */
    fun browsableItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUri: Uri? = null
    ): MediaItem {
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artworkUri)
                    .setIsPlayable(false)
                    .setIsBrowsable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build()
            )
            .build()
    }

    /** A playable row for an mDNS-discovered server (media ID keyed by address). */
    fun playableServerItem(name: String, address: String, artworkUri: Uri? = null): MediaItem =
        tile("$MEDIA_ID_SERVER_PREFIX$address", name, "Tap to connect", artworkUri, GROUP_DISCOVERED)

    /** The current track, or the connected server while nothing plays. */
    fun nowPlayingItem(now: NowPlaying): MediaItem {
        val title = now.title?.takeIf { it.isNotBlank() }
        return tile(
            mediaId = MEDIA_ID_NOW_PLAYING,
            title = title ?: now.serverName,
            subtitle = if (title != null) now.artist.orEmpty() else "Tap to play",
            artworkUri = now.artworkUri,
            group = "Connected to ${now.serverName}",
        )
    }

    private fun tile(mediaId: String, title: String, subtitle: String, artworkUri: Uri?, group: String) =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artworkUri)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(Bundle().apply { putString(CONTENT_STYLE_GROUP_TITLE, group) })
                    .build()
            )
            .build()

    /** A playable row for a saved server (media ID keyed by server UUID). */
    fun savedServerItem(
        server: UnifiedServer,
        connecting: Boolean = false,
        artworkUri: Uri? = null,
    ): MediaItem {
        val subtitle = when {
            server.local == null -> ""
            connecting -> "Connecting..."
            server.isDefaultServer -> "Default server"
            server.lastConnectedMs > 0 ->
                "Last used ${server.formattedLastConnected.replaceFirstChar { it.lowercase() }}"
            else -> "Tap to connect"
        }
        return tile("$MEDIA_ID_SAVED_SERVER_PREFIX${server.id}", server.name, subtitle, artworkUri, GROUP_SAVED)
    }

    /**
     * A non-interactive informational row. Neither playable nor browsable, so
     * Android Auto renders it as plain text the user can read but not tap.
     */
    fun messageItem(mediaId: String, title: String, subtitle: String? = null): MediaItem {
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsPlayable(false)
                    .setIsBrowsable(false)
                    // A sentence: a row has room for it, a tile does not
                    .setExtras(Bundle().apply { putInt(CONTENT_STYLE_SINGLE_ITEM, CONTENT_STYLE_LIST) })
                    .build()
            )
            .build()
    }
}
