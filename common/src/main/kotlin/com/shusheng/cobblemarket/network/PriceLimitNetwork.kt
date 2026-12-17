package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.market.ItemPriceLimitEntry
import com.shusheng.cobblemarket.market.ItemPriceLimitState
import com.shusheng.cobblemarket.market.PokemonBlacklistEntry
import com.shusheng.cobblemarket.market.PokemonPriceLimitEntry
import com.shusheng.cobblemarket.market.PokemonPriceLimitState
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer

import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import net.minecraft.registry.Registries
import net.minecraft.text.Text
import net.minecraft.util.Formatting

// ── DTO 序列化 ──

fun PokemonPriceLimitEntry.write(buf: PacketByteBuf) {
    buf.writeString(speciesId)
    buf.writeInt(vCount)
    buf.writeInt(shinyFilter)
    buf.writeVarInt(aspects.size); aspects.forEach { buf.writeString(it) }
    buf.writeBoolean(minPrice != null); minPrice?.let { buf.writeInt(it) }
    buf.writeBoolean(maxPrice != null); maxPrice?.let { buf.writeInt(it) }
    buf.writeInt(htFilter)
    // ⚠ **别漏**：条目有**两套**序列化 —— 存档那套（PokemonPriceLimitState 里）和**下发客户端**这套。
    //   只改一处的话，存档里明明存上了、界面却永远显示空（同黑名单，2026-09-28 排到的）
    buf.writeVarInt(variantAspects.size); variantAspects.forEach { buf.writeString(it) }
    // 币种：**末尾追加**（payload 顺序铁律）；读写顺序一一对应
    buf.writeString(currency.name)
}

fun readPokemonPriceLimitEntry(buf: PacketByteBuf) = PokemonPriceLimitEntry(
    speciesId = buf.readString(),
    vCount = buf.readInt(),
    shinyFilter = buf.readInt(),
    aspects = (0 until buf.readVarInt()).map { buf.readString() },
    minPrice = if (buf.readBoolean()) buf.readInt() else null,
    maxPrice = if (buf.readBoolean()) buf.readInt() else null,
    htFilter = buf.readInt(),
    // ⚠ 读端顺序必须与上面 `write` **一一对应**
    variantAspects = (0 until buf.readVarInt()).map { buf.readString() },
    currency = MarketCurrency.fromStored(buf.readString())
)

fun ItemPriceLimitEntry.write(buf: PacketByteBuf) {
    buf.writeString(itemId)
    buf.writeNbt(componentsSpec)
    buf.writeBoolean(minPrice != null); minPrice?.let { buf.writeInt(it) }
    buf.writeBoolean(maxPrice != null); maxPrice?.let { buf.writeInt(it) }
    // 币种：末尾追加
    buf.writeString(currency.name)
}

fun readItemPriceLimitEntry(buf: PacketByteBuf) = ItemPriceLimitEntry(
    itemId = buf.readString(),
    componentsSpec = buf.readNbt(),
    minPrice = if (buf.readBoolean()) buf.readInt() else null,
    maxPrice = if (buf.readBoolean()) buf.readInt() else null,
    currency = MarketCurrency.fromStored(buf.readString())
)

// ── C2S: 请求精灵价格限制 ──

class RequestPokemonPriceLimitPayload : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestPokemonPriceLimitPayload>(CobbleMarket.id("request_pokemon_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, RequestPokemonPriceLimitPayload> = PacketCodec.of(
            { _, b -> b.writeInt(0) },
            { b -> b.readInt(); RequestPokemonPriceLimitPayload() }
        )
    }
}

// ── C2S: 添加精灵价格限制（speciesId 空 = 全部精灵；同组合重复添加 = 覆盖） ──

