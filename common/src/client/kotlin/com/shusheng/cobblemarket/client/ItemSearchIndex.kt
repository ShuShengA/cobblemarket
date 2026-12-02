package com.shusheng.cobblemarket.client

import net.minecraft.client.MinecraftClient
import net.minecraft.item.Item
import net.minecraft.item.ItemStack
import net.minecraft.item.tooltip.TooltipType
import net.minecraft.registry.Registries
import net.minecraft.text.Text
import net.minecraft.util.Identifier

/**
 * 物品搜索索引（照原版创造模式 SearchManager 思路，懒构建）：
 * - 物品维度：每个物品默认栈的「itemId + 物品名 + tooltip 文本」纳入匹配——
 *   附魔名/描述等原版创造模式能搜的内容这里同样能搜（并集扩展，原 itemId/名称匹配保留）
 * - TM 招式维度：遍历 Cobblemon Moves 注册表，给每个招式构建带组件的 TM 栈，
 *   招式名/描述等 tooltip 内容一并索引——Cobblemon 以后加招式自动沿用，零改动
 * - 失效重建：语言切换（tooltip 文本随语言）或招式数变化（数据同步/资源重载）
 */
object ItemSearchIndex {

    private const val TM_ITEM_ID = "cobblemon:technical_machine"
    private const val ENCHANTED_BOOK_ID = "minecraft:enchanted_book"
    // 变体候选数量上限：宽泛查询（单字母等）可能命中数百个招式，逐个构造带组件物品栈会拖慢每次按键；
    // 列表本身只显示前几行，截断不影响实际使用
    private const val MAX_VARIANT_CANDIDATES = 100

    private var cacheLang: String? = null
    private var cacheMoveCount = -1
    private var itemTexts: Map<String, String> = emptyMap()
    private var moveTexts: Map<String, String> = emptyMap()
    private var enchantTexts: Map<String, String> = emptyMap()

    private fun ensureBuilt() {
        val lang = MinecraftClient.getInstance().options.language
        val moveCount = try {
            com.cobblemon.mod.common.api.moves.Moves.count()
        } catch (_: Throwable) { -1 }
        if (cacheLang == lang && cacheMoveCount == moveCount) return
        cacheLang = lang
        cacheMoveCount = moveCount

        val itemMap = mutableMapOf<String, String>()
        val moveMap = mutableMapOf<String, String>()
        val enchantMap = mutableMapOf<String, String>()
        val player = MinecraftClient.getInstance().player
        // ⚠ 带 world 的 context（照原版 GUI）—— `DEFAULT` 的 `getRegistryLookup()` 是 null，
        //   模组物品的 tooltip 会退化（精致存储磁盘那类按 Shift 只出 UUID），索引自然就少了那些词、
        //   搜不到。world 为 null 时 `create` 自己退回 DEFAULT。
        val context = Item.TooltipContext.create(MinecraftClient.getInstance().world)
        // 创造模式 tooltip（照原版搜索索引：显示全部信息、无 Shift 提示行，避免搜「shift」误命中）
        val tooltipType = TooltipType.BASIC.withCreative()

        // 物品：默认栈的 ID + 名称 + tooltip 文本
        Registries.ITEM.forEach { item ->
            val id = Registries.ITEM.getId(item).toString()
            val stack = ItemStack(item)
            val sb = StringBuilder()
            sb.append(id).append(' ')
            sb.append(stack.name.string).append(' ')
            stack.getTooltip(context, player, tooltipType).forEach { sb.append(it.string).append(' ') }
            itemMap[id] = sb.toString().lowercase()
        }

        // TM 招式枚举：带招式组件的栈，招式 ID/显示名/描述等一并索引（Cobblemon 未实现创造栏变体枚举，这里补齐）
        try {
            com.cobblemon.mod.common.api.moves.Moves.all().forEach { move ->
                val stack = com.cobblemon.mod.common.item.components.TMMoveComponent.createStack(move)
                val sb = StringBuilder()
                sb.append(move.name).append(' ')
                sb.append(move.displayName.string).append(' ')
                stack.getTooltip(context, player, tooltipType).forEach { sb.append(it.string).append(' ') }
                moveMap[move.name] = sb.toString().lowercase()
            }
        } catch (_: Throwable) {
            // Cobblemon 数据未就绪（登录同步前）时跳过招式维度，下次查询重建
        }

        // 附魔书枚举：全部附魔的满级变体栈（照原版创造栏 ItemGroups 的附魔书枚举——搜「锋利」出锋利附魔书）
        MinecraftClient.getInstance().world?.registryManager?.let { rm ->
            val enchRegistry = rm.get(net.minecraft.registry.RegistryKeys.ENCHANTMENT)
            enchRegistry.streamEntries().forEach { entry ->
                val enchId = entry.registryKey().value.toString()
                val ench = entry.value()
                val stack = net.minecraft.item.EnchantedBookItem.forEnchantment(
                    net.minecraft.enchantment.EnchantmentLevelEntry(entry, ench.maxLevel)
                )
                val sb = StringBuilder()
                sb.append(enchId).append(' ')
                stack.getTooltip(context, player, tooltipType).forEach { sb.append(it.string).append(' ') }
                enchantMap[enchId] = sb.toString().lowercase()
            }
        }

        itemTexts = itemMap
        moveTexts = moveMap
        enchantTexts = enchantMap
    }

