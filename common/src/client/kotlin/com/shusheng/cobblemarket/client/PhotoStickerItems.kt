package com.shusheng.cobblemarket.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.systems.VertexSorter
import com.shusheng.cobblemarket.CobbleMarket
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gl.SimpleFramebuffer
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.render.VertexConsumerProvider
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.util.BufferAllocator
import net.minecraft.item.ItemGroup
import net.minecraft.item.ItemGroups
import net.minecraft.item.ItemStack
import net.minecraft.registry.Registries
import net.minecraft.text.Text
import net.minecraft.util.Identifier
import org.joml.Matrix4f
import org.lwjgl.opengl.GL11

/**
 * **照片编辑器的物品贴图**（2026-11-23）：把创造模式物品栏的分类与物品拿来做贴图素材。
 *
 * 分三块：
 * - [tabs]：创造分类列表（复用 `ItemCategories` 的 id / 名字 / 图标）。
 *   需要 `ItemGroups` 先把各分类的物品列表构建出来（纯客户端本地数据，不向服务端要任何东西）
 * - [stacks]：某个分类里的物品栈（顺序与创造模式物品栏完全一致）
 * - [renderIcon]：把物品图标**离屏渲染**成 [ICON_SIZE] 见方的 [NativeImage]（透明底），
 *   交给 `PhotoCanvas.stamp` 像普通贴图一样盖到照片上
 *
 * ⚠ **安全**：这里全程只读客户端注册表 / 画图标 / 读像素；不碰背包、不碰 ScreenHandler、
 *   不发任何网络包。照片最终发出去的仍是普通 JPEG 字节，不存在刷物品路径（用户 2026-11-23 确认过）。
 *
 * ## 透明底曾经"变成不透明黑"的根因（2026-11-23 实机排查）
 *
 * `NativeImage.loadFromTextureImage(level, flip)` 的 **`flip=true` 不是翻转行，
 *   而是把每个像素的 alpha 强制写成 255**（原版 `ScreenshotRecorder` 这么干是为了截图不透明）。
 *   照着它抄 ⇒ 帧缓冲本来是透明底，读回来 alpha 全变 255，贴图就成了黑块、方块退回平面纹理。
 *   ⇒ 必须 **`loadFromTextureImage(0, false)`**，再 `mirrorVertically()` 自己校正上下方向。
 */
object PhotoStickerItems {

    /** 一个创造分类 tab：id（对注册表取物品列表用）+ 显示名 + 代表物品图标 */
    data class Tab(val id: Identifier, val name: Text, val icon: ItemStack)

    /**
     * 离屏图标边长。GUI 物品图标基准是 16px，这里按 512 渲染：
     * 贴图最大能缩放到画布高的 90%（675 高的照片约 607px），128 的源图放大会明显发糊 / 边缘发糙，
     * 512 在最大档也基本 1:1（代价：选中物品时多渲染一次、约 1MB 临时内存）。
     */
    const val ICON_SIZE = 512

    /** 兜底 PNG 的尺寸上限（与 `PhotoStickers` 同一口径，防呆） */
    private const val MAX_TEXTURE_SIDE = 512

