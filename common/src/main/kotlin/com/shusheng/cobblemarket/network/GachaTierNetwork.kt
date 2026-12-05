package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.currency.CustomShopMode
import com.shusheng.cobblemarket.currency.CustomShopState
import com.shusheng.cobblemarket.currency.GachaBan
import com.shusheng.cobblemarket.currency.GachaService
import com.shusheng.cobblemarket.currency.GachaTier
import com.shusheng.cobblemarket.currency.MAX_GACHA_BANS
import com.shusheng.cobblemarket.currency.MAX_GACHA_ITEM_BANS
import com.shusheng.cobblemarket.currency.MAX_GACHA_TIERS
import com.shusheng.cobblemarket.currency.effectiveKind
import com.shusheng.cobblemarket.currency.readGachaBan
import com.shusheng.cobblemarket.currency.readGachaTier
import com.shusheng.cobblemarket.currency.writeGachaBan
import com.shusheng.cobblemarket.currency.writeGachaTier
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import com.shusheng.cobblemarket.util.PersistHelper
import com.shusheng.cobblemarket.util.RequestThrottle
import net.minecraft.nbt.StringNbtReader
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import net.minecraft.text.Text
import net.minecraft.util.Formatting

/**
 * 单条档位 / 禁止项 SNBT 的字符串上限（防伪造客户端塞超大结构；包总上限 1MB）。
 *
 * ⚠ 32KB → 512KB（2026-11-29）：「所有物种 / 所有物品」全选后一个档位的成员有上千条
 * （约 80~400KB SNBT），32KB 会在保存时被拒。与
 * [com.shusheng.cobblemarket.currency.MAX_GACHA_SPECIES_PICKS] 同步放宽（上限 4096）。
 * 已知风险：8 个拉满档位同时保存时总包可能接近 1MB 包上限（极端配置，常态无碍）。
 */
private const val MAX_GACHA_SNBT_LENGTH = 524_288

/** 列表条数上限（再往上服务端直接拒绝，不截断——避免"存了但没生效"的静默问题） */
private const val MAX_GACHA_SNBT_LIST = 64

/** 标签候选下发上限（全服标签一般几十个；留足余量） */
private const val MAX_GACHA_LABEL_CANDIDATES = 512

/**
 * 请求抽奖店的奖池配置（C2S，仅 `points.shop`）。
 *
 * 档位结构字段太多（含精灵模板、物品组件 NBT），逐字段写 codec 又长又容易错 ——
 * 统一用 **SNBT 字符串**传输，两端复用 [readGachaTier] / [writeGachaTier] 的容错。
 */
data class RequestGachaTiersPayload(val shopId: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestGachaTiersPayload>(CobbleMarket.id("request_gacha_tiers"))
        val CODEC: PacketCodec<PacketByteBuf, RequestGachaTiersPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.shopId, 64) },
            { b -> RequestGachaTiersPayload(b.readString(64)) }
        )
    }
}

/** 抽奖店奖池快照（S2C）：档位 + 商店级禁止名单（SNBT 字符串）+ 物品禁止名单 */
data class GachaTiersPayload(
    val shopId: String,
    val tiers: List<String>,
    val bans: List<String>,
    /** 物品禁止名单（itemId；末尾追加） */
    val itemBans: List<String> = emptyList()
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<GachaTiersPayload>(CobbleMarket.id("gacha_tiers"))
        val CODEC: PacketCodec<PacketByteBuf, GachaTiersPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.shopId, 64)
                b.writeVarInt(p.tiers.size)
                p.tiers.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                b.writeVarInt(p.bans.size)
                p.bans.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                b.writeVarInt(p.itemBans.size)
                p.itemBans.forEach { b.writeString(it, 64) }
            },
            { b ->
                val shopId = b.readString(64)
                val tierCount = b.readVarInt()
                if (tierCount < 0 || tierCount > MAX_GACHA_SNBT_LIST) {
                    throw IllegalArgumentException("gacha tier list out of range: $tierCount")
                }
                val tiers = List(tierCount) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                val banCount = b.readVarInt()
                if (banCount < 0 || banCount > MAX_GACHA_SNBT_LIST) {
                    throw IllegalArgumentException("gacha ban list out of range: $banCount")
                }
                val bans = List(banCount) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                val itemBanCount = b.readVarInt()
                if (itemBanCount < 0 || itemBanCount > MAX_GACHA_SNBT_LIST) {
                    throw IllegalArgumentException("gacha item ban list out of range: $itemBanCount")
                }
                GachaTiersPayload(shopId, tiers, bans, List(itemBanCount) { b.readString(64) })
            }
        )
    }
}

