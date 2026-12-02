package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.RequestPlayerFacePayload
import com.shusheng.cobblemarket.platform.sendToServer
import net.minecraft.client.MinecraftClient
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.util.Identifier
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

/**
 * **服务端脸档案的客户端部分**（2026-11-30）。
 *
 * 服务端存着每个上报过的玩家的 8×8 脸部 PNG（见 `PlayerFaceNetwork`）。
 * 头像渲染走 [PlayerSkinCache.skinFor]：本地没有时经这里**按需请求**，
 * 收到后注册 8×8 纹理、后续渲染直接命中。
 *
 * - 请求按 UUID 去重 + 60 秒冷却（没档案的人每 60 秒才问一次服务端）
 * - 纹理按 uuid 注册在 `cobblemarket:faces/<uuid>`；玩家换皮肤后重新上报，
 *   但要等客户端重启（同一 id 覆盖注册）—— 一次性成本，可接受
 */
object PlayerFaceCache {

    /** 已注册的脸纹理：UUID → Identifier */
    private val textures = ConcurrentHashMap<UUID, Identifier>()

    /** 请求过的 UUID → 上次请求时间（去重 + 冷却） */
    private val askedAt = ConcurrentHashMap<UUID, Long>()

    private const val RETRY_MS = 60_000L

    /** 服务端档案脸（已就绪时）；没就绪返回 null，调用方继续走本地兜底 */
    fun textureFor(uuid: UUID): Identifier? = textures[uuid]

    /** 按需要一次某人的脸（内部去重 + 冷却；服务端没档案会回空包） */
    fun request(uuid: UUID) {
        val now = System.currentTimeMillis()
        val last = askedAt[uuid]
        if (last != null && now - last < RETRY_MS) return
        askedAt[uuid] = now
        sendToServer(RequestPlayerFacePayload(uuid))
    }

    /** 网络回执（**必须在客户端主线程调用**，由 S2C 注册处 `client.execute` 切过来） */
    fun onFace(uuid: UUID, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val client = MinecraftClient.getInstance()
        val buffered = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return
        // 只接受小图（我们上报的是 8×8；防御异常/恶意的超大图）
        if (buffered.width <= 0 || buffered.height <= 0 ||
            buffered.width > 64 || buffered.height > 64
        ) {
            return
        }
        val native = runCatching { PhotoImageCodec.toNativeImage(buffered) }.getOrNull() ?: return
        val id = Identifier.of("cobblemarket", "faces/$uuid")
        client.textureManager.registerTexture(id, NativeImageBackedTexture(native))
        textures[uuid] = id
    }
}
