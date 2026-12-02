package com.shusheng.cobblemarket.client

import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.PropertyMap
import net.minecraft.client.MinecraftClient
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.component.DataComponentTypes
import net.minecraft.component.type.ProfileComponent
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.util.Identifier
import java.util.Optional
import java.util.UUID

/**
 * **照片编辑器隐藏 tab「玩家头颅」的头颅物品与图标缓存**（2026-11-25 彩蛋）。
 *
 * - 每个头颅 = 原版 `minecraft:player_head` 物品，跟创造分类的物品贴图走**同一条**渲染 / 盖章管线
 * - 身份**只按 UUID 认**（不写玩家名）：按 UUID 向会话服务异步解析皮肤
 * - 目前只有作者 + 一位朋友；以后加人往 [HEADS] 里加行（第一个同时是 tab 图标）
 *
 * ## 为什么要自己缓存图标（2026-11-25 用户报「重开窗口 / 切语言后皮肤要重新加载」）
 *
 * 原版玩家头颅每帧都走 `PlayerSkinProvider.getSkinTextures(...)`，而它内部是
 * **15 秒 expireAfterAccess 的缓存** —— 贴图窗口关着超过 15 秒（或切语言触发资源重载）后，
 * 第一帧只能拿到**按 UUID 的默认皮肤**，过几帧才换成真皮肤；界面上就是「头像重新加载了一遍」。
 *
 * ⇒ 皮肤拉取完成后，用 [PhotoStickerItems.renderIcon] 把头颅**离屏渲染成 512×512 图标**并注册成
 * `NativeImageBackedTexture`，之后 tab 图标 / 内容格 / 光标预览 / 盖章一律用这张缓存图 ——
 * 不再依赖皮肤提供器的临时缓存（`NativeImageBackedTexture.load` 是空操作，切语言也不受影响）。
 * 冷启动第一次仍需等皮肤从网络加载（用户确认这是可接受的「加载时间」）。
 *
 * ⚠ 初始 PROFILE 组件先放「完整但无属性」的档案：原版物品渲染器遇到**未完成**的组件会临时
 * `remove` 掉再自己异步补，界面既读不到组件也拿不到进度；这里的解析全程由我们自己掌控。
 *
 * ⚠ 彩蛋：不写更新日志、不进官网同步清单，也不在客户端配置的 `_comments` 里写说明。
 */
object PhotoHeadStickers {

    /** 一个头颅：UUID + 悬停窗里追加的身份说明词条键（可以有**多行**，空列表 = 只显示物品名） */
    private data class Head(val uuid: UUID, val labels: List<String>)

    /** 头颅列表（第一个 = tab 图标）。以后加朋友 / 重要玩家往这里加行即可 */
    private val HEADS: List<Head> = listOf(
        // Shu_ShengA —— CobbleMarket 作者
        Head(
            UUID.fromString("6b8d9b8a-9580-4f8c-b72d-220328d4aea3"),
            listOf("cobblemarket.photo.sticker_head_author"),
        ),
        // CobbleFusion F2P 服主 / Cobblemon Multi Battle 作者
        Head(
            UUID.fromString("407d8a8a-fc9c-4d34-8871-c9c170d677d6"),
            listOf(
                "cobblemarket.photo.sticker_head_fusion_owner",
                "cobblemarket.photo.sticker_head_multi_battle",
            ),
        ),
    )

    /** 与 [HEADS] 一一对应的头颅物品（懒创建，之后保持同一实例） */
    private var cached: List<ItemStack>? = null

    /** 每颗头颅的缓存图标（512×512 离屏渲染）与注册好的纹理 id；null = 还没好 */
    private var iconImages: MutableList<NativeImage?> = ArrayList()
    private var iconTextures: MutableList<Identifier?> = ArrayList()

    /** 皮肤纹理已就绪（要等 `SkinProvider` 的拉取完成再离屏渲染，否则会截到默认皮肤） */
    private var skinReady: MutableList<Boolean> = ArrayList()

    /** 该头颅的图标已处理完（渲染成功，或失败放弃 —— 放弃后界面退回每帧 drawItem） */
    private var iconSettled: MutableList<Boolean> = ArrayList()
    private var iconsSettled = false
    private val iconActions = ArrayList<() -> Unit>()

    /** 头颅物品列表（第一次调用时发起皮肤解析） */
    fun stacks(client: MinecraftClient): List<ItemStack> {
        cached?.let { return it }
        val size = HEADS.size
        iconImages = MutableList(size) { null }
        iconTextures = MutableList(size) { null }
        skinReady = MutableList(size) { false }
        iconSettled = MutableList(size) { false }
        val built = HEADS.mapIndexed { i, head -> newHead(client, i, head.uuid) }
        cached = built
        return built
    }

