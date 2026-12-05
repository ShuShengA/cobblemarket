package com.shusheng.cobblemarket.market

import com.cobblemon.mod.common.api.pokemon.stats.Stats
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.currency.CurrencyService
import com.shusheng.cobblemarket.currency.MarketCurrency
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.text.Text
import net.minecraft.world.PersistentState
import java.util.UUID

enum class BuyOrderType {
    POKEMON, ITEM
}

enum class BuyOrderStatus {
    OPEN, CLOSED
}

/**
 * 待确认交付：卖家已提交、买家尚未决定（货悬空于订单内，资金未结算）。
 * 接受 → 结算+货进买家待领取；拒绝/订单过期/买家关单 → 货退回卖家待领取。
 */
data class PendingDelivery(
    val id: UUID,
    val sellerUuid: UUID,
    val sellerName: String,
    val price: Int,
    // 精灵（POKEMON）
    val pokemonNbt: NbtCompound?,
    val species: String,
    val level: Int,
    val shiny: Boolean,
    val extraData: Map<String, String>,
    // 物品（ITEM）
    val itemNbt: NbtCompound?,
    val count: Int,
    val deliveredAt: Long
) {
    fun toNbt(): NbtCompound = NbtCompound().apply {
        putUuid("id", id)
        putUuid("sellerUuid", sellerUuid)
        putString("sellerName", sellerName)
        putInt("price", price)
        pokemonNbt?.let { put("pokemon", it) }
        putString("species", species)
        putInt("level", level)
        putBoolean("shiny", shiny)
        val extra = NbtCompound()
        extraData.forEach { (k, v) -> extra.putString(k, v) }
        put("extraData", extra)
        itemNbt?.let { put("itemNbt", it) }
        putInt("count", count)
        putLong("deliveredAt", deliveredAt)
    }

    companion object {
        fun fromNbt(nbt: NbtCompound): PendingDelivery {
            val extra = nbt.getCompound("extraData")
            val extraMap = mutableMapOf<String, String>()
            extra.keys.forEach { key -> extraMap[key] = extra.getString(key) }
            return PendingDelivery(
                id = nbt.getUuid("id"),
                sellerUuid = nbt.getUuid("sellerUuid"),
                sellerName = nbt.getString("sellerName"),
                price = nbt.getInt("price"),
                pokemonNbt = if (nbt.contains("pokemon")) nbt.getCompound("pokemon") else null,
                species = nbt.getString("species"),
                level = nbt.getInt("level"),
                shiny = nbt.getBoolean("shiny"),
                extraData = extraMap,
                itemNbt = if (nbt.contains("itemNbt")) nbt.getCompound("itemNbt") else null,
                count = nbt.getInt("count"),
                deliveredAt = nbt.getLong("deliveredAt")
            )
        }
    }
}

/**
 * 求购单条目：买家发布"我要买"订单（精灵 1 只 / 物品若干件 + 单价区间），全服可见；
 * 卖家交付符合要求的货，按实际单价成交（差价退还买家），凑满件数或过期/关闭时退剩余冻结金。
 * 精灵要求字段（物种/闪光/特训/IV/形态/特性/性格）语义照黑名单条目；ITEM 类型下这些字段为默认值。
 */
