package com.shusheng.cobblemarket.market

import com.cobblemon.mod.common.Cobblemon
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.currency.MarketCurrency
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.world.PersistentState
import java.util.UUID


class MarketState private constructor() : PersistentState() {

    private val listings = mutableMapOf<UUID, MarketListing>()
    private val pendingBalances = mutableMapOf<UUID, Long>()
    private val pendingReturns = mutableMapOf<UUID, MutableList<MarketListing>>()

    /**
     * **玩家头像脸档案**（2026-11-30，新 NBT 键 `playerFaces`）：uuid → 8×8 脸部 PNG 字节。
     * 玩家进服后由客户端上报自己的脸；交易界面画离线玩家头像时按需下发
     * （解决离线服 v3 UUID 在 Mojang 查不到皮肤的问题）。挂单结构不动，与挂单解耦。
     */
    private val playerFaces = mutableMapOf<UUID, ByteArray>()

    fun addListing(listing: MarketListing) {
        listings[listing.id] = listing
        markDirty()
    }

    fun removeListing(id: UUID): MarketListing? {
        val removed = listings.remove(id)
        if (removed != null) markDirty()
        return removed
    }

    fun getListing(id: UUID): MarketListing? = listings[id]
    fun getAllListings(): List<MarketListing> = listings.values.toList()
    fun getActiveListings(): List<MarketListing> = listings.values.filter { it.isActive() }

    fun getListingsBySeller(sellerUuid: UUID): List<MarketListing> =
        listings.values.filter { it.sellerUuid == sellerUuid }