/** 请求全服物种标签列表（C2S，仅 `points.shop`）：档位编辑窗的标签候选用 */
data class RequestGachaLabelsPayload(val unused: Boolean = false) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestGachaLabelsPayload>(CobbleMarket.id("request_gacha_labels"))
        val CODEC: PacketCodec<PacketByteBuf, RequestGachaLabelsPayload> = PacketCodec.of(
            { _, _ -> },
            { RequestGachaLabelsPayload() }
        )
    }
}

/** 全服物种标签（S2C）：按出现物种数降序，最多 [MAX_GACHA_LABEL_CANDIDATES] 个 */
data class GachaLabelsPayload(val labels: List<String>) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<GachaLabelsPayload>(CobbleMarket.id("gacha_labels"))
        val CODEC: PacketCodec<PacketByteBuf, GachaLabelsPayload> = PacketCodec.of(
            { p, b ->
                b.writeVarInt(p.labels.size)
                p.labels.forEach { b.writeString(it, 64) }
            },
            { b ->
                val count = b.readVarInt()
                if (count < 0 || count > MAX_GACHA_LABEL_CANDIDATES) {
                    throw IllegalArgumentException("gacha label list out of range: $count")
                }
                GachaLabelsPayload(List(count) { b.readString(64) })
            }
        )
    }
}

// ── 抽取（2026-11-28，P3）──

/** 一次 roll 最多 10 个奖品（十连）；包读端的硬上限 */
private const val MAX_GACHA_ROLL_COUNT = 10

/**
 * 请求抽奖（C2S）：[tenPull] = true 抽 10 次、价格 = 单价 × 10。
 *
 * ⚠ 所有校验 / 扣款 / 交付都在 [GachaService.roll]：这个包只是触发器，
 *   客户端说的数量 / 价格一概不算数。
 */
data class RollGachaPayload(val shopId: String, val tenPull: Boolean) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RollGachaPayload>(CobbleMarket.id("roll_gacha"))
        val CODEC: PacketCodec<PacketByteBuf, RollGachaPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.shopId, 64)
                b.writeBoolean(p.tenPull)
            },
            { b -> RollGachaPayload(b.readString(64), b.readBoolean()) }
        )
    }
}

/**
 * 「抽奖展示结束，确认发放奖品」通知（C2S，2026-11-29）：
 * 客户端在庆祝动画播完 / 十连结果窗打开时发 —— 服务端把本次奖品从待领取取出发放。
 *
 * 奖品流程：结算时**先全部写入待领取**（持久化）；确认后自动领取；提前关界面 / 下线
 * ⇒ 留在待领取，玩家手动领，永不丢（用户拍板方案）。
 *
 * ⚠ 不用 `PacketCodec.unit`（identity 校验会 "Can't encode" 断连，同其它空包）。
 */
data class ConfirmGachaDeliveryPayload(val dummy: Int = 0) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<ConfirmGachaDeliveryPayload>(CobbleMarket.id("confirm_gacha_delivery"))
        val CODEC: PacketCodec<PacketByteBuf, ConfirmGachaDeliveryPayload> = PacketCodec.of(
            { p, b -> b.writeInt(p.dummy) },
            { b -> ConfirmGachaDeliveryPayload(b.readInt()) }
        )
    }
}

/**
 * 「抽奖结果已揭晓」通知（C2S）：客户端在**滚动停格 / 跳过 / 十连开结果窗**的那一刻发。
 *
 * 全服闪光播报**不在服务端结算时立即发** —— 那样聊天框会提前剧透动画结果
 * （2026-11-29 用户实报：「点击抽奖立刻播报了，那动画还有什么作用」）。
 * 服务端结算时只暂存播报行（`GachaService.queueShinyAnnouncement`），收到本包再广播 ——
 * **播报内容仍由服务端生成**，客户端只能决定时机、不能篡改内容；一次性消费防重复刷。
 *
 * ⚠ 不用 `PacketCodec.unit`：unit 校验发送对象与注册实例 identity 一致，
 *   每次 sendToServer 都是新实例会直接抛 "Can't encode" 断连（neoforge 实测踩坑，同 RequestServerConfigPayload）
 */