    /**
     * 创造分类列表（**懒调用**：第一次打开贴图窗口时调一次；空分类自动隐藏）。
     *
     * ⚠ `updateDisplayContext` 是全局缓存：这里 `hasPermissions` 传 false（不显示 OP 物品），
     *   玩家之后打开创造模式物品栏时游戏会自己用真实权限重新构建，互不影响。
     */
    fun tabs(client: MinecraftClient): List<Tab> {
        val player = client.player ?: return emptyList()
        runCatching {
            ItemGroups.updateDisplayContext(
                player.networkHandler.enabledFeatures,
                false,
                player.world.registryManager
            )
        }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to build creative item groups for photo stickers", it)
        }
        return ItemCategories.all().mapNotNull { category ->
            val group = Registries.ITEM_GROUP.get(category.id) ?: return@mapNotNull null
            if (group.type != ItemGroup.Type.CATEGORY || group.displayStacks.isEmpty()) {
                return@mapNotNull null
            }
            Tab(category.id, category.name, category.icon)
        }
    }

    /** 某个创造分类里的物品栈（顺序与创造栏一致；分类已消失时返回空列表） */
    fun stacks(tabId: Identifier): List<ItemStack> =
        Registries.ITEM_GROUP.get(tabId)?.displayStacks?.toList() ?: emptyList()

    /**
     * 把物品渲染成贴图图片（透明底）。只在客户端渲染线程调用。
     * 返回的 [NativeImage] 由调用方（照片编辑器）负责 close。
     */
    fun renderIcon(client: MinecraftClient, stack: ItemStack): NativeImage? {
        if (stack.isEmpty || !RenderSystem.isOnRenderThread()) return null
        val rendered = renderIconViaFramebuffer(client, stack)
        if (rendered != null && !hasOpaqueBlackBackground(rendered)) return rendered
        // 透明底没生效：退回物品模型粒子贴图 PNG（至少不会盖出黑块；方块会变成平面）
        if (rendered != null) {
            val x1 = rendered.width - 1
            val y1 = rendered.height - 1
            CobbleMarket.LOGGER.warn(
                "Item sticker icon came back with an opaque black background ({}); corners={} {} {} {} — using texture fallback",
                stack.item,
                Integer.toHexString(rendered.getColor(0, 0)),
                Integer.toHexString(rendered.getColor(x1, 0)),
                Integer.toHexString(rendered.getColor(0, y1)),
                Integer.toHexString(rendered.getColor(x1, y1))
            )
            rendered.close()
        }
        return texturePixels(client, stack)
    }

    /** 四角都是「不透明纯黑」⇒ 透明底没生效（正常应当是 alpha=0） */
    private fun hasOpaqueBlackBackground(image: NativeImage): Boolean {
        if (image.width < 2 || image.height < 2) return false
        val x1 = image.width - 1
        val y1 = image.height - 1
        return listOf(0 to 0, x1 to 0, 0 to y1, x1 to y1).all { (x, y) ->
            val color = image.getColor(x, y)
            (color ushr 24 and 0xFF) == 0xFF && (color and 0xFFFFFF) == 0
        }
    }

    // ── 离屏渲染 ──

    /**
     * 用透明底画物品图标（`DrawContext.drawItem`），再读回像素（保留 alpha）。
     *
     * 投影 / 模型视图与 `GameRenderer` 画 GUI 时完全一致（正交 0..16、Z 排序 BY_Z、
     * 模型视图平移 -11000），这样物品图标在 16×16 的逻辑格子里正好铺满整张图。
     * ⚠ 清理 / 读回都强制走**原始 GL**：`GlStateManager` 的缓存可能与实际 GL 状态不一致，
     *   原始调用能绕开这些缓存。
     * ⚠ 备份 / 恢复投影矩阵、push/pop 模型视图、画完把主帧缓冲绑回去 —— 一个都不能少。
     */
    private fun renderIconViaFramebuffer(client: MinecraftClient, stack: ItemStack): NativeImage? {
        val size = ICON_SIZE
        val framebuffer = runCatching { SimpleFramebuffer(size, size, true, false) }.getOrNull()
            ?: return null
        val modelView = RenderSystem.getModelViewStack()
        var image: NativeImage? = null
        try {
            RenderSystem.backupProjectionMatrix()
            modelView.pushMatrix()
            framebuffer.beginWrite(true)
            GL11.glColorMask(true, true, true, true)
            GL11.glDepthMask(true)
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
            GL11.glClearColor(0f, 0f, 0f, 0f)
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT)
            // 把 GlStateManager 的缓存同步到实际状态，别把后续界面渲染带歪
            RenderSystem.colorMask(true, true, true, true)
            RenderSystem.depthMask(true)
            RenderSystem.disableScissor()
            RenderSystem.clearColor(0f, 0f, 0f, 0f)
            RenderSystem.enableDepthTest()
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
            RenderSystem.setProjectionMatrix(
                Matrix4f().setOrtho(0f, 16f, 16f, 0f, 1000f, 21000f),
                VertexSorter.BY_Z
            )
            // 模型的 GUI 变换之后，物品正好占满 0..16 这个逻辑格子（16 GUI 像素）
            modelView.identity().translation(0f, 0f, -11000f)
            RenderSystem.applyModelViewMatrix()
            val allocator = BufferAllocator(256)
            try {
                val context = DrawContext(client, VertexConsumerProvider.immediate(allocator))
                context.drawItem(stack, 0, 0)
                context.draw()
            } finally {
                allocator.close()
            }
            framebuffer.endWrite()
            val out = NativeImage(size, size, false)
            // 读回也绕过缓存直接绑定帧缓冲的颜色纹理；
            // ⚠ `loadFromTextureImage` 的第二个参数必须传 **false**（true 会把 alpha 全写成 255）
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, framebuffer.getColorAttachment())
            out.loadFromTextureImage(0, false)
            out.mirrorVertically()
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
            RenderSystem.bindTexture(0)
            image = out
            return out
        } catch (e: Exception) {
            image?.let { runCatching { it.close() } }
            CobbleMarket.LOGGER.warn("Failed to render item sticker icon: {}", stack.item, e)
            return null
        } finally {
            runCatching { framebuffer.delete() }
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
            modelView.popMatrix()
            RenderSystem.applyModelViewMatrix()
            RenderSystem.restoreProjectionMatrix()
            // 主帧缓冲 + 视口绑回去（后续界面渲染直接依赖它）
            client.framebuffer.beginWrite(true)
            RenderSystem.enableDepthTest()
            RenderSystem.colorMask(true, true, true, true)
        }
    }

    // ── 兜底：读物品模型的粒子贴图 PNG ──

    private fun texturePixels(client: MinecraftClient, stack: ItemStack): NativeImage? {
        val model = runCatching {
            client.itemRenderer.getModel(stack, client.world, client.player, 0)
        }.getOrNull() ?: return null
        // 粒子贴图的 id 就是纹理 id（如 minecraft:item/apple → textures/item/apple.png）
        val spriteId = runCatching { model.particleSprite.contents.id }.getOrNull() ?: return null
        val resourceId = Identifier.of(spriteId.namespace, "textures/${spriteId.path}.png")
        val raw = runCatching {
            client.resourceManager.getResource(resourceId).orElse(null)
                ?.inputStream?.use { NativeImage.read(it) }
        }.getOrNull() ?: return null
        if (raw.width <= 0 || raw.height <= 0 ||
            raw.width > MAX_TEXTURE_SIDE || raw.height > MAX_TEXTURE_SIDE
        ) {
            raw.close()
            return null
        }
        if (raw.height == raw.width) return raw
        // 动画贴图是竖条：裁第一帧（方形），别把整条动画压扁
        if (raw.height % raw.width != 0) {
            raw.close()
            return null
        }
        val frame = NativeImage(raw.width, raw.width, false)
        for (y in 0 until raw.width) {
            for (x in 0 until raw.width) {
                frame.setColor(x, y, raw.getColor(x, y))
            }
        }
        raw.close()
        return frame
    }
}
