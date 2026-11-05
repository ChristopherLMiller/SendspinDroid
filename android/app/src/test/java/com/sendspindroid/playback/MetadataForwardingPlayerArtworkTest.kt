package com.sendspindroid.playback

import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.Player
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The artwork [MetadataForwardingPlayer] hands the session: a track without
 * art must not keep the previous track's, and the stand-in is marked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MetadataForwardingPlayerArtworkTest {

    private lateinit var player: MetadataForwardingPlayer
    private val image: Bitmap get() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

    @Before
    fun setUp() {
        player = MetadataForwardingPlayer(mockk<Player>(relaxed = true))
    }

    private val isFallback: Boolean
        get() = player.mediaMetadata.extras
            ?.getBoolean(MetadataForwardingPlayer.EXTRA_ARTWORK_FALLBACK) == true

    @Test
    fun `a clear drops the last track's image and URL`() {
        player.updateMetadata("One", "Artist", "Album", artwork = image,
            artworkUri = Uri.parse("http://server/one.jpg"))

        player.updateMetadata("Two", "Artist", "Album", artwork = null,
            artworkUri = Uri.parse(""), clearArtwork = true)

        assertNull(player.mediaMetadata.artworkData)
        assertNull(player.mediaMetadata.artworkUri)
    }

    @Test
    fun `a clear keeps the URL given with it`() {
        player.updateMetadata("One", "Artist", "Album", artwork = image)

        player.updateMetadata("Two", "Artist", "Album", artwork = null,
            artworkUri = Uri.parse("http://server/two.jpg"), clearArtwork = true)

        assertNull(player.mediaMetadata.artworkData)
        assertEquals("http://server/two.jpg", player.mediaMetadata.artworkUri.toString())
    }

    @Test
    fun `the stand-in is marked as such, and real art is not`() {
        player.updateMetadata("One", "Artist", "Album", artwork = image,
            clearArtwork = true, artworkIsFallback = true)
        assertNotNull(player.mediaMetadata.artworkData)
        assertTrue(isFallback)

        player.updateMetadata("Two", "Artist", "Album", artwork = image)
        assertFalse(isFallback)
    }
}
