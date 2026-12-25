package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.util.StatNames
import com.cobblemon.mod.common.Cobblemon
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.config.CurrencyHandler
import com.shusheng.cobblemarket.currency.CurrencyService
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.event.TransactionCategory
import com.shusheng.cobblemarket.event.TransactionHistory
import com.shusheng.cobblemarket.event.TransactionRecord
import com.shusheng.cobblemarket.event.TransactionType
import com.shusheng.cobblemarket.market.AuctionBid
import com.shusheng.cobblemarket.market.AuctionListing
import com.shusheng.cobblemarket.market.AuctionState
import com.shusheng.cobblemarket.market.AuctionType
import com.shusheng.cobblemarket.market.MarketState
import com.shusheng.cobblemarket.platform.onServerTickEnd
import com.shusheng.cobblemarket.market.BanState
import com.shusheng.cobblemarket.util.PlayerNameText
import com.shusheng.cobblemarket.util.PokemonSize
import com.shusheng.cobblemarket.util.RequestThrottle
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer

import net.minecraft.item.ItemStack
import net.minecraft.nbt.NbtCompound
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.codec.PacketCodecs
import net.minecraft.network.packet.CustomPayload
import net.minecraft.registry.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.text.ClickEvent
import net.minecraft.text.HoverEvent
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import java.util.UUID
import com.shusheng.cobblemarket.util.RecordDetail
import com.shusheng.cobblemarket.util.ItemNameText
import com.shusheng.cobblemarket.util.TypeTextColors

// ── DTO：精简拍卖条目（不含 NBT/出价明细，客户端列表用） ──

data class AuctionEntry(
    val id: UUID,
    val type: String,          // "POKEMON" / "ITEM"
    val sellerUuid: UUID,
    val sellerName: String,
    val species: String,       // 精灵 = 翻译 key（客户端本地翻译）；物品 = itemId
    val level: Int,
    val shiny: Boolean,
    val count: Int,
    val extraData: Map<String, String>,
    val startingPrice: Int,
    val minIncrement: Int,
    val currentPrice: Int,     // 0 = 无人出价
    val currentBidderUuid: UUID?,
    val currentBidderName: String,
    val bidCount: Int,
    val endsAt: Long,
    /** 创建时间：客户端「最新在上」排序用 */
    val createdAt: Long,
    /** 物品拍卖的组件 NBT（附魔/名称等词条显示用；精灵拍卖为 null）。通常几百字节，可接受 */
    val itemNbt: NbtCompound?,
    /**
     * 这场拍卖的币种（枚举名，服务端权威值）。
     *
     * ⚠ 与市场列表同理：**币种是拍卖自己的属性**，客户端显示金额单位一律读它，
     * 别读界面上的「当前币种」状态 —— 漏一处就会把 RP 拍卖标成 ₽。
     */
    val currency: String,
    /**
     * **客户端视角的物品 NBT**（Polymer 等伪装物品才有值，普通物品为 null）。
     * 显示/悬停用 [renderNbt]；交易一律用 [itemNbt]。⚠ 末尾追加 ⇒ 两端同版
     */
    val displayNbt: NbtCompound? = null
) {
    /** 渲染 / 悬停用的物品 NBT：优先客户端视角，旧数据回退真实物品 */
    fun renderNbt(): NbtCompound? = displayNbt ?: itemNbt

    /** 这场拍卖是不是 RP 计价 —— **渲染货币单位就读它**（构造时解析一次，行渲染每帧不再 parse） */
    val isPoints: Boolean = com.shusheng.cobblemarket.currency.MarketCurrency
        .fromStored(currency) == com.shusheng.cobblemarket.currency.MarketCurrency.POINTS

    /**
     * 服主 / 数据包标的**「非法」**（精灵 `customProperties` 里的 `cobblemarket:illegal`）
     * —— 行图标右上角那枚印章角标读它（见 `EntryBadgeRenderer.drawIllegalBadge`）。
     *
     * ⚠ 走 [extraData] 而不是新字段：与 size / moves / teraType / ot 同一套路（那边是
     * `Map<String,String>`，加键**不必动 write/read 的字段顺序** —— 顺序一错就是两端断连）。
     * ⚠ 服务端在 [auctionToEntry] 里**从精灵 NBT 现算**（不是上架快照）⇒ 老拍卖也显示；
     *   物品拍卖根本没有这一项（没有"这只精灵"的概念）⇒ 恒 false。
     */
    val illegal: Boolean = extraData["illegal"] == "true"

    fun write(buf: PacketByteBuf) {
        buf.writeUuid(id)
        buf.writeString(type)
        buf.writeUuid(sellerUuid)
        buf.writeString(sellerName)
        buf.writeString(species)
        buf.writeInt(level)
        buf.writeBoolean(shiny)
        buf.writeInt(count)
        buf.writeVarInt(extraData.size)
        extraData.forEach { (k, v) -> buf.writeString(k); buf.writeString(v) }
        buf.writeInt(startingPrice)
        buf.writeInt(minIncrement)
        buf.writeInt(currentPrice)
        buf.writeBoolean(currentBidderUuid != null)
        currentBidderUuid?.let { buf.writeUuid(it) }
        buf.writeString(currentBidderName)
        buf.writeInt(bidCount)
        buf.writeLong(endsAt)
        buf.writeLong(createdAt)
        buf.writeString(currency)
        buf.writeBoolean(itemNbt != null)
        itemNbt?.let { PacketCodecs.NBT_COMPOUND.encode(buf, it) }
        buf.writeBoolean(displayNbt != null)
        displayNbt?.let { PacketCodecs.NBT_COMPOUND.encode(buf, it) }
    }

    companion object {
        fun read(buf: PacketByteBuf) = AuctionEntry(
            id = buf.readUuid(),
            type = buf.readString(),
            sellerUuid = buf.readUuid(),
            sellerName = buf.readString(),
            species = buf.readString(),
            level = buf.readInt(),
            shiny = buf.readBoolean(),
            count = buf.readInt(),
            extraData = (0 until buf.readVarInt()).associate { buf.readString() to buf.readString() },
            startingPrice = buf.readInt(),
            minIncrement = buf.readInt(),
            currentPrice = buf.readInt(),
            currentBidderUuid = if (buf.readBoolean()) buf.readUuid() else null,
            currentBidderName = buf.readString(),
            bidCount = buf.readInt(),
            endsAt = buf.readLong(),
            createdAt = buf.readLong(),
            currency = buf.readString(),
            itemNbt = if (buf.readBoolean()) PacketCodecs.NBT_COMPOUND.decode(buf) else null,
            displayNbt = if (buf.readBoolean()) PacketCodecs.NBT_COMPOUND.decode(buf) else null
        )
    }
}

fun auctionToEntry(a: AuctionListing, server: MinecraftServer): AuctionEntry = AuctionEntry(
    id = a.id,
    type = a.type.name,
    sellerUuid = a.sellerUuid,
    sellerName = a.sellerName,
    // 精灵发翻译 key（服务端无玩家语言上下文），物品发 itemId
    species = if (a.type == AuctionType.POKEMON) (a.extraData["speciesKey"] ?: a.species) else a.species,
    level = a.level,
    shiny = a.shiny,
    count = a.count,
    // 体型分类：精灵拍卖才有；物品拍卖保持原样。旧拍卖从存档 NBT 现算，无需重新上架
    // 技能同款处理：**旧拍卖没有 moves 快照时从 NBT 现读**（升级上来的服不用重新上架）
    extraData = if (a.type == AuctionType.POKEMON) {
        // 当前能力值（2026-11-05，悬停窗六边形）：与市场挂单同一个缓存；
        // 只加 extraData 键、**不改 write/read 字段顺序**（两端不必因它升级也能读旧数据）
        val stats = if (com.shusheng.cobblemarket.config.CobbleMarketConfig.hoverStatsChart) {
            MarketNetwork.cachedStats(a.id, a.pokemonNbt, server)
        } else null
        // 极巨化 / 初始训练家：与太晶同款，**从拍卖自带的完整 NBT 现读**（老拍卖也显示）
        val dyn = com.shusheng.cobblemarket.util.PokemonDynamax.fromNbt(a.pokemonNbt)
        a.extraData +
            ("size" to PokemonSize.fromNbt(a.pokemonNbt)) +
            ("moves" to com.shusheng.cobblemarket.util.MoveText.resolve(a.extraData["moves"], a.pokemonNbt)) +
            // 太晶同款：老拍卖没有这项快照（太晶显示是后加的）⇒ 从精灵 NBT 现读，
            // 服主升级后不用让玩家把拍卖挨个重新上架
            ("teraType" to com.shusheng.cobblemarket.util.PokemonTera.resolve(
                a.extraData["teraType"], a.pokemonNbt)) +
            ("gmaxFactor" to dyn.gmaxFactor.toString()) +
            ("dmaxLevel" to dyn.dmaxLevel.toString()) +
            ("ot" to com.shusheng.cobblemarket.util.PokemonOT.fromNbt(a.pokemonNbt, server)) +
            // 「非法」角标：与上面几条同款 —— **从精灵 NBT 现算**（老拍卖也显示）
            ("illegal" to com.shusheng.cobblemarket.util.PokemonTags.hasInNbt(
                a.pokemonNbt, com.shusheng.cobblemarket.util.PokemonTags.ILLEGAL).toString()) +
            // 昵称：同款**从拍卖自带的完整 NBT 现读**（走 extraData 加键、不动 write/read 的字段顺序）
            ("nickname" to com.shusheng.cobblemarket.util.PokemonNickname.fromNbt(a.pokemonNbt).orEmpty()) +
            // 当前能力值（值见上面 stats；键名与 `StatsChart.of(Map)` 对应）
            (stats?.let {
                mapOf(
                    "statsHp" to it[0].toString(),
                    "statsAtk" to it[1].toString(),
                    "statsDef" to it[2].toString(),
                    "statsSpe" to it[3].toString(),
                    "statsSpDef" to it[4].toString(),
                    "statsSpAtk" to it[5].toString(),
                )
            } ?: emptyMap<String, String>())
    } else a.extraData,
    startingPrice = a.startingPrice,
    minIncrement = a.minIncrement,
    currentPrice = a.currentPrice,
    currentBidderUuid = a.currentBidderUuid,
    currentBidderName = a.currentBidderName,
    bidCount = a.bids.size,
    endsAt = a.endsAt,
    createdAt = a.createdAt,
    itemNbt = if (a.type == AuctionType.ITEM) a.itemNbt else null,
    currency = a.currency.name,
    displayNbt = if (a.type == AuctionType.ITEM) a.displayNbt else null
)

