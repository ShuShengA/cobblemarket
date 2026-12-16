package com.shusheng.cobblemarket.currency

import com.cobblemon.mod.common.Cobblemon
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies
import com.cobblemon.mod.common.pokemon.Pokemon
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.event.SHOP_SELLER_UUID
import com.shusheng.cobblemarket.event.TransactionCategory
import com.shusheng.cobblemarket.event.TransactionHistory
import com.shusheng.cobblemarket.event.TransactionRecord
import com.shusheng.cobblemarket.event.TransactionType
import com.shusheng.cobblemarket.market.MarketListing
import com.shusheng.cobblemarket.market.MarketState
import com.shusheng.cobblemarket.network.ShareNetwork
import com.shusheng.cobblemarket.util.PersistHelper
import com.shusheng.cobblemarket.util.PlayerNameText
import com.shusheng.cobblemarket.util.RecordDetail
import com.shusheng.cobblemarket.util.RemainingTime
import com.shusheng.cobblemarket.util.SpeciesText
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NbtCompound
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import kotlin.random.Random

/**
 * **抽奖店的抽取引擎**（2026-11-28，P3；计划见 `docs/custom_shop_gacha_plan.md`）。
 *
 * 一次 [roll] = 单抽（1 个奖品）或十连（10 个独立抽取，**不是一个结果乘十**）。
 *
 * 抽取顺序（**每一步都不能颠倒**）：
 * 1. 店 / 开关 / RP 总开关 / 编辑中 / 距离（照 [PointMarketService.buy] 的全部前置校验）
 * 2. 整店冷却 → 有效档位（weight > 0；⚠ 档位冷却已移除，2026-11-29）
 * 3. 先**算出全部奖品并造出来**（造不出来 = 整笔拒绝，分文不扣）
 * 4. 空间预检（精灵按队伍+PC 空位数、物品照购买店口径）—— 放不下就拒绝，不丢东西
 * 5. 扣钱（卡片折扣作用于**总价**）→ 交付 → 失败回滚
 * 6. 冷却**只在交付成功后记**：只有整店冷却（档位冷却已移除）
 * 7. 账本：每个奖品一条 GACHA 记录（price = 单抽折后价）；RP 计价再写 RP 审计
 *
 * 档位内规则：
 * - 候选 = 显式物种（可选形态 / 权重 / 单独闪率）＋ 标签实时展开的物种（默认形态、等概率、档位闪率）
 * - 禁止名单（商店级）在候选阶段过滤：物种相同且（无形态限制 或 抽中形态命中）
 * - 闪光：掷一次骰，结果写进最终 aspects（`shiny`），回执按实际结果报
 * - [GachaTierKind.BOTH]：两类都有内容时先 50/50 选类、类内按权重
 */
object GachaService {

    /** 与 `PointMarketService` 的 `MAX_SHOP_DISTANCE` 同值（那边是 private；改这里时同步改那边） */
    private const val MAX_SHOP_DISTANCE = 8.0

    /** 主背包格数（同 `PointMarketService.MAIN_INVENTORY_SIZE`） */
    private const val MAIN_INVENTORY_SIZE = 36

    /** 单抽滚动带：格子数 / 结果格位置（客户端动画据此停格） */
    const val SPIN_LENGTH = 48
    const val SPIN_STOP_INDEX = 42

    /** 商店界面空闲时循环展示的奖池采样带长度（够铺满宽屏再留循环余量） */
    const val DISPLAY_BAND_LENGTH = 32

    /**
     * 待播报的闪光消息（玩家 UUID → 已构建好的消息行）。
     * 结算时**只暂存**、客户端揭晓结果时再广播 —— 理由见 [queueShinyAnnouncement]。
     */
    private val pendingShinyAnnouncements = HashMap<java.util.UUID, List<Text>>()

    /** 单次 roll 的奖品（交付后生成；回执也用这份数据） */
    data class GachaReward(
        /** [ShopEntry.KIND_POKEMON] / [ShopEntry.KIND_ITEM] */
        val kind: String,
        val tierName: String,
        /** 精灵：物种 id（形如 `cobblemon:pikachu`） */
        val species: String = "",
        /** 精灵：最终形态（闪光时已含 `shiny`） */
        val aspects: List<String> = emptyList(),
        val shiny: Boolean = false,
        /** 物品：交付那件物品栈的 SNBT（客户端据此重建图标） */
        val itemNbt: String = "",
        /**
         * 档位颜色（0xRRGGBB；0 = 不覆盖）—— 只随 SNBT 下发，客户端据此给奖池格子的
         * 九宫格内部区填色（2026-11-30 用户要求）。展示带 / 滚动带 / 十连结果窗共用。
         */
        val tierColor: Int = 0,
    )

    sealed interface RollResult {
        data class Success(
            val rewards: List<GachaReward>,
            /** 实付（折后总价） */
            val total: Long,
            /** 原价总价（折扣前） */
            val originalTotal: Long,
            val currency: MarketCurrency,
            /** 队伍 + PC 都满、转入**待领取**的精灵数（回执提示用；0 = 全部直接到手） */
            val pendingReturns: Int = 0,
            /** 生效的卡片购买折扣率（0 = 没折扣；2026-11-30 追加 —— 成功消息据此显示原价 → 折后） */
            val discountRate: Double = 0.0,
        ) : RollResult

        data class Failure(val message: Text) : RollResult
    }

    /** 抽取过程中间结果：档位 + 抽中的内容 + 造出来的实物 */
    private class RolledPick(
        val tier: GachaTier,
        val species: String = "",
        val aspects: List<String> = emptyList(),
        val shiny: Boolean = false,
        /** 抽中头目（档位 [GachaTier.alphaChance] 掷定；与闪光是两次独立骰） */
        val alpha: Boolean = false,
        val itemSpec: ShopItemSpec? = null,
        var pokemon: Pokemon? = null,
        var stack: ItemStack? = null,
    )

