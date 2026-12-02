package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.ReportPlayerFacePayload
import com.shusheng.cobblemarket.platform.sendToServer
import net.minecraft.client.MinecraftClient
import net.minecraft.client.texture.NativeImageBackedTexture
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * **自己的脸 → 服务端档案**（2026-11-30）。
 *
 * 进服后延迟 4 秒（等自己的皮肤纹理就绪）把当前皮肤的脸部 8×8 裁成 PNG 上报一次；
 * 断开连接（单机退出 / 换服）后重置，下次进服再报。
 *
 * ⚠ 上报的是**客户端当前显示的自己**（正版 = Mojang 皮肤、皮肤站 = 站上皮肤）——
 *   这是所有方案里唯一对离线服也成立、且不需要服务端访问外网的来源。
 * ⚠ 脸在皮肤图的 UV (8,8) 起 8×8，与列表头像 [PlayerSkinCache] 渲染取图的位置一致。
 * ⚠ 换维度不重报（皮肤与维度无关）；同一次连接只报一次。
 */
object PlayerFaceReporter {

    /** 进服后等到「皮肤应当就绪」的时长 */
    private const val REPORT_DELAY_MS = 4_000L

    private var armed = false
    private var reported = false
    private var reportAt = 0L

    /** 由 [com.shusheng.cobblemarket.client.CobbleMarketClient] 的 onClientTick 每 tick 调用 */
    fun tick(client: MinecraftClient) {
        if (client.player == null || client.world == null) {
            // 不在世界里（断开 / 退出存档）：重置，下次进服重新上报
            armed = false
            reported = false
            return
        }
        if (!armed) {
            armed = true
            reported = false
            reportAt = System.currentTimeMillis() + REPORT_DELAY_MS
        }
        if (!reported && System.currentTimeMillis() >= reportAt) {
            reported = true
            report(client)
        }
    }

    private fun report(client: MinecraftClient) {
        val player = client.player ?: return
        val tex = runCatching { player.skinTextures.texture() }.getOrNull() ?: return
        val image = runCatching {
            (client.textureManager.getTexture(tex) as? NativeImageBackedTexture)?.image
        }.getOrNull() ?: return
        val pixels = runCatching { image.copyPixelsRgba() }.getOrNull() ?: return
        val w = image.width
        // 旧版 64×32 皮肤也在 w=64 范围；防御异常小图
        if (w < 16 || image.height < 16) return
        // 脸 = UV (8,8) 的 8×8（与头像渲染同一位置）
        val face = IntArray(64)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                face[y * 8 + x] = pixels[(y + 8) * w + (x + 8)]
            }
        }
        val png = runCatching { encodeFacePng(face) }.getOrNull() ?: return
        if (png.isNotEmpty() && png.size <= ReportPlayerFacePayload.MAX_FACE_BYTES) {
            sendToServer(ReportPlayerFacePayload(png))
        }
    }

    /** ABGR 打包的 8×8 像素 → PNG 字节（保留透明：皮肤脸区域通常不透明，但按 ARGB 原样存） */
    private fun encodeFacePng(abgr: IntArray): ByteArray {
        val argb = IntArray(64)
        for (i in argb.indices) {
            val v = abgr[i]
            val a = (v ushr 24) and 0xFF
            val r = v and 0xFF
            val g = (v ushr 8) and 0xFF
            val b = (v ushr 16) and 0xFF
            argb[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val img = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, 8, 8, argb, 0, 8)
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }
}
