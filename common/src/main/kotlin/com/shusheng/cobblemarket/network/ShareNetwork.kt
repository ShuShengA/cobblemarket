package com.shusheng.cobblemarket.network

import com.cobblemon.mod.common.Cobblemon
import com.cobblemon.mod.common.api.pokemon.stats.Stats
import com.cobblemon.mod.common.pokemon.Pokemon
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.sendToPlayer
import com.shusheng.cobblemarket.util.FusionmonCompat
import com.shusheng.cobblemarket.util.ItemNameText
import com.shusheng.cobblemarket.util.PlayerNameText
import com.shusheng.cobblemarket.util.PokemonSize
import com.shusheng.cobblemarket.util.RecordDetail
import com.shusheng.cobblemarket.util.RequestThrottle
import com.shusheng.cobblemarket.util.SpeciesText
import com.shusheng.cobblemarket.util.StatNames
import com.shusheng.cobblemarket.util.TypeTextColors
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NbtCompound
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.codec.PacketCodecs
import net.minecraft.network.packet.CustomPayload
import net.minecraft.registry.Registries
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.text.ClickEvent
import net.minecraft.text.HoverEvent
import net.minecraft.text.MutableText
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import java.util.UUID

// ── C2S：把自己的精灵/物品分享到全服聊天 ──

/**
 * [kind] 用 [ShareNetwork.KIND_POKEMON] / [ShareNetwork.KIND_ITEM]；
 * 精灵的 [target] = 精灵 UUID，物品的 [target] = 背包主栏槽位索引。
 *
 * **只传标识、不传内容**：服务端按标识在**自己的数据**里取实物（精灵按 UUID 查队伍/PC，
 * 物品按槽位读背包），客户端递上来的任何展示数据一律不信 —— 分享本身不动资产，
 * 但伪造的「分享」会变成全服可见的假消息，所以归属校验放在服务端做。
 */
data class SharePayload(
    val kind: String,
    val target: String,
    /**
     * **客户端视角的物品 NBT**（仅物品分享用；Polymer 伪装物品的真实 id 客户端不认识 ⇒ 用这份显示）。
     * 只影响悬停展示，归属校验仍按槽位在服务端背包里查。⚠ 末尾追加 ⇒ 两端同版
     */
    val itemNbt: net.minecraft.nbt.NbtCompound? = null
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<SharePayload>(CobbleMarket.id("share"))
        val CODEC: PacketCodec<PacketByteBuf, SharePayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.kind); b.writeString(p.target)
                b.writeBoolean(p.itemNbt != null)
                p.itemNbt?.let { PacketCodecs.NBT_COMPOUND.encode(b, it) }
            },
            { b ->
                SharePayload(
                    kind = b.readString(), target = b.readString(),
                    itemNbt = if (b.readBoolean()) PacketCodecs.NBT_COMPOUND.decode(b) else null
                )
            }
        )
    }
}

/**
 * **精灵/物品分享**：把一只精灵或一件物品以富文本播报到全服聊天，其他玩家悬停看详情。
 *
 * 广播路径与拍卖播报（[AuctionNetwork] 的 `announceAuction`）完全一致：服务端构造 [Text] 后
 * 走原版 `sendMessage`，客户端不参与渲染 —— 所以接收侧零代码、无需新增 S2C。
 *
 * 安全口径（与其余网络处理一致）：
 * - **归属校验**：精灵必须真的在自己队伍/PC 里、物品槽位必须非空，查不到直接静默丢弃
 * - **节流**：每人 [CobbleMarketConfig.shareCooldownSeconds] 秒一次（默认 10，服务器配置界面可改），超限回失败提示
 * - **服主开关**：`shareEnabled` 关闭时整条路径不工作
 * - **非法入参不崩服**：UUID 解析失败、槽位越界、物品栈为空都走「静默忽略」而非抛异常
 */
object ShareNetwork {

    const val KIND_POKEMON = "pokemon"
    const val KIND_ITEM = "item"
    const val KIND_IDCARD = "idcard"

    // 分享冷却走服务器配置 `shareCooldownSeconds`（默认 10 秒，范围 1~3600；精灵 / ID 卡 / 物品共用）