data class AddPokemonPriceLimitPayload(
    val speciesId: String,
    val vCount: Int,
    val shinyFilter: Int,
    val minPrice: Int?,
    val maxPrice: Int?,
    val aspects: List<String>,
    // 编辑语义：非空 = 替换原条目（先删旧再插新），null = 新增
    val original: PokemonPriceLimitEntry?,
    // 特训限定：0 = 不限，1 = 仅特训，2 = 不含特训
    val htFilter: Int,
    // 变体限定（species feature，多选）—— ⚠ 追加末尾、读写顺序一一对应（payload 顺序铁律）
    val variantAspects: List<String>,
    /** 规则币种（`PRIMARY` / `POINTS`）；非法值由 handler 用 `fromRequest` 拒绝 */
    val currency: String = MarketCurrency.PRIMARY.name
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AddPokemonPriceLimitPayload>(CobbleMarket.id("add_pokemon_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, AddPokemonPriceLimitPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.speciesId)
                b.writeInt(p.vCount)
                b.writeInt(p.shinyFilter)
                b.writeVarInt(p.aspects.size); p.aspects.forEach { b.writeString(it) }
                b.writeBoolean(p.minPrice != null); p.minPrice?.let { b.writeInt(it) }
                b.writeBoolean(p.maxPrice != null); p.maxPrice?.let { b.writeInt(it) }
                b.writeBoolean(p.original != null); p.original?.write(b)
                b.writeInt(p.htFilter)
                b.writeVarInt(p.variantAspects.size); p.variantAspects.forEach { b.writeString(it) }
                b.writeString(p.currency)
            },
            // ⚠ 读端字段顺序必须与写端一一对应（payload 顺序铁律）
            { b ->
                AddPokemonPriceLimitPayload(
                    speciesId = b.readString(),
                    vCount = b.readInt(),
                    shinyFilter = b.readInt(),
                    aspects = (0 until b.readVarInt()).map { b.readString() },
                    minPrice = if (b.readBoolean()) b.readInt() else null,
                    maxPrice = if (b.readBoolean()) b.readInt() else null,
                    original = if (b.readBoolean()) readPokemonPriceLimitEntry(b) else null,
                    htFilter = b.readInt(),
                    variantAspects = (0 until b.readVarInt()).map { b.readString() },
                    currency = b.readString()
                )
            }
        )
    }
}

// ── C2S: 删除精灵价格限制 ──

data class RemovePokemonPriceLimitPayload(
    val speciesId: String, val vCount: Int, val shinyFilter: Int,
    val aspects: List<String>, val htFilter: Int, val variantAspects: List<String>,
    /** 规则币种（同一条规则的主货币 / RP 两条要分别删） */
    val currency: String = MarketCurrency.PRIMARY.name
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RemovePokemonPriceLimitPayload>(CobbleMarket.id("remove_pokemon_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, RemovePokemonPriceLimitPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.speciesId); b.writeInt(p.vCount); b.writeInt(p.shinyFilter)
                b.writeVarInt(p.aspects.size); p.aspects.forEach { b.writeString(it) }
                b.writeInt(p.htFilter)
                b.writeVarInt(p.variantAspects.size); p.variantAspects.forEach { b.writeString(it) }
                b.writeString(p.currency)
            },
            { b ->
                RemovePokemonPriceLimitPayload(
                    b.readString(), b.readInt(), b.readInt(),
                    (0 until b.readVarInt()).map { b.readString() },
                    b.readInt(),
                    (0 until b.readVarInt()).map { b.readString() },
                    b.readString()
                )
            }
        )
    }
}

// ── S2C: 精灵价格限制列表 ──

data class PokemonPriceLimitDataPayload(val entries: List<PokemonPriceLimitEntry>) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<PokemonPriceLimitDataPayload>(CobbleMarket.id("pokemon_price_limit_data"))
        val CODEC: PacketCodec<PacketByteBuf, PokemonPriceLimitDataPayload> = PacketCodec.of(
            { p, b -> b.writeVarInt(p.entries.size); p.entries.forEach { it.write(b) } },
            { b -> PokemonPriceLimitDataPayload((0 until b.readVarInt()).map { readPokemonPriceLimitEntry(b) }) }
        )
    }
}