data class AnnounceGachaShinyPayload(val dummy: Int = 0) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<AnnounceGachaShinyPayload>(CobbleMarket.id("announce_gacha_shiny"))
        val CODEC: PacketCodec<PacketByteBuf, AnnounceGachaShinyPayload> = PacketCodec.of(
            { p, b -> b.writeInt(p.dummy) },
            { b -> AnnounceGachaShinyPayload(b.readInt()) }
        )
    }
}

/**
 * 抽取结果（S2C）：成功时带**每个奖品**的 SNBT（滚动动画 / 结果窗用），失败只有消息。
 *
 * 奖品 SNBT 结构：`{kind, tier, species, aspects(逗号串), shiny, item(物品栈SNBT)}`
 * —— 与档位一样用 SNBT 字符串，两端各自解析、不写长 codec。
 */
data class GachaRollResultPayload(
    val shopId: String,
    val success: Boolean,
    val message: Text,
    val rewards: List<String>,
    /**
     * 单抽**滚动带**的完整一条（陪衬格 + 结果格，结构同 [rewards]）；
     * 空 = 不走动画（十连 / 失败直接结果窗）。
     */
    val spin: List<String> = emptyList(),
    /** 滚动带里结果格的下标（[spin] 非空时有效） */
    val stopIndex: Int = 0,
    /**
     * 十连：**每条奖品各一条滚动带**（客户端依次播放，CSGO 式连滚）。
     * 末尾追加（2026-11-29）；空 = 不走动画。
     */
    val spinBands: List<List<String>> = emptyList()
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<GachaRollResultPayload>(CobbleMarket.id("gacha_roll_result"))
        val CODEC: PacketCodec<PacketByteBuf, GachaRollResultPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.shopId, 64)
                b.writeBoolean(p.success)
                net.minecraft.text.TextCodecs.PACKET_CODEC.encode(b, p.message)
                b.writeVarInt(p.rewards.size)
                p.rewards.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                // 末尾追加（payload 顺序铁律）
                b.writeVarInt(p.spin.size)
                p.spin.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                b.writeInt(p.stopIndex)
                // 末尾追加：十连的多条滚动带
                b.writeVarInt(p.spinBands.size)
                p.spinBands.forEach { band ->
                    b.writeVarInt(band.size)
                    band.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                }
            },
            { b ->
                val shopId = b.readString(64)
                val success = b.readBoolean()
                val message = net.minecraft.text.TextCodecs.PACKET_CODEC.decode(b)
                val count = b.readVarInt()
                if (count < 0 || count > MAX_GACHA_ROLL_COUNT) {
                    throw IllegalArgumentException("gacha reward list out of range: $count")
                }
                val rewards = List(count) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                val spinCount = b.readVarInt()
                if (spinCount < 0 || spinCount > GachaService.SPIN_LENGTH) {
                    throw IllegalArgumentException("gacha spin list out of range: $spinCount")
                }
                val spin = List(spinCount) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                val stopIndex = b.readInt()
                val bandCount = b.readVarInt()
                if (bandCount < 0 || bandCount > MAX_GACHA_ROLL_COUNT) {
                    throw IllegalArgumentException("gacha spin band count out of range: $bandCount")
                }
                val spinBands = List(bandCount) {
                    val bandSize = b.readVarInt()
                    if (bandSize < 0 || bandSize > GachaService.SPIN_LENGTH) {
                        throw IllegalArgumentException("gacha spin band size out of range: $bandSize")
                    }
                    List(bandSize) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                }
                GachaRollResultPayload(shopId, success, message, rewards, spin, stopIndex, spinBands)
            }
        )
    }
}

