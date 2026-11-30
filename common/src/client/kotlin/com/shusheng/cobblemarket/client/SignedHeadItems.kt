package com.shusheng.cobblemarket.client

import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.PropertyMap
import net.minecraft.client.MinecraftClient
import net.minecraft.component.DataComponentTypes
import net.minecraft.component.type.ProfileComponent
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import java.util.Optional
import java.util.UUID

/**
 * **署名头颅物品**（2026-11-26）：按 uuid 拿一个「会显示真实皮肤」的玩家头颅 ItemStack。
 *
 * ## 为什么不能直接 `GameProfile(uuid, name)`
 *
 * 那样构造的档案**没有皮肤属性** ⇒ 原版头颅渲染只能给默认皮肤（Alex 等）——
 * 玩家看到的是「有皮肤但根本不是那个人」的头（2026-11-26 用户实测指出）。
 *
 * ## 做法：照搬贴图彩蛋（[PhotoHeadStickers]）
 *
 * 用「只有 uuid 的未完成档案」的 `getFuture()` 异步向会话服务解析皮肤，
 * **完成后把档案换成带纹理的那份** —— 之后渲染直接用真实皮肤，不再依赖
 * `PlayerSkinProvider` 的 15 秒访问缓存（那个缓存过期后又会退回默认）。
 *
 * ⚠ ItemStack 按 uuid 缓存（解析结果长期复用，也避免每帧新建对象）；
 *   **换服 / 掉线时要 [reset]**（由 `CobbleMarketClient` 调用）。
 * ⚠ 离线 UUID 解析不到皮肤 ⇒ 保持默认（可接受，与署名按钮同源）。
 */
object SignedHeadItems {

    private val cache = HashMap<UUID, ItemStack>()

    /**
     * 拿某个 uuid 的头颅。皮肤来源**按优先级**：
     *
     * 1. **在线玩家 / 离线服的皮肤** → tab 列表里那条 `PlayerListEntry.profile`
     *    （带 textures 属性的完整档案，**离线模式下也能拿到客户端上报的皮肤**；
     *    会话服务对离线 uuid 永远查不到，2026-11-26 用户实测报出"显示的是原版默认皮肤"）
     * 2. 不在线 → 只有 uuid 的未完成档案 `getFuture()` 向会话服务解析（正版服务器上的离线玩家）
     * 3. 都拿不到 → 默认皮肤（可接受）
     *
     * ⚠ 缓存按 uuid；若缓存条目还没有纹理属性、而玩家**现在**能从 tab 拿到 → 每次 get 时补上
     *   （玩家上线后头像自动变真，不用重开界面）。
     */
    fun get(uuid: UUID, name: String): ItemStack {
        val client = MinecraftClient.getInstance()
        val firstRequest = !cache.containsKey(uuid)
        val stack = cache.getOrPut(uuid) {
            ItemStack(Items.PLAYER_HEAD).also {
                // 初始：有名字 + 无属性 ⇒ 原版渲染器不动组件，按 uuid 给默认皮肤
                it.set(DataComponentTypes.PROFILE, ProfileComponent(GameProfile(uuid, name.ifBlank { "" })))
                requestSessionSkin(it, uuid, client)
            }
        }
        // 优先用 tab 列表的带皮肤档案（在线玩家 / 离线服）
        val entryByUuid = client.networkHandler?.getPlayerListEntry(uuid)
        val entryByName = if (entryByUuid == null && name.isNotBlank()) {
            client.networkHandler?.getPlayerListEntry(name)
        } else {
            null
        }
        val entry = entryByUuid ?: entryByName
        val profile = entry?.profile
        if (firstRequest) {
            // 诊断（每个署名者只打一次）：确认 tab 列表里这名玩家的档案有没有皮肤数据
            CobbleMarketClient.LOGGER.info(
                "[photo] 署名头像首次请求：uuid={} name={} tab按uuid={} tab按名字={} 档案有皮肤数据={} 档案名={}",
                uuid, name,
                entryByUuid != null, entryByName != null,
                profile != null && hasTextures(profile),
                profile?.name
            )
        }
        if (profile != null && hasTextures(profile)) {
            val current = stack.get(DataComponentTypes.PROFILE)?.gameProfile()
            if (current == null || !hasTextures(current)) {
                stack.set(DataComponentTypes.PROFILE, ProfileComponent(profile))
                // 诊断：确认头像皮肤来自 tab 列表（在线玩家 / 离线服都走这里）
                CobbleMarketClient.LOGGER.info(
                    "[photo] 署名头像：uuid={} name={} → 皮肤来源=tab列表（档案名={}）",
                    uuid, name, profile.name
                )
            }
        }
        return stack
    }

    private fun hasTextures(profile: GameProfile): Boolean =
        !profile.properties.get("textures").isNullOrEmpty()

    /** 兜底：只有 uuid 的未完成档案，getFuture() 按 UUID 向会话服务解析（正版账号） */
    private fun requestSessionSkin(stack: ItemStack, uuid: UUID, client: MinecraftClient) {
        runCatching {
            val fetch = ProfileComponent(Optional.empty<String>(), Optional.of(uuid), PropertyMap())
            fetch.getFuture().whenCompleteAsync({ resolved, error ->
                if (error == null && resolved != null) {
                    val current = stack.get(DataComponentTypes.PROFILE)?.gameProfile()
                    // 不要把「已从 tab 列表拿到的真实皮肤」覆盖掉
                    if (current == null || !hasTextures(current)) {
                        stack.set(DataComponentTypes.PROFILE, resolved)
                        CobbleMarketClient.LOGGER.info(
                            "[photo] 署名头像：uuid={} → 皮肤来源=会话服务（档案名={}）",
                            uuid, resolved.gameProfile().name
                        )
                    }
                } else if (error != null) {
                    CobbleMarketClient.LOGGER.info(
                        "[photo] 署名头像：uuid={} → 会话服务解析失败（离线服常见），将显示默认皮肤",
                        uuid
                    )
                }
            }, client)
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to resolve signed head skin for {}", uuid, it)
        }
    }

    /** 断开连接 / 换世界时清空（皮肤的解析结果跟着连接走） */
    fun reset() {
        cache.clear()
    }
}