// ── C2S: 请求物品价格限制 ──

class RequestItemPriceLimitPayload : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestItemPriceLimitPayload>(CobbleMarket.id("request_item_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, RequestItemPriceLimitPayload> = PacketCodec.of(
            { _, b -> b.writeInt(0) },
            { b -> b.readInt(); RequestItemPriceLimitPayload() }
        )
    }
}

// ── C2S: 添加物品价格限制（同物品重复添加 = 覆盖） ──

data class AddItemPriceLimitPayload(
    val itemName: String,
    // 具体变体的组件快照（搜索选中变体时非空）；null = 整个物品（所有变体）
    val componentsSpec: net.minecraft.nbt.NbtCompound? = null,
    val minPrice: Int?,
    val maxPrice: Int?,
    // 编辑语义：非空 = 替换原条目（先删旧再插新），null = 新增
    val originalItemId: String?,
    val originalComponentsSpec: net.minecraft.nbt.NbtCompound?,
    /** 规则币种（`PRIMARY` / `POINTS`）；非法值由 handler 用 `fromRequest` 拒绝 */
    val currency: String = MarketCurrency.PRIMARY.name,
    /** 编辑时**原条目**的币种（用于把旧规则从它自己的币种里删掉） */
    val originalCurrency: String? = null
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AddItemPriceLimitPayload>(CobbleMarket.id("add_item_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, AddItemPriceLimitPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.itemName)
                b.writeNbt(p.componentsSpec)
                b.writeBoolean(p.minPrice != null); p.minPrice?.let { b.writeInt(it) }
                b.writeBoolean(p.maxPrice != null); p.maxPrice?.let { b.writeInt(it) }
                b.writeBoolean(p.originalItemId != null); p.originalItemId?.let { b.writeString(it) }
                b.writeNbt(p.originalComponentsSpec)
                b.writeString(p.currency)
                b.writeBoolean(p.originalCurrency != null); p.originalCurrency?.let { b.writeString(it) }
            },
            { b ->
                AddItemPriceLimitPayload(
                    itemName = b.readString(),
                    componentsSpec = b.readNbt(),
                    minPrice = if (b.readBoolean()) b.readInt() else null,
                    maxPrice = if (b.readBoolean()) b.readInt() else null,
                    originalItemId = if (b.readBoolean()) b.readString() else null,
                    originalComponentsSpec = b.readNbt(),
                    currency = b.readString(),
                    originalCurrency = if (b.readBoolean()) b.readString() else null
                )
            }
        )
    }
}

// ── C2S: 添加手持物品价格限制（服务端读主手物品提取组件快照，不信任客户端传输） ──

data class AddHeldItemPriceLimitPayload(
    val minPrice: Int?,
    val maxPrice: Int?,
    /** 规则币种；非法值由 handler 用 `fromRequest` 拒绝 */
    val currency: String = MarketCurrency.PRIMARY.name
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<AddHeldItemPriceLimitPayload>(CobbleMarket.id("add_held_item_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, AddHeldItemPriceLimitPayload> = PacketCodec.of(
            { p, b ->
                b.writeBoolean(p.minPrice != null); p.minPrice?.let { b.writeInt(it) }
                b.writeBoolean(p.maxPrice != null); p.maxPrice?.let { b.writeInt(it) }
                b.writeString(p.currency)
            },
            { b ->
                AddHeldItemPriceLimitPayload(
                    if (b.readBoolean()) b.readInt() else null,
                    if (b.readBoolean()) b.readInt() else null,
                    b.readString()
                )
            }
        )
    }
}

// ── C2S: 删除物品价格限制 ──

