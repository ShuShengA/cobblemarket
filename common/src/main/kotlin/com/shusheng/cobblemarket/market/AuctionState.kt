package com.shusheng.cobblemarket.market

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.currency.MarketCurrency
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.world.PersistentState
import java.util.UUID


enum class AuctionType {
    POKEMON, ITEM
}

enum class AuctionStatus {
    ACTIVE, SOLD, UNSOLD
}

/** 一次出价记录（完整出价史，退款后仍保留供审计/历史展示） */
data class AuctionBid(
    val bidderUuid: UUID,
    val bidderName: String,
    val amount: Int,
    val at: Long
)

/**
 * 拍卖条目：精灵/物品二选一（按 type），当前价与出价史维护在条目内。
 * 资金模型：出价即扣款（钱悬空于拍卖中），被超价即时退待领余额；结算时赢家款项转卖家（扣手续费）。
 */
data class AuctionListing(
    val id: UUID,
    val type: AuctionType,
    val sellerUuid: UUID,
    val sellerName: String,
    // 精灵字段（POKEMON）
    val pokemonNbt: NbtCompound?,
    val species: String,
    val level: Int,
    val shiny: Boolean,
    val extraData: Map<String, String> = emptyMap(),
    // 物品字段（ITEM，species 字段存 itemId）
    val itemNbt: NbtCompound?,
    val count: Int,
    val startingPrice: Int,
    val minIncrement: Int,
    // 出价时更新当前价与领先者，故为 var
    var currentPrice: Int,
    var currentBidderUuid: UUID?,
    var currentBidderName: String,
    val bids: MutableList<AuctionBid>,
    val createdAt: Long,
    // 反狙击延长会修改结束时间，故为 var
    var endsAt: Long,
    var status: AuctionStatus,
    var returnedAt: Long?,
    /**
     * 这一场用什么币种结算。**追加在末尾并给默认值** ⇒ 旧档读不到这个键就是主货币。
     *
     * ⚠ 币种只在**创建**那一刻定下来，此后出价 / 退款 / 结算 / 手续费**一律从本对象读**
     * （方案「三条硬要求」第 1、3 条）；`AuctionState.returnToOwner()` 把拍品退回挂单时
     * **必须把币种带下去**，否则玩家在待取回里看到的是主货币。
     */
    val currency: MarketCurrency = MarketCurrency.PRIMARY,
    /**
     * **客户端视角的物品 NBT**（Polymer 等伪装物品才有值；空 = 与 [itemNbt] 一致）。
     * 只用于下发给客户端显示，交易一律用 [itemNbt]。末尾追加 + 默认值 ⇒ 旧档读不到就是空。
     */
    val displayNbt: NbtCompound? = null
) {
    fun isActive(): Boolean = status == AuctionStatus.ACTIVE

    /**
     * 本条拍卖结算时 [com.shusheng.cobblemarket.currency.CurrencyService.creditSeller] 后
     * **留在待收款余额的金额**（瞬态、不入 NBT —— toNbt/fromNbt 都不碰它）。
     *
     * 结算（[AuctionState.settleExpiredAuctions] / [AuctionState.forceCancel]）与消息（AuctionNetwork）
     * 分属两处，靠这个字段把「钱实际到没到账」传给选文案的一侧；一条拍卖只结算一次，不会串值。
     */
    var lastCreditPending: Long = 0L

    /** 通知消息 / 悬停窗用的展示名：精灵 = 主属性色名字、物品 = 稀有度色名字（均客户端语言渲染）。
     *  闪光★与下划线由调用方按场景追加（全服播报带★、通知不带），本函数只管名字本体。 */
    fun speciesText(): net.minecraft.text.Text =
        if (type == AuctionType.POKEMON) {
            val plain = net.minecraft.text.Text.translatable(
                extraData["speciesKey"] ?: "cobblemon.species.${species.lowercase()}.name"
            )
            com.shusheng.cobblemarket.util.TypeTextColors.speciesName(plain, extraData["primaryType"], false)
        } else {
            com.shusheng.cobblemarket.util.ItemNameText.rarityColoredNameById(species)
                ?: net.minecraft.text.Text.literal(species)
        }

    fun toNbt(): NbtCompound = NbtCompound().apply {
        putUuid("id", id)
        putString("type", this@AuctionListing.type.name)
        putUuid("sellerUuid", sellerUuid)
        putString("sellerName", sellerName)
        pokemonNbt?.let { put("pokemon", it) }
        putString("species", species)
        putInt("level", level)
        putBoolean("shiny", shiny)
        val extra = NbtCompound()
        extraData.forEach { (k, v) -> extra.putString(k, v) }
        put("extraData", extra)
        itemNbt?.let { put("itemNbt", it) }
        putInt("count", count)
        putInt("startingPrice", startingPrice)
        putInt("minIncrement", minIncrement)
        putInt("currentPrice", currentPrice)
        currentBidderUuid?.let { putUuid("currentBidderUuid", it) }
        putString("currentBidderName", currentBidderName)
        val bidList = NbtList()
        bids.forEach { bid ->
            val b = NbtCompound()
            b.putUuid("bidderUuid", bid.bidderUuid)
            b.putString("bidderName", bid.bidderName)
            b.putInt("amount", bid.amount)
            b.putLong("at", bid.at)
            bidList.add(b)
        }
        put("bids", bidList)
        putLong("createdAt", createdAt)
        putLong("endsAt", endsAt)
        putString("status", status.name)
        returnedAt?.let { putLong("returnedAt", it) }
        putString("currency", currency.name)
        displayNbt?.let { put("displayNbt", it) }
    }

    companion object {
        fun fromNbt(nbt: NbtCompound): AuctionListing {
            val extra = nbt.getCompound("extraData")
            val extraMap = mutableMapOf<String, String>()
            extra.keys.forEach { key -> extraMap[key] = extra.getString(key) }
            val bids = mutableListOf<AuctionBid>()
            nbt.getList("bids", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                val b = element as NbtCompound
                bids.add(AuctionBid(
                    bidderUuid = b.getUuid("bidderUuid"),
                    bidderName = b.getString("bidderName"),
                    amount = b.getInt("amount"),
                    at = b.getLong("at")
                ))
            }
            return AuctionListing(
                id = nbt.getUuid("id"),
                type = AuctionType.valueOf(nbt.getString("type")),
                sellerUuid = nbt.getUuid("sellerUuid"),
                sellerName = nbt.getString("sellerName"),
                pokemonNbt = if (nbt.contains("pokemon")) nbt.getCompound("pokemon") else null,
                species = nbt.getString("species"),
                level = nbt.getInt("level"),
                shiny = nbt.getBoolean("shiny"),
                extraData = extraMap,
                itemNbt = if (nbt.contains("itemNbt")) nbt.getCompound("itemNbt") else null,
                count = nbt.getInt("count"),
                startingPrice = nbt.getInt("startingPrice"),
                minIncrement = nbt.getInt("minIncrement"),
                currentPrice = nbt.getInt("currentPrice"),
                currentBidderUuid = if (nbt.containsUuid("currentBidderUuid")) nbt.getUuid("currentBidderUuid") else null,
                currentBidderName = nbt.getString("currentBidderName"),
                bids = bids,
                createdAt = nbt.getLong("createdAt"),
                endsAt = nbt.getLong("endsAt"),
                status = AuctionStatus.valueOf(nbt.getString("status")),
                returnedAt = if (nbt.contains("returnedAt")) nbt.getLong("returnedAt") else null,
                // 旧档没这个键（getString 给空串）/ 值是垃圾 ⇒ fromStored 一律落主货币，不抛不 warn
                currency = MarketCurrency.fromStored(nbt.getString("currency")),
                displayNbt = if (nbt.contains("displayNbt")) nbt.getCompound("displayNbt") else null
            )
        }
    }
}