    /** 物种候选（显式与标签展开统一到这一层，权重 / 闪率已定） */
    private class SpeciesCandidate(
        val species: String,
        val aspects: List<String>,
        val weight: Int,
        val shinyChance: Float,
    )

    /**
     * 玩家单抽 / 十连。所有校验与扣款都在这里，调用方（网络层）只负责回执。
     *
     * @param tenPull true = 十连（价格 = 单价 × 10，折扣作用于总价）
     */
    fun roll(
        server: MinecraftServer,
        player: ServerPlayerEntity,
        shopId: String,
        tenPull: Boolean,
    ): RollResult {
        val shop = CustomShopState.get(server).find(shopId)
        if (shop == null || shop.mode != CustomShopMode.GACHA) {
            return RollResult.Failure(
                Text.translatable("cobblemarket.points.store.err.shop_not_found")
            )
        }
        if (!shop.enabled) {
            return RollResult.Failure(Text.translatable("cobblemarket.points.store.err.shop_disabled"))
        }
        if (shop.currency == MarketCurrency.POINTS && !CobbleMarketConfig.pointsEnabled) {
            return RollResult.Failure(
                Text.translatable("cobblemarket.network.points_disabled", CurrencyService.pointsIcon())
            )
        }
        if (ShopEditLock.isLocked(shopId)) {
            return RollResult.Failure(
                Text.translatable("cobblemarket.points.store.err.shop_being_edited")
            )
        }
        if (!isNearBoundNpc(player, shop)) {
            return RollResult.Failure(Text.translatable("cobblemarket.points.store.err.too_far"))
        }

        // 本店不提供十连（2026-11-29 用户要求「有些服务器不想提供十连抽」）：
        // **服务端最终判据** —— 客户端不画十连按钮只是 UI，改包也进不来
        if (tenPull && !shop.allowTenPull) {
            return RollResult.Failure(Text.translatable("cobblemarket.gacha.err.ten_pull_disabled"))
        }

        val now = System.currentTimeMillis()
        val cooldownState = CustomShopCooldownState.get(server)
        val shopCooldownMs = shop.cooldownHours.coerceAtLeast(0) * 3_600_000L
        if (shopCooldownMs > 0) {
            val remaining = cooldownState.shopRemaining(shop.id, player.uuid, shopCooldownMs, now)
            if (remaining > 0L) return RollResult.Failure(onCooldownText(remaining))
        }

        // 有效档位 = 权重 > 0（⚠ 档位冷却已移除，2026-11-29 用户拍板：
        //   与整店冷却定位重叠、玩家界面又看不到，留着只会让人以为概率被暗改）
        val eligibleTiers = shop.gachaTiers.filter { it.weight > 0 }
        if (eligibleTiers.isEmpty()) {
            return RollResult.Failure(Text.translatable("cobblemarket.gacha.err.no_tiers"))
        }

        val count = if (tenPull) 10 else 1
        // 防溢出：gachaPrice 上限 1e9，×10 远小于 Long.MAX_VALUE
        val originalTotal = shop.gachaPrice * count
        val discount = PointMarketService.cardShopDiscount(server, shop, player.uuid)
        val total = PointMarketService.discountedShopPrice(originalTotal, discount.rate)
        if (CurrencyService.balance(player, shop.currency) < java.math.BigInteger.valueOf(total)) {
            return RollResult.Failure(
                Text.translatable(
                    "cobblemarket.points.store.err.not_enough_points",
                    CurrencyService.unitText(shop.currency)
                )
            )
        }

        // ── 先抽 + 造货：在此之前什么都没碰；任何一步失败 = 整笔拒绝，分文不扣 ──
        val picks = ArrayList<RolledPick>(count)
        repeat(count) {
            val tier = weightedPick(eligibleTiers) { it.weight }
                ?: return RollResult.Failure(Text.translatable("cobblemarket.gacha.err.no_tiers"))
            val pick = rollFromTier(tier, shop.gachaBans, shop.gachaItemBans)
                ?: return RollResult.Failure(
                    Text.translatable("cobblemarket.gacha.err.empty_tier", Text.literal(tier.name))
                )
            if (pick.itemSpec != null) {
                // 数量按档位的**物品模板**随机（未配置 = 1；被物品自身最大堆叠夹住）
                val stack = PointMarketFactory.createItems(
                    pick.itemSpec, itemCountFor(tier, pick.itemSpec), server.registryManager
                )
                    ?.firstOrNull()
                    ?: return RollResult.Failure(
                        // 抽奖专用措辞：共用「商品数据异常，暂时无法购买」会串味（2026-11-30 排查）
                        Text.translatable("cobblemarket.gacha.err.generate_failed")
                    )
                pick.stack = stack
            } else {
                pick.pokemon = buildPokemon(tier, pick, player)
                    ?: return RollResult.Failure(
                        Text.translatable("cobblemarket.gacha.err.generate_failed")
                    )
            }
            picks += pick
        }

        // ── 扣钱 → 奖品**写入待领取**（2026-11-29 用户拍板：展示结束后才真正发放）──
        // 物品不再做空间预检：奖品先持久化进待领取（和「市场下架退回」同一套），发放时放不下就留在待领取。
        // ⚠ 免费抽奖（单价 0）**跳过扣款**：[CurrencyService.remove] 在 amount <= 0 时直接返回 false，
        //   照常调用会把免费店误判成「余额不足」（2026-11-29 用户实测报的）
        val charged = total > 0L
        if (charged && !CurrencyService.remove(player, shop.currency, total)) {
            return RollResult.Failure(
                Text.translatable(
                    "cobblemarket.points.store.err.not_enough_points",
                    CurrencyService.unitText(shop.currency)
                )
            )
        }
        // 上次抽奖还没确认发放（玩家提前关界面 / 重抽）→ 先把旧的领掉，防堆积
        if (pendingGachaDeliveries.containsKey(player.uuid)) confirmDelivery(player)
        stashRewardsToPending(player, server, picks)

        // ── 冷却：奖品写入待领取成功即记（成交已定，发放只是展示流程；只剩整店冷却）──
        if (shopCooldownMs > 0) cooldownState.recordShopPurchase(shop.id, player.uuid, now)

        // ── 账本：每个奖品一条（price = 单抽折后价，十连合计 = 总价 ±1）──
        val perUnitPrice = PointMarketService.discountedShopPrice(shop.gachaPrice, discount.rate)
        val history = TransactionHistory.get(server)
        for (pick in picks) {
            val pokemon = pick.pokemon
            history.addRecord(
                TransactionRecord(
                    timestamp = now,
                    type = TransactionType.GACHA,
                    category = if (pokemon != null) TransactionCategory.POKEMON
                    else TransactionCategory.ITEM,
                    sellerUuid = SHOP_SELLER_UUID,
                    sellerName = shop.name,
                    buyerUuid = player.uuid,
                    buyerName = player.name.string,
                    // ⚠ **与交易历史模板同口径**（对照 PointMarketService.speciesForHistory）：
                    //   精灵存**翻译 key** —— 存物种 id 会让界面显示 `cobblemon:rayquaza` 原文、
                    //   也没有属性色（2026-11-29 用户实测报「抽奖记录没按模板来」）；
                    //   物品存 itemId（`rollItem` 已把 species 填成 itemId，这里再兜一层）
                    species = if (pokemon != null) {
                        SpeciesText.translationKeyOf(pick.species)
                    } else {
                        pick.itemSpec?.itemId ?: pick.species
                    },
                    price = perUnitPrice.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    fee = 0,
                    detail = rewardDetail(server, pick),
                    currency = shop.currency,
                    // 精灵名上色用的主属性 key（物品记录空串）—— 与 PointMarketService.primaryTypeForHistory
                    // 同一个字符串口径（`cobblemon.type.fire`）
                    primaryType = pokemon?.let { "cobblemon.type.${it.primaryType.name.lowercase()}" } ?: "",
                    fromShop = true,
                    shopName = shop.name,
                    shopId = shop.id
                )
            )
        }
        // RP 账本只记 RP 变动（主货币抽奖只进交易历史，别混进 RP 的 CSV）
        if (shop.currency == MarketCurrency.POINTS) {
            PointsAuditLogger.log(
                PointsLogType.STORE_BUY,
                player.uuid,
                player.name.string,
                total,
                PointsState.get(server).getBalance(player.uuid),
                player.name.string,
                "抽奖（${shop.name}）×$count",
                "Gacha draw (${shop.name}) x$count"
            )
        }
        PersistHelper.requestSave(server)
        // 抽到闪光精灵 ⇒ **暂存**全服播报（与购买 / 领取同一套口径；十连多只就一行一只）。
        // ⚠ 不能在这里直接广播：聊天框会提前剧透滚动/庆祝动画的结果（2026-11-29 用户实报）
        queueShinyAnnouncement(player, shop, picks)
        CobbleMarket.LOGGER.info(
            "Gacha[{}]: {} rolled {} time(s) for {} {}",
            shop.id, player.name.string, count, total, shop.currency.name
        )

        val rewards = picks.map { pick ->
            if (pick.pokemon != null) {
                GachaReward(
                    kind = ShopEntry.KIND_POKEMON,
                    tierName = pick.tier.name,
                    species = pick.species,
                    aspects = pick.aspects + if (pick.shiny) listOf("shiny") else emptyList(),
                    shiny = pick.shiny,
                    tierColor = pick.tier.color and 0xFFFFFF
                )
            } else {
                GachaReward(
                    kind = ShopEntry.KIND_ITEM,
                    tierName = pick.tier.name,
                    itemNbt = encodeRewardStack(server, pick.stack),
                    tierColor = pick.tier.color and 0xFFFFFF
                )
            }
        }
        // pendingReturns 恒 0：奖品此时全在待领取（尚未发放），「有几件进待领取」的旧提示不再适用；
        // 真正的「放不下留在待领取」在 confirmDelivery 时提示
        return RollResult.Success(rewards, total, originalTotal, shop.currency, 0, discount.rate)
    }