    /**
     * 悬停详情里最多列几个证章名，其余折成「+N」。
     * 截图里那行图标能排 10 个（[com.shusheng.cobblemarket.screen.EntryBadgeRenderer.MARKS_PER_ROW]），
     * 但这里是**文字**：证章名连着排开会被原版 tooltip 自动折行，几十枚的精灵直接变成满屏竖条
     * （2026-09-17 用户实测踩到）——只留开头几个，其余用数量收口。
     */
    private const val MARKS_SHOWN = 3

    /**
     * 分享大图快照的存活时长与条数上限：聊天消息会一直在滚动区里，但十分钟前那条没人会再去悬停，
     * 过期的就该放掉。条数上限防刷屏刷爆内存。
     */
    private const val PREVIEW_TTL_MS = 10 * 60 * 1000L
    private const val PREVIEW_MAX = 128

    /** 一次分享的大图数据：临时 id → 快照（插入序，超上限淘汰最旧的）。只在主线程读写 */
    private class CachedPreview(val payload: ObjectPreviewPayload, val at: Long)
    private val previews = LinkedHashMap<String, CachedPreview>()

    /**
     * 给聊天悬浮大图（`ObjectPreviewNetwork` 的 `share` kind）取这次分享的快照。
     *
     * 与拍卖/求购的「按 id 现取」不同，这里取的是**广播那一刻的快照**：拍卖的拍品在服务器上一直存在，
     * 而分享的东西可能马上被交易、放生、丢弃——现取会取到「已经不是消息里那个东西」的结果，甚至取不到。
     */
    fun getPreview(id: UUID): ObjectPreviewPayload? {
        val key = id.toString()
        val entry = previews[key] ?: return null
        if (System.currentTimeMillis() - entry.at > PREVIEW_TTL_MS) {
            previews.remove(key)
            return null
        }
        return entry.payload
    }