/** 保存整份奖池（C2S，仅 `points.shop`）：档位 + 精灵禁止名单 + 物品禁止名单一起替换 */
data class SaveGachaTiersPayload(
    val shopId: String,
    val tiers: List<String>,
    val bans: List<String>,
    /** 物品禁止名单（itemId；末尾追加） */
    val itemBans: List<String> = emptyList()
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SaveGachaTiersPayload>(CobbleMarket.id("save_gacha_tiers"))
        val CODEC: PacketCodec<PacketByteBuf, SaveGachaTiersPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.shopId, 64)
                b.writeVarInt(p.tiers.size)
                p.tiers.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                b.writeVarInt(p.bans.size)
                p.bans.forEach { b.writeString(it, MAX_GACHA_SNBT_LENGTH) }
                b.writeVarInt(p.itemBans.size)
                p.itemBans.forEach { b.writeString(it, 64) }
            },
            { b ->
                val shopId = b.readString(64)
                val tierCount = b.readVarInt()
                if (tierCount < 0 || tierCount > MAX_GACHA_SNBT_LIST) {
                    throw IllegalArgumentException("gacha tier list out of range: $tierCount")
                }
                val tiers = List(tierCount) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                val banCount = b.readVarInt()
                if (banCount < 0 || banCount > MAX_GACHA_SNBT_LIST) {
                    throw IllegalArgumentException("gacha ban list out of range: $banCount")
                }
                val bans = List(banCount) { b.readString(MAX_GACHA_SNBT_LENGTH) }
                val itemBanCount = b.readVarInt()
                if (itemBanCount < 0 || itemBanCount > MAX_GACHA_SNBT_LIST) {
                    throw IllegalArgumentException("gacha item ban list out of range: $itemBanCount")
                }
                SaveGachaTiersPayload(shopId, tiers, bans, List(itemBanCount) { b.readString(64) })
            }
        )
    }
}

/**
 * 抽奖店奖池的网络通道（2026-11-28，P1b）。
 *
 * ⚠ S2C 两步注册（common 这里 + 客户端 `CobbleMarketClient.init`），缺一不可；
 * C2S 的 `registerC2S` 必须写在本函数体内；NeoForge 还要在 `C2SClientRegistration.kt`
 * 对两个 C2S 做空注册，漏了协商直接断连。
 */
object GachaTierNetwork {

