package app.winters.octo.design

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

// The grain's strengths as a white picture `side` pixels square, each pixel
// as opaque as its speck is strong. The phone has its own.
internal fun grainPicture(strengths: ByteArray, side: Int): ImageBitmap {
    val bytes = ByteArray(strengths.size * 4) { strengths[it / 4] }
    val bitmap = Bitmap()
    bitmap.installPixels(ImageInfo(side, side, ColorType.BGRA_8888, ColorAlphaType.PREMUL), bytes, side * 4)
    bitmap.setImmutable()
    return bitmap.asComposeImageBitmap()
}
