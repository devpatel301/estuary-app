package chat.estuary.desktop.tools

import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Renders the app icon (an SVG) for the installers: `estuary.ico` (Windows), `estuary.icns`
 * (macOS), `estuary.png` (Linux) and MSIX's logos (`msix/`), all PNG images. Run by :desktop's
 * `desktopIcons` task. Arguments: the SVG, the output directory.
 */
fun main(args: Array<String>) {
    val (svgPath, outPath) = args
    val svg = File(svgPath).readBytes()
    val out = File(outPath).apply { mkdirs() }
    val cache = HashMap<Int, ByteArray>()
    fun png(size: Int) = cache.getOrPut(size) { render(svg, size) }

    out.resolve("estuary.png").writeBytes(png(512))
    out.resolve("estuary.ico").writeBytes(ico(listOf(16, 20, 24, 32, 40, 48, 64, 128, 256).map { it to png(it) }))
    out.resolve("estuary.icns").writeBytes(
        icns(
            listOf(
                "icp4" to 16, "icp5" to 32, "ic11" to 32, "ic12" to 64, "ic07" to 128,
                "ic13" to 256, "ic08" to 256, "ic14" to 512, "ic09" to 512, "ic10" to 1024,
            ).map { (type, size) -> type to png(size) },
        ),
    )

    // MSIX's logos (Start, the taskbar, the Store), named with the qualifiers its resource index
    // (makepri) picks a size by: scale-* for the tile sizes, targetsize-* for the small icons.
    val msix = out.resolve("msix").apply { mkdirs() }
    fun logo(name: String, size: Int) = msix.resolve(name).writeBytes(png(size))
    for ((scale, factor) in listOf(100 to 1, 200 to 2, 400 to 4)) {
        logo("Square44x44Logo.scale-$scale.png", 44 * factor)
        logo("Square150x150Logo.scale-$scale.png", 150 * factor)
        logo("StoreLogo.scale-$scale.png", 50 * factor)
    }
    for (size in listOf(16, 24, 32, 48, 256)) {
        logo("Square44x44Logo.targetsize-$size.png", size)
        // The taskbar's, without the tile's plate behind it.
        logo("Square44x44Logo.targetsize-${size}_altform-unplated.png", size)
    }
}

/** The SVG drawn at [size]×[size] pixels, as a PNG. */
private fun render(svg: ByteArray, size: Int): ByteArray {
    val dom = SVGDOM(Data.makeFromBytes(svg))
    dom.setContainerSize(size.toFloat(), size.toFloat())
    val surface = Surface.makeRasterN32Premul(size, size)
    dom.render(surface.canvas)
    val png = surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)
    return checkNotNull(png) { "PNG encoding failed" }.bytes
}

/** A Windows icon file of PNG images (Windows Vista and later read those). */
private fun ico(images: List<Pair<Int, ByteArray>>): ByteArray {
    val bytes = ByteArrayOutputStream()
    val le = LittleEndian(bytes)
    le.short(0) // reserved
    le.short(1) // icon
    le.short(images.size)
    var offset = 6 + 16 * images.size
    for ((size, png) in images) {
        le.byte(if (size >= 256) 0 else size) // width (0 = 256)
        le.byte(if (size >= 256) 0 else size) // height
        le.byte(0) // no palette
        le.byte(0) // reserved
        le.short(1) // colour planes
        le.short(32) // bits per pixel
        le.int(png.size)
        le.int(offset)
        offset += png.size
    }
    images.forEach { (_, png) -> bytes.write(png) }
    return bytes.toByteArray()
}

/** A macOS icon file: typed PNG images (OS X 10.7 and later). */
private fun icns(images: List<Pair<String, ByteArray>>): ByteArray {
    val body = ByteArrayOutputStream()
    DataOutputStream(body).use { data ->
        for ((type, png) in images) {
            data.writeBytes(type)
            data.writeInt(8 + png.size)
            data.write(png)
        }
    }
    val file = ByteArrayOutputStream()
    DataOutputStream(file).use { data ->
        data.writeBytes("icns")
        data.writeInt(8 + body.size())
        body.writeTo(data)
    }
    return file.toByteArray()
}

private class LittleEndian(private val out: ByteArrayOutputStream) {
    fun byte(value: Int) = out.write(value and 0xFF)
    fun short(value: Int) {
        byte(value)
        byte(value shr 8)
    }
    fun int(value: Int) {
        short(value)
        short(value shr 16)
    }
}
