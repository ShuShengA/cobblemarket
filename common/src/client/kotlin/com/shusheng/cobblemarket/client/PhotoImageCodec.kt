package com.shusheng.cobblemarket.client

import net.minecraft.client.texture.NativeImage
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/**
 * 照片图片的编解码工具（2026-11-20）。
 *
 * ⚠⚠ **MC 的 `NativeImage.read` 只支持 PNG**（STB 在客户端编译时通常裁掉了 JPEG）——
 *   照片是 JPEG，直接 `NativeImage.read` 会解码失败（实测日志：三档 JPEG 编码成功、解码全挂）。
 *   所以 JPEG 一律走 **ImageIO → BufferedImage → NativeImage** 这条路。
 *
 * 线程：ImageIO 解码与像素转换都是纯内存操作，可以在后台线程做；
 * 只有 `TextureManager.registerTexture` 必须在客户端主线程。
 */
object PhotoImageCodec {

    /** 解码 JPEG（或任意 ImageIO 支持的格式）；失败返回 null */
    fun decode(bytes: ByteArray): BufferedImage? =
        runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()

    /**
     * 解码 JPEG 并缩到指定尺寸（**相册缩略图**用）。
     *
     * ⚠ 直接 `ImageIO.read` 解 1280 宽的照片要十几毫秒 —— 相册一屏十几张会卡；
     *   这里用 `ImageReadParam.setSourceSubsampling` 让 JPEG **按 1/2、1/4、1/8… 块降采样解码**，
     *   再平滑缩到目标尺寸，单张 1~3ms。
     */
    fun decodeThumbnail(bytes: ByteArray, outW: Int, outH: Int): BufferedImage? = runCatching {
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes))?.use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) return@runCatching null
            val reader = readers.next()
            try {
                reader.input = input
                val fullW = reader.getWidth(0)
                var sub = 1
                while (fullW / (sub * 2) >= outW) sub *= 2
                val param = reader.defaultReadParam
                param.setSourceSubsampling(sub, sub, 0, 0)
                val src = reader.read(0, param)
                val out = BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB)
                val g = out.createGraphics()
                try {
                    g.setRenderingHint(
                        java.awt.RenderingHints.KEY_INTERPOLATION,
                        java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR
                    )
                    g.drawImage(src, 0, 0, outW, outH, null)
                } finally {
                    g.dispose()
                }
                out
            } finally {
                reader.dispose()
            }
        }
    }.getOrNull()

    /**
     * BufferedImage（ARGB 打包）→ NativeImage。
     * ⚠ `NativeImage.setColor` 吃的是内存 RGBA 布局（小端 int = ABGR），
     *   所以这里把 `a<<24|r<<16|g<<8|b` 转成 `a<<24|b<<16|g<<8|r`。
     */
    fun toNativeImage(image: BufferedImage): NativeImage {
        val native = NativeImage(image.width, image.height, false)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val argb = image.getRGB(x, y)
                val a = (argb ushr 24) and 0xFF
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                native.setColor(x, y, (a shl 24) or (b shl 16) or (g shl 8) or r)
            }
        }
        return native
    }

    /**
     * NativeImage（ABGR 打包）→ 不透明的 BufferedImage（TYPE_INT_RGB）。
     * 照片没有透明像素；用于重新编码 / 转存。逐像素，**主线程调用**（约 1280×675）。
     */
    fun nativeToBufferedRgb(image: NativeImage): BufferedImage {
        val buffered = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                buffered.setRGB(x, y, argbFromAbgr(image.getColor(x, y)))
            }
        }
        return buffered
    }

    /**
     * `NativeImage.copyPixelsRgba()` 拿到的 ABGR 像素数组 → BufferedImage（TYPE_INT_RGB）。
     * 批量 `setRGB` 一次写入；**后台线程**可用于编码前的画布快照（数组是副本，不碰 NativeImage）。
     */
    fun bufferedFromAbgrPixels(pixels: IntArray, width: Int, height: Int): BufferedImage {
        val argb = IntArray(width * height)
        for (i in argb.indices) argb[i] = argbFromAbgr(pixels[i])
        val buffered = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        buffered.setRGB(0, 0, width, height, argb, 0, width)
        return buffered
    }

    /** 0xRRGGBB → NativeImage 的 ABGR 打包（alpha = FF），供画笔颜色用 */
    fun packOpaqueAbgr(rgb: Int): Int =
        (0xFF shl 24) or ((rgb and 0xFF) shl 16) or (rgb and 0x00FF00) or ((rgb ushr 16) and 0xFF)

    /** ABGR 打包 int（R 低 8 位、A 高 8 位）→ ARGB 打包 int */
    private fun argbFromAbgr(abgr: Int): Int {
        val a = (abgr ushr 24) and 0xFF
        val r = abgr and 0xFF
        val g = (abgr ushr 8) and 0xFF
        val b = (abgr ushr 16) and 0xFF
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
