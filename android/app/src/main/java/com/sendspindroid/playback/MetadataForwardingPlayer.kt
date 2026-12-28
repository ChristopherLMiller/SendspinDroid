package com.sendspindroid.playback

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A ForwardingPlayer that provides dynamic metadata for lock screen and notifications.
 *
 * The problem: ExoPlayer's metadata comes from the MediaItem, which is set once when
 * playback starts. For live streams like SendSpin, track metadata changes dynamically
 * but the lock screen shows stale "no title" text.
 *
 * The solution: This wrapper intercepts [getMediaMetadata] calls and returns our
 * current track metadata. The MediaSession uses this player, so lock screen and
 * notifications always show the current track.
 *
 * ## Usage
 * ```kotlin
 * val forwardingPlayer = MetadataForwardingPlayer(exoPlayer)
 * mediaSession = MediaSession.Builder(this, forwardingPlayer).build()
 *
 * // Update metadata when track changes:
 * forwardingPlayer.updateMetadata("Song Title", "Artist Name", "Album", bitmap)
 * ```
 *
 * @param player The underlying ExoPlayer instance
 * @param onArtworkServed Told, after each metadata update, the URI
 *   [publishArtwork] gave for the current artwork, or null while there is none.
 * @param publishArtwork Serves the artwork's JPEG bytes at a `content://` URI
 *   and returns it (see [ArtworkProvider]). That URI is the one the metadata
 *   carries while there is artwork; without it, the server's URL is.
 */