    // ── 抽取 ──

    private fun rollFromTier(
        tier: GachaTier, bans: List<GachaBan>, itemBans: List<String>
    ): RolledPick? =
        when (tier.kind) {
            GachaTierKind.POKEMON -> rollPokemon(tier, bans)
            GachaTierKind.ITEM -> rollItem(tier, itemBans)
            GachaTierKind.BOTH -> {
                val hasPokemon = tier.speciesPicks.isNotEmpty() || tier.labels.isNotEmpty()
                val hasItem = tier.items.any { it.weight > 0 && it.item.itemId !in itemBans }
                when {
                    hasPokemon && hasItem ->
                        if (Random.nextInt(2) == 0) rollPokemon(tier, bans) else rollItem(tier, itemBans)
                    hasPokemon -> rollPokemon(tier, bans)
                    else -> rollItem(tier, itemBans)
                }
            }
        }

    private fun rollPokemon(tier: GachaTier, bans: List<GachaBan>): RolledPick? {
        // 禁止名单在候选阶段过滤（标签展开的物种也在内）
        val candidates = speciesCandidates(tier)
            .filter { !isBanned(it.species, it.aspects, bans) }
        val picked = weightedPick(candidates) { maxOf(0, it.weight) } ?: return null
        val shiny = picked.shinyChance > 0f && Random.nextFloat() < picked.shinyChance
        // 头目是**档位级**骰（不随物种覆盖），与闪光独立
        val alpha = tier.alphaChance > 0f && Random.nextFloat() < tier.alphaChance
        return RolledPick(
            tier = tier,
            species = picked.species,
            aspects = picked.aspects,
            shiny = shiny,
            alpha = alpha
        )
    }

