package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.CobbleMarket
import net.minecraft.client.MinecraftClient
import net.minecraft.client.texture.NativeImage
import net.minecraft.util.Identifier

/**
 * 一张可盖到照片上的贴图：缩略图直接用 [id] 当静态资源纹理画，盖章时用 [image] 的像素。
 * [image] 由读取方（照片编辑器）负责 close。
 */
class LoadedSticker(val id: Identifier, val image: NativeImage)

/**
 * **照片贴图清单**（2026-11-21）。
 *
 * 贴图是一组静态 PNG，放在 `textures/gui/stickers/` 目录下（**正方形画布、透明背景**）。
 * 以后换 / 加贴图只需放同名文件或往 [IDS] 里加一行 —— 编辑器贴图窗口会自动列出来。
 *
 * 尺寸建议 **256×256**：照片贴图默认盖印约 130px、可放大到画布高的 90%，
 * 且盖印是**最近邻缩放** —— 源图太小会明显块状（原 32×32 的几张已因此被替换，2026-11-30）。
 *
 * ⚠ 缺文件 / 非法 PNG 一律跳过并 warn，不让界面崩；全部缺失时窗口显示「暂无贴图」。
 * ⚠ 贴图必须是 PNG（`NativeImage.read` 只支持 PNG）；尺寸上限 512 防呆。
 */
object PhotoStickers {

    /**
     * 内置贴图清单。
     *
     * 2026-11-30：旧的五张占位图已删；用户提供了一批 256×256 正式贴图
     * （爱心 / 月亮 / 闪光 1·2 / 骷髅 / 太阳 / Zzz），旧的蓝色 sparkle 保留在最后。
     * 旧收藏夹里指向已删贴图的条目会在加载时跳过（warn），不会崩。
     */
    val IDS: List<Identifier> = listOf(
        Identifier.of("cobblemarket", "textures/gui/stickers/heart.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/moon.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/shiny1.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/shiny2.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/skull.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/sun.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/zzz.png"),
        Identifier.of("cobblemarket", "textures/gui/stickers/sparkle.png"),
    )

    private const val MAX_SIDE = 512

    /**
     * 从资源包读贴图像素（PNG）。在客户端渲染线程调用。
     * 返回的 [LoadedSticker.image] 交给照片编辑器统一释放。
     */
    fun load(client: MinecraftClient): List<LoadedSticker> {
        val loaded = ArrayList<LoadedSticker>(IDS.size)
        for (id in IDS) {
            val image = runCatching {
                client.resourceManager.getResource(id).orElse(null)
                    ?.inputStream?.use { NativeImage.read(it) }
            }.getOrNull()
            if (image == null) {
                CobbleMarket.LOGGER.warn("Photo sticker missing or unreadable: {}", id)
                continue
            }
            if (image.width <= 0 || image.height <= 0 ||
                image.width > MAX_SIDE || image.height > MAX_SIDE
            ) {
                image.close()
                CobbleMarket.LOGGER.warn("Photo sticker has invalid size: {}", id)
                continue
            }
            loaded += LoadedSticker(id, image)
        }
        return loaded
    }
}