    fun search(
        /**
         * 币种过滤（**必选**，不是可选）：主货币与 RP 的价格不可比，混在一起排序与价格区间筛选
         * 会**双双失去意义**（方案风险清单第 8 条 + 「tab 不能后补」）。列表按币种分 tab，这里一次只查一种。
         */
        currency: MarketCurrency = MarketCurrency.PRIMARY,
        species: String? = null,
        shiny: Boolean? = null,
        minLevel: Int? = null,
        maxLevel: Int? = null,
        minPrice: Int? = null,
        maxPrice: Int? = null,
        sortBy: SortMode = SortMode.PRICE_ASC,
        gender: String? = null,
        typeFilter: String? = null,
        // 特性/性格精确匹配（翻译 key，extraData 原值比较）
        ability: String? = null,
        nature: String? = null,
        ivExact: Map<String, Int> = emptyMap(),
        // IV 比较方式（key 同 ivExact）：0 = 等于，1 = 大于等于，2 = 小于等于
        ivOps: Map<String, Int> = emptyMap(),
        sellerUuid: UUID? = null,
        sellerName: String? = null,
        // 特训筛选三态：0 = 不限，1 = 仅含训练，2 = 仅不含训练
        htFilter: Int = 0,
        /** 太晶属性（属性 key，如 `cobblemon.type.fire`）；null = 不限 */
        teraFilter: String? = null,
        /** 超极巨化；null = 不限。旧挂单 extraData 缺这个键 ⇒ 按"非超极巨"处理（新挂单会写） */
        gmax: Boolean? = null
    ): List<MarketListing> {
        // 先按币种砍一半，后面的筛选/排序都只在同币种内做
        var results = getActiveListings().filter { it.currency == currency }
        // 搜索词可能带多个候选 id（客户端把中文词展开成「所有名字含该词的物种」，用 | 连接）：
        // 拆开做「任一命中」—— 中文名互为子串时（鬼斯 / 鬼斯通）输短的必须两个都出得来
        species?.let { s ->
            val tokens = s.split('|').filter { it.isNotEmpty() }
            results = results.filter { listing ->
                val storedName = listing.extraData["speciesName"]
                tokens.any { t ->
                    listing.species.contains(t, ignoreCase = true) ||
                        (storedName?.contains(t, ignoreCase = true) == true) ||
                        // 同一个搜索框也匹配**卖家名**（2026-09-24 与管理端的两个搜索框合并）——
                        // 与拍卖场的客户端过滤同一语义。卖家名不随语言变化，中文查询要靠客户端
                        // 把原文一并拼进 tokens（见 localizeSpeciesQuery）
                        listing.sellerName.contains(t, ignoreCase = true)
                }
            }
        }
        shiny?.let { s -> results = results.filter { it.shiny == s } }
        minLevel?.let { l -> results = results.filter { it.level >= l } }
        maxLevel?.let { l -> results = results.filter { it.level <= l } }
        minPrice?.let { p -> results = results.filter { it.price >= p } }
        maxPrice?.let { p -> results = results.filter { it.price <= p } }
        gender?.let { g -> results = results.filter { it.extraData["gender"]?.equals(g, ignoreCase = true) == true } }
        teraFilter?.let { t -> results = results.filter {
            it.extraData["teraType"]?.equals(t, ignoreCase = true) == true
        } }
        gmax?.let { g -> results = results.filter {
            (it.extraData["gmaxFactor"]?.toBooleanStrictOrNull() ?: false) == g
        } }
        // 属性：可选中 1 个或 2 个（`fire` / `fire|ghost`）——
        // 1 个 = 主属性或副属性命中它就算；2 个 = 主副属性**集合精确相等**。见 [TypeFilter]
        typeFilter?.let { t -> results = results.filter {
            com.shusheng.cobblemarket.util.TypeFilter.matches(
                it.extraData["primaryType"].orEmpty(),
                it.extraData["secondaryType"].orEmpty(),
                t
            )
        } }
        // 特性精确匹配（翻译 key）；性格按生效性格匹配（薄荷改成该性格也算）
        ability?.let { a -> results = results.filter { it.extraData["ability"] == a } }
        nature?.let { n -> results = results.filter { it.extraData["nature"] == n } }
        ivExact.forEach { (statName, value) ->
            // 按有效值匹配：特训项（ht 值 >= 0）用特训值，未特训用真实值——
            // 原生 31 与训练 31 搜 31 都应命中。比较方式按 ivOps（默认等于）
            val op = ivOps[statName] ?: 0
            val htName = statName.replace("ivs", "ht")
            results = results.filter {
                val real = it.extraData[statName]?.toIntOrNull() ?: 0
                val ht = it.extraData[htName]?.toIntOrNull() ?: -1
                val eff = if (ht >= 0) ht else real
                when (op) {
                    1 -> eff >= value
                    2 -> eff <= value
                    else -> eff == value
                }
            }
        }
        sellerUuid?.let { u -> results = results.filter { it.sellerUuid == u } }
        sellerName?.let { s -> results = results.filter { it.sellerName.contains(s, ignoreCase = true) } }
        // 特训筛选三态：六项特训值（-1 = 未特训）任一 >= 0 即有特训
        if (htFilter != 0) {
            results = results.filter { listing ->
                val d = listing.extraData
                val hasHt = (d["htHp"]?.toIntOrNull() ?: -1) >= 0 || (d["htAtk"]?.toIntOrNull() ?: -1) >= 0 ||
                    (d["htDef"]?.toIntOrNull() ?: -1) >= 0 || (d["htSpAtk"]?.toIntOrNull() ?: -1) >= 0 ||
                    (d["htSpDef"]?.toIntOrNull() ?: -1) >= 0 || (d["htSpd"]?.toIntOrNull() ?: -1) >= 0
                if (htFilter == 1) hasHt else !hasHt
            }
        }
        return when (sortBy) {
            SortMode.PRICE_ASC -> results.sortedBy { it.price }
            SortMode.PRICE_DESC -> results.sortedByDescending { it.price }
            SortMode.LEVEL_ASC -> results.sortedBy { it.level }
            SortMode.LEVEL_DESC -> results.sortedByDescending { it.level }
            SortMode.NEWEST -> results.sortedByDescending { it.createdAt }
            SortMode.OLDEST -> results.sortedBy { it.createdAt }
        }
    }

    fun countActiveBySeller(sellerUuid: UUID): Int =
        listings.values.count { it.sellerUuid == sellerUuid && it.isActive() }