class AuctionState private constructor() : PersistentState() {

    private val auctions = mutableMapOf<UUID, AuctionListing>()

    fun addAuction(auction: AuctionListing) {
        auctions[auction.id] = auction
        markDirty()
    }

    fun getAuction(id: UUID): AuctionListing? = auctions[id]

    fun markModified() = markDirty()

    fun getActiveAuctions(): List<AuctionListing> =
        auctions.values.filter { it.isActive() }.sortedByDescending { it.createdAt }

    fun countActiveBySeller(sellerUuid: UUID): Int =
        auctions.values.count { it.sellerUuid == sellerUuid && it.isActive() }

    // 结算扫描节流：与挂单过期检查同款（nanoTime 单调时钟节流，判定用 wall-clock）
    // 结束警告声状态（内存即可：重启后重新警告无害）；按结束时刻区分，反狙击延长后重新敲
    private val warnEndsAt = mutableMapOf<UUID, Long>()
    private val warnKnockCount = mutableMapOf<UUID, Int>()

    // 快结束全服聊天播报状态（2026-12-25；内存即可：重启后已播阶段会重来 —— 最坏某场再补播一次，无害）
    private class EndingNoticeState(val initialDurationMs: Long, var fired: Int = 0)
    private val endingNotices = mutableMapOf<UUID, EndingNoticeState>()