    private fun cachePreview(shareId: UUID, payload: ObjectPreviewPayload) {
        val now = System.currentTimeMillis()
        previews[shareId.toString()] = CachedPreview(payload, now)
        // 顺带清理过期条目，再按插入序淘汰最旧的
        val iterator = previews.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.at > PREVIEW_TTL_MS) iterator.remove()
        }
        while (previews.size > PREVIEW_MAX) {
            val oldest = previews.keys.firstOrNull() ?: break
            previews.remove(oldest)
        }
    }

    /** 物品栈 → 整栈 NBT（客户端 `ItemStack.fromNbtOrEmpty` 直接解）；空栈/编码失败返回 null */
    private fun encodeStack(stack: ItemStack, registryManager: RegistryWrapper.WrapperLookup): NbtCompound? {
        if (stack.isEmpty) return null
        return try {
            stack.encode(registryManager) as? NbtCompound
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn("Failed to encode shared item stack: {}", e.message)
            null
        }
    }

    fun register() {
        registerC2S(SharePayload.ID, SharePayload.CODEC) { payload, player ->
            val server = player.server
            // 整段都在主线程：冷却/开关的拒绝也要回包，而发包与广播都要求主线程
            server.execute {
                if (!CobbleMarketConfig.shareEnabled) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.share.disabled")))
                    return@execute
                }
                // 冷却**必须回包**：静默丢弃会让玩家以为分享坏了（点了没反应、聊天里也没消息）
                val cooldownMs = CobbleMarketConfig.shareCooldownSeconds.coerceIn(1, 3600) * 1000L
                if (!RequestThrottle.allow(player.uuid, "share", cooldownMs)) {
                    // 括号里给**剩余**秒数（动态）
                    val remain = RequestThrottle.remainingSeconds(player.uuid, "share", cooldownMs)
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.share.cooldown", remain))
                    )
                    return@execute
                }
                // 这次分享的大图快照 id：消息里挂的识别指令与缓存共用它
                val shareId = UUID.randomUUID()
                val message = when (payload.kind) {
                    KIND_POKEMON -> pokemonShareMessage(player, shareId, payload.target)
                    KIND_ITEM -> itemShareMessage(player, shareId, payload.target, payload.itemNbt)
                    // ID 卡（2026-10-17）：把自己**整张卡**发到全服（数据取分享那一刻的快照）
                    KIND_IDCARD -> idCardShareMessage(player, shareId)
                    // 非法 kind 只可能是改过的客户端：静默丢弃，与存档读取的容错语义相反
                    else -> null
                }
                if (message == null) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.network.not_found")))
                    return@execute
                }
                server.playerManager.playerList.forEach { it.sendMessage(message) }
                sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.share.success")))
            }
        }
    }

    /** 精灵分享：按 UUID 在自己的队伍 + PC 里查（查不到 = 伪造，丢弃） */
    private fun pokemonShareMessage(player: ServerPlayerEntity, shareId: UUID, rawUuid: String): Text? {
        val uuid = runCatching { UUID.fromString(rawUuid) }.getOrNull() ?: return null
        val pokemon = Cobblemon.storage.getParty(player).find { it.uuid == uuid }
            ?: Cobblemon.storage.getPC(player).find { it.uuid == uuid }
            ?: return null
        cachePokemonPreview(shareId, player, pokemon)
        return buildPokemonMessage(player, shareId, pokemon)
    }

    /** 把一只**活精灵**缓存成大图快照（分享 / 「买到闪光」播报共用，保证两处的大图与悬停窗同源） */
    private fun cachePokemonPreview(shareId: UUID, player: ServerPlayerEntity, pokemon: Pokemon) {
        // 大图快照：形态取真实 aspects（闪光补 "shiny"，缺了会把闪光画成普通色，与各界面同口径）；
        // 携带物设成「隐藏」的不下发（同挂单/大图通道）
        cachePreview(
            shareId,
            ObjectPreviewPayload(
                id = shareId.toString(),
                isPokemon = true,
                speciesId = pokemon.species.resourceIdentifier.toString(),
                aspects = pokemon.aspects.toList(),
                shiny = pokemon.shiny,
                // 携带物**总是**下发（大图要如实显示它带了什么）；
                // 「模型手里拿不拿」由 heldItemVisible 带下去（用户 2026-09-26 拍板：隐藏只管模型）
                heldItemNbt = encodeStack(pokemon.heldItem(), player.serverWorld.registryManager),
                heldItemVisible = pokemon.heldItemVisible,
                itemId = "",
                itemNbt = null,
                itemComponentsSpec = null,
                count = 1,
                // 完整信息行：从**活精灵**现组装（与市场 / 拍卖走同一条入口 —— 等级 / 属性+太晶 /
                // 极巨 / 性格 / 特性 / 球种 / 携带物 / IV+EV / 亲密度 / OT / 技能 / 证章一应俱全）。
                // ⚠ 尾部那两行（卖家 / 价格）由客户端按 `isShare` **整个略掉** —— 展示没有交易信息
                listing = MarketNetwork.buildListingEntryForShare(
                    pokemon = pokemon,
                    ownerUuid = player.uuid,
                    ownerName = player.name.string,
                    id = shareId,
                    server = player.server
                ),
                isShare = true
            )
        )
    }

    /**
     * **系统播报**（「买到闪光精灵」等）用的可悬停名字：名字本体照分享那套（金色 ★ + 属性色 + 灰方括号），
     * 另外把大图快照按 [ShareNetwork.getPreview] 的同一套缓存登记好 —— 鼠标停上去由客户端自绘
     * 大图 + 完整悬停窗，与分享 / 拍卖播报完全同源。
     *
     * 名字上挂的 `/cobblemarket share <id>` 与分享一致：**只用来让 `ChatObjectPreview` 认出对象**，
     * 点击是空分支（点了没反应）。
     */
    fun hoverablePokemonName(player: ServerPlayerEntity, pokemon: Pokemon): Text {
        val shareId = UUID.randomUUID()
        cachePokemonPreview(shareId, player, pokemon)
        return Text.literal("").append(pokemonNameText(pokemon))
            .styled {
                it.withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, "/cobblemarket share $shareId"))
            }
    }

    /**
     * **系统播报**（抽奖物品等）用的可悬停物品名：名字本体照物品分享那套（灰色 `[]` + 稀有度色），
     * 大图快照按 [cachePreview] 同一套登记 —— 鼠标停上去由客户端自绘大图 + 原版物品悬停窗，
     * 与物品分享播报完全同源（与 [hoverablePokemonName] 对称）。
     *
     * 名字上挂的 `/cobblemarket share <id>` 与分享一致：**只用来让 `ChatObjectPreview` 认出对象**，
     * 点击是空分支（点了没反应）。
     */
    fun hoverableItemName(player: ServerPlayerEntity, stack: ItemStack): Text {
        val shareId = UUID.randomUUID()
        cachePreview(
            shareId,
            ObjectPreviewPayload(
                id = shareId.toString(),
                isPokemon = false,
                speciesId = "",
                aspects = emptyList(),
                shiny = false,
                heldItemNbt = null,
                itemId = Registries.ITEM.getId(stack.item).toString(),
                // 系统播报的物品是**服务端生成**的，没有 Polymer 客户端视角问题，直接编码整栈 NBT
                itemNbt = encodeStack(stack, player.serverWorld.registryManager),
                itemComponentsSpec = null,
                count = stack.count,
                isShare = true
            )
        )
        // 物品名走稀有度色（= 物品栏悬停的名字颜色），外面套灰色 `[]` —— 与 itemShareMessage 同款
        val nameText = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            .append(
                ItemNameText.rarityColoredName(stack)
                    ?: Text.translatable(stack.item.translationKey)
            )
            .append(Text.literal("]").formatted(Formatting.GRAY))
        return Text.literal("").append(nameText)
            .styled {
                it.withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, "/cobblemarket share $shareId"))
            }
    }

    /** 物品分享：按槽位定位到背包主栏里的那个栈（越界/空栈一律丢弃；槽位号来自客户端，必须先校验范围） */
    private fun itemShareMessage(
        player: ServerPlayerEntity,
        shareId: UUID,
        rawSlot: String,
        clientItemNbt: net.minecraft.nbt.NbtCompound?
    ): Text? {
        val slot = rawSlot.toIntOrNull() ?: return null
        val main = player.inventory.main
        if (slot !in main.indices) return null
        val stack = main[slot]
        if (stack.isEmpty) return null
        // 数量按**背包里的总数**算：选择界面的列表把同类物品跨栈合并成一行（64+32 显示 96），
        // 玩家点的是那一行，分享出去的数字不该缩水成其中一个栈（用交易匹配的同一套相等规则，
        // 与列表的合并口径一致）。展示用，不涉及资产变动
        val total = main.sumOf { if (itemsEqualForTrading(it, stack)) it.count else 0 }

        cachePreview(
            shareId,
            ObjectPreviewPayload(
                id = shareId.toString(),
                isPokemon = false,
                speciesId = "",
                aspects = emptyList(),
                shiny = false,
                heldItemNbt = null,
                itemId = Registries.ITEM.getId(stack.item).toString(),
                // 客户端视角优先：Polymer 伪装物品的真实 NBT 客户端重建为空 ⇒ 没图标、没悬停窗
                itemNbt = clientItemNbt ?: encodeStack(stack, player.serverWorld.registryManager),
                itemComponentsSpec = null,
                count = total,
                // 展示：物品词条走客户端现算的原版 tooltip，没有尾部那两行（见 isShare 的说明）
                isShare = true
            )
        )

        // 物品名走稀有度色（= 物品栏悬停的名字颜色，含自定义名），外面套灰色 `[]`
        // ⚠ **不带下划线**：MC 里下划线的语义是「可点击」，而这个名字点了什么都不做（纯悬停出大图）
        //   ⇒ 能悬停的用 `[]`（2026-10-06 标记统一，见 `docs/hover_marker_unify_plan.md`）
        // ⚠ 方括号与名字**平级**挂在空 literal 下 —— 带色的文字不能当父节点，否则名字会继承括号的灰
        val nameText = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            .append(
                com.shusheng.cobblemarket.util.ItemNameText.rarityColoredName(stack)
                    ?: Text.translatable(stack.item.translationKey)
            )
            .append(Text.literal("]").formatted(Formatting.GRAY))
        return shareMessage(
            player = player,
            shareId = shareId,
            nameText = nameText
        )
    }

    /** ID 卡分享：把自己的**整张卡**发到全服（数据取分享那一刻的快照，与精灵/物品同一套缓存语义） */
    private fun idCardShareMessage(player: ServerPlayerEntity, shareId: UUID): Text? {
        // ⚠ includeMarks = false：ID 卡会发给**全服所有玩家**，绝不能带上监察者的标记
        //   （标记者 / 时间 / 理由都是内部信息，2026-11-17 用户实测发现会泄露）
        val row = com.shusheng.cobblemarket.overview.PlayerOverviewService
            .buildRow(player.server, player.uuid, includeMarks = false) ?: return null
        // 装备 / 经验：分享者本人在线，直接从实体读（总览列表不填这两样，省流量）
        val registry = player.serverWorld.registryManager
        fun encode(stack: net.minecraft.item.ItemStack): net.minecraft.nbt.NbtCompound? =
            if (stack.isEmpty) null
            else runCatching { stack.encode(registry) as? net.minecraft.nbt.NbtCompound }.getOrNull()
        val rowWithGear = row.copy(
            headItem = encode(player.getEquippedStack(net.minecraft.entity.EquipmentSlot.HEAD)),
            chestItem = encode(player.getEquippedStack(net.minecraft.entity.EquipmentSlot.CHEST)),
            legsItem = encode(player.getEquippedStack(net.minecraft.entity.EquipmentSlot.LEGS)),
            feetItem = encode(player.getEquippedStack(net.minecraft.entity.EquipmentSlot.FEET)),
            experienceLevel = player.experienceLevel,
            experienceProgress = player.experienceProgress
        )
        cachePreview(
            shareId,
            ObjectPreviewPayload(
                id = shareId.toString(),
                isPokemon = false,
                speciesId = "",
                aspects = emptyList(),
                shiny = false,
                heldItemNbt = null,
                itemId = "",
                itemNbt = null,
                itemComponentsSpec = null,
                count = 0,
                isShare = true,
                idCardRow = rowWithGear
            )
        )
        val nameText = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            // ⚠ 必须显式设色：消息主体整条是 `Formatting.BLUE`，不设色会继承成蓝色
            //   （精灵 / 物品的名字自带属性色 / 稀有度色，盖得住；ID 卡没有这个颜色 —— 2026-10-17 用户报）
            //   金色：与「卡片 = 值钱的东西」的观感一致（用户 2026-10-17 定）
            .append(Text.translatable("cobblemarket.share.id_card_name").formatted(Formatting.GOLD))
            .append(Text.literal("]").formatted(Formatting.GRAY))
        return shareMessage(player, shareId, nameText)
    }

    private fun buildPokemonMessage(player: ServerPlayerEntity, shareId: UUID, pokemon: Pokemon): Text =
        shareMessage(player, shareId, pokemonNameText(pokemon))

    /** 精灵名的统一写法（金色 ★ + 属性色 + 昵称 + 灰方括号）—— 分享播报与系统播报共用 */
    private fun pokemonNameText(pokemon: Pokemon): Text {
        val primaryTypeKey = "cobblemon.type.${pokemon.primaryType.name.lowercase()}"
        // 名字颜色按**当前形态**取主属性色（与列表/悬停窗同一口径：阿罗拉形态显示冰色而非物种默认色）；
        // 外面套灰色 `[]`、**不带下划线**（理由同物品名那段：下划线是「可点击」的意思，这条名字点了不做事）
        val nameText = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            // 名字后跟「（昵称）」（没有昵称则原样；展示的是**活精灵**，直接读）。
            // ⚠ 必须留在这一层里：方括号 + 名字 + 昵称一起被 `shareMessage` 的 clickEvent 覆盖，
            //   鼠标停在昵称上照样出悬停大图（与名字同范围、同样不可点）
            .append(
                com.shusheng.cobblemarket.util.PokemonNickname.withNickname(
                    Text.literal("").append(SpeciesText.translated(pokemon.species)).styled {
                        it.withColor(TypeTextColors.color(primaryTypeKey))
                    },
                    com.shusheng.cobblemarket.util.PokemonNickname.from(pokemon)
                )
            )
            .append(Text.literal("]").formatted(Formatting.GRAY))
        // Fusionmon 融合标识：淡紫 ∞ 放名字前（闪光 ★ 之后）；没装 Fusionmon 时保持原样
        val fusionPrefix: Text = if (FusionmonCompat.isFusion(pokemon)) {
            Text.literal(FusionmonCompat.SYMBOL + " ")
                .styled { it.withColor(FusionmonCompat.COLOR) }
        } else Text.literal("")
        return if (pokemon.shiny) {
            Text.literal("").append(Text.literal("★ ").formatted(Formatting.GOLD)).append(fusionPrefix).append(nameText)
        } else {
            Text.literal("").append(fusionPrefix).append(nameText)
        }
    }

    /**
     * 消息骨架：`[分享] <玩家名> 分享了 [<名字>]`；`[分享]` 金、主体蓝、名字自带样式、方括号灰，
     * 挂着一条**给聊天悬浮大图认人的指令**（悬停详情由客户端自绘，见 `ChatObjectPreview`）。
     *
     * ⚠ 名字**用 `[]` 而不是下划线**（2026-10-06 标记统一，见 `docs/hover_marker_unify_plan.md`）：
     * 下划线在 MC 里的语义是「可点击」，而这条名字点了什么都不做（纯悬停出大图）。
     *
     * 那条 `/cobblemarket share <id>` 是需求「不要点击跳转」下唯一可行的识别手段：
     * 原版聊天文字能挂的只有 clickEvent / hoverEvent，客户端 `ChatObjectPreview` 就是顺着
     * clickEvent 里的指令词认出「鼠标下是哪个对象」的。点击它时执行的是个**空分支**（客户端什么都不做），
     * 所以对玩家而言点了没反应。
     */
    private fun shareMessage(player: ServerPlayerEntity, shareId: UUID, nameText: Text): Text {
        val clickable = Text.literal("").append(nameText)
            .styled {
                // ⚠ **只挂点击、不挂悬停**（2026-09-29，与拍卖 / 求购播报统一）：悬停详情改由
                //   客户端自绘的悬浮窗给（`ChatObjectPreview`）—— 原版灰框显示不了完整内容、
                //   精灵更是连图标都画不出来。`pokemonHover` / `itemHover` 暂时留着（万一要回退），
                //   等用户验收后再决定删不删
                it.withClickEvent(
                        ClickEvent(ClickEvent.Action.RUN_COMMAND, "/cobblemarket share $shareId")
                    )
            }
        // ⚠ 前缀**走词条**，别硬编码 —— 服务端写死的字在英文客户端上照样是中文
        //   （2026-10-01 用户实测：`[分享] Shu_ShengA showcased …`，后半句是词条、前缀不是）。
        //   ⚠ 那个空格留在代码里（不是语言差异），跟着语言走的只有方括号里那个词。
        return Text.translatable("cobblemarket.chat.share_prefix").formatted(Formatting.GOLD)
            .append(" ")
            .append(
                Text.translatable(
                    "cobblemarket.chat.share_announce",
                    PlayerNameText.of(player.name.string),
                    clickable
                ).formatted(Formatting.BLUE)
            )
    }

    /**
     * 精灵悬浮详情：结构照拍卖播报的 `buildAnnouncementHover`（同一套行序与配色，玩家在哪看到都一样），
     * 只是数据直接读精灵对象 —— 分享没有拍卖那份 `extraData` 缓存。
     * 比拍卖多一行**证章**（分享的意义就是展示，证章是稀有个体标签；聊天画不了纹理，用证章名）。
     */
    private fun pokemonHover(pokemon: Pokemon, server: net.minecraft.server.MinecraftServer): Text {
        val lines = mutableListOf<Text>()
        val genderText = when (pokemon.gender.name) {
            "MALE" -> Text.translatable("cobblemarket.aspect.male")
            "FEMALE" -> Text.translatable("cobblemarket.aspect.female")
            else -> Text.literal("")
        }
        val sizeTag = PokemonSize.from(pokemon)
        lines.add(
            Text.translatable("cobblemarket.gui.lv").append(Text.literal("${pokemon.level}"))
                .append(Text.literal(" "))
                .append(genderText)
                .append(
                    if (sizeTag.isEmpty()) Text.literal("")
                    else Text.literal((if (genderText.string.isEmpty()) "" else " ") + sizeTag)
                )
        )
        val primaryTypeKey = "cobblemon.type.${pokemon.primaryType.name.lowercase()}"
        lines.add(
            Text.translatable("cobblemarket.gui.tooltip_type").append(
                Text.translatable(primaryTypeKey).styled { it.withColor(TypeTextColors.color(primaryTypeKey)) }
            ).append(
                pokemon.secondaryType?.let { secondary ->
                    val key = "cobblemon.type.${secondary.name.lowercase()}"
                    Text.literal(" + ").append(
                        Text.translatable(key).styled { it.withColor(TypeTextColors.color(key)) }
                    )
                } ?: Text.literal("")
            ).append(
                // 太晶属性（官方 `Pokemon.teraType`）：**常驻显示** —— 展示这条**直接读精灵对象**，连快照都不用。
                // ⚠ 别写回「只在 ≠ 主属性时才画」：那条被用户否过（理由见 MarketNetwork.buildListingExtra 的同名键）
                run {
                    val key = "cobblemon.type.${pokemon.teraType.id.path}"
                    Text.translatable(
                        "cobblemarket.gui.tooltip_tera",
                        Text.translatable(key).styled { s -> s.withColor(TypeTextColors.color(key)) }
                    )
                }
            )
        )
        // 极巨行：属性行下面、有才显示（与各处界面走同一个组装入口）—— 展示直接读**活精灵**
        com.shusheng.cobblemarket.util.PokemonExtraLines.dynamax(pokemon.gmaxFactor, pokemon.dmaxLevel)
            ?.let { lines.add(it) }
        lines.add(Text.translatable("cobblemarket.gui.tooltip_nature").append(Text.translatable("cobblemon.nature.${pokemon.effectiveNature.name.path}")))
        lines.add(Text.translatable("cobblemarket.gui.tooltip_ability").append(Text.translatable("cobblemon.ability.${pokemon.ability.name}")))
        // 球名走**稀有度色**（与悬停窗 / 物品栏一致）—— 2026-09-25 用户报展示的聊天悬停没跟上。
        // ⚠ 别退回「拼词条 key 再念出来」：那一步出来是白字（同拍卖播报那条路的坑）
        lines.add(
            ItemNameText.ballLine(
                "item.${pokemon.caughtBall.name.namespace}.${pokemon.caughtBall.name.path}",
                pokemon.caughtBall.name.toString()
            )
        )
        // 携带物：**总是**列出（含设成「隐藏」的）；隐藏时注明一句 —— 模型上不显示它、
        // 而这里照常显示，不注明的话玩家会以为「明明带了东西却没显示」是数据错了（用户 2026-09-26）
        val held = pokemon.heldItem()
        if (!held.isEmpty) {
            // 携带物名走稀有度色（与物品栏悬停一致）
            val heldLine = Text.translatable("cobblemarket.gui.tooltip_held").append(
                com.shusheng.cobblemarket.util.ItemNameText.rarityColoredName(held)
                    ?: Text.translatable(held.item.translationKey))
            if (!pokemon.heldItemVisible) {
                heldLine.append(Text.translatable("cobblemarket.gui.held_hidden").formatted(Formatting.GRAY))
            }
            lines.add(heldLine)
        }
        // IV/EV 六行：行色按属性色系、EV 恒红（与出价弹窗、拍卖播报完全一致）
        lines.add(Text.translatable("cobblemarket.gui.tooltip_ivs"))
        fun ivLine(stat: Text, statKey: Stats, color: Formatting): Text =
            Text.literal("  ").append(stat)
                .append(Text.literal(": ${pokemon.ivs[statKey]}"))
                .formatted(color)
                .append(Text.literal("  EV: ${pokemon.evs[statKey]}").formatted(Formatting.RED))
        lines.add(ivLine(Text.literal(StatNames.HP), Stats.HP, Formatting.GREEN))
        lines.add(ivLine(Text.literal(StatNames.ATK), Stats.ATTACK, Formatting.RED))
        lines.add(ivLine(Text.literal(StatNames.DEF), Stats.DEFENCE, Formatting.GOLD))
        lines.add(ivLine(Text.literal(StatNames.SP_ATK), Stats.SPECIAL_ATTACK, Formatting.BLUE))
        lines.add(ivLine(Text.literal(StatNames.SP_DEF), Stats.SPECIAL_DEFENCE, Formatting.GREEN))
        lines.add(ivLine(Text.literal(StatNames.SPEED), Stats.SPEED, Formatting.LIGHT_PURPLE))
        lines.add(
            Text.translatable("cobblemarket.gui.friendship", pokemon.friendship)
                .styled { it.withColor(0xFF99CC) }
        )
        // 初始训练家：亲密度下面（与各处界面同位置）—— 展示读活精灵，官方缓存名优先
        com.shusheng.cobblemarket.util.PokemonExtraLines.originalTrainer(
            com.shusheng.cobblemarket.util.PokemonOT.from(pokemon, server)
        )?.let { lines.add(it) }
        // 技能（亲密度下方）：两行、一行两个 —— 与悬停窗**同源**（[MoveText.rows]，词条由客户端本地翻译）。
        // ⚠ 聊天悬停是纯文本、画不了分割线，所以只补两行技能；空行跳过，免得工具提示里多出空档
        com.shusheng.cobblemarket.util.MoveText.rows(com.shusheng.cobblemarket.util.MoveText.of(pokemon))
            .forEach { row -> if (row.string.isNotEmpty()) lines.add(row) }
        if (pokemon.marks.isNotEmpty()) {
            // 分隔符走词条、证章名保持 Text（不取 `.string`）—— 服务端语言 ≠ 客户端语言，
            // 这里拼死的顿号在英文端会很怪（照 `AuctionNetwork` 那份证章行的做法，同一套写法）
            val shown = pokemon.marks.take(MARKS_SHOWN)
            val rest = pokemon.marks.size - shown.size
            var marksValue: MutableText = Text.literal("")
            shown.forEachIndexed { i, mark ->
                if (i > 0) marksValue = marksValue.append(Text.translatable("cobblemarket.gui.marks_sep"))
                marksValue = marksValue.append(mark.getName())
            }
            if (rest > 0) marksValue = marksValue.append(Text.literal(" +$rest"))
            lines.add(Text.translatable("cobblemarket.gui.tooltip_marks").append(marksValue))
        }

        var hover: MutableText = Text.literal("")
        lines.forEachIndexed { i, line ->
            hover = hover.append(line)
            if (i < lines.size - 1) hover = hover.append(Text.literal("\n"))
        }
        return hover
    }

    /** 物品悬浮详情：数量 + 附魔词条（与拍卖播报的物品版同一套，玩家在哪看到都一样） */
    private fun itemHover(stack: ItemStack, count: Int, registryManager: RegistryWrapper.WrapperLookup): Text {
        val lines = mutableListOf<Text>()
        lines.add(Text.translatable("cobblemarket.auction.count").append(Text.literal("$count")))
        // 附魔词条要从整栈 NBT 里读（与拍卖 hover 共用 RecordDetail 的提取逻辑）
        val nbt = try {
            stack.encode(registryManager) as? NbtCompound
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn("Failed to encode shared item: {}", e.message)
            null
        }
        RecordDetail.enchantmentLevels(nbt).forEach { (key, level) ->
            lines.add(
                Text.translatable("enchantment.${key.replace(':', '.')}")
                    .append(Text.literal(" ${romanNumeral(level)}"))
                    .formatted(Formatting.AQUA)
            )
        }
        var hover: MutableText = Text.literal("")
        lines.forEachIndexed { i, line ->
            hover = hover.append(line)
            if (i < lines.size - 1) hover = hover.append(Text.literal("\n"))
        }
        return hover
    }

    /** 附魔等级罗马数字（原版惯例；超 10 直接阿拉伯数字） */
    private fun romanNumeral(v: Int): String = when (v) {
        1 -> "I"; 2 -> "II"; 3 -> "III"; 4 -> "IV"; 5 -> "V"
        6 -> "VI"; 7 -> "VII"; 8 -> "VIII"; 9 -> "IX"; 10 -> "X"
        else -> v.toString()
    }
}
