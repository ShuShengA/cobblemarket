package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.PhotoNetwork
import net.minecraft.client.texture.NativeImage
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * **照片上传压缩管线**（2026-11-21 从 `PhotoCapture` 抽出来，拍照确认界面与照片编辑器共用）。
 *
 * 规则与 1.3.9 拍照时完全一致：
 * - 宽度由大到小尝试 [WIDTHS]（1280 → 1024 → 768），宽于源图时直接用源图（不放大）；
 * - JPEG 质量 0.85 起每档 −0.05，压到 [MAX_BYTES]（256KB）以内，最低 0.35；
 * - 成功后把字节**再解码成预览 NativeImage**（与聊天悬停的解码路径一致，颜色不会错）。
 *
 * ⚠⚠ **MC 的 `NativeImage.read` 只支持 PNG**（STB 在客户端编译时裁掉了 JPEG）——
 *   预览解码必须走 [PhotoImageCodec.decode]（ImageIO），见 1.3.9 的实测日志。
 * ⚠ 本函数是纯内存操作，放**后台线程**调用；返回的 `NativeImage` 由调用方注册纹理或 close。
 */
object PhotoCompressor {

    /**
     * 上传图的宽度候选（高度按 [compress] 的 aspect 算）。
     * JPEG 压到上限仍不达标才逐档降；宽于源图的档直接用源图（放大不会更清晰）。
     */
    private val WIDTHS = listOf(1280, 1024, 768)

    /** 单张上限（与服务端一致） */
    private const val MAX_BYTES = PhotoNetwork.MAX_PHOTO_BYTES

    /** JPEG 质量：0.85 起，每档 −0.05，最低 0.35（再低画质不可用，宁可降分辨率） */
    private const val MAX_QUALITY = 0.85f
    private const val MIN_QUALITY = 0.35f
    private const val QUALITY_STEP = 0.05f

    /**
     * 后台线程：按 [WIDTHS] 由大到小尝试，JPEG 质量自适应压到 [MAX_BYTES] 以内。
     *
     * @param aspect 目标宽高比：拍照传 [PhotoFrame.INNER_ASPECT]，照片编辑器传画布自身宽高比。
     * @return 字节 + 预览图；全部档位都不达标 / 解码失败时返回 null。
     */
    fun compress(source: BufferedImage, aspect: Double = PhotoFrame.INNER_ASPECT): Pair<ByteArray, NativeImage>? {
        for (width in WIDTHS) {
            val image = if (width >= source.width) source else scaleBuffered(source, width, aspect)
            val bytes = encodeJpeg(image, MAX_BYTES) ?: continue
            // ⚠ 不能用 NativeImage.read 解 JPEG（MC 的 STB 只带 PNG）——
            //   实测日志：JPEG 编码成功、NativeImage.read 全部失败，见 PhotoImageCodec
            val decoded = PhotoImageCodec.decode(bytes)
            if (decoded == null) {
                CobbleMarketClient.LOGGER.warn(
                    "Photo preview decode failed ({}x{}, {} bytes)", image.width, image.height, bytes.size
                )
                continue
            }
            val preview = PhotoImageCodec.toNativeImage(decoded)
            CobbleMarketClient.LOGGER.info(
                "Photo processed: {}x{} ({} bytes)", image.width, image.height, bytes.size
            )
            return bytes to preview
        }
        return null
    }

    /** JPEG 自适应质量：超上限就降一档重压；降到 [MIN_QUALITY] 还超则返回 null（调用方降分辨率） */
    private fun encodeJpeg(image: BufferedImage, maxBytes: Int): ByteArray? {
        var quality = MAX_QUALITY
        var firstError: Throwable? = null
        while (quality >= MIN_QUALITY - 0.001f) {
            val result = runCatching { writeJpeg(image, quality) }
            val bytes = result.getOrNull()
            if (bytes != null && bytes.size <= maxBytes) return bytes
            if (bytes == null && firstError == null) firstError = result.exceptionOrNull()
            quality -= QUALITY_STEP
        }
        // 编码抛异常（例如运行环境缺 JPEG writer）必须留痕，否则只剩一行「截图失败」没法查
        firstError?.let {
            CobbleMarketClient.LOGGER.warn("JPEG encode failed ({}x{})", image.width, image.height, it)
        }
        return null
    }

    private fun writeJpeg(image: BufferedImage, quality: Float): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        try {
            val param = writer.defaultWriteParam
            param.compressionMode = ImageWriteParam.MODE_EXPLICIT
            param.compressionQuality = quality
            val out = ByteArrayOutputStream()
            ImageIO.createImageOutputStream(out).use { stream ->
                writer.output = stream
                writer.write(null, IIOImage(image, null, null), param)
            }
            return out.toByteArray()
        } finally {
            writer.dispose()
        }
    }

    /** 等比缩到指定宽度（双线性；高度按 [aspect]） */
    private fun scaleBuffered(source: BufferedImage, width: Int, aspect: Double): BufferedImage {
        val height = (width / aspect).toInt().coerceAtLeast(1)
        val target = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = target.createGraphics()
        try {
            graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR
            )
            graphics.drawImage(source, 0, 0, width, height, null)
        } finally {
            graphics.dispose()
        }
        return target
    }
}