    /**
     * 该拍卖本 tick 是否该发「快结束全服播报」：按**总时长比例**提醒两次 ——
     * 剩余 ≤ 1/2 时第 1 次、剩余 ≤ 1/5 时第 2 次；每阶段每场只播一次（反狙击延长不重播）。
     *
     * - 初始总时长（首次看到时的 `endsAt - createdAt`，即创建后 1 秒内）≤ 5 分钟的短档位**整场不播** ——
     *   开这种拍卖就是喊当前在线的人来抢，上架播报已经够了
     * - 阈值按**当前**总时长（`endsAt - createdAt`）算：被反狙击延长后「还剩 1/5」的时点顺延
     * - 一次只播一声：若因重启等原因两个阶段都没播过、而剩余已经 ≤ 1/5，只补第 2 声（fired 直接记 2）
     */
    fun pollEndingNotice(auction: AuctionListing, now: Long): Boolean {
        val state = endingNotices.getOrPut(auction.id) {
            EndingNoticeState(auction.endsAt - auction.createdAt)
        }
        if (state.initialDurationMs <= ENDING_NOTICE_MIN_DURATION_MS) return false
        val remaining = auction.endsAt - now
        if (remaining <= 0) return false
        val total = auction.endsAt - auction.createdAt
        val eligible = when {
            remaining * 5 <= total -> 2
            remaining * 2 <= total -> 1
            else -> 0
        }
        if (state.fired >= eligible) return false
        state.fired = eligible
        return true
    }

    /** 轮询该拍卖当前应敲的警告声次（1/2/3；0 = 无需敲）。每个结束时刻每声只返回一次。
     *  三声节奏：剩 10s / 6s / 3s（紧凑间隔，第三声与结算落槌留出 3 秒间隙） */
    fun pollWarnKnock(id: UUID, endsAt: Long, now: Long): Int {
        val remaining = endsAt - now
        val k = when {
            remaining > 10_000L -> 0
            remaining > 6_000L -> 1
            remaining > 3_000L -> 2
            else -> 3
        }
        if (k <= 0) return 0
        if (warnEndsAt[id] != endsAt) {
            warnEndsAt[id] = endsAt
            warnKnockCount[id] = 0
        }
        val cur = warnKnockCount[id] ?: 0
        if (cur >= k) return 0
        warnKnockCount[id] = k
        return k
    }