    fun expireOldListings(currentTime: Long) {
        // 无节流：过期挂单应立即下架（15 秒节流窗口内过期挂单仍可被购买，语义不一致；
        // 全表 filter 极轻，请求触发频率也不高）
        val expired = listings.values.filter { it.isActive() && it.expiresAt <= currentTime }
        expired.forEach { listing ->
            listing.status = ListingStatus.EXPIRED
            listing.returnedAt = currentTime
            pendingReturns.getOrPut(listing.sellerUuid) { mutableListOf() }.add(listing)
        }
        cleanupOldReturns(currentTime)
        if (expired.isNotEmpty()) markDirty()
    }

    fun getPendingReturns(playerUuid: UUID): List<MarketListing> =
        pendingReturns[playerUuid] ?: emptyList()

    fun addPendingReturn(playerUuid: UUID, listing: MarketListing) {
        listing.returnedAt = System.currentTimeMillis()
        pendingReturns.getOrPut(playerUuid) { mutableListOf() }.add(listing)
        markDirty()
    }

    /** 按配置清理超期未领取的退回（配置 0 = 永不清理） */
    private fun cleanupOldReturns(currentTime: Long) {
        val retentionDays = com.shusheng.cobblemarket.config.CobbleMarketConfig.pendingReturnRetentionDays
        if (retentionDays <= 0) return
        val retentionMs = retentionDays * 24L * 60 * 60 * 1000
        var removedCount = 0
        pendingReturns.entries.toList().forEach { (uuid, returns) ->
            val kept = returns.filter { listing ->
                // 旧存档条目没有 returnedAt：用过期时间近似进入时间（误差 ≤ 节流窗口）
                val enteredAt = listing.returnedAt ?: listing.expiresAt
                if (currentTime - enteredAt > retentionMs) {
                    listings.remove(listing.id)
                    removedCount++
                    com.shusheng.cobblemarket.util.CleanupLogger.log(
                        category = "POKEMON",
                        playerUuid = uuid,
                        listingId = listing.id,
                        detail = listing.species,
                        price = listing.price,
                        retainedDays = (currentTime - enteredAt) / 86_400_000L
                    )
                    false
                } else true
            }
            if (kept.size != returns.size) {
                if (kept.isEmpty()) pendingReturns.remove(uuid) else pendingReturns[uuid] = kept.toMutableList()
            }
        }
        if (removedCount > 0) {
            markDirty()
            CobbleMarket.LOGGER.warn(
                "Cleaned up {} unclaimed pokemon returns after {} days retention",
                removedCount, retentionDays
            )
        }
    }

    fun claimReturns(player: ServerPlayerEntity): Int {
        val playerReturns = pendingReturns[player.uuid] ?: return 0
        val remaining = mutableListOf<MarketListing>()
        var returned = 0
        playerReturns.forEach { listing ->
            val success = try {
                returnPokemon(player, listing)
            } catch (e: Exception) {
                // 单条 NBT 损坏等异常不阻塞其他退款
                CobbleMarket.LOGGER.warn("Failed to return pokemon listing {} to {}: {}", listing.id, player.uuid, e.message)
                false
            }
            if (success) {
                returned++
                // 精灵已归还玩家，挂单生命周期终结，立即删除避免存档膨胀
                listings.remove(listing.id)
                try {
                    com.shusheng.cobblemarket.event.MarketEvents.RETURN.trigger(com.shusheng.cobblemarket.event.ReturnEvent(player.uuid, listing))
                } catch (e: Exception) {
                    // 事件订阅者异常只影响日志，精灵已归还，绝不重新入队（否则会重复发放）
                    CobbleMarket.LOGGER.warn("Return event handler failed for listing {}: {}", listing.id, e.message)
                }
            } else {
                remaining.add(listing)
            }
        }
        if (remaining.isEmpty()) {
            pendingReturns.remove(player.uuid)
        } else {
            pendingReturns[player.uuid] = remaining
        }
        if (returned > 0) markDirty()
        return returned
    }