    /**
     * 把奖品物品栈编码成回执 SNBT。
     *
     * ⚠ 完整编码可能失败（物品带**无法序列化的组件**时 `ItemStack.encode` 返回 null）——
     *   以前直接 `orEmpty()` ⇒ 回执里没有 item 字段 ⇒ 客户端重建不出栈 ⇒
     *   奖池带那一格是空的、单抽庆祝动画也播不了（退回 1 格结果窗），而物品实际已交付成功。
     *   （2026-11-29 用户实测：手持加的特殊物品抽出来后「空格子 + 莫名弹窗」）
     * 兜底 = **id + count 的最小 NBT**（组件信息会丢，但图标/动画正常；实际交付的物品不受影响，
     *   已经完整进背包了）。兜底时出声，方便定位是哪件物品序列化失败。
     */
    private fun encodeRewardStack(server: MinecraftServer, stack: ItemStack?): String {
        if (stack == null || stack.isEmpty) return ""
        val full = runCatching { stack.encode(server.registryManager)?.toString() }.getOrNull()
        if (!full.isNullOrEmpty()) return full
        val itemId = runCatching {
            net.minecraft.registry.Registries.ITEM.getId(stack.item).toString()
        }.getOrNull().orEmpty()
        CobbleMarket.LOGGER.warn(
            "Gacha: item stack encode failed, falling back to id+count (item={}, count={})",
            itemId, stack.count
        )
        return runCatching {
            NbtCompound().apply {
                putString("id", itemId)
                putInt("count", stack.count.coerceIn(1, 64))
            }.toString()
        }.getOrDefault("")
    }

    /**
     * 抽中物品时生成的数量：按档位的**物品模板**随机（未配置 / 1~1 = 1）。
     * ⚠ 必须夹在物品自身的最大堆叠之内 —— [RolledPick.stack] 只存一堆，
     *   超堆会被 createItems 拆成多堆，回执与实际交付就对不上。
     */
    private fun itemCountFor(tier: GachaTier, spec: ShopItemSpec): Int {
        val maxStack = runCatching {
            net.minecraft.util.Identifier.tryParse(spec.itemId)
                ?.let { net.minecraft.registry.Registries.ITEM.get(it).maxCount }
                ?.coerceAtLeast(1)
        }.getOrNull() ?: 64
        val tpl = tier.itemTemplate ?: return 1
        val lo = tpl.minCount.coerceIn(1, maxStack)
        val hi = tpl.maxCount.coerceIn(lo, maxStack)
        return if (hi > lo) Random.nextInt(lo, hi + 1) else lo
    }

    private fun rollItem(tier: GachaTier, itemBans: List<String>): RolledPick? {
        // 物品禁止名单：命中直接不参与（档位内容不用改）
        val candidates = tier.items.filter { it.item.itemId !in itemBans }
        val pick = weightedPick(candidates) { maxOf(0, it.weight) } ?: return null
        // species 对物品 = itemId（交易历史模板口径：物品记录存 itemId；
        // ⚠ 原来不填 ⇒ 账本里物品名是空串，2026-11-29 用户实测报「抽奖记录没按模板来」）
        return RolledPick(tier = tier, species = pick.item.itemId, itemSpec = pick.item)
    }

    /**
     * 档位的物种候选：显式物种 + 标签实时展开的物种（默认形态、等概率）。
     *
     * ⚠ 标签展开是全表遍历（物种 ~1000）：每次抽取都会跑，十连 = 10 次。
     *   保持只读、不缓存 —— 官方数据包重载后标签会变，缓存会吃到旧值。
     */
    private fun speciesCandidates(tier: GachaTier): List<SpeciesCandidate> {
        val result = ArrayList<SpeciesCandidate>()
        tier.speciesPicks.forEach { p ->
            result += SpeciesCandidate(
                species = p.species,
                aspects = p.aspects,
                weight = p.weight ?: 1,
                shinyChance = p.shinyChance ?: tier.shinyChance
            )
        }
        if (tier.labels.isNotEmpty()) {
            PokemonSpecies.species.forEach { species ->
                if (species.labels.none { it in tier.labels }) return@forEach
                val id = species.resourceIdentifier.toString()
                // 显式配过默认形态的同一物种不重复计入（显式那条优先，自带权重 / 闪率）
                if (result.any { it.species == id && it.aspects.isEmpty() }) return@forEach
                result += SpeciesCandidate(
                    species = id,
                    aspects = emptyList(),
                    weight = 1,
                    shinyChance = tier.shinyChance
                )
            }
        }
        return result
    }

    private fun isBanned(species: String, aspects: List<String>, bans: List<GachaBan>): Boolean =
        bans.any { ban ->
            ban.species == species &&
                (ban.aspects.isEmpty() || aspects.any { it in ban.aspects })
        }

    /** 按权重抽一个；权重 0 的不参与，null 已在上游折算为 1；全 0 / 空表返回 null */
    private fun <T> weightedPick(items: List<T>, weightOf: (T) -> Int): T? {
        val valid = items.filter { weightOf(it) > 0 }
        if (valid.isEmpty()) return null
        var roll = Random.nextLong(valid.sumOf { weightOf(it).toLong() })
        for (item in valid) {
            roll -= weightOf(item)
            if (roll < 0) return item
        }
        return valid.last()
    }