data class BuyOrder(
    val id: UUID,
    val buyerUuid: UUID,
    val buyerName: String,
    val type: BuyOrderType,
    // 精灵要求（POKEMON）
    val speciesId: String?,    // null = 任意精灵
    val speciesKey: String?,   // 物种翻译 key（客户端翻译显示）；null = 任意精灵
    val shinyFilter: Int,      // 照黑名单：-1 不限 / 0 仅非闪 / 1 仅闪
    val htFilter: Int,         // 照黑名单：0 不限 / 1 仅特训 / 2 不含特训
    val ivHp: Int, val ivAtk: Int, val ivDef: Int,   // -1 = 不限；**至少**（≥，按有效值）
    val ivSpAtk: Int, val ivSpDef: Int, val ivSpd: Int,
    val aspects: List<String>, // 形态照黑名单语义：["*"]=不限，[]=默认形态，[x..]=子集
    val abilityKey: String?,   // 特性翻译 key，null = 不限
    val natureKey: String?,    // 性格翻译 key，null = 不限
    // 物品要求（ITEM）
    val itemId: String,
    // 物品组件要求（ITEM）：null/空 = 该物品所有变体（旧数据兼容）；
    // 非空 = 交付物品组件须包含此快照（ItemRuleComponents 包含匹配，与黑名单/限价同语义）
    val itemComponentsSpec: NbtCompound? = null,
    // 数量（精灵固定 1 只；物品=件数，多个卖家可部分交付）
    val totalCount: Int,
    var remainingCount: Int,
    // 单价区间（冻结金 = maxPrice × totalCount）
    val minPrice: Int,
    val maxPrice: Int,
    // 买家备注（额外需求提醒卖家，如"最好是母的"；长度服务端钳制）
    val note: String,
    val createdAt: Long,
    val expiresAt: Long,
    var status: BuyOrderStatus,
    var returnedAt: Long?,
    // 待确认交付（货悬空于订单内；锁定策略下同时最多 1 条）
    val pendingDeliveries: MutableList<PendingDelivery> = mutableListOf(),
    /**
     * 这一单用什么币种结算。**追加在末尾并给默认值** ⇒ 旧档读不到这个键就是主货币。
     *
     * ⚠ 币种只在**创建**那一刻定下来，此后冻结 / 退款 / 交付结算 / 中介费**一律从本对象读**
     * （方案「三条硬要求」第 1、3 条）；`BuyOrderState.returnPending()` 把货退回挂单时
     * **必须把币种带下去**，否则玩家在待取回里看到的是主货币。
     */
    val currency: MarketCurrency = MarketCurrency.PRIMARY,
    /**
     * 创建时冻结的**手续费总额**（按 `maxPrice × totalCount` 算）。
     *
     * 2026-10-28 起手续费由**买家**承担：发布时连同货款一起冻结，成交时从这笔冻结里扣实际手续费，
     * 卖家拿全额；取消 / 过期 / 凑满时**剩余的手续费冻结一并退还买家**（多退少补）。
     *
     * ⚠ 旧档没有这个键 = 0 ⇒ 仍按旧规则结算（手续费从卖家所得里扣），保证升级不破坏存量订单。
     */
    val feeFrozenTotal: Long = 0L,
    /** 剩余未消耗的手续费冻结：每次成交扣实际手续费（钳到 ≥0），关闭时随货款一起退 */
    var feeFrozenRemaining: Long = 0L
) {
    fun isOpen(): Boolean = status == BuyOrderStatus.OPEN

    /** 当前剩余冻结金 = 剩余货款 + 剩余手续费冻结（关闭/过期时退还买家） */
    fun frozenRemaining(): Long = maxPrice.toLong() * remainingCount + feeFrozenRemaining

    /**
     * 精灵是否满足求购要求。匹配语义与黑名单一致：
     * IV 按有效值（特训项用特训值）；形态 ["*"] 不限 / [] 仅默认形态 / 列表=子集。
     */
    fun matchesPokemon(pokemon: com.cobblemon.mod.common.pokemon.Pokemon): Boolean {
        if (speciesId != null && speciesId != pokemon.species.resourceIdentifier.toString()) return false
        if (shinyFilter != PokemonBlacklistEntry.SHINY_ANY &&
            pokemon.shiny != (shinyFilter == PokemonBlacklistEntry.SHINY_YES)) return false
        val targetHasHt = pokemon.ivs.hyperTrainedIVs.values.any { it >= 0 }
        if (htFilter != PokemonBlacklistEntry.HT_ANY && targetHasHt != (htFilter == PokemonBlacklistEntry.HT_ONLY)) return false
        val htIvs = pokemon.ivs.hyperTrainedIVs
        val ivs = pokemon.ivs
        // ⚠ 2026-10-17 起是「**至少**」（≥）、不是精确匹配：IV 越高越好，买家填 20 的本意是"≥20"
        //   （旧挂单因此只会变宽松 —— 原本能交付的仍然能交付，不存在突然交付不了）
        // ⚠ `ivs[...]` 返回 Int? ⇒ 取不到时按 0 算（保守：不满足下限），否则 `<` 不能用可空
        if (ivHp >= 0 && (htIvs[Stats.HP] ?: ivs[Stats.HP] ?: 0) < ivHp) return false
        if (ivAtk >= 0 && (htIvs[Stats.ATTACK] ?: ivs[Stats.ATTACK] ?: 0) < ivAtk) return false
        if (ivDef >= 0 && (htIvs[Stats.DEFENCE] ?: ivs[Stats.DEFENCE] ?: 0) < ivDef) return false
        if (ivSpAtk >= 0 && (htIvs[Stats.SPECIAL_ATTACK] ?: ivs[Stats.SPECIAL_ATTACK] ?: 0) < ivSpAtk) return false
        if (ivSpDef >= 0 && (htIvs[Stats.SPECIAL_DEFENCE] ?: ivs[Stats.SPECIAL_DEFENCE] ?: 0) < ivSpDef) return false
        if (ivSpd >= 0 && (htIvs[Stats.SPEED] ?: ivs[Stats.SPEED] ?: 0) < ivSpd) return false
        if (PokemonBlacklistEntry.ALL_FORMS !in aspects) {
            val formAspectUnion = buildSet {
                addAll(pokemon.species.standardForm.aspects)
                pokemon.species.forms.forEach { addAll(it.aspects) }
            }
            if (aspects.isEmpty()) {
                if (formAspectUnion.any { it in pokemon.aspects }) return false
            } else if (!pokemon.aspects.containsAll(aspects)) {
                return false
            }
        }
        if (abilityKey != null && abilityKey != "cobblemon.ability.${pokemon.ability.name}") return false
        if (natureKey != null && natureKey != "cobblemon.nature.${pokemon.effectiveNature.name.path}") return false
        return true
    }

    /**
     * 通知消息用的展示名：精灵 = 物种翻译 key（客户端语言渲染）或「任意精灵」key；物品 = 物品翻译 key。
     *
     * ⚠⭐ 物种名的属性色**在这里上**（2026-09-26 起），**别在调用方再打补丁** —— 求购这条线有 6 条
     * 聊天消息共用它（交付被接受 / 被退回 / 过期 / 强制下架 / 待确认交付），逐条补就是「修一处漏一处」。
     */
    fun requirementText(): net.minecraft.text.Text =
        if (type == BuyOrderType.POKEMON) {
            // 精灵名走**主属性色**，与下面物品分支的稀有度色对称 ——
            // 此前精灵分支无色，5 条通知（强制下架 / 交付到账 / 被拒收×2 / 到期）里的名字全是白字，
            // 而同一个函数的物品分支却有颜色（2026-09-26 用户报「其他地方懒得一个一个找了」）
            com.shusheng.cobblemarket.util.TypeTextColors.speciesName(
                net.minecraft.text.Text.translatable(speciesKey ?: "cobblemarket.buy_order.any_pokemon"),
                com.shusheng.cobblemarket.util.TypeTextColors.typeKeyOf(speciesId, true).ifEmpty { null },
                false
            )
        } else {
            // 物品名走稀有度色（= 物品栏悬停的名字颜色）；求购单只有 itemId、没有完整栈
            com.shusheng.cobblemarket.util.ItemNameText.rarityColoredNameById(itemId)
                ?: net.minecraft.text.Text.literal(itemId)
        }

    /**
     * 该求购单物种的**主属性 key**（`cobblemon.type.xxx`）；「任意精灵」或解析不出物种时返回 null。
     *
     * ⚠ 必须按**形态**取属性，不能拿基础物种：阿罗拉六尾的基础物种是火系、它自己却是冰系 ——
     * 用物种属性会做出「图是冰、字是火」的自相矛盾（口径同 `EntryBadgeRenderer.speciesTypeColor`
     * 与本模组各处的 `primaryType` 快照）。
     */
    private fun primaryTypeKey(): String? {
        val id = speciesId ?: return null
        // ⚠ 完整注册表：求购单可以指向未实现物种（规则按 id 工作）
        val species = com.cobblemon.mod.common.api.pokemon.PokemonSpecies.species
            .firstOrNull { it.resourceIdentifier.toString() == id } ?: return null
        val formAspects = if (PokemonBlacklistEntry.ALL_FORMS in aspects) emptySet() else aspects.toSet()
        return "cobblemon.type.${species.getForm(formAspects).primaryType.name.lowercase()}"
    }

    fun toNbt(): NbtCompound = NbtCompound().apply {
        putUuid("id", id)
        putUuid("buyerUuid", buyerUuid)
        putString("buyerName", buyerName)
        putString("type", this@BuyOrder.type.name)
        speciesId?.let { putString("speciesId", it) }
        speciesKey?.let { putString("speciesKey", it) }
        putInt("shinyFilter", shinyFilter)
        putInt("htFilter", htFilter)
        putInt("ivHp", ivHp)
        putInt("ivAtk", ivAtk)
        putInt("ivDef", ivDef)
        putInt("ivSpAtk", ivSpAtk)
        putInt("ivSpDef", ivSpDef)
        putInt("ivSpd", ivSpd)
        val aspectList = NbtList()
        aspects.forEach { aspectList.add(net.minecraft.nbt.NbtString.of(it)) }
        put("aspects", aspectList)
        abilityKey?.let { putString("abilityKey", it) }
        natureKey?.let { putString("natureKey", it) }
        putString("itemId", itemId)
        itemComponentsSpec?.takeIf { !it.isEmpty }?.let { put("itemComponents", it) }
        putInt("totalCount", totalCount)
        putInt("remainingCount", remainingCount)
        putInt("minPrice", minPrice)
        putInt("maxPrice", maxPrice)
        putString("note", note)
        putLong("createdAt", createdAt)
        putLong("expiresAt", expiresAt)
        putString("status", status.name)
        returnedAt?.let { putLong("returnedAt", it) }
        val pendingList = NbtList()
        pendingDeliveries.forEach { pendingList.add(it.toNbt()) }
        put("pendingDeliveries", pendingList)
        putString("currency", currency.name)
        // 2026-10-28 新增（买家承担手续费）：只在新订单上写，旧档缺键 = 0 ⇒ 走旧结算
        if (feeFrozenTotal > 0L) putLong("feeFrozenTotal", feeFrozenTotal)
        if (feeFrozenRemaining > 0L) putLong("feeFrozenRemaining", feeFrozenRemaining)
    }

    companion object {
        fun fromNbt(nbt: NbtCompound): BuyOrder = BuyOrder(
            id = nbt.getUuid("id"),
            buyerUuid = nbt.getUuid("buyerUuid"),
            buyerName = nbt.getString("buyerName"),
            type = BuyOrderType.valueOf(nbt.getString("type")),
            speciesId = if (nbt.contains("speciesId")) nbt.getString("speciesId") else null,
            speciesKey = if (nbt.contains("speciesKey")) nbt.getString("speciesKey") else null,
            shinyFilter = nbt.getInt("shinyFilter"),
            htFilter = nbt.getInt("htFilter"),
            ivHp = nbt.getInt("ivHp"),
            ivAtk = nbt.getInt("ivAtk"),
            ivDef = nbt.getInt("ivDef"),
            ivSpAtk = nbt.getInt("ivSpAtk"),
            ivSpDef = nbt.getInt("ivSpDef"),
            ivSpd = nbt.getInt("ivSpd"),
            aspects = nbt.getList("aspects", NbtList.STRING_TYPE.toInt()).map { it.asString() },
            abilityKey = if (nbt.contains("abilityKey")) nbt.getString("abilityKey") else null,
            natureKey = if (nbt.contains("natureKey")) nbt.getString("natureKey") else null,
            itemId = nbt.getString("itemId"),
            itemComponentsSpec = if (nbt.contains("itemComponents")) nbt.getCompound("itemComponents").takeIf { !it.isEmpty } else null,
            totalCount = nbt.getInt("totalCount"),
            remainingCount = nbt.getInt("remainingCount"),
            minPrice = nbt.getInt("minPrice"),
            maxPrice = nbt.getInt("maxPrice"),
            // 旧存档无 note 字段 → 空串
            note = if (nbt.contains("note")) nbt.getString("note") else "",
            createdAt = nbt.getLong("createdAt"),
            expiresAt = nbt.getLong("expiresAt"),
            status = BuyOrderStatus.valueOf(nbt.getString("status")),
            returnedAt = if (nbt.contains("returnedAt")) nbt.getLong("returnedAt") else null,
            pendingDeliveries = nbt.getList("pendingDeliveries", NbtList.COMPOUND_TYPE.toInt())
                .map { PendingDelivery.fromNbt(it as NbtCompound) }
                .toMutableList(),
            // 旧档没这个键（getString 给空串）/ 值是垃圾 ⇒ fromStored 一律落主货币，不抛不 warn
            currency = MarketCurrency.fromStored(nbt.getString("currency")),
            // 旧档缺键 = 0（没冻结手续费）⇒ 成交时走旧规则，不破坏存量订单
            feeFrozenTotal = if (nbt.contains("feeFrozenTotal")) nbt.getLong("feeFrozenTotal") else 0L,
            feeFrozenRemaining = if (nbt.contains("feeFrozenRemaining")) {
                nbt.getLong("feeFrozenRemaining").coerceAtLeast(0L)
            } else 0L
        )
    }
}

