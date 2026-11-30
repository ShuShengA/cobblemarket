package com.shusheng.cobblemarket.client

import net.minecraft.client.MinecraftClient
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.util.Identifier
import java.io.ByteArrayInputStream

/**
 * **位置传送按钮图标的客户端动态纹理**（多张，按**文件名**缓存；照 [TierIconTextures]）。
 *
 * 一轮交互：打开传送界面 → 数据快照里带着每个条目的 `iconFile` → 客户端把缺的图
 * **批量**请求回来（`RequestTeleportIconsPayload`）→ 服务端逐个回 [accept]。
 *
 * - **空数组 = 服务端读不出来**（文件不存在 / 不是 PNG / 太大）：记进 [failed]，
 *   界面回退到默认维度图标；重进界面时 [retryFailed] 给一次重试机会。
 * - 同名覆盖要等重连后才会更新（与 RP 券图同机制；换文件名则下次请求新图）。
 *
 * ⚠ 注册/销毁都必须在**客户端主线程**（调用方在 `client.execute {}` 里调）。
 */
object TeleportIconTextures {

    /**
     * 一张已就绪的图标：绘制用的纹理 id + 原始像素尺寸 + **原始像素图**。
     *
     * ⚠ [image] 的所有权归 `NativeImageBackedTexture`（[reset] / 同名替换销毁纹理时一起关闭）——
     *   外部**只读不关**。传送网格的「按内部区遮罩裁切」需要读像素来生成遮罩图（2026-11-30）。
     */
    class Entry(val id: Identifier, val width: Int, val height: Int, val image: NativeImage)

    private val entries = mutableMapOf<String, Entry>()
    private val failed = mutableSetOf<String>()
    private var nextId = 0

    /** 取一张已就绪的图标；null = 还没到货 / 读不出来（调用方回退默认图） */
    fun get(fileName: String): Entry? = entries[fileName]

    fun isFailed(fileName: String): Boolean = fileName in failed

    /** 重进界面时给失败过的文件名一次重试机会（服主可能刚把图补上） */
    fun retryFailed() {
        failed.clear()
    }

    fun accept(fileName: String, bytes: ByteArray) {
        if (bytes.isEmpty()) {
            failed += fileName
            return
        }
        val image = try {
            NativeImage.read(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            com.shusheng.cobblemarket.CobbleMarket.LOGGER.warn(
                "Failed to decode teleport icon {}: {}", fileName, e.message
            )
            failed += fileName
            return
        }
        if (image.width <= 0 || image.height <= 0 || image.width > MAX_SIDE || image.height > MAX_SIDE) {
            com.shusheng.cobblemarket.CobbleMarket.LOGGER.warn(
                "Teleport icon {} has an unreasonable size ({}x{}); ignored",
                fileName, image.width, image.height
            )
            image.close()
            failed += fileName
            return
        }

        // 同名重复到货（换服 / 重进界面）：先释放旧的，避免纹理泄漏
        entries.remove(fileName)?.let {
            runCatching { MinecraftClient.getInstance().textureManager.destroyTexture(it.id) }
        }

        // 纹理 id 用自增序号而不是文件名：文件名是服主起的，可能含空格/中文/非法字符
        val id = Identifier.of("cobblemarket", "dynamic/teleport_icon_${nextId++}")
        try {
            MinecraftClient.getInstance().textureManager.registerTexture(id, NativeImageBackedTexture(image))
        } catch (e: Exception) {
            com.shusheng.cobblemarket.CobbleMarket.LOGGER.warn(
                "Failed to register teleport icon texture {}: {}", fileName, e.message
            )
            image.close()
            failed += fileName
            return
        }
        entries[fileName] = Entry(id, image.width, image.height, image)
        failed -= fileName
    }

    /** 断开连接 / 换服时释放（纹理归 MC 管，这里清状态并让它销毁） */
    fun reset() {
        entries.values.forEach { entry ->
            runCatching { MinecraftClient.getInstance().textureManager.destroyTexture(entry.id) }
        }
        entries.clear()
        failed.clear()
        nextId = 0
    }

    /** 单边上限 2048（与服务端 `ConfigImage.MAX_SIDE` 一致） */
    private const val MAX_SIDE = 2048
}
