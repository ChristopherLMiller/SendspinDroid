package com.sendspindroid.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.core.content.ContextCompat
import com.sendspindroid.R
import java.io.ByteArrayOutputStream

/**
 * The picture of a server in Android Auto's server list: a speaker on a color
 * that stays the server's own, so two servers can be told apart at a glance.
 * [ArtworkProvider] serves them.
 */
internal object ServerTileArt {

    private const val SIZE_PX = 320

    /** Top left and bottom right of each tile's gradient, dark enough for white on top. */
    private val COLORS = listOf(
        0xFF7E57C2.toInt() to 0xFF38207A.toInt(),
        0xFF1E88E5.toInt() to 0xFF0B3C78.toInt(),
        0xFF00897B.toInt() to 0xFF003F38.toInt(),
        0xFFD81B60.toInt() to 0xFF6A0A35.toInt(),
        0xFFEF6C00.toInt() to 0xFF7A2E00.toInt(),
        0xFF43A047.toInt() to 0xFF17501B.toInt(),
    )

    val count: Int get() = COLORS.size

    /** Which tile the server known by [key] has. */
    fun indexFor(key: String): Int = Math.floorMod(key.hashCode(), COLORS.size)

    /** Tile [index] as a JPEG. */
    fun render(context: Context, index: Int): ByteArray {
        val (from, to) = COLORS[index]
        val size = SIZE_PX.toFloat()
        val bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawRect(0f, 0f, size, size, Paint().apply {
            shader = LinearGradient(0f, 0f, size, size, from, to, Shader.TileMode.CLAMP)
        })
        ContextCompat.getDrawable(context, R.drawable.ic_auto_servers)?.run {
            val inset = SIZE_PX / 4
            setBounds(inset, inset, SIZE_PX - inset, SIZE_PX - inset)
            draw(canvas)
        }
        return ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)
            bitmap.recycle()
            stream.toByteArray()
        }
    }
}
