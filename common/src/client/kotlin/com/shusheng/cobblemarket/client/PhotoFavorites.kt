package com.shusheng.cobblemarket.client

import com.google.gson.GsonBuilder
import com.shusheng.cobblemarket.platform.configDir
import net.minecraft.client.MinecraftClient
import net.minecraft.item.ItemStack
import net.minecraft.nbt.StringNbtReader
import net.minecraft.util.Identifier
import java.io.File

/**
 * **照片贴图的收藏夹**（2026-11-24）：客户端本地 json，每个玩家自己一份。
 *
 * - **内置贴图**按贴图 id 存（`textures/gui/stickers/xxx.png`）
 * - **物品图标**按 ItemStack 的 SNBT 存 —— **带组件**，染色药水 / 附魔书这些不会串成同一个
 *
 * ⚠ 读盘逐条容错（数据层铁律）：缺字段 / 非法 id / 物品在当前世界不存在（模组被删）一律
 *   跳过并 warn，绝不整体失败；文件不存在按空收藏夹处理。
 * ⚠ 只在客户端调用；不涉及网络包。
 */
object PhotoFavorites {

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private fun configFile(): File = configDir().resolve("cobblemarket-photo-favorites.json").toFile()

    private val files = LinkedHashSet<Identifier>()
    private val items = ArrayList<ItemStack>()
    private var loaded = false

    /** 懒加载（照片编辑器第一次打开时调一次）；物品解码需要当前世界的注册表 */
    fun load(client: MinecraftClient) {
        if (loaded) return
        loaded = true
        val lookup = client.player?.world?.registryManager ?: return
        val file = configFile()
        if (!file.exists()) return
        runCatching {
            val data = gson.fromJson(file.readText(), Map::class.java)
                ?: return@runCatching
            (data["files"] as? List<*>)?.take(MAX_ENTRIES)?.forEach { raw ->
                val id = (raw as? String)?.let { runCatching { Identifier.tryParse(it) }.getOrNull() }
                if (id != null) files += id
            }
            (data["items"] as? List<*>)?.take(MAX_ENTRIES)?.forEach { raw ->
                val snbt = raw as? String ?: return@forEach
                val stack = runCatching {
                    ItemStack.fromNbt(lookup, StringNbtReader.parse(snbt)).orElse(null)
                }.getOrNull()
                if (stack != null) items += stack
            }
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to load photo favorites", it)
        }
    }

    fun fileIds(): List<Identifier> = files.toList()

    fun itemStacks(): List<ItemStack> = items.toList()

    fun isFileFavorite(id: Identifier): Boolean = id in files

    fun isItemFavorite(stack: ItemStack): Boolean =
        items.any { ItemStack.areItemsAndComponentsEqual(it, stack) }

    /** 切换内置贴图的收藏；返回切换后是否为「已收藏」 */
    fun toggleFile(client: MinecraftClient, id: Identifier): Boolean {
        val now: Boolean
        if (files.remove(id)) {
            now = false
        } else {
            files += id
            now = true
        }
        save(client)
        return now
    }

    /** 切换物品图标的收藏（严格按 物品 + 组件）；返回切换后是否为「已收藏」 */
    fun toggleItem(client: MinecraftClient, stack: ItemStack): Boolean {
        val existing = items.firstOrNull { ItemStack.areItemsAndComponentsEqual(it, stack) }
        val now: Boolean
        if (existing != null) {
            items.remove(existing)
            now = false
        } else if (items.size < MAX_ENTRIES) {
            items += stack.copy()
            now = true
        } else {
            now = false
        }
        save(client)
        return now
    }

    private fun save(client: MinecraftClient) {
        val lookup = client.player?.world?.registryManager ?: return
        runCatching {
            val file = configFile()
            file.parentFile?.mkdirs()
            file.writeText(
                gson.toJson(
                    mapOf(
                        "files" to files.map { it.toString() },
                        "items" to items.mapNotNull { stack ->
                            runCatching { stack.encode(lookup).toString() }.getOrNull()
                        }
                    )
                )
            )
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to save photo favorites", it)
        }
    }

    /** 收藏上限（防坏文件把界面撑爆） */
    private const val MAX_ENTRIES = 500
}