// ── C2S：OP 强制下架拍卖 ──

data class ForceCancelAuctionPayload(val auctionId: UUID) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<ForceCancelAuctionPayload>(CobbleMarket.id("force_cancel_auction"))
        val CODEC: PacketCodec<PacketByteBuf, ForceCancelAuctionPayload> = PacketCodec.of(
            { p, b -> b.writeUuid(p.auctionId) },
            { b -> ForceCancelAuctionPayload(b.readUuid()) }
        )
    }
}

// ── S2C：结束倒计时警告声（定向发给卖家/出价参与者；auctionId 用于界面锤子图标联动，knock = 1/2/3 渐强） ──

data class AuctionWarnSoundPayload(val auctionId: UUID, val knock: Int) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AuctionWarnSoundPayload>(CobbleMarket.id("auction_warn_sound"))
        val CODEC: PacketCodec<PacketByteBuf, AuctionWarnSoundPayload> = PacketCodec.of(
            { p, b -> b.writeUuid(p.auctionId); b.writeInt(p.knock) },
            { b -> AuctionWarnSoundPayload(b.readUuid(), b.readInt()) }
        )
    }
}

// ── S2C：成交落槌音效（定向发给卖家/赢家/出价参与者；auctionId 用于界面落槌动画联动） ──

data class AuctionSettleSoundPayload(val auctionId: UUID) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AuctionSettleSoundPayload>(CobbleMarket.id("auction_settle_sound"))
        val CODEC: PacketCodec<PacketByteBuf, AuctionSettleSoundPayload> = PacketCodec.of(
            { p, b -> b.writeUuid(p.auctionId) },
            { b -> AuctionSettleSoundPayload(b.readUuid()) }
        )
    }
}

// ── C2S：请求拍卖时长档位（进入上架界面时请求，客户端按钮按真实配置显示） ──

class RequestAuctionDurationsPayload : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestAuctionDurationsPayload>(CobbleMarket.id("request_auction_durations"))
        val CODEC: PacketCodec<PacketByteBuf, RequestAuctionDurationsPayload> = PacketCodec.of(
            { _, b -> b.writeInt(0) },
            { b -> b.readInt(); RequestAuctionDurationsPayload() }
        )
    }
}

// ── S2C：拍卖时长档位列表（分钟制，与配置文件一致）+ 默认最低加价（上架界面占位符显示用） ──

data class AuctionDurationsPayload(val durations: List<Int>, val minIncrement: Int) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AuctionDurationsPayload>(CobbleMarket.id("auction_durations"))
        val CODEC: PacketCodec<PacketByteBuf, AuctionDurationsPayload> = PacketCodec.of(
            { p, b ->
                b.writeVarInt(p.durations.size); p.durations.forEach { b.writeInt(it) }
                b.writeInt(p.minIncrement)
            },
            { b -> AuctionDurationsPayload((0 until b.readVarInt()).map { b.readInt() }, b.readInt()) }
        )
    }
}

// ── C2S：请求拍卖列表 ──

data class RequestAuctionListPayload(
    /**
     * 查询币种 —— **原始字符串，不在这里解析**（理由同市场：解码处容错会把伪造值
     * 静默当成主货币，必须留给 handler 用 `MarketCurrency.fromRequest` 严格校验）。
     * 展示层过滤，只决定「看哪一半拍卖」，客户端可传。
     */
    val currency: String
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestAuctionListPayload>(CobbleMarket.id("request_auction_list"))
        val CODEC: PacketCodec<PacketByteBuf, RequestAuctionListPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.currency) },
            { b -> RequestAuctionListPayload(b.readString()) }
        )
    }
}

// ── C2S：上架精灵拍卖 ──

data class CreatePokemonAuctionPayload(
    val pokemonUuid: UUID,
    val startingPrice: Int,
    val minIncrement: Int,     // <= 0 = 用服务器默认
    val durationIndex: Int,
    /** 计价币种 —— **原始字符串，在这里不解析**（理由同市场：留给 handler 用 fromRequest 严格校验） */
    val currency: String
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<CreatePokemonAuctionPayload>(CobbleMarket.id("create_pokemon_auction"))
        val CODEC: PacketCodec<PacketByteBuf, CreatePokemonAuctionPayload> = PacketCodec.of(
            { p, b ->
                b.writeUuid(p.pokemonUuid); b.writeInt(p.startingPrice); b.writeInt(p.minIncrement)
                b.writeInt(p.durationIndex); b.writeString(p.currency)
            },
            { b ->
                CreatePokemonAuctionPayload(
                    pokemonUuid = b.readUuid(), startingPrice = b.readInt(), minIncrement = b.readInt(),
                    durationIndex = b.readInt(), currency = b.readString()
                )
            }
        )
    }
}

// ── C2S：上架物品拍卖 ──

data class CreateItemAuctionPayload(
    val itemId: String,
    val itemNbt: NbtCompound,
    val count: Int,
    val startingPrice: Int,
    val minIncrement: Int,
    val durationIndex: Int,
    /** 计价币种 —— **原始字符串，在这里不解析**（理由同市场：留给 handler 用 fromRequest 严格校验） */
    val currency: String,
    /**
     * 背包主栏槽位（`-1` = 未知）。Polymer 伪装物品的客户端 id 与服务端不同 —— 有槽位时
     * 服务端直接取自己背包里的真实物品（同 `SellItemPayload.slot`，2026-10-28）。
     * ⚠ 末尾追加 ⇒ **两端同版**
     */
    val slot: Int = -1
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<CreateItemAuctionPayload>(CobbleMarket.id("create_item_auction"))
        val CODEC: PacketCodec<PacketByteBuf, CreateItemAuctionPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.itemId)
                PacketCodecs.NBT_COMPOUND.encode(b, p.itemNbt)
                b.writeInt(p.count)
                b.writeInt(p.startingPrice)
                b.writeInt(p.minIncrement)
                b.writeInt(p.durationIndex)
                b.writeString(p.currency)
                b.writeInt(p.slot)
            },
            { b ->
                CreateItemAuctionPayload(
                    itemId = b.readString(), itemNbt = PacketCodecs.NBT_COMPOUND.decode(b),
                    count = b.readInt(), startingPrice = b.readInt(), minIncrement = b.readInt(),
                    durationIndex = b.readInt(), currency = b.readString(), slot = b.readInt()
                )
            }
        )
    }
}

// ── C2S：出价 ──

data class PlaceBidPayload(val auctionId: UUID, val amount: Int) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<PlaceBidPayload>(CobbleMarket.id("auction_place_bid"))
        val CODEC: PacketCodec<PacketByteBuf, PlaceBidPayload> = PacketCodec.of(
            { p, b -> b.writeUuid(p.auctionId); b.writeInt(p.amount) },
            { b -> PlaceBidPayload(b.readUuid(), b.readInt()) }
        )
    }
}

// ── S2C：拍卖列表（全量 ACTIVE） ──

data class AuctionListDataPayload(val entries: List<AuctionEntry>) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AuctionListDataPayload>(CobbleMarket.id("auction_list_data"))
        val CODEC: PacketCodec<PacketByteBuf, AuctionListDataPayload> = PacketCodec.of(
            { p, b -> b.writeVarInt(p.entries.size); p.entries.forEach { it.write(b) } },
            { b -> AuctionListDataPayload((0 until b.readVarInt()).map { AuctionEntry.read(b) }) }
        )
    }
}

// ── S2C：增量事件（NEW = 新上架 / BID = 出价或反狙击延长 / SETTLED = 结算移除） ──

data class AuctionEventPayload(val event: String, val entry: AuctionEntry?) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AuctionEventPayload>(CobbleMarket.id("auction_event"))
        val CODEC: PacketCodec<PacketByteBuf, AuctionEventPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.event)
                b.writeBoolean(p.entry != null)
                p.entry?.write(b)
            },
            { b -> AuctionEventPayload(b.readString(), if (b.readBoolean()) AuctionEntry.read(b) else null) }
        )
    }
}

object AuctionNetwork {

    // 警告轮询计数（每秒执行一次）
    private var warnTick = 0