data class RemoveItemPriceLimitPayload(
    val itemId: String,
    val componentsSpec: net.minecraft.nbt.NbtCompound?,
    /** 规则币种（同一条规则的主货币 / RP 两条要分别删） */
    val currency: String = MarketCurrency.PRIMARY.name
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RemoveItemPriceLimitPayload>(CobbleMarket.id("remove_item_price_limit"))
        val CODEC: PacketCodec<PacketByteBuf, RemoveItemPriceLimitPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.itemId); b.writeNbt(p.componentsSpec); b.writeString(p.currency) },
            { b -> RemoveItemPriceLimitPayload(b.readString(), b.readNbt(), b.readString()) }
        )
    }
}

// ── S2C: 物品价格限制列表 ──

data class ItemPriceLimitDataPayload(val entries: List<ItemPriceLimitEntry>) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<ItemPriceLimitDataPayload>(CobbleMarket.id("item_price_limit_data"))
        val CODEC: PacketCodec<PacketByteBuf, ItemPriceLimitDataPayload> = PacketCodec.of(
            { p, b -> b.writeVarInt(p.entries.size); p.entries.forEach { it.write(b) } },
            { b -> ItemPriceLimitDataPayload((0 until b.readVarInt()).map { readItemPriceLimitEntry(b) }) }
        )
    }
}

object PriceLimitNetwork {

    fun register() {
        registerS2CType(PokemonPriceLimitDataPayload.ID, PokemonPriceLimitDataPayload.CODEC)
        registerS2CType(ItemPriceLimitDataPayload.ID, ItemPriceLimitDataPayload.CODEC)

        registerC2S(RequestPokemonPriceLimitPayload.ID, RequestPokemonPriceLimitPayload.CODEC) { _, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                val entries = PokemonPriceLimitState.get(server).getAll()
                sendToPlayer(player, PokemonPriceLimitDataPayload(entries.reversed()))
            }
        }