    /**
     * **按 id 领取**指定退回条目（抽奖奖品「展示结束后自动发放」用，2026-11-29）：
     * 只处理 [ids] 里的条目，其余原样留在待领取。领取失败（PC 也满）的留在待领取。
     *
     * @return 成功归还要领取的条目数
     */
    fun claimReturnsByIds(player: ServerPlayerEntity, ids: Collection<UUID>): Int {
        if (ids.isEmpty()) return 0
        val playerReturns = pendingReturns[player.uuid] ?: return 0
        val remaining = mutableListOf<MarketListing>()
        var returned = 0
        playerReturns.forEach { listing ->
            if (listing.id !in ids) {
                remaining.add(listing)
                return@forEach
            }
            val success = try {
                returnPokemon(player, listing)
            } catch (e: Exception) {
                CobbleMarket.LOGGER.warn(
                    "Gacha claim: failed returning pokemon listing {} to {}: {}",
                    listing.id, player.uuid, e.message
                )
                false
            }
            if (success) {
                returned++
                listings.remove(listing.id)
                try {
                    com.shusheng.cobblemarket.event.MarketEvents.RETURN.trigger(
                        com.shusheng.cobblemarket.event.ReturnEvent(player.uuid, listing)
                    )
                } catch (e: Exception) {
                    // 事件订阅者异常只影响日志，精灵已归还，绝不重新入队（否则会重复发放）
                    CobbleMarket.LOGGER.warn("Return event handler failed for listing {}: {}", listing.id, e.message)
                }
            } else {
                remaining.add(listing)
            }
        }
        if (remaining.isEmpty()) pendingReturns.remove(player.uuid) else pendingReturns[player.uuid] = remaining
        // ⚠ **必须标脏**（2026-11-30 修复）：抽奖「停格自动发放」走的正是这里 —— 漏标脏会导致
        //   ① 待领取的移除不落盘（重启后精灵复活、可重复领取）
        //   ② PersistHelper 的 mtime 验证看到「什么都没写」→ 误报「保存失败」红字
        //   （用户连续抽奖后实测报出）。物品侧的 claimReturnsByIds 一直有 markDirty，这里对齐。
        if (returned > 0) markDirty()
        return returned
    }

    private fun returnPokemon(player: ServerPlayerEntity, listing: MarketListing): Boolean {
        val pokemon = com.shusheng.cobblemarket.util.PokemonLoader.fromNbt(
            player.serverWorld.registryManager, listing.pokemonNbt
        )
        // Cobblemon 的 Party.add 在队伍满时自动转入 PC（溢出兜底），无需额外处理
        return Cobblemon.storage.getParty(player).add(pokemon)
    }

    fun markModified() = markDirty()

    /** 存/更新某玩家的脸（上限 [MAX_PLAYER_FACES] 人防存档膨胀；超出后不接受新玩家） */
    fun setPlayerFace(uuid: UUID, face: ByteArray) {
        if (face.isEmpty()) return
        if (uuid !in playerFaces && playerFaces.size >= MAX_PLAYER_FACES) return
        playerFaces[uuid] = face
        markDirty()
    }

    /** 取某玩家的脸（空 = 没有档案，调用方回空包） */
    fun playerFace(uuid: UUID): ByteArray? = playerFaces[uuid]

    fun addPendingBalance(playerUuid: UUID, amount: Long) {
        pendingBalances[playerUuid] = (pendingBalances[playerUuid] ?: 0L) + amount
        markDirty()
    }

    fun getPendingBalance(playerUuid: UUID): Long = pendingBalances[playerUuid] ?: 0L

    /** 领取至多 [upTo] 的余额（差额留在账本），返回实际领取量；单次调用内完成，避免调用方分两步补差。 */
    fun claimPendingBalance(playerUuid: UUID, upTo: Long): Long {
        val amount = pendingBalances[playerUuid] ?: return 0L
        val taken = minOf(amount, upTo)
        if (taken >= amount) {
            pendingBalances.remove(playerUuid)
        } else {
            pendingBalances[playerUuid] = amount - taken
        }
        if (taken > 0L) markDirty()
        return taken
    }