    /** 每帧调一次（照片编辑器 render 开头）：把皮肤已就绪的头颅离屏渲染成缓存图标 */
    fun tick(client: MinecraftClient) {
        val list = cached ?: return
        if (iconsSettled) return
        for (i in list.indices) {
            if (iconSettled[i] || !skinReady[i]) continue
            val image = runCatching { PhotoStickerItems.renderIcon(client, list[i]) }.getOrNull()
            if (image == null) {
                // 渲染失败：放弃这颗头颅的图标（界面退回每帧 drawItem），别每帧重试
                iconSettled[i] = true
                continue
            }
            val id = PhotoTextureIds.next("photo_head")
            client.textureManager.registerTexture(id, NativeImageBackedTexture(image))
            iconImages[i] = image
            iconTextures[i] = id
            iconSettled[i] = true
        }
        if (iconSettled.all { it }) {
            iconsSettled = true
            val actions = iconActions.toList()
            iconActions.clear()
            actions.forEach { it() }
        }
    }

    /** 这个物品是不是彩蛋头颅之一（同一实例比较；还没创建时不算） */
    fun isPhotoHead(stack: ItemStack): Boolean = indexOf(stack) != null

    /** 这个头颅悬停时追加的身份说明词条键（不是彩蛋头颅 / 没配说明则为空表） */
    fun labelsFor(stack: ItemStack): List<String> {
        val index = indexOf(stack) ?: return emptyList()
        return HEADS.getOrNull(index)?.labels ?: emptyList()
    }

    /** 这颗头颅的缓存图标纹理（null = 还没渲染好） */
    fun iconTexture(stack: ItemStack): Identifier? = indexOf(stack)?.let { iconTextures.getOrNull(it) }

    /** 这颗头颅的缓存图标像素（盖章时拷贝一份用；null = 还没渲染好） */
    fun iconImage(stack: ItemStack): NativeImage? = indexOf(stack)?.let { iconImages.getOrNull(it) }

    /** 所有头颅的图标是否都已处理完（成功渲染或放弃） */
    fun iconsSettled(): Boolean = iconsSettled

    /** 所有头颅的图标处理完后执行一次 [action]（客户端渲染线程）；已处理完则立即执行 */
    fun whenIconsSettled(action: () -> Unit) {
        if (iconsSettled) {
            action()
            return
        }
        iconActions += action
    }

    private fun indexOf(stack: ItemStack): Int? {
        val list = cached ?: return null
        val byIdentity = list.indexOfFirst { it === stack }
        if (byIdentity >= 0) return byIdentity
        // 收藏夹里存的是 ItemStack 副本 → 按 PROFILE 的 UUID 兜底认（头像 / 说明 / 缓存图标都适用）
        val uuid = stack.get(DataComponentTypes.PROFILE)?.gameProfile()?.id ?: return null
        val byUuid = list.indexOfFirst { it.get(DataComponentTypes.PROFILE)?.gameProfile()?.id == uuid }
        return if (byUuid >= 0) byUuid else null
    }

    private fun newHead(client: MinecraftClient, index: Int, uuid: UUID): ItemStack {
        val stack = ItemStack(Items.PLAYER_HEAD)
        // 初始：有名字 + 无属性 ⇒ isCompleted() = true，原版渲染器不会动组件，按 UUID 给默认皮肤
        stack.set(DataComponentTypes.PROFILE, ProfileComponent(GameProfile(uuid, "")))
        // 只有 UUID 的未完成档案：getFuture() 才会按 UUID 向会话服务解析（与玩家名无关）
        val fetch = ProfileComponent(Optional.empty<String>(), Optional.of(uuid), PropertyMap())
        runCatching {
            fetch.getFuture().whenCompleteAsync({ resolved, error ->
                if (error != null) {
                    CobbleMarketClient.LOGGER.warn(
                        "Failed to resolve photo head skin for {}", uuid, error
                    )
                } else {
                    stack.set(DataComponentTypes.PROFILE, resolved)
                }
                waitForSkin(client, index, stack)
            }, client)
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to start photo head skin resolve for {}", uuid, it)
            waitForSkin(client, index, stack)
        }
        return stack
    }

    /** 档案解析完后再等皮肤纹理真正就绪（否则离屏渲染会截到默认皮肤） */
    private fun waitForSkin(client: MinecraftClient, index: Int, stack: ItemStack) {
        val profile = stack.get(DataComponentTypes.PROFILE)
        if (profile == null) {
            markSkinReady(index)
            return
        }
        runCatching {
            client.skinProvider.fetchSkinTextures(profile.gameProfile()).whenCompleteAsync({ _, _ ->
                // 完成回调先于 GL 上传；真正的截图在之后的 [tick]（下一帧）里做
                markSkinReady(index)
            }, client)
        }.onFailure {
            markSkinReady(index)
        }
    }

    private fun markSkinReady(index: Int) {
        if (index < skinReady.size) skinReady[index] = true
    }
}