    fun register() {
        registerS2CType(AuctionListDataPayload.ID, AuctionListDataPayload.CODEC)
        registerS2CType(AuctionEventPayload.ID, AuctionEventPayload.CODEC)
        registerS2CType(AuctionSettleSoundPayload.ID, AuctionSettleSoundPayload.CODEC)
        registerS2CType(AuctionWarnSoundPayload.ID, AuctionWarnSoundPayload.CODEC)
        registerS2CType(AuctionDurationsPayload.ID, AuctionDurationsPayload.CODEC)

        registerC2S(RequestAuctionDurationsPayload.ID, RequestAuctionDurationsPayload.CODEC) { _, player ->
            // 只读数据，无权限要求：上架界面时长按钮 + 最低加价占位符显示用
            sendToPlayer(player, AuctionDurationsPayload(
                CobbleMarketConfig.auctionDurationOptions,
                CobbleMarketConfig.auctionMinBidIncrement
            ))
        }

        // 结束倒计时警告：每秒轮询活跃拍卖，向卖家/出价参与者定向发送渐强警告声；
        // 同一轮里也做「快结束全服播报」（2026-12-25）：按总时长比例，剩余 1/2、1/5 时各全服（除卖家）播一次
        onServerTickEnd { server ->
            warnTick++
            if (warnTick < 20) return@onServerTickEnd
            warnTick = 0
            val now = System.currentTimeMillis()
            val state = AuctionState.get(server)
            state.getActiveAuctions().forEach { auction ->
                val knock = state.pollWarnKnock(auction.id, auction.endsAt, now)
                if (knock > 0) {
                    val related = mutableSetOf(auction.sellerUuid)
                    auction.bids.forEach { related.add(it.bidderUuid) }
                    related.forEach { uuid ->
                        server.playerManager.getPlayer(uuid)?.let { p ->
                            sendToPlayer(p, AuctionWarnSoundPayload(auction.id, knock))
                        }
                    }
                }
                // 快结束全服播报：每阶段每场只播一次（反狙击延长不重播；≤5 分钟短档位整场不播 ——
                // 见 AuctionState.pollEndingNotice）
                if (state.pollEndingNotice(auction, now)) {
                    announceAuctionEnding(server, auction, now)
                }
            }
            // 到期结算走同一定时器：拍卖到期后 1 秒内自动结算并通知（落槌/铃声/聊天消息），
            // 不依赖玩家打开拍卖场或出价触发；请求路径里的 settleAndBroadcast 保留作为即时结算
            settleAndBroadcast(server)
        }

        registerC2S(RequestAuctionListPayload.ID, RequestAuctionListPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allow(player.uuid, "auction_list", RequestThrottle.READ_INTERVAL_MS)) return@registerC2S
            val server = player.server
            server.execute {
                settleAndBroadcast(server)
                // 币种（展示层过滤）：非法值直接拒，不能拿 fromStored 容错
                val currency = MarketCurrency.fromRequest(payload.currency)
                if (currency == null) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.network.invalid_currency"))
                    )
                    return@execute
                }
                sendToPlayer(player, auctionListPayload(server, currency))
            }
        }

        registerC2S(CreatePokemonAuctionPayload.ID, CreatePokemonAuctionPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allowNotify(player, "create_pokemon_auction", RequestThrottle.WRITE_INTERVAL_MS)) return@registerC2S
            val server = player.server
            server.execute {
                if (banBlocked(server, player)) return@execute
                if (auctionPokemonBlocked(player)) return@execute
                // 币种（创建类请求）：非法值拒绝 + RP 两道闸；非空即通过
                val currency = validateCreateCurrency(player, payload.currency) ?: return@execute
                if (!checkStartingPrice(player, payload.startingPrice)) return@execute
                val durationMs = resolveDurationMs(player, payload.durationIndex) ?: return@execute

                val party = Cobblemon.storage.getParty(player)
                val pc = Cobblemon.storage.getPC(player)
                var pokemon = party.find { it.uuid == payload.pokemonUuid }
                val fromParty = pokemon != null
                if (pokemon == null) pokemon = pc.find { it.uuid == payload.pokemonUuid }
                if (pokemon == null) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.not_found")))
                    return@execute
                }
                // 对战中不可拍卖（整个队伍）：战斗系统动态读队伍，抽走任何精灵都可能造成战斗内模型消失或变相复制
                if (com.shusheng.cobblemarket.market.BattleGuard.isPlayerInBattle(player.uuid)) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.in_battle")))
                    return@execute
                }
                // 队伍至少要留一只精灵
                if (fromParty && party.occupied() <= 1) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.party_last")))
                    return@execute
                }
                // 不可交易：官方 `Pokemon.tradeable = false` 的精灵（原版交换界面会锁住这只）。
                // ⚠ 我们这条路径必须同样遵守 —— 否则那个开关在我们这里形同虚设
                if (!pokemon.tradeable) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.trade.untradeable")))
                    return@execute
                }
                // 黑名单检查（照搬上架路径）；拦下时把**命中的那条规则**一并说清（见 RuleReasonText）
                val blacklisted = com.shusheng.cobblemarket.market.PokemonBlacklistState.get(server).findMatch(pokemon)
                if (blacklisted != null) {
                    val msg = com.shusheng.cobblemarket.market.RuleReasonText.blacklistBlocked(blacklisted)
                    sendToPlayer(player, MarketResultPayload(false, msg))
                    return@execute
                }
                // 携带物黑名单检查：拉黑的物品不允许随精灵上架（防绕过物品黑名单，与蛋交易联动同语义）
                val heldItem = pokemon.heldItem()
                val heldItemId = if (heldItem.isEmpty) null
                    else net.minecraft.registry.Registries.ITEM.getId(heldItem.item).toString()
                if (heldItemId != null && com.shusheng.cobblemarket.market.ItemBlacklistState.get(server)
                        .matches(heldItem, player.serverWorld.registryManager)
                ) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.blacklist.held_item_blocked")))
                    return@execute
                }
                // 价格限制：起拍价视为上架价格校验（形态照黑名单语义）+ 携带物规则合并。
                // ⚠ 规则**按拍卖自己的币种**取（2026-10-24）：主货币与 RP 各有一套。
                // pokemonLimit 顺带带回"决定上下限的那两条规则"——拦下时要把理由说清（见 RuleReasonText）
                val pokemonLimit = com.shusheng.cobblemarket.market.PokemonPriceLimitState.get(server)
                    .check(pokemon, currency)
                val bounds = pokemonLimit?.let { m ->
                    val itemBounds = if (heldItemId != null)
                        com.shusheng.cobblemarket.market.ItemPriceLimitState.get(server)
                            .getPriceBounds(heldItem, player.serverWorld.registryManager, currency)
                    else null
                    com.shusheng.cobblemarket.market.mergePriceBounds(m.bounds, itemBounds)
                }
                if (bounds != null) {
                    // 空区间 = 多条同档限价规则交叉锁死，任何价格都过不了校验：明确告知而不是轮流报上下限
                    if (bounds.isEmptyRange) {
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.price_limit.conflict"), retryable = true))
                        return@execute
                    }
                    // 携带物参与限价时用带说明的提示，玩家才知道总价里包含了携带物部分
                    if (bounds.min != null && payload.startingPrice < bounds.min) {
                        val key = if (heldItemId != null) "cobblemarket.auction.price_limit.held_below_min" else "cobblemarket.auction.price_limit.below_min"
                        val msg = com.shusheng.cobblemarket.market.RuleReasonText.priceLimit(
                            // 金额带**拍卖币种**的单位（RP 拍卖显示 RP 图标）
                            Text.translatable(key, CurrencyService.amountText(bounds.min, currency)),
                            pokemonLimit.minEntry
                        )
                        sendToPlayer(player, MarketResultPayload(false, msg, retryable = true))
                        return@execute
                    }
                    if (bounds.max != null && payload.startingPrice > bounds.max) {
                        val key = if (heldItemId != null) "cobblemarket.auction.price_limit.held_above_max" else "cobblemarket.auction.price_limit.above_max"
                        val msg = com.shusheng.cobblemarket.market.RuleReasonText.priceLimit(
                            Text.translatable(key, CurrencyService.amountText(bounds.max, currency)),
                            pokemonLimit.maxEntry
                        )
                        sendToPlayer(player, MarketResultPayload(false, msg, retryable = true))
                        return@execute
                    }
                }
                // 拍卖数量上限
                val maxAuctions = CobbleMarketConfig.maxAuctionsPerPlayer
                if (maxAuctions > 0 && AuctionState.get(server).countActiveBySeller(player.uuid) >= maxAuctions) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.max_active", maxAuctions)))
                    return@execute
                }

                // 先完成所有可能失败的操作（序列化 + 数据构建）
                val heldItemStack = pokemon.heldItem()
                val nbt = try {
                    pokemon.saveToNBT(player.serverWorld.registryManager, NbtCompound())
                } catch (e: Exception) {
                    CobbleMarket.LOGGER.error("Failed to serialize pokemon {} for auction by {}: {}", payload.pokemonUuid, player.uuid, e.message)
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.listing_failed")))
                    return@execute
                }
                val extra = buildAuctionExtra(pokemon, heldItemStack, player.serverWorld.registryManager)
                val now = System.currentTimeMillis()
                val auction = AuctionListing(
                    id = UUID.randomUUID(),
                    type = AuctionType.POKEMON,
                    sellerUuid = player.uuid,
                    sellerName = player.name.string,
                    pokemonNbt = nbt,
                    species = pokemon.species.name,
                    level = pokemon.level,
                    shiny = pokemon.shiny,
                    extraData = extra,
                    itemNbt = null,
                    count = 0,
                    startingPrice = payload.startingPrice,
                    minIncrement = if (payload.minIncrement > 0) payload.minIncrement else CobbleMarketConfig.auctionMinBidIncrement,
                    currentPrice = 0,
                    currentBidderUuid = null,
                    currentBidderName = "",
                    bids = mutableListOf(),
                    createdAt = now,
                    endsAt = now + durationMs,
                    status = com.shusheng.cobblemarket.market.AuctionStatus.ACTIVE,
                    returnedAt = null,
                    currency = currency
                )

                // 副作用阶段：移除精灵 → 入库
                val removed = try {
                    if (fromParty) party.remove(pokemon) else pc.remove(pokemon)
                } catch (e: Exception) {
                    CobbleMarket.LOGGER.error("Failed to remove pokemon {} for auction by {}: {}", payload.pokemonUuid, player.uuid, e.message)
                    false
                }
                if (!removed) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.listing_failed")))
                    return@execute
                }
                AuctionState.get(server).addAuction(auction)
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.auction.created")))
                broadcastEvent(server, "NEW", auctionToEntry(auction, server))
                announceAuction(server, auction)
                recordAuction(server, auction, TransactionType.ADD)
            }
        }

        registerC2S(CreateItemAuctionPayload.ID, CreateItemAuctionPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allowNotify(player, "create_item_auction", RequestThrottle.WRITE_INTERVAL_MS)) return@registerC2S
            val server = player.server
            server.execute {
                if (banBlocked(server, player)) return@execute
                if (auctionItemBlocked(player)) return@execute
                // 币种（创建类请求）：非法值拒绝 + RP 两道闸
                val currency = validateCreateCurrency(player, payload.currency) ?: return@execute
                if (!checkStartingPrice(player, payload.startingPrice)) return@execute
                val durationMs = resolveDurationMs(player, payload.durationIndex) ?: return@execute
                if (payload.count <= 0) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.not_found")))
                    return@execute
                }

                val main = player.inventory.main
                // 重建目标物品，以服务端重建的物品为准（不信任客户端 itemId/itemNbt 的一致性）
                // ➕ 有槽位时直接用清单栏该槽位的真实物品（Polymer 伪装物品的客户端 id 与服务端不同）
                val targetStack = payload.slot
                    .takeIf { it in 0 until main.size }
                    ?.let { main[it] }
                    ?.takeIf { !it.isEmpty }
                    ?.let { it.copy().apply { count = 1 } }
                    ?: ItemStack.fromNbtOrEmpty(player.serverWorld.registryManager, payload.itemNbt)
                if (targetStack.isEmpty) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.not_found")))
                    return@execute
                }
                val authoritativeItemId = Registries.ITEM.getId(targetStack.item).toString()
                // 蛋交易开关（默认关闭）：蛋走物品链路不经过精灵黑名单，需服主显式开启
                if (isEggItem(authoritativeItemId) && !com.shusheng.cobblemarket.config.CobbleMarketConfig.eggTradingEnabled) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.network.egg_trading_disabled"))
                    )
                    return@execute
                }
                if (com.shusheng.cobblemarket.market.ItemBlacklistState.get(server)
                        .matches(targetStack, player.serverWorld.registryManager)
                ) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.blacklist.item_blocked")))
                    return@execute
                }
                // 规则按**拍卖自己的币种**取（2026-10-24，与精灵侧、市场侧同一处理）
                val itemBounds = com.shusheng.cobblemarket.market.ItemPriceLimitState.get(server)
                    .getPriceBounds(targetStack, player.serverWorld.registryManager, currency)
                if (itemBounds != null) {
                    // 空区间 = 多条同档限价规则交叉锁死，任何价格都过不了校验：明确告知而不是轮流报上下限
                    if (itemBounds.isEmptyRange) {
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.price_limit.conflict"), retryable = true))
                        return@execute
                    }
                    // 价格限制是单价语义：拍卖起拍价为整组总价，下限/上限按数量换算
                    val minTotal = itemBounds.min?.toLong()?.times(payload.count)
                    val maxTotal = itemBounds.max?.toLong()?.times(payload.count)
                    if (minTotal != null && payload.startingPrice.toLong() < minTotal) {
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable(
                            "cobblemarket.auction.price_limit.below_min",
                            CurrencyService.amountText(minTotal, currency)
                        ), retryable = true))
                        return@execute
                    }
                    if (maxTotal != null && payload.startingPrice.toLong() > maxTotal) {
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable(
                            "cobblemarket.auction.price_limit.above_max",
                            CurrencyService.amountText(maxTotal, currency)
                        ), retryable = true))
                        return@execute
                    }
                }

                // 容器内容校验：黑名单/限价/蛋开关对容器内物品同样生效（防塞箱绕过）
                val containerReject = com.shusheng.cobblemarket.market.ContainerTradeCheck.check(targetStack, server)
                if (containerReject != null) {
                    sendToPlayer(player, MarketResultPayload(false, containerReject))
                    return@execute
                }

                val maxAuctions = CobbleMarketConfig.maxAuctionsPerPlayer
                if (maxAuctions > 0 && AuctionState.get(server).countActiveBySeller(player.uuid) >= maxAuctions) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.max_active", maxAuctions)))
                    return@execute
                }

                // main 已在上面（取 targetStack 时）定义
                var available = 0
                for (i in 0 until main.size) {
                    val stack = main[i]
                    if (itemsEqualForTrading(stack, targetStack)) available += stack.count
                }
                if (available < payload.count) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.not_found")))
                    return@execute
                }
                val listingNbt = try {
                    main.firstOrNull { itemsEqualForTrading(it, targetStack) }
                        ?.encode(player.serverWorld.registryManager) as? NbtCompound
                } catch (e: Exception) {
                    CobbleMarket.LOGGER.error("Failed to encode item stack for auction by {}: {}", player.uuid, e.message)
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.listing_failed")))
                    return@execute
                }
                if (listingNbt == null) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.not_found")))
                    return@execute
                }

                // 副作用阶段：扣物品（照搬上架路径）
                var remaining = payload.count
                for (i in 0 until main.size) {
                    val stack = main[i]
                    if (itemsEqualForTrading(stack, targetStack)) {
                        val r = minOf(remaining, stack.count)
                        val before = stack.count
                        stack.decrement(r)
                        // 按「实际扣掉多少」计，而不是「计划扣多少」：若外部模组在数据层拦截了
                        // decrement（静默不生效），实际扣减量为 0 → remaining 不减 → 最终触发下面的
                        // 防御性回滚，不会出现「挂单已入库但物品仍在背包」的虚增。
                        // ⚠ 钳在 [0, r]：静默失败时段 0；外部往该栈加物品时（before-count 可能为负）段 r
                        //   —— 后者保证与改动前行为一致（直接相减会把回滚量算成负数）。
                        remaining -= (before - stack.count).coerceIn(0, r)
                        if (remaining <= 0) break
                    }
                }
                if (remaining > 0) {
                    // 防御性校验：available 预检已保证足额，正常不可达；异常时退还已扣部分，绝不吞玩家物品
                    giveBackItem(targetStack.copyWithCount(payload.count - remaining), player)
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.listing_failed")))
                    return@execute
                }
                // 手动同步背包，确保客户端先收到背包更新、再收到上架结果（与上架路径一致）
                player.inventory.markDirty()
                player.currentScreenHandler.sendContentUpdates()
                val now = System.currentTimeMillis()
                val auction = AuctionListing(
                    id = UUID.randomUUID(),
                    type = AuctionType.ITEM,
                    sellerUuid = player.uuid,
                    sellerName = player.name.string,
                    pokemonNbt = null,
                    species = authoritativeItemId,
                    level = 0,
                    shiny = false,
                    extraData = emptyMap(),
                    itemNbt = listingNbt,
                    count = payload.count,
                    startingPrice = payload.startingPrice,
                    minIncrement = if (payload.minIncrement > 0) payload.minIncrement else CobbleMarketConfig.auctionMinBidIncrement,
                    currentPrice = 0,
                    currentBidderUuid = null,
                    currentBidderName = "",
                    bids = mutableListOf(),
                    createdAt = now,
                    endsAt = now + durationMs,
                    status = com.shusheng.cobblemarket.market.AuctionStatus.ACTIVE,
                    returnedAt = null,
                    currency = currency,
                    // 客户端 id 与服务端真实 id 不同（Polymer 伪装物品）时，额外存一份客户端视角的物品
                    // 用于列表显示；交易始终用 itemNbt（真实物品）
                    displayNbt = payload.itemNbt.takeIf { payload.itemId != authoritativeItemId }
                )
                AuctionState.get(server).addAuction(auction)
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.auction.created")))
                broadcastEvent(server, "NEW", auctionToEntry(auction, server))
                announceAuction(server, auction)
                recordAuction(server, auction, TransactionType.ADD)
            }
        }

        registerC2S(PlaceBidPayload.ID, PlaceBidPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allowNotify(player, "auction_bid", RequestThrottle.WRITE_INTERVAL_MS)) return@registerC2S
            val server = player.server
            server.execute {
                if (banBlocked(server, player)) return@execute
                if (marketBlocked(player)) return@execute
                settleAndBroadcast(server)
                val auction = AuctionState.get(server).getAuction(payload.auctionId)
                if (auction == null || !auction.isActive()) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.ended")))
                    return@execute
                }
                // 类型子开关（2026-10-25）：按**拍卖自身的类型**判，关闭后存量拍卖也不可出价
                if (auction.type == AuctionType.POKEMON) {
                    if (auctionPokemonBlocked(player)) return@execute
                } else if (auction.type == AuctionType.ITEM) {
                    if (auctionItemBlocked(player)) return@execute
                }
                // 到期即拒绝：不依赖 15 秒结算节流，防止过期出价被反狙击复活拍卖
                if (auction.endsAt <= System.currentTimeMillis()) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.ended")))
                    return@execute
                }
                if (auction.sellerUuid == player.uuid) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.cannot_bid_own")))
                    return@execute
                }
                // 物品拍卖治理即时生效：蛋交易开关关闭/物品黑名单拦截存量拍卖的出价（卖家可自行下架取回）
                if (auction.type == AuctionType.ITEM) {
                    if (isEggItem(auction.species) && !CobbleMarketConfig.eggTradingEnabled) {
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.egg_trading_disabled")))
                        return@execute
                    }
                    val auctionStack = auction.itemNbt?.let {
                        ItemStack.fromNbtOrEmpty(player.serverWorld.registryManager, it)
                    } ?: ItemStack.EMPTY
                    if (com.shusheng.cobblemarket.market.ItemBlacklistState.get(server)
                            .matches(auctionStack, player.serverWorld.registryManager)
                    ) {
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.blacklist.item_blocked")))
                        return@execute
                    }
                }
                // 精灵拍卖治理即时生效：存量精灵拍卖加入黑名单后拦截出价
                if (auction.type == AuctionType.POKEMON) {
                    val pokemon = try {
                        com.shusheng.cobblemarket.util.PokemonLoader.fromNbt(
                            player.serverWorld.registryManager,
                            auction.pokemonNbt ?: throw IllegalStateException("missing pokemonNbt")
                        )
                    } catch (e: Exception) {
                        CobbleMarket.LOGGER.warn("Failed to load pokemon NBT for auction {}: {}", auction.id, e.message)
                        sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.ended")))
                        return@execute
                    }
                    val blacklisted = com.shusheng.cobblemarket.market.PokemonBlacklistState.get(server).findMatch(pokemon)
                    if (blacklisted != null) {
                        val msg = com.shusheng.cobblemarket.market.RuleReasonText.blacklistBlocked(blacklisted)
                        sendToPlayer(player, MarketResultPayload(false, msg))
                        return@execute
                    }
                }
                if (payload.amount < auction.startingPrice || payload.amount <= auction.currentPrice) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.bid_too_low")))
                    return@execute
                }
                // 加价幅度（首笔出价只需 ≥ 起拍价）
                if (auction.currentPrice > 0 && payload.amount - auction.currentPrice < auction.minIncrement) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.bid_increment", CurrencyHandler.formatAmount(auction.minIncrement))))
                    return@execute
                }
                // 扣款与退款：
                // - 自己连续加价：只净扣差价（旧款即自己当前持有的出价，无需进出待领余额）
                // - 他人出价：全额扣款，前出价者退款进待领余额并通知
                //   （outbid 通知的"当前价"用新出价金额，currentPrice 在下方才更新）
                // ⚠ **买家侧币种闸**：出价买 RP 拍卖 = 把 RP 从买家转到卖家，正是「玩家间 RP 交易」
                //   开关要拦的那条后门。跟市场直购同一道闸（只拦创建不拦成交 = 后门照开）
                if (pointsGateBlocked(player, auction.currency)) return@execute
                val prevBidder = auction.currentBidderUuid
                val selfRebid = prevBidder == player.uuid && auction.currentPrice > 0
                val deductAmount = if (selfRebid) payload.amount - auction.currentPrice else payload.amount
                // ⚠ 扣款按**拍卖自己的币种**（绝不读请求）：RP 拍卖冻结的是 RP，不是主货币
                if (!CurrencyService.remove(player, auction.currency, deductAmount.toLong())) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.not_enough")))
                    return@execute
                }
                if (prevBidder != null && auction.currentPrice > 0 && !selfRebid) {
                    // 退款与扣款**同币种**（同取自拍卖对象）：主货币在线自动发放（背包满/离线留账，
                    // 离线登录自动领取）、RP 直接到账 —— 被超越的人可能离线，creditSeller 两条路都覆盖。
                    // 返回值 = 留在待收款余额的金额（部分=在线背包满、全留=离线或背包全满），据此选文案
                    val refundLeft = CurrencyService.creditSeller(server, prevBidder, auction.currency, auction.currentPrice.toLong())
                    val outbidText = when {
                        refundLeft <= 0L -> Text.translatable(
                            "cobblemarket.auction.outbid",
                            CurrencyService.amountText(payload.amount, auction.currency),
                            TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny)
                        )
                        refundLeft < auction.currentPrice -> Text.translatable(
                            "cobblemarket.auction.outbid_partial",
                            CurrencyService.amountText(payload.amount, auction.currency),
                            TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny),
                            CurrencyService.amountText(refundLeft, auction.currency)
                        )
                        else -> Text.translatable(
                            "cobblemarket.auction.outbid_pending",
                            CurrencyService.amountText(payload.amount, auction.currency),
                            TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny)
                        )
                    }.formatted(Formatting.YELLOW)
                    // 出价者离线则入队补发
                    com.shusheng.cobblemarket.market.OfflineMessageState.notify(server, prevBidder, outbidText)
                    // 被超越的人**在线**时补一声提示音（他多半正看着别的界面，光有聊天红字容易错过）
                    server.playerManager.getPlayer(prevBidder)?.let { sendSound(it, "auction_outbid") }
                }
                val now = System.currentTimeMillis()
                // 反狙击：结束前窗口内的出价延长结束时间
                val antiSnipeSeconds = CobbleMarketConfig.auctionAntiSnipeSeconds
                if (antiSnipeSeconds > 0 && auction.endsAt - now < antiSnipeSeconds * 1000L) {
                    auction.endsAt = now + antiSnipeSeconds * 1000L
                }
                auction.bids.add(AuctionBid(player.uuid, player.name.string, payload.amount, now))
                auction.currentPrice = payload.amount
                auction.currentBidderUuid = player.uuid
                auction.currentBidderName = player.name.string
                AuctionState.get(server).markModified()
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.auction.bid_placed")))
                broadcastEvent(server, "BID", auctionToEntry(auction, server))
                // 拍主在线 ⇒ 每次出价都通知（拍卖周期长，卖家不会一直盯着界面；2026-12-01 用户口径：
                // 只通知在线拍主 —— 离线不补发，上线看界面 / 等结算消息即可）。
                // 文案模板照拍主的结算通知：拍品名带色 + 金额金色（amountText）
                server.playerManager.getPlayer(auction.sellerUuid)?.let { seller ->
                    seller.sendMessage(
                        Text.translatable(
                            "cobblemarket.auction.new_bid_seller",
                            TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny),
                            CurrencyService.amountText(payload.amount, auction.currency)
                        ).formatted(Formatting.GREEN),
                        false
                    )
                    sendSound(seller, "auction_bid")
                }
            }
        }

        registerC2S(ForceCancelAuctionPayload.ID, ForceCancelAuctionPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allowNotify(player, "force_cancel_auction", RequestThrottle.WRITE_INTERVAL_MS)) return@registerC2S
            if (!MarketPermissions.has(player, MarketPermissions.AUCTION)) return@registerC2S
            val server = player.server
            server.execute {
                val state = AuctionState.get(server)
                val auction = state.getAuction(payload.auctionId)
                if (auction == null || !auction.isActive()) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.ended")))
                    return@execute
                }
                val bidder = auction.currentBidderUuid
                val bidAmount = auction.currentPrice
                val ok = state.forceCancel(server, auction)
                if (!ok) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.listing_failed")))
                    return@execute
                }
                // 通知卖家与出价者（离线则入队补发），广播 SETTLED 让全服列表同步移除
                com.shusheng.cobblemarket.market.OfflineMessageState.notify(
                    server, auction.sellerUuid,
                    Text.translatable("cobblemarket.auction.force_cancelled_seller",
                        TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny))
                        .formatted(Formatting.RED)
                )
                if (bidder != null && bidAmount > 0) {
                    // 退款去向按「实际到账情况」选文案（forceCancel 里 creditSeller 的结果记在拍卖上）：
                    // RP 直接回 RP 余额；主货币全额到账 / 部分留账（背包满）/ 全留（离线或背包全满）
                    val bidderSpecies = TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny)
                    val refundLeft = auction.lastCreditPending
                    val bidderText = when {
                        auction.currency == MarketCurrency.POINTS ->
                            Text.translatable("cobblemarket.auction.force_cancelled_bidder_points", bidderSpecies)
                        refundLeft <= 0L ->
                            Text.translatable("cobblemarket.auction.force_cancelled_bidder", bidderSpecies)
                        refundLeft < bidAmount ->
                            Text.translatable("cobblemarket.auction.force_cancelled_bidder_partial", bidderSpecies,
                                CurrencyService.amountText(refundLeft, auction.currency))
                        else ->
                            Text.translatable("cobblemarket.auction.force_cancelled_bidder_pending", bidderSpecies)
                    }.formatted(Formatting.RED)
                    com.shusheng.cobblemarket.market.OfflineMessageState.notify(server, bidder, bidderText)
                }
                // 强制下架用 CANCELLED 事件：客户端立即移除，不播 1.5 秒落槌动画（管理操作要干脆）
                broadcastEvent(server, "CANCELLED", auctionToEntry(auction, server))
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.auction.force_cancelled")))
                recordAuction(server, auction, TransactionType.CANCEL, "admin")
            }
        }
    }

    // ── 共享校验/广播 ──

    private fun banBlocked(server: MinecraftServer, player: net.minecraft.server.network.ServerPlayerEntity): Boolean {
        val now = System.currentTimeMillis()
        val banInfo = BanState.get(server).getBanInfo(player.uuid, now) ?: return false
        // 提示统一走 BanState.noticeText：Text 对象不拼串 ⇒ 按**客户端语言**渲染
        sendToPlayer(player, MarketResultPayload(false, BanState.noticeText(banInfo.expiresAt, banInfo.reason, now)))
        return true
    }

    private fun checkStartingPrice(player: net.minecraft.server.network.ServerPlayerEntity, startingPrice: Int): Boolean {
        if (startingPrice > 0) return true
        sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.invalid_price")))
        return false
    }

    private fun resolveDurationMs(player: net.minecraft.server.network.ServerPlayerEntity, durationIndex: Int): Long? {
        val options = CobbleMarketConfig.auctionDurationOptions
        if (options.isEmpty()) {
            sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.auction.no_duration")))
            return null
        }
        val minutes = options.getOrElse(durationIndex.coerceIn(0, options.size - 1)) { options.first() }
        return minutes * 60_000L
    }

    /** 结算到期拍卖并广播 SETTLED 事件（各数据请求入口调用，实现惰性结算） */
    fun settleAndBroadcast(server: MinecraftServer) {
        val settled = AuctionState.get(server).settleExpiredAuctions(server, System.currentTimeMillis())
        if (settled.isNotEmpty()) {
            // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
            com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
        }
        settled.forEach { auction ->
            broadcastEvent(server, "SETTLED", auctionToEntry(auction, server))
            // 成交落槌：定向发给卖家/赢家/所有出价参与者（在线的），无关玩家不打扰
            val related = mutableSetOf(auction.sellerUuid)
            auction.currentBidderUuid?.let { related.add(it) }
            auction.bids.forEach { related.add(it.bidderUuid) }
            related.forEach { uuid ->
                server.playerManager.getPlayer(uuid)?.let { p ->
                    sendToPlayer(p, AuctionSettleSoundPayload(auction.id))
                }
            }
            // 聊天通知：卖家（成交/流拍）+ 赢家（离线则入队补发）
            if (auction.status == com.shusheng.cobblemarket.market.AuctionStatus.SOLD) {
                // 手续费走**唯一入口**（与结算实扣同源）：卖家到手 = 成交价 - 手续费，
                // 消息里一并说明避免疑问；各算各的迟早与实扣对不上
                val fee = com.shusheng.cobblemarket.market.auctionFeeOf(server, auction, System.currentTimeMillis())
                val received = (auction.currentPrice - fee).toLong()
                // 卖家侧实际到账情况（结算时 creditSeller 的结果记在拍卖上）：
                // 全额到账（在线）/ 部分（背包满）/ 全留待收款（离线或背包全满，登录自动领取）
                val sellerLeft = auction.lastCreditPending
                val sellerSpecies = TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny)
                // 金额 + 单位按**拍卖自己的币种**（主货币 ₽ / RP 图标）
                val priceText = CurrencyService.amountText(auction.currentPrice.toLong(), auction.currency)
                val feeText = CurrencyService.amountText(fee.toLong(), auction.currency)
                val sellerText = when {
                    // RP 直接到账；主货币全额到账
                    auction.currency == MarketCurrency.POINTS || sellerLeft <= 0L ->
                        Text.translatable("cobblemarket.auction.settled_seller", sellerSpecies,
                            priceText, CurrencyService.amountText(received, auction.currency), feeText)
                    sellerLeft < received ->
                        Text.translatable("cobblemarket.auction.settled_seller_partial", sellerSpecies,
                            priceText, CurrencyService.amountText(received - sellerLeft, auction.currency),
                            feeText, CurrencyService.amountText(sellerLeft, auction.currency))
                    else ->
                        Text.translatable("cobblemarket.auction.settled_seller_pending", sellerSpecies,
                            priceText, CurrencyService.amountText(received, auction.currency), feeText)
                }.formatted(Formatting.GOLD)
                com.shusheng.cobblemarket.market.OfflineMessageState.notify(server, auction.sellerUuid, sellerText)
                auction.currentBidderUuid?.let { winnerUuid ->
                    com.shusheng.cobblemarket.market.OfflineMessageState.notify(
                        server, winnerUuid,
                        Text.translatable("cobblemarket.auction.settled_winner",
                            TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny))
                            .formatted(Formatting.GOLD)
                    )
                    // 赢家庆祝动画（在线者）：与落槌铃声同批发送，天然同步
                    if (auction.type == com.shusheng.cobblemarket.market.AuctionType.POKEMON) {
                        CelebrationNetwork.sendFromEntry(server, winnerUuid, auction.species, auction.shiny, auction.extraData, CelebrationSource.AUCTION)
                    } else {
                        // 物品拍卖：物品栈 NBT 与竞得数量都在拍卖记录里（数量按拍到的，不是上架总量）
                        auction.itemNbt?.let {
                            CelebrationNetwork.sendItem(server, winnerUuid, it, auction.count, CelebrationSource.AUCTION)
                        }
                    }
                }
                // 成交全服播报（与创建播报闭环：上架有人喊、成交有人喊；流拍/强制下架不播，2026-08-30 拍板）
                // 成交 CSV 记录在 AuctionState.settleExpiredAuctions 内已有，这里不重复记
                server.playerManager.playerList.forEach { it.sendMessage(settlementAnnouncement(auction)) }
            } else {
                com.shusheng.cobblemarket.market.OfflineMessageState.notify(
                    server, auction.sellerUuid,
                    Text.translatable("cobblemarket.auction.settled_unsold",
                        TypeTextColors.withShinyStar(auction.speciesText(), auction.shiny))
                        .formatted(Formatting.YELLOW)
                )
                recordAuction(server, auction, TransactionType.CANCEL, "unsold")
            }
        }
    }

    private fun broadcastEvent(server: MinecraftServer, event: String, entry: AuctionEntry?) {
        server.playerManager.playerList.forEach { p ->
            sendToPlayer(p, AuctionEventPayload(event, entry))
        }
    }

    private fun auctionListPayload(server: MinecraftServer, currency: MarketCurrency): AuctionListDataPayload =
        AuctionListDataPayload(
            AuctionState.get(server).getActiveAuctions()
                // 币种是拍卖自己的属性：一次只发一种 —— 两种币的价格不可比，混在一起
                // 排序（当前价）与比价就都失去意义
                .filter { it.currency == currency }
                .map { auctionToEntry(it, server) }
        )

    // 照搬 MarketNetwork.buildListingExtra（保持展示字段一致）
    private fun buildAuctionExtra(
        pokemon: com.cobblemon.mod.common.pokemon.Pokemon,
        heldItemStack: ItemStack,
        registryManager: net.minecraft.registry.RegistryWrapper.WrapperLookup
    ): Map<String, String> {
        val htIvs = pokemon.ivs.hyperTrainedIVs // 极限特训值表（-1 = 未特训）
        val extra = mutableMapOf(
            "speciesId" to pokemon.species.resourceIdentifier.toString(),
            "speciesName" to pokemon.species.translatedName.string,
            "speciesKey" to com.shusheng.cobblemarket.util.SpeciesText.translationKey(pokemon.species),
            "primaryType" to "cobblemon.type.${pokemon.primaryType.name.lowercase()}",
            // 太晶属性（官方字段 `Pokemon.teraType`）：**常驻下发** —— 理由见 MarketNetwork.buildListingExtra
            // 的同名键（别写回「只在 ≠ 主属性时才下发」，那条被用户否过）
            "teraType" to "cobblemon.type.${pokemon.teraType.id.path}",
            "ivsHp" to pokemon.ivs[com.cobblemon.mod.common.api.pokemon.stats.Stats.HP].toString(),
            "ivsAtk" to pokemon.ivs[com.cobblemon.mod.common.api.pokemon.stats.Stats.ATTACK].toString(),
            "ivsDef" to pokemon.ivs[com.cobblemon.mod.common.api.pokemon.stats.Stats.DEFENCE].toString(),
            "ivsSpAtk" to pokemon.ivs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_ATTACK].toString(),
            "ivsSpDef" to pokemon.ivs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_DEFENCE].toString(),
            "ivsSpd" to pokemon.ivs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPEED].toString(),
            "htHp" to (htIvs[com.cobblemon.mod.common.api.pokemon.stats.Stats.HP] ?: -1).toString(),
            "htAtk" to (htIvs[com.cobblemon.mod.common.api.pokemon.stats.Stats.ATTACK] ?: -1).toString(),
            "htDef" to (htIvs[com.cobblemon.mod.common.api.pokemon.stats.Stats.DEFENCE] ?: -1).toString(),
            "htSpAtk" to (htIvs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_ATTACK] ?: -1).toString(),
            "htSpDef" to (htIvs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_DEFENCE] ?: -1).toString(),
            "htSpd" to (htIvs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPEED] ?: -1).toString(),
            "evsHp" to pokemon.evs[com.cobblemon.mod.common.api.pokemon.stats.Stats.HP].toString(),
            "evsAtk" to pokemon.evs[com.cobblemon.mod.common.api.pokemon.stats.Stats.ATTACK].toString(),
            "evsDef" to pokemon.evs[com.cobblemon.mod.common.api.pokemon.stats.Stats.DEFENCE].toString(),
            "evsSpAtk" to pokemon.evs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_ATTACK].toString(),
            "evsSpDef" to pokemon.evs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_DEFENCE].toString(),
            "evsSpd" to pokemon.evs[com.cobblemon.mod.common.api.pokemon.stats.Stats.SPEED].toString(),
            "friendship" to pokemon.friendship.toString(),
            "nature" to "cobblemon.nature.${pokemon.effectiveNature.name.path}",
            // 原生性格（薄荷不改）：与 nature 不同 = 用过薄荷，客户端斜体显示
            "natureBase" to "cobblemon.nature.${pokemon.nature.name.path}",
            "ability" to "cobblemon.ability.${pokemon.ability.name}",
            "gender" to pokemon.gender.name,
            "ball" to "item.${pokemon.caughtBall.name.namespace}.${pokemon.caughtBall.name.path}",
            "ballItem" to pokemon.caughtBall.name.toString(),
            // 携带物：**总是**下发 —— 行信息 / 弹窗 / 图标 / 大图都要如实显示它带了什么。
            // 「精灵模型手里拿不拿」是另一回事，由 heldItemVisible 单独下发、客户端渲染模型时读
            //（用户 2026-09-26 拍板：隐藏只管模型；此前隐藏就整个不下发，交易信息凭空少一行）
            // heldItemNbt 仅在带组件时非空，客户端据此重建图标，否则只按 ID 建会丢附魔光效与自定义名
            "heldItemId" to if (heldItemStack.isEmpty) "" else Registries.ITEM.getId(heldItemStack.item).toString(),
            "heldItemNbt" to encodeHeldItemNbt(heldItemStack, registryManager),
            "heldItemVisible" to pokemon.heldItemVisible.toString(),
            "aspects" to pokemon.aspects.joinToString(","),
            "marks" to pokemon.marks.map { it.texture.toString() }.joinToString(","),
            // 证章翻译 key 列表（客户端本地翻译）：聊天悬停只画得了文字，纹理路径给不出名字。
            // 老存档没有这个键 = 空串 → 悬停里不显示证章行（只增不改，不需要迁移）
            "markKeys" to pokemon.marks.joinToString(",") { it.name },
            // 技能槽快照（4 个槽用「,」连接、空槽空串）：悬停窗技能块用，见 MoveText
            "moves" to com.shusheng.cobblemarket.util.MoveText.of(pokemon)
        )
        pokemon.secondaryType?.let { extra["secondaryType"] = "cobblemon.type.${it.name.lowercase()}" }
        return extra
    }

    // ── 拍卖全服聊天播报：上架播报 / 快结束播报共用同一套「名字 + [点击出价]」拼装 ──

    /** 拍品名：灰 `[` `]` + 名字（自带色：精灵属性色 / 物品稀有度色）+ 昵称 + 闪光前置金 ★。
     *  ⚠ 名字**不带下划线**：MC 里下划线的语义是「可点击」，而名字点了什么都不做（纯悬停出大图）。
     *  ⚠ 方括号与名字**平级**挂在空 literal 下 —— 带色的文字不能当父节点，否则名字会继承括号的灰色
     *    （颜色写在段自己身上，见 CLAUDE.md「名字带色、陪衬文字不设色、段落平级」） */
    private fun auctionNameText(auction: AuctionListing): Text {
        // styled/append 只在 MutableText 上，speciesText 返回 Text，先包一层 literal 再摆平级段
        val baseName: Text = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            // 名字后跟「（昵称）」（没有昵称则原样）—— ⚠ 必须留在这一层里：
            //   它连同方括号一起在下面 `peekableAuctionName` 的 clickEvent 覆盖范围内，鼠标停在昵称上照样出大图
            .append(
                com.shusheng.cobblemarket.util.PokemonNickname.withNickname(
                    auction.speciesText(),
                    com.shusheng.cobblemarket.util.PokemonNickname.fromNbt(auction.pokemonNbt)
                )
            )
            .append(Text.literal("]").formatted(Formatting.GRAY))
        return TypeTextColors.withShinyStar(baseName, auction.type == AuctionType.POKEMON && auction.shiny)
    }

    /**
     * 可悬停的拍品名：挂 `/cobblemarket auctionpeek <id>`（客户端那条是个**空分支**，点了什么都不做）。
     * 唯一用途是让 `ChatObjectPreview` 顺着 clickEvent 认出「鼠标下是哪场拍卖」⇒ 悬停出大图。
     * ⚠ **不能删**：识别全靠它，删了名字就悬停不出大图了（真能点的那条挂在 [点击出价] 上）。
     * ⚠ 名字与 [点击出价] **各挂各的点击**，别再合并成一层：一层覆盖两段的话，名字就变成「点了会打开出价界面」。
     *
     * @param trailingSpace 名字后是否带一个**也挂着识别指令**的空格：
     *   上架播报里名字后紧跟 [点击出价]，空格不挂指令的话鼠标从名字往右挪到按钮会**闪一下重出、并再叫一声**
     *   （2026-10-06 用户实测报出）；快结束播报里名字后面是普通文案（词条自带空格），传 false 免得双空格。
     */
    private fun peekableAuctionName(auction: AuctionListing, trailingSpace: Boolean = true): Text {
        val out = Text.literal("").append(auctionNameText(auction))
        if (trailingSpace) out.append(Text.literal(" "))
        return out.styled {
            it.withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, "/cobblemarket auctionpeek ${auction.id}"))
        }
    }

    /** 金色下划线的 [点击出价] 按钮：点击直达出价弹窗（`/cobblemarket auction <id> <币种>`） */
    private fun auctionBidButton(auction: AuctionListing): Text {
        val bidLabel = Text.translatable("cobblemarket.chat.bid_button").formatted(Formatting.GOLD, Formatting.UNDERLINE)
        return Text.literal("").append(bidLabel)
            .styled {
                // ⚠ **只挂点击、不挂悬停**（2026-09-29 用户拍板）：悬停详情改由客户端的自绘悬浮窗给
                //   （`ChatObjectPreview`）—— 原版那个灰框只能显示服务端拼的纯文本，长词条一行放不下、
                //   精灵更是画不了图标。`buildAnnouncementHover` 暂时留着（万一居中方案要回退），
                //   等用户验收后再决定删不删。
                // ⚠ 指令末尾的**币种参数是 1.3.0 的 RP 功能**（1.2.1 上没有）—— 上浮时保留它
                it.withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, "/cobblemarket auction ${auction.id} ${auction.currency.name}"))
            }
    }

    /** 「拍品名 + [点击出价]」组合（上架播报里 clickableName 的位置） */
    private fun auctionClickableName(auction: AuctionListing): Text =
        Text.literal("").append(peekableAuctionName(auction)).append(auctionBidButton(auction))

    /** 全服播报新拍品：拍品名可悬停出大图（客户端指令 `/cobblemarket auctionpeek <id>` —— 点了不做事）、
     *  金色 [点击出价] 按钮点击直达出价弹窗（客户端指令 `/cobblemarket auction <id> <币种>`）。
     *
     *  ⚠ **能点的用下划线、能悬停的用 `[]`**（2026-10-06 标记统一，见 `docs/hover_marker_unify_plan.md`）：
     *  名字只做悬停 ⇒ 用灰色 `[]` 框住、**不带下划线**；下划线只留给末尾那个真能点的 [点击出价]。
     *
     *  ⚠ 命令末尾**必须带上这场拍卖的币种**：界面一次只查一种货币，不带币种的话客户端只能先查主货币、
     *  找不到再换另一种（多一轮往返 + 等节流窗口），运气差就直接静默无反应。带币种则一次命中。
     *  客户端对多出来的这一段是容错的（悬停预览只取前两段，见 ChatObjectPreview）。 */
    private fun announceAuction(server: MinecraftServer, auction: AuctionListing) {
        // 金额与货币名恒金（聊天颜色模板）；主体蓝（2026-08-30 拍板），名字属性色/按钮/金额子样式优先于父级蓝
        // 金额 + 单位按**拍卖自己的币种**（主货币 ₽ / RP 图标，唯一落点在 CurrencyService.amountText）
        val priceText = CurrencyService.amountText(auction.startingPrice, auction.currency)
        // ⚠ 标签必须走词条：服务端拼的 Text 在客户端渲染时才翻译，硬编码中文会在英文端露出来
        //   （中括号与尾空格：词条含中括号（与 [点击出价] 等惯例一致），空格由这里补）
        val msg = Text.translatable("cobblemarket.chat.auction_tag").formatted(Formatting.GOLD)
            .append(Text.literal(" "))
            .append(
                Text.translatable(
                    "cobblemarket.chat.auction_announce",
                    PlayerNameText.of(auction.sellerName),
                    auctionClickableName(auction),
                    priceText
                ).formatted(Formatting.BLUE)
            )
        server.playerManager.playerList.forEach { it.sendMessage(msg) }
        // 屏幕顶部的上架通知（用户 2026-10-07 定）：**只发给别人** —— 上架者自己不发（他知道自己刚做了什么）。
        // ⚠ 精灵那几个字段直接从 `extraData` 取，与庆祝动画同一套口径（见 CelebrationNetwork.sendFromEntry）——
        //   别自己去解析 pokemonNbt，两处口径不一致的话，同一个形态在两边的表现会不一样。
        broadcastMarketNotice(
            server,
            MarketNoticePayload(
                isPokemon = auction.type == AuctionType.POKEMON,
                speciesId = auction.extraData["speciesId"] ?: auction.species,
                aspects = (auction.extraData["aspects"] ?: "").split(",").filter { it.isNotEmpty() },
                shiny = auction.shiny,
                heldItemNbt = auction.extraData["heldItemNbt"].orEmpty(),
                heldItemVisible = auction.extraData["heldItemVisible"] != "false",
                // 客户端视角物品优先：Polymer 伪装物品的真实 NBT 客户端重建为空 ⇒ 气泡没图标
                itemNbt = auction.displayNbt ?: auction.itemNbt,
                count = auction.count,
                fromAuction = true
            ),
            exceptUuid = auction.sellerUuid
        )
    }

    /**
     * 快结束全服聊天播报（2026-12-25）：按总时长比例由每秒扫描触发 —— 剩余 ≤ 1/2、≤ 1/5 时各一次
     * （`AuctionState.pollEndingNotice` 保证每阶段只播一次，反狙击延长不重播；≤5 分钟短档位整场不播）。
     * 发给全服在线玩家、**不含卖家**（他知道自己上架了什么）；有出价 →「当前价」、没人出价 →「起拍价」。
     * 拍品名悬停大图 / [点击出价] 与上架播报共用 [peekableAuctionName] / [auctionBidButton]，两处画法一致。
     */
    private fun announceAuctionEnding(server: MinecraftServer, auction: AuctionListing, now: Long) {
        val hasBid = auction.currentPrice > 0
        val priceText = CurrencyService.amountText(
            if (hasBid) auction.currentPrice else auction.startingPrice, auction.currency
        )
        // 剩余时间走统一入口（中英各自本地化；反狙击延长后的 endsAt 是实时的）
        val remaining = com.shusheng.cobblemarket.util.RemainingTime.text(
            auction.endsAt, "cobblemarket.auction.ending", now = now, localizedUnits = true
        )
        val msg = Text.translatable("cobblemarket.chat.auction_tag").formatted(Formatting.GOLD)
            .append(Text.literal(" "))
            .append(
                Text.translatable(
                    if (hasBid) "cobblemarket.chat.auction_ending_announce"
                    else "cobblemarket.chat.auction_ending_announce_no_bid",
                    PlayerNameText.of(auction.sellerName),
                    // 名字后面跟的是普通文案（词条自带空格）⇒ 不带尾随空格（那个空格只用于紧接 [点击出价] 的连续悬停）
                    peekableAuctionName(auction, trailingSpace = false),
                    remaining,
                    auctionBidButton(auction),
                    priceText
                ).formatted(Formatting.BLUE)
            )
        server.playerManager.playerList.forEach { p ->
            if (p.uuid != auction.sellerUuid) p.sendMessage(msg)
        }
    }

    /** 物品附魔词条行（提取逻辑共享 RecordDetail.enchantmentLevels）；
     *  NBT 键是 ID 形式（minecraft:fortune），翻译 key 需转点号（enchantment.minecraft.fortune） */
    private fun enchantmentLines(auction: AuctionListing): List<Text> =
        com.shusheng.cobblemarket.util.RecordDetail.enchantmentLevels(auction.itemNbt).map { (key, level) ->
            Text.translatable("enchantment.${key.replace(':', '.')}")
                .append(Text.literal(" ${romanNumeral(level)}"))
                .formatted(Formatting.AQUA)
        }

    /** 附魔等级罗马数字（原版惯例；超 10 直接阿拉伯数字） */
    private fun romanNumeral(v: Int): String = when (v) {
        1 -> "I"; 2 -> "II"; 3 -> "III"; 4 -> "IV"; 5 -> "V"
        6 -> "VI"; 7 -> "VII"; 8 -> "VIII"; 9 -> "IX"; 10 -> "X"
        else -> v.toString()
    }

    /** CSV 账本记录：创建=上架、成交=卖出（赢家为买家）、流拍/强制下架=下架（reason 区分）；与市场账本同库 */
    private fun recordAuction(server: MinecraftServer, auction: AuctionListing, type: TransactionType, reason: String? = null) {
        val category = if (auction.type == AuctionType.POKEMON) TransactionCategory.POKEMON else TransactionCategory.ITEM
        val detailBase = if (auction.type == AuctionType.POKEMON)
            RecordDetail.pokemon(auction.pokemonNbt, server, auction.extraData, auction.level, auction.shiny)
        else
            RecordDetail.item(auction.itemNbt, auction.count, server.registryManager)
        // 账本 fee 与实际扣费一致：走**唯一入口**（含按拍卖币种选费率、逾期翻倍、卡片折扣）
        val fee = if (type == TransactionType.PURCHASE)
            com.shusheng.cobblemarket.market.auctionFeeOf(server, auction, System.currentTimeMillis())
        else 0
        TransactionHistory.get(server).addRecord(TransactionRecord(
            timestamp = System.currentTimeMillis(),
            type = type,
            category = category,
            sellerUuid = auction.sellerUuid,
            sellerName = auction.sellerName,
            buyerUuid = if (type == TransactionType.PURCHASE) auction.currentBidderUuid else null,
            buyerName = if (type == TransactionType.PURCHASE) auction.currentBidderName else "",
            species = if (auction.type == AuctionType.POKEMON) (auction.extraData["speciesKey"] ?: auction.species) else auction.species,
            price = if (type == TransactionType.PURCHASE) auction.currentPrice else auction.startingPrice,
            fee = fee,
            currency = auction.currency,
            detail = if (reason != null) "$detailBase|reason=$reason" else detailBase,
            // 客户端视角物品（Polymer 伪装物品才有）：历史界面按它渲染正确名字
            displayNbt = auction.displayNbt
        ))
    }

    /** 成交全服播报：金 [拍卖] 标签 + 蓝主体 + 属性色名字（闪光带金★）+ 金金额——金币符号恒金铁律；
     *  名字不带点击（拍品已结束），纯展示 */
    private fun settlementAnnouncement(auction: AuctionListing): Text {
        // 名字本体已带色（见 AuctionListing.speciesText），闪光补前置金★；名字后跟「（昵称）」
        val nameText = TypeTextColors.withShinyStar(
            com.shusheng.cobblemarket.util.PokemonNickname.withNickname(
                auction.speciesText(),
                com.shusheng.cobblemarket.util.PokemonNickname.fromNbt(auction.pokemonNbt)
            ),
            auction.type == AuctionType.POKEMON && auction.shiny
        )
        // 金额 + 单位按**拍卖自己的币种**（成交播报同样不能写死主货币）
        val priceText = CurrencyService.amountText(auction.currentPrice, auction.currency)
        return Text.translatable("cobblemarket.chat.auction_tag").formatted(Formatting.GOLD)
            .append(Text.literal(" "))
            .append(Text.translatable("cobblemarket.chat.auction_sold_announce", PlayerNameText.of(auction.currentBidderName), priceText, nameText).formatted(Formatting.BLUE))
    }

    /** 聊天悬停里最多列几个证章名，其余折成「+N」。列表悬停窗那行图标能排 10 个
     *  （`EntryBadgeRenderer.MARKS_PER_ROW`），但这里是**文字**：证章名连着排开会被原版 tooltip
     *  自动折行，几十枚的精灵直接变成一屏竖条（2026-09-17 实测踩到）——只留开头几个收口。 */
    private const val MARKS_SHOWN = 3

    /** 悬浮详情（多行彩色文字，发出时为快照）：结构仿出价弹窗左列——名字行/属性/性格/特性/携带物/IV+EV 竖排六行，
     *  尾部拍卖信息（起拍价/最低加价/结束时间）；物品版 = 数量 + 拍卖信息 */
    private fun buildAnnouncementHover(auction: AuctionListing, server: MinecraftServer): Text {
        val lines = mutableListOf<Text>()
        if (auction.type == AuctionType.POKEMON) {
            val extra = auction.extraData
            // ⚠ 这里的 extra 是**挂单快照**（`auction.extraData`），不是 `auctionToEntry` 组装的那份
            //   ⇒ 极巨/OT 拿不到那份 Map，只能**同样从拍卖自带的完整 NBT 现读**（老拍卖也显示）
            val dyn = com.shusheng.cobblemarket.util.PokemonDynamax.fromNbt(auction.pokemonNbt)
            val otName = com.shusheng.cobblemarket.util.PokemonOT.fromNbt(auction.pokemonNbt, server)
            // 名字行：Lv + 性别 + 体型字母（名字本身在消息正文，这里补数值；聊天悬浮窗画不了纹理，体型用字母）
            val genderText = when (extra["gender"]) {
                "MALE" -> Text.translatable("cobblemarket.aspect.male")
                "FEMALE" -> Text.translatable("cobblemarket.aspect.female")
                else -> Text.literal("")
            }
            val sizeTag = PokemonSize.fromNbt(auction.pokemonNbt)
            val lvLine = Text.translatable("cobblemarket.gui.lv").append(Text.literal("${auction.level}"))
                .append(Text.literal(" "))
                .append(genderText)
                .append(
                    if (sizeTag.isEmpty()) Text.literal("")
                    else Text.literal((if (genderText.string.isEmpty()) "" else " ") + sizeTag)
                )
            lines.add(lvLine)
            // 属性行（主 + 副）：属性名按属性色着色，与出价弹窗一致
            val primaryType = extra["primaryType"] ?: ""
            val secondaryType = extra["secondaryType"] ?: ""
            lines.add(
                Text.translatable("cobblemarket.gui.tooltip_type").append(
                    if (primaryType.isNotEmpty())
                        Text.translatable(primaryType).styled { it.withColor(TypeTextColors.color(primaryType)) }
                    else Text.literal("-")
                ).append(
                    if (secondaryType.isNotEmpty())
                        Text.literal(" + ").append(
                            Text.translatable(secondaryType).styled { it.withColor(TypeTextColors.color(secondaryType)) })
                    else Text.literal("")
                ).append(
                    // 太晶属性：官方 `Pokemon.teraType` 默认 = 主属性 ⇒ 服务端只在 ≠ 主属性时才写这个键，
                    // 空串 = 整段不画（没装太晶附属模组时与以前完全一样）
                    extra["teraType"].orEmpty().takeIf { it.isNotEmpty() }?.let { tera ->
                        Text.translatable(
                            "cobblemarket.gui.tooltip_tera",
                            Text.translatable(tera).styled { it.withColor(TypeTextColors.color(tera)) }
                        )
                    } ?: Text.literal("")
                )
            )
            // 极巨行：属性行下面、有才显示（与各处界面走同一个组装入口）
            com.shusheng.cobblemarket.util.PokemonExtraLines.dynamax(dyn.gmaxFactor, dyn.dmaxLevel)
                ?.let { lines.add(it) }
            // 性格（薄荷生效值） / 特性 / 球种
            extra["nature"]?.takeIf { it.isNotEmpty() }?.let { lines.add(Text.translatable("cobblemarket.gui.tooltip_nature").append(Text.translatable(it))) }
            extra["ability"]?.takeIf { it.isNotEmpty() }?.let { lines.add(Text.translatable("cobblemarket.gui.tooltip_ability").append(Text.translatable(it))) }
            // 球名走**稀有度色**（与悬停窗 / 物品栏一致）：大师球在物品栏里是紫的（EPIC），
            // 直接念词条出来是白字 —— 2026-09-25 用户报这条聊天悬停没跟上
            //（悬停窗那条路 2026-09-20 就修过了，是同一个「同一只精灵两处不同色」的坑）
            extra["ball"]?.takeIf { it.isNotEmpty() }
                ?.let { lines.add(ItemNameText.ballLine(it, extra["ballItem"].orEmpty())) }
            // 携带物（有则一行）
            // 携带物名走稀有度色（与物品栏悬停一致）；extra 里只有 id 没有完整栈，用默认栈取稀有度
            extra["heldItemId"].orEmpty().takeIf { it.isNotEmpty() }
                ?.let { ItemNameText.rarityColoredNameById(it) }
                ?.let {
                    val line = Text.translatable("cobblemarket.gui.tooltip_held").append(it)
                    // 玩家把携带物设成「隐藏」时注明一句：模型上不显示它、而这里照常列出，
                    // 否则玩家会以为「明明带了东西却没显示」是数据错了（用户 2026-09-26）
                    if (extra["heldItemVisible"] == "false") {
                        line.append(Text.translatable("cobblemarket.gui.held_hidden").formatted(Formatting.GRAY))
                    }
                    lines.add(line)
                }
            // IV 段：标签 + 六行竖排（仿出价弹窗左列：stat:IV  EV:N，行色按属性色系，EV 红；聊天 16 色近似弹窗 ARGB）
            lines.add(Text.translatable("cobblemarket.gui.tooltip_ivs"))
            val hp = Text.literal(StatNames.HP)
            val atk = Text.literal(StatNames.ATK)
            val def = Text.literal(StatNames.DEF)
            val spa = Text.literal(StatNames.SP_ATK)
            val spd = Text.literal(StatNames.SP_DEF)
            val spe = Text.literal(StatNames.SPEED)
            fun ivLine(stat: Text, ivKey: String, evKey: String, color: Formatting): Text =
                Text.literal("  ").append(stat)
                    .append(Text.literal(": ${extra[ivKey]?.toIntOrNull() ?: 0}"))
                    .formatted(color) // 整段「stat:IV」同色（与弹窗行色一致，文字+数字都变色）
                    .append(Text.literal("  EV: ${extra[evKey]?.toIntOrNull() ?: 0}").formatted(Formatting.RED))
            lines.add(ivLine(hp, "ivsHp", "evsHp", Formatting.GREEN))
            lines.add(ivLine(atk, "ivsAtk", "evsAtk", Formatting.RED))
            lines.add(ivLine(def, "ivsDef", "evsDef", Formatting.GOLD))
            lines.add(ivLine(spa, "ivsSpAtk", "evsSpAtk", Formatting.BLUE))
            lines.add(ivLine(spd, "ivsSpDef", "evsSpDef", Formatting.GREEN))
            lines.add(ivLine(spe, "ivsSpd", "evsSpd", Formatting.LIGHT_PURPLE))
            // 亲密度（与出价弹窗一致：粉色，六项个体值下方）
            lines.add(
                Text.translatable("cobblemarket.gui.friendship", extra["friendship"]?.toIntOrNull() ?: 0)
                    .styled { it.withColor(0xFF99CC) }
            )
            // 初始训练家：亲密度下面（与各处界面同位置）
            com.shusheng.cobblemarket.util.PokemonExtraLines.originalTrainer(otName)
                ?.let { lines.add(it) }
            // 技能（亲密度下方）：两行、一行两个 —— 与悬停窗**同源**（MoveText.rows，词条由客户端本地翻译）。
            // ⚠ 聊天悬停是纯文本、画不了分割线，所以这里只补两行技能（本 hover 其余段落也都没有分割线）；
            // 空行直接跳过，免得聊天工具提示里多出空档
            com.shusheng.cobblemarket.util.MoveText
                .rows(com.shusheng.cobblemarket.util.MoveText.resolve(extra["moves"], auction.pokemonNbt))
                .forEach { row -> if (row.string.isNotEmpty()) lines.add(row) }
            // 证章（技能块下方）：与列表悬停窗、分享播报同一位置。分隔符也走词条，
            // 客户端本地翻译（服务端语言 ≠ 客户端语言，这里拼的中文顿号在英文端会很怪）
            val markKeys = extra["markKeys"].orEmpty().split(",").filter { it.isNotBlank() }
            if (markKeys.isNotEmpty()) {
                val shown = markKeys.take(MARKS_SHOWN)
                var marksValue: net.minecraft.text.MutableText = Text.literal("")
                shown.forEachIndexed { i, key ->
                    if (i > 0) marksValue = marksValue.append(Text.translatable("cobblemarket.gui.marks_sep"))
                    marksValue = marksValue.append(Text.translatable(key))
                }
                val rest = markKeys.size - shown.size
                if (rest > 0) marksValue = marksValue.append(Text.literal(" +$rest"))
                lines.add(Text.translatable("cobblemarket.gui.tooltip_marks").append(marksValue))
            }
        } else {
            lines.add(Text.translatable("cobblemarket.auction.count").append(Text.literal("${auction.count}")))
            // 附魔词条行（原版 tooltip 同款：附魔名 + 罗马等级，AQUA 色）
            lines.addAll(enchantmentLines(auction))
        }
        // 价格两行：标签 + 金色千分位金额 + 金色货币名（与出价界面/管理端同款）
        lines.add(
            Text.translatable("cobblemarket.auction.starting_price_label").append(
                CurrencyService.amountText(auction.startingPrice, auction.currency))
        )
        lines.add(
            Text.translatable("cobblemarket.auction.min_increment_label").append(
                CurrencyService.amountText(auction.minIncrement, auction.currency))
        )
        // 结束时间与拍卖场界面**同一口径**（此前这里自成一派：「结束时间719分钟」，既没冒号格式也不同）。
        // ⚠ 这是发消息那一刻的快照，不是实时值 —— 挂单后续被反狙击延长也不会刷新
        lines.add(Text.translatable("cobblemarket.auction.ends").append(
            com.shusheng.cobblemarket.util.RemainingTime.text(auction.endsAt, "cobblemarket.auction.ending")))
        var hover: net.minecraft.text.MutableText = Text.literal("")
        lines.forEachIndexed { i, line ->
            hover = hover.append(line)
            if (i < lines.size - 1) hover = hover.append(Text.literal("\n"))
        }
        return hover
    }
}
