package app.winters.octo.design

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

// The grain's strengths as a white picture `side` pixels square, each pixel
// as opaque as its speck is strong. The desktop has its own.
internal fun grainPicture(strengths: ByteArray, side: Int): ImageBitmap {
    val pixels = IntArray(strengths.size) { (strengths[it].toInt() and 0xFF shl 24) or 0xFFFFFF }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888).asImageBitmap()
}