class BuyOrderState private constructor() : PersistentState() {

    private val orders = mutableMapOf<UUID, BuyOrder>()

    fun addOrder(order: BuyOrder) {
        orders[order.id] = order
        markDirty()
    }

    fun getOrder(id: UUID): BuyOrder? = orders[id]

    /**
     * 某一币种的全部在售求购单（列表界面一次只看一种货币，照拍卖场）。
     *
     * ⚠ 管理员那边也走这里 —— 管理端列表同样按币种过滤，与玩家端共用同一套过滤逻辑，
     * 改一处两边生效（方案「界面完全一致」）。
     */
    fun getOpenOrders(currency: MarketCurrency): List<BuyOrder> =
        orders.values.filter { it.isOpen() && it.currency == currency }.sortedByDescending { it.createdAt }

    fun countOpenByBuyer(buyerUuid: UUID): Int =
        orders.values.count { it.buyerUuid == buyerUuid && it.isOpen() }

    fun markModified() = markDirty()

    /**
     * 待确认交付的货物入队：ownerUuid 接收（买家接受=SOLD；卖家退回=CANCELLED/EXPIRED）。
     * 返回是否成功入队；失败时调用方保持 pending 原状，等待下次重试。
     */
    fun returnPending(
        server: MinecraftServer,
        order: BuyOrder,
        pending: PendingDelivery,
        ownerUuid: UUID,
        ownerName: String,
        status: ListingStatus
    ): Boolean {
        return try {
            val retentionMs = CobbleMarketConfig.pendingReturnRetentionDays * 24L * 60 * 60 * 1000
            when (order.type) {
                BuyOrderType.POKEMON -> {
                    val listing = MarketListing(
                        id = pending.id,
                        sellerUuid = ownerUuid,
                        sellerName = ownerName,
                        pokemonNbt = pending.pokemonNbt ?: NbtCompound(),
                        species = pending.species,
                        level = pending.level,
                        shiny = pending.shiny,
                        price = pending.price,
                        createdAt = pending.deliveredAt,
                        expiresAt = System.currentTimeMillis() + retentionMs,
                        status = status,
                        extraData = pending.extraData,
                        // ⚠ 币种必须从**订单**带下来：否则玩家在待取回里看到的是主货币（RP 单标成 ₽）
                        currency = order.currency
                    )
                    MarketState.get(server).addPendingReturn(ownerUuid, listing)
                }
                BuyOrderType.ITEM -> {
                    val listing = ItemListing(
                        id = pending.id,
                        sellerUuid = ownerUuid,
                        sellerName = ownerName,
                        itemId = order.itemId,
                        itemNbt = pending.itemNbt ?: NbtCompound(),
                        count = pending.count,
                        price = pending.price,
                        createdAt = pending.deliveredAt,
                        expiresAt = System.currentTimeMillis() + retentionMs,
                        status = status,
                        // 币种从订单带下来（理由同精灵分支）
                        currency = order.currency
                    )
                    ItemMarketState.get(server).addPendingReturn(ownerUuid, listing)
                }
            }
            true
        } catch (e: Exception) {
            // 入队失败（单条损坏不阻塞其他流程）——返回 false，调用方保持 pending 原状
            CobbleMarket.LOGGER.error("Failed to enqueue pending delivery {} return for {}: {}", pending.id, ownerUuid, e.message)
            false
        }
    }