    /** 造精灵：模板（等级 / IV / 性格 / 球 …）照用，物种 / 形态 / 闪光按抽中的覆盖 */
    private fun buildPokemon(tier: GachaTier, pick: RolledPick, player: ServerPlayerEntity): Pokemon? {
        val base = tier.template ?: ShopPokemonSpec(species = pick.species)
        val aspects = pick.aspects.toMutableList().apply { if (pick.shiny) add("shiny") }
        val spec = base.copy(
            species = pick.species,
            aspects = aspects,
            // 闪光已经在抽取时掷定（回执要报实际结果），不让工厂再掷一次
            shinyChance = 0f,
            // 头目同上：抽取时掷定，命中就写成头目（模板里的旧布尔值保留为「恒为头目」的口子）
            alpha = pick.alpha || base.alpha
        )
        return runCatching { PointMarketFactory.createPokemon(spec, player) }
            .onFailure {
                CobbleMarket.LOGGER.warn("Gacha: createPokemon failed for {}: {}", pick.species, it)
            }
            .getOrNull()
    }

    // ── 空间 / 交付 ──

    /**
     * 交付抽中的精灵：**队伍 → PC → 待领取**（2026-11-28 用户拍板）。
     *
     * - `Party.add` 在队伍满时**自动转入 PC**（Cobblemon 原生，同待领取领取路径）；
     * - 两边都满 ⇒ 构造一条虚拟挂单进 `MarketState.pendingReturns` ——
     *   与下架 / 对战中的退回**同一条待领取路线**（领取界面、预览、清理全部照旧）；
     * - 序列化失败（极端）宁可打 error 日志也不静默吞精灵。
     *
     * @return 转入待领取的精灵数
     */
    // ── 待领取暂存与发放（2026-11-29 用户拍板「先写待领取，展示结束再发放」）──

    /**
     * 本次抽奖写入待领取的条目（玩家 UUID → 引用；动画结束确认后由 [confirmDelivery] 自动领取）。
     * ⚠ 只存内存：服务端重启后丢失 ⇒ 条目仍在**持久化**的待领取里，玩家手动领取，不会丢
     *   （这正是「先写待领取再发放」方案的意义 —— 没有任何「悬空未发放」的风险）。
     */
    private data class GachaPendingRef(val isItem: Boolean, val id: java.util.UUID)
    private val pendingGachaDeliveries = HashMap<java.util.UUID, List<GachaPendingRef>>()

    /**
     * 把本次奖品**全部写入待领取**：
     * 精灵 → [MarketState.addPendingReturn]（与下架退回同一套；队伍 / PC 的划分留给领取时自动处理）；
     * 物品 → `ItemMarketState.addPendingReturn`。
     * 客户端展示结束（庆祝动画播完 / 十连结果窗打开）发确认包 → [confirmDelivery] 自动领取；
     * 提前关界面 / 下线 ⇒ 留在待领取，玩家手动领。
     */
    private fun stashRewardsToPending(
        player: ServerPlayerEntity,
        server: MinecraftServer,
        picks: List<RolledPick>,
    ) {
        val refs = ArrayList<GachaPendingRef>(picks.size)
        val pokeState = MarketState.get(server)
        val itemState = com.shusheng.cobblemarket.market.ItemMarketState.get(server)
        for (pick in picks) {
            val pokemon = pick.pokemon
            if (pokemon != null) {
                val listing = buildPendingListing(player, pokemon, server)
                if (listing == null) {
                    CobbleMarket.LOGGER.error(
                        "Gacha: cannot stash pokemon {} for {} into pending returns",
                        pick.species, player.name.string
                    )
                    continue
                }
                pokeState.addPendingReturn(player.uuid, listing)
                refs += GachaPendingRef(false, listing.id)
                continue
            }
            val stack = pick.stack ?: continue
            // 待领取 = 交付通道：存**真实物品**（Polymer 伪装物品如 Mega 石在这里是空壳，必须先解包，
            // 否则确认发放后玩家拿到的是没有功能的底材）；展示仍用 pick.stack 的客户端视角那份（displayNbt）。
            val realStack = PointMarketFactory.unwrapClientFakeStack(stack, server.registryManager)
            val listing = buildPendingItemListing(player, realStack, server, displayStack = stack)
            if (listing == null) {
                // 连待领取条目都造不出来（栈无法编码）——**当场交付**兜底，绝不吞
                CobbleMarket.LOGGER.warn(
                    "Gacha: cannot encode item {} for {}, delivering directly",
                    pick.itemSpec?.itemId, player.name.string
                )
                if (!deliverItems(player, listOf(realStack.copy()))) {
                    runCatching { player.dropItem(realStack.copy(), false) }
                }
                continue
            }
            itemState.addPendingReturn(player.uuid, listing)
            refs += GachaPendingRef(true, listing.id)
        }
        pendingGachaDeliveries[player.uuid] = refs
        PersistHelper.requestSave(server)
    }