    /**
     * 结算到期拍卖，返回已结算条目列表（供调用方广播增量事件）。
     * 成交：赢家物品进其待取回（复用挂单取回链路），卖家成交价-手续费进待领余额；
     * 流拍：物品退回卖家待取回。失败出价者的钱在被超价时已即时退还。
     */
    fun settleExpiredAuctions(server: MinecraftServer, currentTime: Long): List<AuctionListing> {
        // 无节流：到期拍卖应立即结算（15 秒节流会让错开到期的拍卖挂「结算中」十几秒，
        // 落槌延迟；全表 filter 本身极轻，惰性触发频率也低，无需节流）
        val due = auctions.values.filter { it.isActive() && it.endsAt <= currentTime }
        val settled = mutableListOf<AuctionListing>()
        due.forEach { auction ->
            val winnerUuid = auction.currentBidderUuid
            val sold = winnerUuid != null && auction.currentPrice > 0
            // 先设终态再入队（挂单状态由 auction.status 决定）；入队失败恢复 ACTIVE 待下次扫描重试
            auction.status = if (sold) AuctionStatus.SOLD else AuctionStatus.UNSOLD
            val ownerUuid = if (sold) winnerUuid else auction.sellerUuid
            val ownerName = if (sold) auction.currentBidderName else auction.sellerName
            val returned = returnToOwner(server, auction, ownerUuid, ownerName)
            if (!returned) {
                // 入队失败（极罕见）：恢复 ACTIVE，下次结算扫描重试；不移除、不转资金（物品与钱都保持原状）
                auction.status = AuctionStatus.ACTIVE
                CobbleMarket.LOGGER.error("Failed to enqueue auction {} return; will retry on next settle scan", auction.id)
                return@forEach
            }
            if (sold) {
                // 手续费走**唯一入口**（按拍卖自己的币种选费率；卡片折扣/逾期翻倍只对主货币生效）
                val fee = auctionFeeOf(server, auction, currentTime)
                // 卖家入账：主货币在线自动发放（背包满/离线留待领余额账本）、RP **直接到账** ——
                // 卖家可能离线，creditSeller 两条路都覆盖（RP 不进待领，方案「RP 收入直接到账」）。
                // 留在账本的金额记到拍卖上，AuctionNetwork 发成交消息时据此选文案
                auction.lastCreditPending = com.shusheng.cobblemarket.currency.CurrencyService.creditSeller(
                    server, auction.sellerUuid, auction.currency, (auction.currentPrice - fee).toLong()
                )
                // RP 审计账本：买卖各一笔。两侧差额 = 卖家承担的手续费（销毁），写进详情里备查。
                // ⚠ 赢家的钱在**出价时**就已扣走，这里记的是成交事件、不是扣款（见 PointsAuditLogger KDoc）
                if (auction.currency == MarketCurrency.POINTS) {
                    val goods = auction.extraData["speciesKey"] ?: auction.species
                    com.shusheng.cobblemarket.currency.PointsAuditLogger.logMarketTrade(
                        server, winnerUuid, auction.currentBidderName,
                        auction.sellerUuid, auction.sellerName,
                        auction.currentPrice.toLong(), (auction.currentPrice - fee).toLong(),
                        "拍卖成交：$goods（手续费 $fee）",
                        "Auction sale: $goods (fee $fee)"
                    )
                }
                // 金融系统成交挂钩子：拍卖成交计入赢家（买入方）交易额；赢家可能离线，IP/OP 判定在 recordTrade 内按在线状态取。
                // ⚠ **RP 拍卖不调** —— recordTrade 喂着紫卡/黑卡门槛与贷款额度公式，
                //   让 RP 来回刷交易量等于白送资格（方案「统计隔离」）
                if (auction.currency == MarketCurrency.PRIMARY) {
                    com.shusheng.cobblemarket.finance.FinanceState.get(server).recordTrade(
                        server, winnerUuid, auction.sellerUuid, auction.currentPrice.toLong(), currentTime
                    )
                }
                try {
                    com.shusheng.cobblemarket.event.TransactionHistory.get(server).addRecord(
                        com.shusheng.cobblemarket.event.TransactionRecord(
                            timestamp = currentTime,
                            type = com.shusheng.cobblemarket.event.TransactionType.PURCHASE,
                            category = if (auction.type == AuctionType.POKEMON)
                                com.shusheng.cobblemarket.event.TransactionCategory.POKEMON
                            else
                                com.shusheng.cobblemarket.event.TransactionCategory.ITEM,
                            sellerUuid = auction.sellerUuid,
                            sellerName = auction.sellerName,
                            buyerUuid = winnerUuid,
                            buyerName = auction.currentBidderName,
                            // 精灵用翻译 key（历史界面客户端翻译显示中文名），物品为 itemId
                            species = auction.extraData["speciesKey"] ?: auction.species,
                            price = auction.currentPrice,
                            fee = fee,
                            currency = auction.currency,
                            detail = if (auction.type == AuctionType.POKEMON)
                                com.shusheng.cobblemarket.util.RecordDetail.pokemon(auction.pokemonNbt, server, auction.extraData, auction.level, auction.shiny)
                            else
                                com.shusheng.cobblemarket.util.RecordDetail.item(auction.itemNbt, auction.count, server.registryManager),
                            // 客户端视角物品（Polymer 伪装物品才有）：历史界面按它渲染正确名字
                            displayNbt = auction.displayNbt
                        )
                    )
                } catch (e: Exception) {
                    CobbleMarket.LOGGER.warn("Failed to record auction sale for {}: {}", auction.id, e.message)
                }
            }
            auction.returnedAt = currentTime
            settled.add(auction)
            // 结算完成即清除：资产已转移（货进待取回/钱进待领余额），交易已入历史，
            // 拍卖记录无任何功能引用，立即移除避免存档膨胀
            auctions.remove(auction.id)
            warnEndsAt.remove(auction.id)
            warnKnockCount.remove(auction.id)
            endingNotices.remove(auction.id)
        }
        if (settled.isNotEmpty()) markDirty()
        return settled
    }