    /**
     * 到期自动关闭：待确认交付退回卖家，剩余冻结金退买家待领余额，条目立即移除。
     * 任一 pending 退回失败：**已入队的条目先落地**（从订单出列），订单保持 OPEN，
     * 下次重试只处理剩余的（绝不丢悬空货，也不会把已入队的货重复入队）。
     * 返回已关闭列表供调用方广播事件。
     */
    fun settleExpiredOrders(server: MinecraftServer, currentTime: Long): List<BuyOrder> {
        val due = orders.values.filter { it.isOpen() && it.expiresAt <= currentTime }
        val closed = mutableListOf<BuyOrder>()
        due.forEach { order ->
            // 入队成功的条目**立即出列**：若保留在 pendingDeliveries 里，订单下次重试会
            // 把同一批货再入队一次 ⇒ 卖家待领取出现两份 = 物品/精灵复制
            val failed = order.pendingDeliveries.filterNot { pending ->
                returnPending(server, order, pending, pending.sellerUuid, pending.sellerName, ListingStatus.EXPIRED)
            }
            if (failed.isNotEmpty()) {
                order.pendingDeliveries.clear()
                order.pendingDeliveries.addAll(failed)
                markDirty()
                return@forEach
            }
            order.pendingDeliveries.clear()
            order.status = BuyOrderStatus.CLOSED
            order.returnedAt = currentTime
            // 退冻结金给买家：主货币在线自动发放（背包满/离线留账，离线登录自动领取）、
            // RP **直接到账**（照结算的 creditSeller 口径，见 CurrencyService）
            // ⚠ 金额含**剩余手续费冻结**（2026-10-28 起手续费由买家承担、按 maxPrice 预估冻结）
            val refund = order.frozenRemaining()
            val refundLeft = CurrencyService.creditSeller(server, order.buyerUuid, order.currency, refund)
            if (refund > 0) {
                // 到期可能由任意玩家触发，买家多半不在线 ⇒ 走离线消息队列（金额按订单币种显示，RP 单带 RP 图标）
                val refundText = CurrencyService.amountText(refund, order.currency)
                val msg = when {
                    // RP 直接到账；主货币全额到账（在线）
                    order.currency == MarketCurrency.POINTS || refundLeft <= 0L ->
                        Text.translatable("cobblemarket.buy_order.expired_refunded", refundText)
                    refundLeft < refund ->
                        Text.translatable(
                            "cobblemarket.buy_order.expired_refunded_partial", refundText,
                            CurrencyService.amountText(refundLeft, order.currency)
                        )
                    else ->
                        Text.translatable("cobblemarket.buy_order.expired_refunded_pending", refundText)
                }
                OfflineMessageState.notify(server, order.buyerUuid, msg)
            }
            orders.remove(order.id)
            closed.add(order)
        }
        if (closed.isNotEmpty()) markDirty()
        return closed
    }