    /**
     * 抽奖奖品 → 一条**待领取物品条目**（终态 CANCELLED、价格 0、卖家 = 玩家本人）。
     *
     * [stack] 是**真实物品**（交付用）；[displayStack] 是客户端的视角栈（展示用）。
     * 两者 id 不同时（Polymer 伪装物品）额外存一份 `displayNbt` —— 与市场 / 拍卖同一口径：
     * 交易用真实物品，界面渲染用客户端视角。
     */
    private fun buildPendingItemListing(
        player: ServerPlayerEntity,
        stack: ItemStack,
        server: MinecraftServer,
        displayStack: ItemStack? = null,
    ): com.shusheng.cobblemarket.market.ItemListing? {
        if (stack.isEmpty) return null
        val nbt = runCatching { stack.encode(server.registryManager) as? NbtCompound }.getOrNull()
            ?: return null
        val itemId = runCatching {
            net.minecraft.registry.Registries.ITEM.getId(stack.item).toString()
        }.getOrNull() ?: return null
        val displayNbt = displayStack
            ?.takeIf { !it.isEmpty }
            ?.takeIf {
                runCatching {
                    net.minecraft.registry.Registries.ITEM.getId(it.item).toString()
                }.getOrNull() != itemId
            }
            ?.let { runCatching { it.encode(server.registryManager) as? NbtCompound }.getOrNull() }
        val now = System.currentTimeMillis()
        return com.shusheng.cobblemarket.market.ItemListing(
            id = java.util.UUID.randomUUID(),
            sellerUuid = player.uuid,
            sellerName = player.name.string,
            itemId = itemId,
            itemNbt = nbt,
            count = stack.count.coerceAtLeast(1),
            price = 0,
            createdAt = now,
            expiresAt = 0L,
            status = com.shusheng.cobblemarket.market.ListingStatus.CANCELLED,
            displayNbt = displayNbt
        )
    }

    /**
     * **确认发放**：客户端「展示结束」时发 `ConfirmGachaDeliveryPayload` 触发
     * （玩家重抽时 [roll] 也会先调一次领掉旧的，防堆积）。
     * 从待领取按 id 取出本次条目 → 精灵进队伍 / PC、物品进背包；
     * **放不下的留在待领取**（红点 + 聊天提示），永不丢。
     */
    fun confirmDelivery(player: ServerPlayerEntity) {
        val refs = pendingGachaDeliveries.remove(player.uuid) ?: return
        if (refs.isEmpty()) return
        val server = player.server
        val pokeState = MarketState.get(server)
        val itemState = com.shusheng.cobblemarket.market.ItemMarketState.get(server)
        val pokeIds = refs.filterNot { it.isItem }.mapTo(HashSet()) { it.id }
        val itemIds = refs.filter { it.isItem }.mapTo(HashSet()) { it.id }
        val pokeReturned = if (pokeIds.isNotEmpty()) pokeState.claimReturnsByIds(player, pokeIds) else 0
        val itemClaim = if (itemIds.isNotEmpty()) itemState.claimReturnsByIds(player, itemIds)
        else com.shusheng.cobblemarket.market.ItemMarketState.ClaimResult(0, false)
        val itemReturned = itemClaim.returned
        // ⚠ 只在状态真的改动过时才落盘：奖品一件都放不下（留在待领取）时什么都没改 ——
        //   无条件 requestSave 会让 save() 空跑（不写文件、mtime 不变）→ 校验 4 次后误报
        //   「市场数据保存失败」（2026-12-16 服主日志实测）
        if (pokeReturned > 0 || itemClaim.changed) PersistHelper.requestSave(server)
        // 红点刷新（可能有没领掉的留在待领取）—— 静默，别触发「离线收益」提示音
        com.shusheng.cobblemarket.network.sendPendingReturns(player, server, silent = true)
        // ⚠ 提示只报**本次确认里没发出去的**（2026-11-30 用户报：每次抽奖都提示「有 8 件放不下」——
        //   那是以前抽的、一直没手动领的**历史待领取**；原实现统计玩家待领取总数，把旧账一起报了。
        //   历史条目由红点 / 待领取列表展示，不该每次抽奖再提示一遍）
        val remaining = (pokeIds.size - pokeReturned) + (itemIds.size - itemReturned)
        if (remaining > 0) {
            player.sendMessage(
                Text.translatable("cobblemarket.gacha.kept_pending", remaining)
                    .formatted(Formatting.GREEN),
                false
            )
        }
    }

    /**
     * 为「放不下」的抽奖精灵构造一条**待领取挂单**（终态 CANCELLED、价格 0、卖家 = 玩家本人）。
     *
     * - 待领取列表的预览是从 `pokemonNbt` 现场重建的，`extraData` 只影响少量展示字段，
     *   这里补 speciesKey / primaryType（名字上色）就够；
     * - `expiresAt = 0`：这是发放物不是挂单，待领取的超期清理只看 `returnedAt`（照旧生效）。
     */
    private fun buildPendingListing(
        player: ServerPlayerEntity,
        pokemon: Pokemon,
        server: MinecraftServer,
    ): MarketListing? {
        val nbt = runCatching {
            pokemon.saveToNBT(server.registryManager, NbtCompound())
        }.getOrNull() ?: return null
        val now = System.currentTimeMillis()
        return MarketListing(
            id = java.util.UUID.randomUUID(),
            sellerUuid = player.uuid,
            sellerName = player.name.string,
            pokemonNbt = nbt,
            species = pokemon.species.name,
            level = pokemon.level,
            shiny = pokemon.shiny,
            price = 0,
            createdAt = now,
            expiresAt = 0L,
            status = com.shusheng.cobblemarket.market.ListingStatus.CANCELLED,
            extraData = mapOf(
                "speciesId" to pokemon.species.resourceIdentifier.toString(),
                "speciesName" to pokemon.species.translatedName.string,
                "speciesKey" to com.shusheng.cobblemarket.util.SpeciesText.translationKey(pokemon.species),
                "primaryType" to "cobblemon.type.${pokemon.primaryType.name.lowercase()}"
            ),
            currency = MarketCurrency.PRIMARY
        )
    }