    /** OP 强制下架：强制流拍——物品退卖家待领取，当前出价者全额退款进待收款。返回是否成功。 */
    fun forceCancel(server: MinecraftServer, auction: AuctionListing): Boolean {
        if (!auction.isActive()) return false
        val bidder = auction.currentBidderUuid
        val bidAmount = auction.currentPrice
        auction.status = AuctionStatus.UNSOLD
        val returned = returnToOwner(server, auction, auction.sellerUuid, auction.sellerName)
        if (!returned) {
            auction.status = AuctionStatus.ACTIVE
            return false
        }
        if (bidder != null && bidAmount > 0) {
            // 退还出价：与扣款**同币种**（取自拍卖对象）—— 主货币在线自动发放（背包满/离线留待领余额）、
            // RP 直接到账。留在账本的金额记到拍卖上，AuctionNetwork 发通知时据此选文案
            auction.lastCreditPending = com.shusheng.cobblemarket.currency.CurrencyService.creditSeller(
                server, bidder, auction.currency, bidAmount.toLong()
            )
        }
        auction.returnedAt = System.currentTimeMillis()
        auctions.remove(auction.id)
        warnEndsAt.remove(auction.id)
        warnKnockCount.remove(auction.id)
        endingNotices.remove(auction.id)
        markDirty()
        return true
    }

    /** 结算产物包装成挂单进接收者的待取回列表（完全复用现有取回/保留期清理链路）。返回是否成功入队。 */
    private fun returnToOwner(server: MinecraftServer, auction: AuctionListing, ownerUuid: UUID, ownerName: String): Boolean {
        return try {
            when (auction.type) {
                AuctionType.POKEMON -> {
                    val listing = MarketListing(
                        id = auction.id,
                        sellerUuid = ownerUuid,
                        sellerName = ownerName,
                        pokemonNbt = auction.pokemonNbt ?: NbtCompound(),
                        species = auction.species,
                        level = auction.level,
                        shiny = auction.shiny,
                        price = auction.currentPrice,
                        createdAt = auction.createdAt,
                        expiresAt = auction.endsAt,
                        status = if (auction.status == AuctionStatus.SOLD) ListingStatus.SOLD else ListingStatus.EXPIRED,
                        extraData = auction.extraData
                    )
                    MarketState.get(server).addPendingReturn(ownerUuid, listing)
                }
                AuctionType.ITEM -> {
                    val listing = ItemListing(
                        id = auction.id,
                        sellerUuid = ownerUuid,
                        sellerName = ownerName,
                        itemId = auction.species,
                        itemNbt = auction.itemNbt ?: NbtCompound(),
                        count = auction.count,
                        price = auction.currentPrice,
                        createdAt = auction.createdAt,
                        expiresAt = auction.endsAt,
                        status = if (auction.status == AuctionStatus.SOLD) ListingStatus.SOLD else ListingStatus.EXPIRED
                    )
                    ItemMarketState.get(server).addPendingReturn(ownerUuid, listing)
                }
            }
            true
        } catch (e: Exception) {
            // 结算产物入队失败（单条损坏不阻塞其他结算）——记录告警，条目保持终态；成交分支据此退款给买家
            CobbleMarket.LOGGER.error("Failed to enqueue auction {} return for {}: {}", auction.id, ownerUuid, e.message)
            false
        }
    }