    override fun writeNbt(nbt: NbtCompound, registryLookup: RegistryWrapper.WrapperLookup): NbtCompound {
        val list = NbtList()
        listings.values.forEach { listing -> list.add(listing.toNbt()) }
        nbt.put("listings", list)

        val balances = NbtCompound()
        pendingBalances.forEach { (uuid, amount) -> balances.putLong(uuid.toString(), amount) }
        nbt.put("pendingBalances", balances)

        val returns = NbtCompound()
        pendingReturns.forEach { (uuid, returned) ->
            val rlist = NbtList()
            returned.forEach { rlist.add(it.toNbt()) }
            returns.put(uuid.toString(), rlist)
        }
        nbt.put("pendingReturns", returns)

        // 玩家脸档案（新键，只增不改；旧档没有这个键 = 空表）
        val faces = NbtList()
        playerFaces.forEach { (uuid, face) ->
            val entry = NbtCompound()
            entry.putString("uuid", uuid.toString())
            entry.putByteArray("face", face)
            faces.add(entry)
        }
        nbt.put("playerFaces", faces)
        return nbt
    }

    companion object {
        /** 脸档案上限（防存档膨胀）：2000 人 × 几百字节 ≈ 几百 KB，足够任何服务器 */
        private const val MAX_PLAYER_FACES = 2000

        private val TYPE = PersistentState.Type(
            { MarketState() },
            { nbt, _ ->
                MarketState().apply {
                    nbt.getList("listings", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val listing = MarketListing.fromNbt(element as NbtCompound)
                            listings[listing.id] = listing
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted market listing: {}", e.message)
                        }
                    }
                    val balances = nbt.getCompound("pendingBalances")
                    balances.keys.forEach { key ->
                        try {
                            pendingBalances[UUID.fromString(key)] = balances.getLong(key)
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted pending balance for '{}': {}", key, e.message)
                        }
                    }
                    val returns = nbt.getCompound("pendingReturns")
                    returns.keys.forEach { key ->
                        try {
                            val rlist = returns.getList(key, NbtList.COMPOUND_TYPE.toInt())
                            val mlist = mutableListOf<MarketListing>()
                            rlist.forEach { element ->
                                try {
                                    mlist.add(MarketListing.fromNbt(element as NbtCompound))
                                } catch (e: Exception) {
                                    CobbleMarket.LOGGER.warn("Skipping corrupted returned listing for '{}': {}", key, e.message)
                                }
                            }
                            pendingReturns[UUID.fromString(key)] = mlist
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted pending return entry '{}': {}", key, e.message)
                        }
                    }
                    // 玩家脸档案（新键；逐条容错，损坏条目跳过）
                    nbt.getList("playerFaces", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val entry = element as NbtCompound
                            val uuid = UUID.fromString(entry.getString("uuid"))
                            val face = entry.getByteArray("face")
                            if (face.isNotEmpty()) playerFaces[uuid] = face
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted player face: {}", e.message)
                        }
                    }
                    // 迁移清理：终态且未被任何待领取列表引用的挂单是历史遗留孤儿数据，
                    // 继续保留只会让存档无限膨胀，读取时直接丢弃
                    val referenced = pendingReturns.values.flatten().map { it.id }.toSet()
                    val orphans = listings.keys.filter { id ->
                        val l = listings[id]!!
                        !l.isActive() && id !in referenced
                    }
                    orphans.forEach { listings.remove(it) }
                    if (orphans.isNotEmpty()) {
                        CobbleMarket.LOGGER.info("Cleaned up {} orphan pokemon listings from old save data", orphans.size)
                    }
                }
            },
            null
        )

        fun get(server: MinecraftServer): MarketState {
            return server.overworld.persistentStateManager.getOrCreate(TYPE, CobbleMarket.MOD_ID)
        }
    }
}