@UnstableApi
class MetadataForwardingPlayer(
    player: Player,
    private val onArtworkServed: ((Uri?) -> Unit)? = null,
    private val publishArtwork: ((ByteArray) -> Uri)? = null
) : ForwardingPlayer(player) {

    // Current metadata (updated from Go player callbacks)
    @Volatile
    private var currentTitle: String? = null

    @Volatile
    private var currentArtist: String? = null

    @Volatile
    private var currentAlbum: String? = null

    @Volatile
    private var currentArtworkData: ByteArray? = null

    @Volatile
    private var currentArtworkUri: Uri? = null

    // Where publishArtwork serves currentArtworkData; null while there is none.
    @Volatile
    private var currentArtworkContentUri: Uri? = null

    @Volatile
    private var currentAlbumArtist: String? = null

    @Volatile
    private var currentYear: Int? = null

    @Volatile
    private var currentTrackNumber: Int? = null

    // Whether the artwork is the stand-in for a track that has none
    @Volatile
    private var currentArtworkIsFallback = false

    // The stream's format as shown, "FLAC 24-bit / 48 kHz", or null to show none
    @Volatile
    private var currentFormatLabel: String? = null

    // Cached MediaMetadata object (rebuilt when metadata changes)
    @Volatile
    private var cachedMetadata: MediaMetadata = MediaMetadata.EMPTY

    /**
     * Updates the current track metadata.
     *
     * Handles three cases for each string field:
     * - null: Don't update (partial update - preserve existing value)
     * - empty string: Clear the field (track has no data for this field)
     * - non-empty string: Update with new value
     *
     * Call this when receiving metadata updates from the server.
     * The new metadata will be returned by [getMediaMetadata] for
     * lock screen and notification display.
     *
     * @param title Track title (null = preserve, empty = clear)
     * @param artist Track artist (null = preserve, empty = clear)
     * @param album Album name (null = preserve, empty = clear)
     * @param artwork Album artwork bitmap (null = preserve existing)
     * @param artworkUri Artwork URL (null = preserve, empty = clear)
     * @param clearArtwork If true, clears artwork even when bitmap is null
     * @param albumArtist Album artist (null or empty = none)
     * @param year Release year (null = none)
     * @param trackNumber Track number on the album (null = none)
     * @param artworkIsFallback [artwork] is the stand-in for a track that has
     *   none: marked in the metadata's extras ([EXTRA_ARTWORK_FALLBACK]), so
     *   the app can show its own placeholder in its place
     *
     * Unlike the fields above, [albumArtist], [year] and [trackNumber] replace
     * the previous values on every call, so a caller that leaves them out
     * clears them. messaging.md, server/state: "Every message MUST carry the
     * full state of each role object it includes."
     */
    fun updateMetadata(
        title: String?,
        artist: String?,
        album: String?,
        artwork: Bitmap? = null,
        artworkUri: Uri? = null,
        clearArtwork: Boolean = false,
        albumArtist: String? = null,
        year: Int? = null,
        trackNumber: Int? = null,
        artworkIsFallback: Boolean = false
    ) {
        // null = preserve, empty = clear, value = update
        if (title != null) {
            currentTitle = title.ifEmpty { null }
        }
        if (artist != null) {
            currentArtist = artist.ifEmpty { null }
        }
        if (album != null) {
            currentAlbum = album.ifEmpty { null }
        }
        currentAlbumArtist = albumArtist?.ifEmpty { null }
        currentYear = year
        currentTrackNumber = trackNumber

        // Handle artwork bitmap
        if (artwork != null) {
            val jpeg = ByteArrayOutputStream().use { stream ->
                artwork.compress(Bitmap.CompressFormat.JPEG, 90, stream)
                stream.toByteArray()
            }
            currentArtworkData = jpeg
            currentArtworkContentUri = publishArtwork?.invoke(jpeg)
        } else if (clearArtwork) {
            // Explicitly clear artwork (new track has no artwork)
            currentArtworkData = null
            currentArtworkUri = null
            currentArtworkContentUri = null
        }
        // After the clear, so a clear of the image keeps a URL given with it
        if (artworkUri != null) {
            currentArtworkUri = if (artworkUri.toString().isEmpty()) null else artworkUri
        }
        currentArtworkIsFallback = artworkIsFallback && currentArtworkData != null

        // Rebuild cached metadata
        rebuildMetadata()
        onArtworkServed?.invoke(currentArtworkContentUri)

        // Notify listeners that metadata changed
        // This triggers the MediaSession to update notifications
        listeners.forEach { listener ->
            listener.onMediaMetadataChanged(cachedMetadata)
        }
    }

    /**
     * Shows the stream's format after the artist and album on the subtitle,
     * the second line of Android Auto's Now Playing, or no format for null.
     * The title and artist are left alone, so the notification and the lock
     * screen, which show those, are not changed.
     */
    fun setStreamFormatLabel(label: String?) {
        if (label == currentFormatLabel) return
        currentFormatLabel = label
        rebuildMetadata()
        // Only while there is a track: getMediaMetadata shows nothing of ours without one
        if (currentTitle == null && currentArtist == null) return
        listeners.forEach { listener ->
            listener.onMediaMetadataChanged(cachedMetadata)
        }
    }

    /**
     * Rebuilds the cached MediaMetadata from current values.
     */
    private fun rebuildMetadata() {
        // Build subtitle for Android Auto's DISPLAY_SUBTITLE
        // (e.g. "Artist - Album - FLAC 24-bit / 48 kHz")
        val subtitle = listOfNotNull(currentArtist, currentAlbum, currentFormatLabel)
            .joinToString(" - ")
            .ifEmpty { null }

        cachedMetadata = MediaMetadata.Builder()
            .setTitle(currentTitle)
            .setDisplayTitle(currentTitle)
            .setSubtitle(subtitle)  // Android Auto uses DISPLAY_SUBTITLE for second line
            .setArtist(currentArtist)
            .setAlbumTitle(currentAlbum)
            // The track artist stands in when the server sends no album artist.
            .setAlbumArtist(currentAlbumArtist ?: currentArtist)
            // roles/metadata/v1.md: "`year?`: integer - release year". Media3
            // 1.9.0 hands only recordingYear on to the platform session (as
            // METADATA_KEY_YEAR), so it is set as well.
            .setReleaseYear(currentYear)
            .setRecordingYear(currentYear)
            .setTrackNumber(currentTrackNumber)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true)
            .apply {
                // artworkData is for the notification and lock screen. Android
                // Auto reads artworkUri, and loads only a content:// one, so
                // the served copy of the same image goes before the server's URL.
                currentArtworkData?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
                (currentArtworkContentUri ?: currentArtworkUri)?.let { setArtworkUri(it) }
                if (currentArtworkIsFallback) {
                    setExtras(Bundle().apply { putBoolean(EXTRA_ARTWORK_FALLBACK, true) })
                }
            }
            .build()
    }

    /**
     * Clears all metadata (e.g., on disconnect).
     */
    fun clearMetadata() {
        currentTitle = null
        currentArtist = null
        currentAlbum = null
        currentArtworkData = null
        currentArtworkUri = null
        currentArtworkContentUri = null
        currentArtworkIsFallback = false
        currentAlbumArtist = null
        currentYear = null
        currentTrackNumber = null
        cachedMetadata = MediaMetadata.EMPTY
        onArtworkServed?.invoke(null)

        listeners.forEach { listener ->
            listener.onMediaMetadataChanged(cachedMetadata)
        }
    }

    /**
     * Returns our dynamic metadata instead of the static MediaItem metadata.
     *
     * This is the key override - MediaSession calls this to get metadata
     * for lock screen and notifications.
     */
    override fun getMediaMetadata(): MediaMetadata {
        return if (currentTitle != null || currentArtist != null) {
            cachedMetadata
        } else {
            super.getMediaMetadata()
        }
    }

    /**
     * Returns the current media item with our enhanced metadata injected.
     *
     * Android Auto's legacy compat bridge reads metadata from the MediaItem
     * (not getMediaMetadata()), so we must override this to include artwork
     * and other enhanced fields.
     */
    override fun getCurrentMediaItem(): MediaItem? {
        val baseItem = super.getCurrentMediaItem() ?: return null
        val metadata = getMediaMetadata()
        if (metadata == MediaMetadata.EMPTY) return baseItem

        return baseItem.buildUpon()
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        /** In the metadata's extras, true while the artwork is the stand-in for none. */
        const val EXTRA_ARTWORK_FALLBACK = "com.sendspindroid.ARTWORK_FALLBACK"
    }

    // Track listeners for metadata change notifications
    // CopyOnWriteArrayList is thread-safe for iteration while allowing concurrent modification
    private val listeners = CopyOnWriteArrayList<Player.Listener>()

    override fun addListener(listener: Player.Listener) {
        super.addListener(listener)
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners.remove(listener)
    }
}