        registerC2S(AddPokemonPriceLimitPayload.ID, AddPokemonPriceLimitPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                val vCount = payload.vCount.coerceIn(-1, PokemonPriceLimitState.V_COUNT_RANGE.last)
                val shinyFilter = payload.shinyFilter.coerceIn(
                    PokemonPriceLimitEntry.SHINY_ANY, PokemonPriceLimitEntry.SHINY_YES)
                // 价格合法性：单侧可空，填写时必须为正；min > max 的规则没有任何建设性用途，直接拒绝
                val minPrice = payload.minPrice
                val maxPrice = payload.maxPrice
                if ((minPrice != null && minPrice <= 0) || (maxPrice != null && maxPrice <= 0)) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.invalid_price").formatted(Formatting.RED), false)
                    sendResultSound(player, false)   // 被拒也要有听觉反馈（此前只有聊天栏红字）
                    return@execute
                }
                if (minPrice != null && maxPrice != null && minPrice > maxPrice) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.invalid_range").formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                // 物种留空 = 全部精灵；非空时解析为权威 ID
                val speciesId = if (payload.speciesId.isBlank()) {
                    ""
                } else {
                    com.shusheng.cobblemarket.util.SpeciesText.resolveByNameOrId(payload.speciesId)
                        ?: run {
                            player.sendMessage(
                                Text.translatable("cobblemarket.blacklist.not_found").formatted(Formatting.RED), false)
                            sendResultSound(player, false)
                            return@execute
                        }
                }
                val state = PokemonPriceLimitState.get(server)
                // 形态列表上限（同求购单/黑名单）：恶意/异常输入不随条目持久化膨胀
                // 变体列表上限：同上，恶意客户端塞海量 aspect 会随条目持久化并全服广播
                // ⚠ 提示词**别复用 blacklist.not_found**（那是"找不到物种"）—— 服主会跑去改物种
                if (payload.variantAspects.size > PokemonBlacklistEntry.MAX_ASPECTS) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.rule.too_many_aspects", PokemonBlacklistEntry.MAX_ASPECTS)
                            .formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                if (payload.aspects.size > PokemonBlacklistEntry.MAX_ASPECTS) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.rule.too_many_aspects", PokemonBlacklistEntry.MAX_ASPECTS)
                            .formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                // 编辑语义：替换原条目（改了形态/物种/V 数/闪光/特训/币种等 key 字段时，旧条目不再残留）
                // ⚠ 旧条目要从**它自己的币种**里删（编辑时允许切币种）
                payload.original?.let {
                    state.remove(
                        it.speciesId, it.vCount, it.shinyFilter, it.aspects, it.htFilter,
                        it.variantAspects, it.currency
                    )
                }
                state.add(
                    PokemonPriceLimitEntry(
                        speciesId, vCount, shinyFilter, minPrice, maxPrice, payload.aspects,
                        payload.htFilter.coerceIn(PokemonPriceLimitEntry.HT_ANY, PokemonPriceLimitEntry.HT_NONE),
                        // ⚠ 与**读档侧同口径**：剔掉退役的「全部变体」哨兵（留着它这条规则会永不命中）
                        payload.variantAspects.filter { it != PokemonPriceLimitEntry.LEGACY_ALL_VARIANTS },
                        // 管理端请求：非法币种按主货币兜底（仅影响规则归属，不涉及资产）
                        MarketCurrency.fromStored(payload.currency)
                    )
                )
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendResultSound(player)   // 添加成功反馈（管理操作不回结果包，只给音效）
                val entries = PokemonPriceLimitState.get(server).getAll()
                sendToPlayer(player, PokemonPriceLimitDataPayload(entries.reversed()))
            }
        }

        registerC2S(RemovePokemonPriceLimitPayload.ID, RemovePokemonPriceLimitPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                // ⚠ 只在真的删掉时才落盘：remove 没匹配到条目不标脏，无条件 requestSave 会让
                //   save() 空跑（不写文件、mtime 不变）→ mtime 校验误报「市场数据保存失败」
                if (PokemonPriceLimitState.get(server).remove(
                        payload.speciesId, payload.vCount, payload.shinyFilter, payload.aspects,
                        payload.htFilter, payload.variantAspects, MarketCurrency.fromStored(payload.currency)
                    )
                ) {
                    com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                }
                sendResultSound(player)   // 删除成功反馈
                val entries = PokemonPriceLimitState.get(server).getAll()
                sendToPlayer(player, PokemonPriceLimitDataPayload(entries.reversed()))
            }
        }

        registerC2S(RequestItemPriceLimitPayload.ID, RequestItemPriceLimitPayload.CODEC) { _, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                val entries = ItemPriceLimitState.get(server).getAll()
                sendToPlayer(player, ItemPriceLimitDataPayload(entries.reversed()))
            }
        }

        registerC2S(AddItemPriceLimitPayload.ID, AddItemPriceLimitPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                val minPrice = payload.minPrice
                val maxPrice = payload.maxPrice
                if ((minPrice != null && minPrice <= 0) || (maxPrice != null && maxPrice <= 0)) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.invalid_price").formatted(Formatting.RED), false)
                    sendResultSound(player, false)   // 被拒也要有听觉反馈（此前只有聊天栏红字）
                    return@execute
                }
                if (minPrice != null && maxPrice != null && minPrice > maxPrice) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.invalid_range").formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                val itemId = resolveItemId(payload.itemName)
                if (itemId == null) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.blacklist.item_not_found").formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                val state = ItemPriceLimitState.get(server)
                // 编辑语义：替换原条目（改选了物品 / 切了币种时，旧条目不再残留）
                // ⚠ 旧条目从**它自己的币种**里删（编辑时允许切币种）
                val currency = MarketCurrency.fromStored(payload.currency)
                payload.originalItemId?.let {
                    state.remove(
                        it, payload.originalComponentsSpec,
                        payload.originalCurrency?.let(MarketCurrency::fromStored) ?: currency
                    )
                }
                state.add(
                    ItemPriceLimitEntry(
                        itemId = itemId,
                        // 搜索路径的变体条目：客户端传组件快照，服务端重建后重新提取白名单组件（不盲信）
                        componentsSpec = com.shusheng.cobblemarket.market.ItemRuleComponents.sanitizeSpec(
                            itemId, payload.componentsSpec, player.serverWorld.registryManager
                        ),
                        minPrice = minPrice,
                        maxPrice = maxPrice,
                        currency = currency
                    )
                )
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendResultSound(player)   // 添加成功反馈（管理操作不回结果包，只给音效）
                val entries = ItemPriceLimitState.get(server).getAll()
                sendToPlayer(player, ItemPriceLimitDataPayload(entries.reversed()))
            }
        }

        registerC2S(AddHeldItemPriceLimitPayload.ID, AddHeldItemPriceLimitPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                val minPrice = payload.minPrice
                val maxPrice = payload.maxPrice
                if ((minPrice != null && minPrice <= 0) || (maxPrice != null && maxPrice <= 0)) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.invalid_price").formatted(Formatting.RED), false)
                    sendResultSound(player, false)   // 被拒也要有听觉反馈（此前只有聊天栏红字）
                    return@execute
                }
                if (minPrice != null && maxPrice != null && minPrice > maxPrice) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.invalid_range").formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                val heldStack = player.mainHandStack.copy()
                if (heldStack.isEmpty) {
                    player.sendMessage(
                        Text.translatable("cobblemarket.price_limit.held_item_empty").formatted(Formatting.RED), false)
                    sendResultSound(player, false)
                    return@execute
                }
                val state = ItemPriceLimitState.get(server)
                state.add(
                    ItemPriceLimitEntry(
                        itemId = net.minecraft.registry.Registries.ITEM.getId(heldStack.item).toString(),
                        componentsSpec = com.shusheng.cobblemarket.market.ItemRuleComponents.extractSpec(heldStack, player.serverWorld.registryManager),
                        minPrice = minPrice,
                        maxPrice = maxPrice,
                        currency = MarketCurrency.fromStored(payload.currency)
                    )
                )
                // 交易后强制落盘（防杀进程/崩溃蒸发，见 PersistHelper）
                com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                sendResultSound(player)   // 添加成功反馈
                val entries = ItemPriceLimitState.get(server).getAll()
                sendToPlayer(player, ItemPriceLimitDataPayload(entries.reversed()))
            }
        }

        registerC2S(RemoveItemPriceLimitPayload.ID, RemoveItemPriceLimitPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.PRICE_LIMIT)) return@registerC2S
            val server = player.server
            server.execute {
                // ⚠ 只在真的删掉时才落盘：remove 没匹配到条目不标脏，无条件 requestSave 会让
                //   save() 空跑（不写文件、mtime 不变）→ mtime 校验误报「市场数据保存失败」
                if (ItemPriceLimitState.get(server).remove(
                        payload.itemId, payload.componentsSpec, MarketCurrency.fromStored(payload.currency)
                    )
                ) {
                    com.shusheng.cobblemarket.util.PersistHelper.requestSave(server)
                }
                sendResultSound(player)   // 删除成功反馈
                val entries = ItemPriceLimitState.get(server).getAll()
                sendToPlayer(player, ItemPriceLimitDataPayload(entries.reversed()))
            }
        }
    }

    // 与物品黑名单一致的解析语义：ID 路径精确 > 翻译名精确 > 翻译名包含
    private fun resolveItemId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains(":")) return trimmed
        val lower = trimmed.lowercase().replace(" ", "_")
        Registries.ITEM.forEach { item ->
            val id = Registries.ITEM.getId(item)
            if (id.path == lower) return id.toString()
        }
        Registries.ITEM.forEach { item ->
            val id = Registries.ITEM.getId(item)
            if (item.name.string == trimmed) return id.toString()
        }
        Registries.ITEM.forEach { item ->
            val id = Registries.ITEM.getId(item)
            val name = item.name.string
            if (name.contains(trimmed)) return id.toString()
        }
        return null
    }
}