    override fun writeNbt(nbt: NbtCompound, registryLookup: RegistryWrapper.WrapperLookup): NbtCompound {
        val list = NbtList()
        auctions.values.forEach { auction -> list.add(auction.toNbt()) }
        nbt.put("auctions", list)
        return nbt
    }

    companion object {
        /** 快结束全服播报的短档位下限：初始总时长 ≤ 5 分钟的拍卖整场不播（开这种拍卖是喊当前在线的人，上架播报已足够） */
        private const val ENDING_NOTICE_MIN_DURATION_MS = 5 * 60 * 1000L

        private val TYPE = PersistentState.Type(
            { AuctionState() },
            { nbt, _ ->
                AuctionState().apply {
                    nbt.getList("auctions", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val auction = AuctionListing.fromNbt(element as NbtCompound)
                            // 只加载 ACTIVE：已结束拍卖的资产在结算时已转移完毕（旧存档瘦身）
                            if (auction.isActive()) auctions[auction.id] = auction
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted auction: {}", e.message)
                        }
                    }
                }
            },
            null
        )

        fun get(server: MinecraftServer): AuctionState =
            server.overworld.persistentStateManager.getOrCreate(TYPE, "${CobbleMarket.MOD_ID}_auctions")
    }
}

/**
 * **拍卖成交手续费（唯一计算入口）**：按拍卖**自己的币种**选费率，再叠逾期翻倍 / 卡片折扣。
 *
 * ⚠ 结算实扣、结算通知消息、CSV 账本三处都走它 —— 各算各的迟早对不上，
 * 而「消息里写的手续费」与「实际扣的」不一致是最伤信任的一类 bug。
 *
 * ⚠ **卡片折扣与逾期翻倍只对主货币生效**（方案：RP 的手续费与折扣只跟主货币有关，
 * RP 不参与金融）。RP 用独立的 `pointsAuctionFeePercent`（默认 0 = 免）。
 */
fun auctionFeeOf(server: MinecraftServer, auction: AuctionListing, now: Long): Int {
    val isPoints = auction.currency == MarketCurrency.POINTS
    val feePercent = if (isPoints)
        com.shusheng.cobblemarket.config.CobbleMarketConfig.pointsAuctionFeePercent
    else
        com.shusheng.cobblemarket.config.CobbleMarketConfig.auctionFeePercent
    if (feePercent <= 0) return 0
    // toLong 先提升：Int×Int 在 价格×费率 超过 21.5 亿时环绕溢出（fee 会算成负/0，逃税或凭空生钱）
    val base = Math.ceil(auction.currentPrice.toLong() * feePercent / 100.0).toLong()
        .coerceAtMost(Int.MAX_VALUE.toLong())
    if (isPoints) return base.toInt()
    return com.shusheng.cobblemarket.finance.FinanceService.applyHolderDiscount(
        com.shusheng.cobblemarket.finance.FinanceState.get(server),
        auction.sellerUuid,
        com.shusheng.cobblemarket.finance.FinanceService.applyFeeMultiplier(
            com.shusheng.cobblemarket.finance.FinanceState.get(server), auction.sellerUuid, now, base
        )
    ).toInt()
}