    /** 塞进背包；返回 false = 没全塞下（调用方回滚钱与已交付的精灵） */
    private fun deliverItems(player: ServerPlayerEntity, stacks: List<ItemStack>): Boolean {
        val inserted = ArrayList<ItemStack>()
        for (stack in stacks) {
            val before = stack.count
            player.inventory.insertStack(stack)
            val put = before - stack.count
            if (put > 0) inserted.add(stack.copy().apply { count = put })
            if (!stack.isEmpty) {
                takeBackItems(player, inserted)
                return false
            }
        }
        return true
    }

    /** 交付失败时把已进背包的那部分取回来（按物品 + 组件匹配，不碰别的东西） */
    private fun takeBackItems(player: ServerPlayerEntity, inserted: List<ItemStack>) {
        val inventory = player.inventory
        inserted.forEach { wanted ->
            var left = wanted.count
            for (slot in 0 until MAIN_INVENTORY_SIZE) {
                if (left <= 0) break
                val existing = inventory.getStack(slot)
                if (existing.isEmpty || !ItemStack.areItemsAndComponentsEqual(existing, wanted)) continue
                val take = minOf(left, existing.count)
                existing.decrement(take)
                if (existing.isEmpty) inventory.setStack(slot, ItemStack.EMPTY)
                left -= take
            }
        }
    }

    private fun isNearBoundNpc(player: ServerPlayerEntity, shop: CustomShop): Boolean {
        val maxSq = MAX_SHOP_DISTANCE * MAX_SHOP_DISTANCE
        return shop.npcUuids.any { uuid ->
            player.serverWorld.getEntity(uuid)?.squaredDistanceTo(player)?.let { it <= maxSq } == true
        }
    }

    private fun onCooldownText(remainingMs: Long): Text = Text.translatable(
        "cobblemarket.points.store.err.on_cooldown",
        RemainingTime.text(
            System.currentTimeMillis() + remainingMs,
            // 抽奖专用「可抽奖」，别用购买店的「可购买」（2026-11-30 排查）
            "cobblemarket.gacha.cooldown_ready",
            localizedUnits = true
        )
    )

    // ── 滚动带（单抽动画的数据） ──

    /** GachaReward → 回执/滚动带 SNBT（结构见 `GachaRollResultPayload` 注释） */
    fun rewardSnbt(reward: GachaReward): String {
        val c = NbtCompound()
        c.putString("kind", reward.kind)
        c.putString("tier", reward.tierName)
        if (reward.species.isNotEmpty()) {
            c.putString("species", reward.species)
            if (reward.aspects.isNotEmpty()) c.putString("aspects", reward.aspects.joinToString(","))
            c.putBoolean("shiny", reward.shiny)
        }
        if (reward.itemNbt.isNotEmpty()) c.putString("item", reward.itemNbt)
        // 档位颜色（新键；0 = 不写 ⇒ 客户端用默认底色）—— 奖池带的每一格都带上，
        // 玩家端的抽奖店界面才能按档位区分格子底色（2026-11-30）
        if (reward.tierColor != 0) c.putInt("col", reward.tierColor and 0xFFFFFF)
        return c.toString()
    }

    /**
     * 构造**单抽滚动带**：一条完整的横向奖品流（结果格固定在 [SPIN_STOP_INDEX]），
     * 客户端据此播「CSGO 式右→左减速停格」动画。十连不走这个（直接结果窗）。
     *
     * ⚠ 陪衬格是**纯展示数据**：按奖池真实规则采样（档位权重 / 档位内权重 / 禁止名单），
     *   只造物品栈拿图标、**不交付任何东西**，也不消耗冷却。
     */
    /** 十连：**每条奖品各造一条滚动带**（客户端依次播放 CSGO 式连滚，2026-11-29） */
    fun buildSpins(server: MinecraftServer, shop: CustomShop, results: List<GachaReward>): List<List<String>> =
        results.map { buildSpin(server, shop, it) }

    fun buildSpin(server: MinecraftServer, shop: CustomShop, result: GachaReward?): List<String> {
        val list = ArrayList<String>(SPIN_LENGTH)
        repeat(SPIN_LENGTH) { i ->
            list += if (i == SPIN_STOP_INDEX) {
                result?.let { rewardSnbt(it) } ?: "{}"
            } else {
                sampleDisplayRewardRetry(server, shop)?.let { rewardSnbt(it) } ?: "{}"
            }
        }
        return list
    }

    /**
     * 展示采样 + **失败重试**（2026-11-30）：偶发采样失败写 `"{}"` 会让客户端带子里出现
     * 一个空格子（用户报「某一格突然消失」）。失败时换一轮重采，几次都失败才写占位。
     */
    private fun sampleDisplayRewardRetry(
        server: MinecraftServer,
        shop: CustomShop,
        attempts: Int = 4,
    ): GachaReward? {
        repeat(attempts) { sampleDisplayReward(server, shop)?.let { return it } }
        return null
    }