    fun register() {
        registerS2CType(GachaTiersPayload.ID, GachaTiersPayload.CODEC)
        registerS2CType(GachaLabelsPayload.ID, GachaLabelsPayload.CODEC)
        registerS2CType(GachaRollResultPayload.ID, GachaRollResultPayload.CODEC)

        // 全服物种标签候选：收集所有 species 的 labels（按出现物种数降序）
        registerC2S(RequestGachaLabelsPayload.ID, RequestGachaLabelsPayload.CODEC) { _, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allow(player.uuid, "request_gacha_labels", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val counts = mutableMapOf<String, Int>()
                com.cobblemon.mod.common.api.pokemon.PokemonSpecies.species.forEach { species ->
                    species.labels.forEach { label -> counts[label] = (counts[label] ?: 0) + 1 }
                }
                val labels = counts.entries
                    .sortedByDescending { it.value }
                    .map { it.key }
                    .take(MAX_GACHA_LABEL_CANDIDATES)
                sendToPlayer(player, GachaLabelsPayload(labels))
            }
        }

        registerC2S(RequestGachaTiersPayload.ID, RequestGachaTiersPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allow(player.uuid, "request_gacha_tiers", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val shop = CustomShopState.get(player.server).find(payload.shopId)
                    ?: return@execute
                if (shop.mode != CustomShopMode.GACHA) return@execute
                sendToPlayer(player, snapshot(shop))
            }
        }

        registerC2S(SaveGachaTiersPayload.ID, SaveGachaTiersPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "save_gacha_tiers", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val shop = state.find(payload.shopId)
                if (shop == null || shop.mode != CustomShopMode.GACHA) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.shop.err.not_found_short"))
                    )
                    return@execute
                }
                // ⚠ 不截断：超限 / 解析失败一律**整份拒绝**，避免"存了但没生效"的静默问题
                if (payload.tiers.size > MAX_GACHA_TIERS || payload.bans.size > MAX_GACHA_BANS) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.gacha.too_many"))
                    )
                    return@execute
                }
                val tiers = ArrayList<GachaTier>(payload.tiers.size)
                for (raw in payload.tiers) {
                    val nbt = runCatching { StringNbtReader.parse(raw) }.getOrNull()
                    val tier = nbt?.let { runCatching { readGachaTier(it) }.getOrNull() }
                    if (tier == null) {
                        sendToPlayer(
                            player,
                            MarketResultPayload(false, Text.translatable("cobblemarket.gacha.invalid_data"))
                        )
                        return@execute
                    }
                    // 档位类型**由内容推导**（2026-11-29 用户拍板：编辑器不声明类型）——
                    // 覆盖客户端传来的 kind，防伪包构造「BOTH 却只有一类内容」这类不一致
                    tiers += tier.copy(kind = tier.effectiveKind())
                }
                if (tiers.map { it.id }.toSet().size != tiers.size) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.gacha.invalid_data"))
                    )
                    return@execute
                }
                val bans = ArrayList<GachaBan>(payload.bans.size)
                for (raw in payload.bans) {
                    val nbt = runCatching { StringNbtReader.parse(raw) }.getOrNull()
                    val ban = nbt?.let { runCatching { readGachaBan(it) }.getOrNull() }
                    if (ban == null) {
                        sendToPlayer(
                            player,
                            MarketResultPayload(false, Text.translatable("cobblemarket.gacha.invalid_data"))
                        )
                        return@execute
                    }
                    bans += ban
                }
                // 物品禁止名单：只认合法 itemId（去重、上限），有非法条目整份拒绝
                if (payload.itemBans.size > MAX_GACHA_ITEM_BANS) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.gacha.too_many"))
                    )
                    return@execute
                }
                val itemBans = ArrayList<String>(payload.itemBans.size)
                for (raw in payload.itemBans) {
                    val id = net.minecraft.util.Identifier.tryParse(raw.trim())
                    if (id == null) {
                        sendToPlayer(
                            player,
                            MarketResultPayload(false, Text.translatable("cobblemarket.gacha.invalid_data"))
                        )
                        return@execute
                    }
                    if (id.toString() !in itemBans) itemBans += id.toString()
                }
                shop.gachaTiers = tiers
                shop.gachaBans = bans
                shop.gachaItemBans = itemBans
                // ⚠ 必须 markDirty：CustomShop 的 var 字段直接赋值**不会**标脏（只有 CustomShopState 的
                //   方法内部会）。不标脏 ⇒ PersistentStateManager.save() 空跑、文件 mtime 不变 ⇒
                //   PersistHelper 4 次验证后误报「市场数据保存失败」（2026-11-28 用户实测报出）
                state.markDirty()
                PersistHelper.requestSave(player.server)
                sendToPlayer(
                    player,
                    MarketResultPayload(true, Text.translatable("cobblemarket.gacha.tiers_saved"))
                )
                // 回发一份新快照（客户端据此刷新界面）
                sendToPlayer(player, snapshot(shop))
            }
        }

        // 抽奖结果揭晓（客户端滚停 / 跳过 / 开结果窗的那一刻）：广播暂存的闪光播报。
        // 结算时不播（否则聊天框提前剧透动画结果）—— 见 GachaService.queueShinyAnnouncement
        registerC2S(AnnounceGachaShinyPayload.ID, AnnounceGachaShinyPayload.CODEC) { _, player ->
            val server = player.server
            server.execute { GachaService.announcePendingShiny(player) }
        }

        // 抽奖**展示结束**：把奖品从待领取取出发放（动画播完 / 十连结果窗打开时发）
        registerC2S(ConfirmGachaDeliveryPayload.ID, ConfirmGachaDeliveryPayload.CODEC) { _, player ->
            val server = player.server
            server.execute { GachaService.confirmDelivery(player) }
        }

        // 抽奖（单抽 / 十连）：全部业务在 GachaService.roll —— 校验 → 抽取 → 扣款 → 交付 → 冷却
        registerC2S(RollGachaPayload.ID, RollGachaPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allowNotify(player, "gacha_roll", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            val server = player.server
            server.execute {
                when (val result = GachaService.roll(server, player, payload.shopId, payload.tenPull)) {
                    is GachaService.RollResult.Failure -> {
                        player.sendMessage(result.message.copy().formatted(Formatting.RED), false)
                        sendSound(player, "result_fail")
                        sendToPlayer(
                            player,
                            GachaRollResultPayload(payload.shopId, false, result.message, emptyList())
                        )
                    }

                    is GachaService.RollResult.Success -> {
                        // 成功消息：奖品明细由客户端结果窗 / 滚动动画展示，聊天只给一句摘要；
                        // 奖品此时在**待领取**里，展示结束才自动发放（2026-11-29 用户拍板）—— 摘要里说明
                        // **卡片购买折扣**（2026-11-30）：享受优惠时照购买成功（bought_discounted）的口径
                        // 展示「原价 → 折后（卡片优惠 X%）」——服务端扣款本来就是折后价，这里让玩家看得见
                        val rolledText = if (result.discountRate > 0.0 && result.originalTotal > 0L) {
                            Text.translatable(
                                "cobblemarket.gacha.rolled_discounted",
                                result.rewards.size,
                                com.shusheng.cobblemarket.currency.CurrencyService.amountText(
                                    result.originalTotal, result.currency
                                ),
                                com.shusheng.cobblemarket.currency.CurrencyService.amountText(
                                    result.total, result.currency
                                ),
                                com.shusheng.cobblemarket.util.discountPercentTextWithSymbol(result.discountRate)
                            )
                        } else {
                            Text.translatable("cobblemarket.gacha.rolled", result.rewards.size)
                        }
                        // ⚠ 两句之间用**换行符**而不是空格：聊天栏宽度不够时会在空格处折行，
                        //   第二行开头会多出一个空格（2026-12-05 用户实测）。换行符是同一聊天条目内的换行，
                        //   第二行从行首开始，颜色仍跟随整条消息。
                        var message = rolledText.append(Text.literal("\n"))
                            .append(Text.translatable("cobblemarket.gacha.pending_hint"))
                        message = message.formatted(Formatting.GREEN)
                        player.sendMessage(message, false)
                        // ⚠ 成功音**不在这里发**：点击瞬间响「成功」= 提前剧透「抽中了」
                        //   （与闪光播报同理，2026-11-29 用户实报）。客户端在结果揭晓
                        //   （滚停 / 跳过 / 十连开结果窗）时本地播，见 GachaShopScreen.finishSpin。
                        //   失败音照旧即时发（失败要立刻给反馈）
                        // 奖品此刻临时在待领取（展示结束才发放）—— 刷新红点但**静默**，
                        // 别触发「离线收益」提示音（2026-11-29 用户报抽奖动画里多一声）
                        sendPendingReturns(player, server, silent = true)
                        val shop = CustomShopState.get(server).find(payload.shopId)
                        // 冷却已开始：把最新剩余时间回给抽奖者（界面据此置灰 / 倒计时）
                        shop?.let { sendToPlayer(player, PointMarketNetwork.buildCooldownStatus(player, it)) }
                        // 单抽：一条滚动带；十连：**每条奖品各一条**（客户端依次连滚，2026-11-29）
                        val spin = if (!payload.tenPull && shop != null) {
                            GachaService.buildSpin(server, shop, result.rewards.firstOrNull())
                        } else {
                            emptyList()
                        }
                        val spinBands = if (payload.tenPull && shop != null) {
                            GachaService.buildSpins(server, shop, result.rewards)
                        } else {
                            emptyList()
                        }
                        sendToPlayer(
                            player,
                            GachaRollResultPayload(
                                payload.shopId, true, message,
                                result.rewards.map { GachaService.rewardSnbt(it) },
                                spin,
                                GachaService.SPIN_STOP_INDEX,
                                spinBands
                            )
                        )
                    }
                }
            }
        }
    }

    private fun snapshot(shop: com.shusheng.cobblemarket.currency.CustomShop): GachaTiersPayload =
        GachaTiersPayload(
            shop.id,
            shop.gachaTiers.map { writeGachaTier(it).toString() },
            shop.gachaBans.map { writeGachaBan(it).toString() },
            shop.gachaItemBans
        )
}