    /**
     * 买家主动关闭：待确认交付退回卖家，退剩余冻结金（主货币在线自动发放、离线/背包满留待领余额），
     * 条目立即移除。
     *
     * @return **留在待收款余额的金额**（0 = 全额到账）；null = 有货物退回失败
     *   （已成功的已入队并从订单出列、订单保持 OPEN，失败的下次重试不会重复入队）。
     */
    fun closeByBuyer(server: MinecraftServer, order: BuyOrder): Long? {
        if (!order.isOpen()) return null
        // 入队成功的条目立即出列（理由同 settleExpiredOrders）：失败重试不会重复入队复制货物
        val failed = order.pendingDeliveries.filterNot { pending ->
            returnPending(server, order, pending, pending.sellerUuid, pending.sellerName, ListingStatus.CANCELLED)
        }
        if (failed.isNotEmpty()) {
            order.pendingDeliveries.clear()
            order.pendingDeliveries.addAll(failed)
            markDirty()
            return null
        }
        order.pendingDeliveries.clear()
        order.status = BuyOrderStatus.CLOSED
        order.returnedAt = System.currentTimeMillis()
        // 退冻结金给买家（币种从订单读，理由同上）；返回值供调用方选退款文案
        val left = CurrencyService.creditSeller(server, order.buyerUuid, order.currency, order.frozenRemaining())
        orders.remove(order.id)
        markDirty()
        return left
    }

    /** 凑满交付后移除条目（剩余冻结金为 0，无退款；生命周期终结立即删除避免存档膨胀） */
    fun removeOrder(id: UUID) {
        if (orders.remove(id) != null) markDirty()
    }

    override fun writeNbt(nbt: NbtCompound, registryLookup: RegistryWrapper.WrapperLookup): NbtCompound {
        val list = NbtList()
        orders.values.forEach { order -> list.add(order.toNbt()) }
        nbt.put("orders", list)
        return nbt
    }

    companion object {
        private val TYPE = PersistentState.Type(
            { BuyOrderState() },
            { nbt, _ ->
                BuyOrderState().apply {
                    nbt.getList("orders", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val order = BuyOrder.fromNbt(element as NbtCompound)
                            // 只加载 OPEN：已关闭订单的冻结金在关闭时已退还完毕
                            if (order.isOpen()) orders[order.id] = order
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted buy order: {}", e.message)
                        }
                    }
                }
            },
            null
        )

        fun get(server: MinecraftServer): BuyOrderState =
            server.overworld.persistentStateManager.getOrCreate(TYPE, "${CobbleMarket.MOD_ID}_buy_orders")
    }
}