    /**
     * 采样一只**展示用**奖品（不交付、不进账本）。
     *
     * ⚠ **展示采样一律不标闪光**（2026-11-29 用户指出）：空闲展示带 / 滚动带陪衬格都是假奖品，
     *   把它们随机涂成闪光会误导玩家「带子里有流星」、也相当于把没抽中的闪光提前亮给客户端看。
     *   只有**真实抽中的那一格**（[buildSpin] 的结果格 / 回执里的 rewards）才带闪光。
     */
    private fun sampleDisplayReward(server: MinecraftServer, shop: CustomShop): GachaReward? {
        val tiers = shop.gachaTiers.filter { it.weight > 0 }
        if (tiers.isEmpty()) return null
        val tier = weightedPick(tiers) { it.weight } ?: return null
        val pick = rollFromTier(tier, shop.gachaBans, shop.gachaItemBans) ?: return null
        return if (pick.itemSpec != null) {
            // 展示格也按物品模板的数量随机（纯展示、不交付 —— 让预览更像真实掉落）
            val stack = PointMarketFactory.createItems(
                pick.itemSpec, itemCountFor(tier, pick.itemSpec), server.registryManager
            )
                ?.firstOrNull() ?: return null
            GachaReward(
                kind = ShopEntry.KIND_ITEM,
                tierName = tier.name,
                itemNbt = encodeRewardStack(server, stack),
                tierColor = tier.color and 0xFFFFFF
            )
        } else {
            // ⚠ 展示采样**不带闪光**（见本函数注释）：pick.shiny 只用于真实抽取，这里有意丢弃
            GachaReward(
                kind = ShopEntry.KIND_POKEMON,
                tierName = tier.name,
                species = pick.species,
                aspects = pick.aspects,
                shiny = false,
                tierColor = tier.color and 0xFFFFFF
            )
        }
    }

    /**
     * **空闲展示带**（打开抽奖店时下发）：按奖池真实规则采样一批展示用奖品（不交付、不进账本），
     * 客户端在奖池区**慢慢循环滚动**展示 —— 让玩家看得出这个池子能出什么（2026-11-29 用户指出）。
     */
    fun buildDisplayBand(server: MinecraftServer, shop: CustomShop): List<String> {
        if (shop.gachaTiers.none { it.weight > 0 }) return emptyList()
        val list = ArrayList<String>(DISPLAY_BAND_LENGTH)
        repeat(DISPLAY_BAND_LENGTH) {
            list += sampleDisplayRewardRetry(server, shop)?.let { rewardSnbt(it) } ?: "{}"
        }
        return list
    }

    /**
     * **暂存**抽中闪光精灵的全服播报（与购买 / 领取同一套：方括号前缀 + 蓝色正文，
     * 精灵名带悬停详情；十连里多只闪光就一行一只）。
     *
     * ⚠ **结算时不能直接广播** —— 聊天框会比滚动 / 庆祝动画更早剧透结果
     *   （2026-11-29 用户实报「点击抽奖立刻播报了，那动画有什么作用」）。
     *   客户端在**结果揭晓那一刻**（滚停 / 跳过 / 十连开结果窗）发
     *   `AnnounceGachaShinyPayload`，由 [announcePendingShiny] 广播 ——
     *   文案仍由服务端生成，客户端只能决定时机；一次性消费、覆盖旧的。
     */
    private fun queueShinyAnnouncement(
        player: ServerPlayerEntity,
        shop: CustomShop,
        picks: List<RolledPick>,
    ) {
        // 播报对象（2026-11-29 档位播报按钮）：
        // - 档位开了播报（GachaTier.announce）⇒ 该档抽到的**任何**奖品（精灵 / 物品、不论闪不闪）都播；
        // - 否则精灵**闪光**才播（原口径）。每件奖品最多一行（档位优先，闪光信息在精灵名悬停里）。
        val prefix = Text.translatable("cobblemarket.chat.gacha_tag", Text.literal(shop.name))
            .formatted(Formatting.GOLD)
        val playerName = PlayerNameText.of(player.name.string)
        val lines = ArrayList<Text>()
        for (pick in picks) {
            val pokemon = pick.pokemon
            val shinyPokemon = pokemon != null && pokemon.shiny
            if (!pick.tier.announce && !shinyPokemon) continue
            val body: Text = if (pokemon != null) {
                Text.translatable(
                    "cobblemarket.chat.shiny_gacha",
                    playerName,
                    ShareNetwork.hoverablePokemonName(player, pokemon)
                ).formatted(Formatting.BLUE)
            } else {
                val stack = pick.stack ?: continue
                // 物品行：「[物品名] ×N」——名字走「分享」同一套可悬停（灰方括号 + 稀有度色 +
                // `/cobblemarket share <id>` 识别指令），×N 陪衬不设色（吃行色）
                val shown = Text.literal("").append(ShareNetwork.hoverableItemName(player, stack))
                if (stack.count > 1) shown.append(Text.literal(" ×${stack.count}"))
                Text.translatable("cobblemarket.chat.gacha_item", playerName, shown)
                    .formatted(Formatting.BLUE)
            }
            lines += prefix.copy().append(Text.literal(" ")).append(body)
        }
        if (lines.isNotEmpty()) pendingShinyAnnouncements[player.uuid] = lines
    }

    /**
     * 结果已揭晓（客户端 `AnnounceGachaShinyPayload`）：广播暂存的播报行并清除（一次性消费）。
     * 行内容可能是**闪光播报**（原口径）或**档位播报**（档位开了播报按钮，物品也算）。
     */
    fun announcePendingShiny(player: ServerPlayerEntity) {
        val lines = pendingShinyAnnouncements.remove(player.uuid) ?: return
        val server = player.server
        lines.forEach { line ->
            server.playerManager.playerList.forEach { it.sendMessage(line) }
        }
    }

    /** 账本「详情」列：精灵写完整数值，物品写 NBT 摘要（同购买店的 detailForHistory） */
    private fun rewardDetail(server: MinecraftServer, pick: RolledPick): String =
        try {
            val pokemon = pick.pokemon
            if (pokemon != null) {
                RecordDetail.pokemon(
                    pokemon.saveToNBT(server.registryManager, NbtCompound()),
                    server, emptyMap(), pokemon.level, pokemon.shiny
                )
            } else {
                val nbt = pick.stack?.encode(server.registryManager) as? NbtCompound
                if (nbt == null) "" else RecordDetail.item(nbt, pick.stack?.count ?: 1, server.registryManager)
            }
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn("Gacha: failed to build history detail: {}", e.message)
            ""
        }
}
