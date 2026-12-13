package chat.estuary.media

import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class DesktopMediaToolsTest {

    @Test
    fun squarePictureIsACentredSquareJpeg() = runBlocking {
        val dir = Files.createTempDirectory("estuary-media").toFile()
        try {
            val surface = Surface.makeRasterN32Premul(900, 600)
            surface.canvas.clear(Color.RED)
            val png = dir.resolve("wide.png").apply { writeBytes(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes) }
            val out = DesktopMediaTools(dir.resolve("outgoing")).squarePicture(png.toURI().toString())
            val image = Image.makeFromEncoded(java.io.File(out).readBytes())
            assertEquals(600 to 600, image.width to image.height)
            assertEquals(listOf(0xFF.toByte(), 0xD8.toByte()), java.io.File(out).readBytes().take(2))
        } finally {
            dir.deleteRecursively()
        }
    }
}