    /** 全部物品 ID（按 id 排序；排除 AIR）—— 物品选择器「空查询展示全量」用。 */
    fun allItemIds(): List<String> {
        ensureBuilt()
        return itemTexts.keys.filter { it != "minecraft:air" }.sorted()
    }

    /** 查询命中的 itemId 列表（物品 ID/名称/tooltip 文本维度）。
     * 不含 TM/附魔的粗粒度追加——变体候选走 [variantCandidates]（带组件快照），条目级精确匹配走 [entryMatches] */
    fun itemIdsMatchingStrict(query: String): List<String> {
        ensureBuilt()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return itemTexts.filterValues { it.contains(q) }.keys.toList()
    }

    /** 创造模式物品栏分组行（抽奖档位编辑「物品 tab」左侧的来源行） */
    data class ItemGroupRow(
        /** 分组显示名（客户端语言本地化） */
        val name: net.minecraft.text.Text,
        /** 行首图标（原版创造栏的图标物品） */
        val icon: ItemStack,
        /** 该分组里的物品 id（按创造栏顺序、去重） */
        val itemIds: List<String>,
        /** [itemIds] 的集合形态（成员判断用，避免逐次线性扫描） */
        val itemIdSet: Set<String>,
    )

    private var itemGroupRows: List<ItemGroupRow>? = null

    /**
     * **创造模式物品栏的分组**（懒构建一次；空组 / 不显示的组跳过）——
     * 2026-11-29 用户口径：物品添加照这个分组做「来源行」，点行后右栏只列该栏位的物品。
     *
     * ⚠ 客户端静态注册（ItemGroups）在进游戏前可能尚未就绪 —— 构建失败按空表缓存，
     *   下次调用重试（把失败结果留成 null）。
     */
    fun itemGroups(): List<ItemGroupRow> {
        itemGroupRows?.let { return it }
        val out = ArrayList<ItemGroupRow>()
        val ok = runCatching {
            for (group in net.minecraft.item.ItemGroups.getGroups()) {
                if (!group.shouldDisplay()) continue
                val ids = group.displayStacks.mapNotNull { stack ->
                    if (stack.isEmpty) null
                    else Registries.ITEM.getId(stack.item).toString()
                }.distinct().filter { it != "minecraft:air" }
                if (ids.isEmpty()) continue
                out.add(
                    ItemGroupRow(
                        name = group.displayName ?: group.icon.name,
                        icon = group.icon,
                        itemIds = ids,
                        itemIdSet = ids.toHashSet()
                    )
                )
            }
        }
        if (ok.isFailure) return emptyList()
        itemGroupRows = out
        return out
    }

    /** 查询命中的招式 ID 集合（服务端按条目 NBT 组件精确过滤 TM 用） */
    fun tmMovesMatching(query: String): Set<String> {
        ensureBuilt()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptySet()
        return moveTexts.filterValues { it.contains(q) }.keys
    }

    /** 查询命中的附魔 ID 集合（服务端按条目 NBT 组件精确过滤附魔书用） */
    fun enchantsMatching(query: String): Set<String> {
        ensureBuilt()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptySet()
        return enchantTexts.filterValues { it.contains(q) }.keys
    }

    /**
     * 搜索命中的「具体变体」候选（TM 招式 / 附魔书，带组件快照）。
     * 供黑名单/价格限制/求购单的添加对话框展开变体：搜「打鼾」得到「招式学习器 · 打鼾」，
     * 选中后条目只命中这一个招式，不会连坐全部变体（无组件条目）。
     */
    fun variantCandidates(query: String): List<ItemCandidate> {
        ensureBuilt()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val registryManager = MinecraftClient.getInstance().world?.registryManager ?: return emptyList()
        val out = mutableListOf<ItemCandidate>()

        if (TM_ITEM_ID in itemTexts) {
            val tmName = displayNameOf(TM_ITEM_ID)
            moveTexts.filterValues { it.contains(q) }.keys.forEach { moveName ->
                if (out.size >= MAX_VARIANT_CANDIDATES) return@forEach
                val move = com.cobblemon.mod.common.api.moves.Moves.getByName(moveName) ?: return@forEach
                val spec = com.shusheng.cobblemarket.market.ItemRuleComponents.extractSpec(
                    com.cobblemon.mod.common.item.components.TMMoveComponent.createStack(move), registryManager
                ) ?: return@forEach
                out.add(ItemCandidate(TM_ITEM_ID, spec, "$tmName · ${move.displayName.string}"))
            }
        }
        if (ENCHANTED_BOOK_ID in itemTexts) {
            val bookName = displayNameOf(ENCHANTED_BOOK_ID)
            val enchants = registryManager.get(net.minecraft.registry.RegistryKeys.ENCHANTMENT)
            enchantTexts.filterValues { it.contains(q) }.keys.forEach { enchId ->
                if (out.size >= MAX_VARIANT_CANDIDATES) return@forEach
                val entry = enchants.getEntry(Identifier.tryParse(enchId) ?: return@forEach).orElse(null)
                    ?: return@forEach
                val enchantment = entry.value()
                // 逐级展开（I..上限）：条目语义是「附魔等级 ≥」，选 I = 全部等级、选满级 = 只有满级
                for (level in 1..enchantment.maxLevel) {
                    if (out.size >= MAX_VARIANT_CANDIDATES) break
                    val spec = com.shusheng.cobblemarket.market.ItemRuleComponents.extractSpec(
                        net.minecraft.item.EnchantedBookItem.forEnchantment(
                            net.minecraft.enchantment.EnchantmentLevelEntry(entry, level)
                        ), registryManager
                    ) ?: continue
                    out.add(ItemCandidate(ENCHANTED_BOOK_ID, spec, "$bookName · ${enchantmentName(enchantment, level)}"))
                }
            }
        }
        return out
    }

    /** 附魔名 + 罗马数字等级（照原版 Enchantment.getName：等级 1 且上限 1 的附魔不带后缀） */
    private fun enchantmentName(enchantment: net.minecraft.enchantment.Enchantment, level: Int): String =
        if (level == 1 && enchantment.maxLevel == 1) enchantment.description.string
        else "${enchantment.description.string} ${net.minecraft.text.Text.translatable("enchantment.level.$level").string}"

    /** 物品显示名（缺翻译回退资源路径，与界面原 itemDisplay 一致） */
    private fun displayNameOf(itemId: String): String {
        val id = Identifier.tryParse(itemId) ?: return itemId
        val item = Registries.ITEM.get(id)
        return if (item.name.string == item.translationKey) id.path else item.name.string
    }

    /** 条目级匹配（本地过滤，条目带 NBT 时精确）：itemId 文本命中 || TM 条目且 NBT 招式命中 || 附魔书条目且 NBT 附魔命中；空查询恒真 */
    fun entryMatches(itemId: String, itemNbt: net.minecraft.nbt.NbtCompound?, query: String): Boolean {
        ensureBuilt()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        if (itemTexts[itemId]?.contains(q) == true) return true
        val rm = MinecraftClient.getInstance().world?.registryManager ?: return false
        // ⚠ 条目带组件时按**实际显示名**再匹一次：索引只建默认物品栈，`custom_name`
        //   （数据包自定义物品如 Zapdosite）不在里面 —— 拍卖场 / 求购单 / 黑名单等列表
        //   搜不到这类物品就是这个原因（2026-10-28 用户实测）。懒计算：仅默认文本未命中时重建
        if (itemNbt != null) {
            val display = runCatching { ItemStack.fromNbtOrEmpty(rm, itemNbt).name.string.lowercase() }.getOrNull()
            if (display != null && display.contains(q)) return true
        }
        if (itemId == TM_ITEM_ID) {
            val moves = moveTexts.filterValues { it.contains(q) }.keys
            if (moves.isEmpty()) return false
            val move = com.shusheng.cobblemarket.network.tmMoveOfItemNbt(itemNbt, rm) ?: return false
            return move in moves
        }
        if (itemId == ENCHANTED_BOOK_ID) {
            // 索引文本命中 + 条目附魔显示名命中（Direct/Reference entry 都兼容——显示名不依赖注册表 key）
            if (enchantTexts.values.none { it.contains(q) }) return false
            return enchantsOfItemNbt(itemNbt, rm).any { it.contains(q) }
        }
        return false
    }

    /** 规则条目匹配（黑名单/限价/求购单列表搜索）：带组件快照时构造物品 NBT 走 [entryMatches] 精确；
     * 无组件条目仅物品文本命中（搜「锋利」只出锋利V 条目，不把「所有附魔书」条目带出来）。空查询恒真 */
    fun ruleEntryMatches(itemId: String, componentsSpec: net.minecraft.nbt.NbtCompound?, query: String): Boolean {
        val nbt = if (componentsSpec != null && !componentsSpec.isEmpty) net.minecraft.nbt.NbtCompound().apply {
            putString("id", itemId)
            putInt("count", 1)
            put("components", componentsSpec)
        } else null
        return entryMatches(itemId, nbt, query)
    }

    /** 条目 NBT 的附魔显示名文本列表（非附魔书或解析失败返回空；精确过滤用——显示名不依赖注册表 key，Direct entry 兼容） */
    private fun enchantsOfItemNbt(itemNbt: net.minecraft.nbt.NbtCompound?, registryLookup: net.minecraft.registry.RegistryWrapper.WrapperLookup): List<String> {
        if (itemNbt == null) return emptyList()
        return try {
            val stack = ItemStack.fromNbtOrEmpty(registryLookup, itemNbt)
            if (stack.isEmpty) emptyList()
            else {
                // 附魔书存 stored_enchantments 组件（普通物品才是 enchantments）——读 stored，回退普通
                val comp = stack.get(net.minecraft.component.DataComponentTypes.STORED_ENCHANTMENTS)
                    ?: stack.enchantments
                comp.enchantments.map { it.value().description.string.lowercase() }
            }
        } catch (_: Throwable) { emptyList() }
    }
}
