package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.currency.CustomShopError
import com.shusheng.cobblemarket.currency.CustomShopState
import com.shusheng.cobblemarket.currency.CustomShopMode
import com.shusheng.cobblemarket.currency.CustomShopType
import com.shusheng.cobblemarket.currency.CustomShopClaimState
import com.shusheng.cobblemarket.currency.CustomShopCooldownState
import com.shusheng.cobblemarket.currency.DEFAULT_CLAIM_HOURS
import com.shusheng.cobblemarket.currency.MAX_CLAIM_HOURS
import com.shusheng.cobblemarket.currency.MAX_COOLDOWN_HOURS
import com.shusheng.cobblemarket.currency.MAX_GACHA_PRICE
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.currency.NpcDisplayMeta
import com.shusheng.cobblemarket.currency.customShopErrorText
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import com.shusheng.cobblemarket.util.PersistHelper
import com.shusheng.cobblemarket.util.RequestThrottle
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import net.minecraft.registry.Registries
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.text.Text
import kotlin.math.sqrt
import java.util.UUID

// ── 协议上限（客户端伪造也撑不爆包；与数据层上限同值）──

private const val ADMIN_MAX_TEXT = 64
private const val ADMIN_MAX_ID = 128
private const val ADMIN_MAX_SHOPS = 64
private const val ADMIN_MAX_NPCS_PER_SHOP = 16
private const val ADMIN_MAX_NEARBY = 32

/** 管理界面的「附近实体」半径（格）—— 绑定 / 解绑都在这个范围内 */
private const val ADMIN_NEARBY_RADIUS = 16.0

/** 绑定操作服务端复核的距离（与列表同值；防伪造包远程绑） */
private const val ADMIN_BIND_RADIUS = 16.0

/** 管理列表里一个商城 NPC 的显示信息 */
data class CustomShopNpcInfo(
    val uuid: String,
    val typeId: String,
    val customName: String,
    /** 距玩家多少格；-1 = 不在玩家所在世界 / 区块未加载 */
    val distance: Int,
    /** 宝可梦物种 id（如 `cobblemon:pikachu`）；非宝可梦 / 旧绑定为空 */
    val species: String = "",
    /** 宝可梦形态 aspects（空格分隔）；非宝可梦 / 旧绑定为空 */
    val aspects: String = ""
)

/** 管理列表里的一家商店 */
data class CustomShopAdminInfo(
    val id: String,
    val name: String,
    val type: String,
    val enabled: Boolean,
    val pokemonCount: Int,
    val itemCount: Int,
    /** 实际绑定的 NPC 总数（[npcs] 最多只带 16 条） */
    val npcCount: Int,
    val npcs: List<CustomShopNpcInfo>,
    /** [MarketCurrency] 名（`PRIMARY` / `POINTS`）—— 管理界面显示用 */
    val currency: String = MarketCurrency.PRIMARY.name,
    /** [CustomShopMode] id（`normal` / `claim`）—— 管理界面显示用 */
    val mode: String = CustomShopMode.NORMAL.id,
    /** 领取周期（小时）—— 只有 `claim` 店用得到 */
    val claimHours: Int = DEFAULT_CLAIM_HOURS,
    /** 整店购买冷却（小时，0 = 不开）—— 只有 `normal` 店用得到 */
    val cooldownHours: Int = 0,
    /** 商品各自冷却（小时，0 = 不开）—— 只有 `normal` 店用得到 */
    val itemCooldownHours: Int = 0,
    /** 本店紫卡购买折扣覆盖（-1 = 跟随卡配置、0 = 本店不优惠、0~1 = 覆盖） */
    val purpleCardShopDiscount: Double = -1.0,
    /** 本店黑卡购买折扣覆盖（同上；黑卡优先于紫卡） */
    val blackCardShopDiscount: Double = -1.0,
    /** 抽奖店的**每次抽奖价格**（0 = 免费；只有 `gacha` 店用得到，2026-11-29 追加） */
    val gachaPrice: Long = 0L,
    /** 抽奖店**是否提供十连抽**（默认 false = 不提供；2026-11-29 追加，详情页「十连抽」开关回显用） */
    val allowTenPull: Boolean = false
)

/** 管理界面「附近实体」列表的一项 */
data class CustomShopNearbyInfo(
    val uuid: String,
    val typeId: String,
    val customName: String,
    val distance: Int,
    /** 已绑定到哪家店（空 = 未绑定） */
    val boundShopId: String,
    val boundShopName: String,
    /** 宝可梦物种 id（如 `cobblemon:pikachu`）；非宝可梦为空 */
    val species: String = "",
    /** 宝可梦形态 aspects（空格分隔）；非宝可梦为空 */
    val aspects: String = ""
)

/**
 * 商店管理界面的数据快照（S2C）。
 * 商店列表与「附近实体」一次下发：界面打开时只需要一个往返。
 */
data class CustomShopAdminListPayload(
    val shops: List<CustomShopAdminInfo>,
    val nearby: List<CustomShopNearbyInfo>
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<CustomShopAdminListPayload>(CobbleMarket.id("custom_shop_admin_list"))
        val CODEC: PacketCodec<PacketByteBuf, CustomShopAdminListPayload> = PacketCodec.of(
            { p, b ->
                b.writeInt(p.shops.size)
                p.shops.forEach { s ->
                    b.writeString(s.id, ADMIN_MAX_TEXT)
                    b.writeString(s.name, ADMIN_MAX_TEXT)
                    b.writeString(s.type, ADMIN_MAX_TEXT)
                    b.writeBoolean(s.enabled)
                    b.writeInt(s.pokemonCount)
                    b.writeInt(s.itemCount)
                    b.writeInt(s.npcCount)
                    b.writeString(s.currency, ADMIN_MAX_TEXT)
                    b.writeString(s.mode, ADMIN_MAX_TEXT)
                    b.writeInt(s.claimHours)
                    // ⚠ 追加在**末尾**（payload 顺序铁律）
                    b.writeInt(s.cooldownHours)
                    b.writeInt(s.itemCooldownHours)
                    // ⚠ 追加在**末尾**（payload 顺序铁律）
                    b.writeDouble(s.purpleCardShopDiscount)
                    b.writeDouble(s.blackCardShopDiscount)
                    // ⚠ 追加在本店的字段块末尾（2026-11-29：抽奖价格 / 是否允许十连）
                    b.writeLong(s.gachaPrice)
                    b.writeBoolean(s.allowTenPull)
                    b.writeInt(s.npcs.size)
                    s.npcs.forEach { n ->
                        b.writeString(n.uuid, ADMIN_MAX_TEXT)
                        b.writeString(n.typeId, ADMIN_MAX_ID)
                        b.writeString(n.customName, ADMIN_MAX_TEXT)
                        b.writeInt(n.distance)
                        b.writeString(n.species.take(ADMIN_MAX_ID), ADMIN_MAX_ID)
                        b.writeString(n.aspects.take(ADMIN_MAX_ID), ADMIN_MAX_ID)
                    }
                }
                b.writeInt(p.nearby.size)
                p.nearby.forEach { n ->
                    b.writeString(n.uuid, ADMIN_MAX_TEXT)
                    b.writeString(n.typeId, ADMIN_MAX_ID)
                    b.writeString(n.customName, ADMIN_MAX_TEXT)
                    b.writeInt(n.distance)
                    b.writeString(n.boundShopId, ADMIN_MAX_TEXT)
                    b.writeString(n.boundShopName, ADMIN_MAX_TEXT)
                    b.writeString(n.species.take(ADMIN_MAX_ID), ADMIN_MAX_ID)
                    b.writeString(n.aspects.take(ADMIN_MAX_ID), ADMIN_MAX_ID)
                }
            },
            { b ->
                val shopCount = b.readInt()
                if (shopCount < 0 || shopCount > ADMIN_MAX_SHOPS) {
                    throw IllegalArgumentException("custom shop admin count out of range: $shopCount")
                }
                val shops = List(shopCount) {
                    val id = b.readString(ADMIN_MAX_TEXT)
                    val name = b.readString(ADMIN_MAX_TEXT)
                    val type = b.readString(ADMIN_MAX_TEXT)
                    val enabled = b.readBoolean()
                    val pokemonCount = b.readInt()
                    val itemCount = b.readInt()
                    val npcCount = b.readInt()
                    val currency = b.readString(ADMIN_MAX_TEXT)
                    val mode = b.readString(ADMIN_MAX_TEXT)
                    val claimHours = b.readInt()
                    val cooldownHours = b.readInt()
                    val itemCooldownHours = b.readInt()
                    val purpleCardShopDiscount = b.readDouble()
                    val blackCardShopDiscount = b.readDouble()
                    val gachaPrice = b.readLong()
                    val allowTenPull = b.readBoolean()
                    val npcListCount = b.readInt()
                    if (npcListCount < 0 || npcListCount > ADMIN_MAX_NPCS_PER_SHOP) {
                        throw IllegalArgumentException("custom shop admin npc count out of range: $npcListCount")
                    }
                    val npcs = List(npcListCount) {
                        CustomShopNpcInfo(
                            uuid = b.readString(ADMIN_MAX_TEXT),
                            typeId = b.readString(ADMIN_MAX_ID),
                            customName = b.readString(ADMIN_MAX_TEXT),
                            distance = b.readInt(),
                            species = b.readString(ADMIN_MAX_ID),
                            aspects = b.readString(ADMIN_MAX_ID)
                        )
                    }
                    CustomShopAdminInfo(
                        id, name, type, enabled, pokemonCount, itemCount, npcCount, npcs, currency, mode,
                        claimHours, cooldownHours, itemCooldownHours, purpleCardShopDiscount, blackCardShopDiscount,
                        gachaPrice, allowTenPull
                    )
                }
                val nearbyCount = b.readInt()
                if (nearbyCount < 0 || nearbyCount > ADMIN_MAX_NEARBY) {
                    throw IllegalArgumentException("custom shop admin nearby count out of range: $nearbyCount")
                }
                val nearby = List(nearbyCount) {
                    CustomShopNearbyInfo(
                        uuid = b.readString(ADMIN_MAX_TEXT),
                        typeId = b.readString(ADMIN_MAX_ID),
                        customName = b.readString(ADMIN_MAX_TEXT),
                        distance = b.readInt(),
                        boundShopId = b.readString(ADMIN_MAX_TEXT),
                        boundShopName = b.readString(ADMIN_MAX_TEXT),
                        species = b.readString(ADMIN_MAX_ID),
                        aspects = b.readString(ADMIN_MAX_ID)
                    )
                }
                CustomShopAdminListPayload(shops, nearby)
            }
        )
    }
}

// ── C2S ──

data class RequestCustomShopAdminPayload(val unused: Boolean = false) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestCustomShopAdminPayload>(CobbleMarket.id("request_custom_shop_admin"))
        val CODEC: PacketCodec<PacketByteBuf, RequestCustomShopAdminPayload> = PacketCodec.of(
            { _, _ -> }, { RequestCustomShopAdminPayload() }
        )
    }
}

data class CreateCustomShopPayload(
    val id: String,
    val name: String,
    val type: String,
    /** [MarketCurrency] 名（`PRIMARY` / `POINTS`）；空 = 兼容旧客户端，落主货币 */
    val currency: String = MarketCurrency.PRIMARY.name,
    /** [CustomShopMode] id（`normal` / `claim`） */
    val mode: String = CustomShopMode.NORMAL.id,
    /** 领取周期（小时）；只有 `claim` 用得到 */
    val claimHours: Int = DEFAULT_CLAIM_HOURS,
    /** 整店购买冷却（小时，0 = 不开）；`normal` 与 `gacha`（抽奖后的整店冷却）用得到 */
    val cooldownHours: Int = 0,
    /** 商品各自冷却（小时，0 = 不开）；只有 `normal` 店用（抽奖店的档位冷却已移除） */
    val itemCooldownHours: Int = 0,
    /** 抽奖店：每次抽奖价格（0 = 免费）；只有 `gacha` 用得到 */
    val gachaPrice: Long = 0L,
    /** 抽奖店：是否提供十连抽（默认 false = 不提供；2026-11-29 追加，只对 `gacha` 有意义） */
    val allowTenPull: Boolean = false
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<CreateCustomShopPayload>(CobbleMarket.id("create_custom_shop"))
        val CODEC: PacketCodec<PacketByteBuf, CreateCustomShopPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.id, ADMIN_MAX_TEXT)
                b.writeString(p.name, ADMIN_MAX_TEXT)
                b.writeString(p.type, ADMIN_MAX_TEXT)
                // ⚠ 追加在**末尾**（payload 顺序铁律）
                b.writeString(p.currency, ADMIN_MAX_TEXT)
                b.writeString(p.mode, ADMIN_MAX_TEXT)
                b.writeInt(p.claimHours)
                // ⚠ 追加在**末尾**（payload 顺序铁律）
                b.writeInt(p.cooldownHours)
                b.writeInt(p.itemCooldownHours)
                b.writeLong(p.gachaPrice)
                // ⚠ 追加在**末尾**（payload 顺序铁律）
                b.writeBoolean(p.allowTenPull)
            },
            { b ->
                CreateCustomShopPayload(
                    id = b.readString(ADMIN_MAX_TEXT),
                    name = b.readString(ADMIN_MAX_TEXT),
                    type = b.readString(ADMIN_MAX_TEXT),
                    currency = b.readString(ADMIN_MAX_TEXT),
                    mode = b.readString(ADMIN_MAX_TEXT),
                    claimHours = b.readInt(),
                    cooldownHours = b.readInt(),
                    itemCooldownHours = b.readInt(),
                    gachaPrice = b.readLong(),
                    allowTenPull = b.readBoolean()
                )
            }
        )
    }
}

data class RenameCustomShopPayload(val id: String, val name: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RenameCustomShopPayload>(CobbleMarket.id("rename_custom_shop"))
        val CODEC: PacketCodec<PacketByteBuf, RenameCustomShopPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeString(p.name, ADMIN_MAX_TEXT) },
            { b -> RenameCustomShopPayload(b.readString(ADMIN_MAX_TEXT), b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

data class SetCustomShopTypePayload(val id: String, val type: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SetCustomShopTypePayload>(CobbleMarket.id("set_custom_shop_type"))
        val CODEC: PacketCodec<PacketByteBuf, SetCustomShopTypePayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeString(p.type, ADMIN_MAX_TEXT) },
            { b -> SetCustomShopTypePayload(b.readString(ADMIN_MAX_TEXT), b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

/**
 * 设置已有商店的**整店购买冷却**（小时，0 = 不开）—— 2026-10-26 管理界面「设置冷却」用。
 * ⚠ 与建店时的冷却字段同源（[CustomShopState.setCooldownHours]）；只对普通购买店有意义。
 */
data class SetCustomShopCooldownPayload(
    val id: String,
    /** 整店冷却（小时，0 = 不开） */
    val hours: Int,
    /** 商品各自冷却（小时，0 = 不开） */
    val itemHours: Int = 0
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SetCustomShopCooldownPayload>(CobbleMarket.id("set_custom_shop_cooldown"))
        val CODEC: PacketCodec<PacketByteBuf, SetCustomShopCooldownPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeInt(p.hours); b.writeInt(p.itemHours) },
            { b -> SetCustomShopCooldownPayload(b.readString(ADMIN_MAX_TEXT), b.readInt(), b.readInt()) }
        )
    }
}

/**
 * 设置**抽奖店的每次抽奖价格**（2026-11-29 管理端详情页「抽奖价格」）。
 *
 * 0 = 免费；只有 `gacha` 店用得到，服务端对其它模式按类型错误拒绝。
 */
data class SetCustomShopGachaPricePayload(
    val id: String,
    val price: Long
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SetCustomShopGachaPricePayload>(CobbleMarket.id("set_custom_shop_gacha_price"))
        val CODEC: PacketCodec<PacketByteBuf, SetCustomShopGachaPricePayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeLong(p.price) },
            { b -> SetCustomShopGachaPricePayload(b.readString(ADMIN_MAX_TEXT), b.readLong()) }
        )
    }
}

/**
 * 设置**抽奖店是否提供十连抽**（2026-11-29 管理端详情页「十连抽」开关）。
 *
 * ⚠ 这是服务端最终判据（`GachaService.roll` 会拒绝 tenPull）；只有 `gacha` 店用得到，
 *   服务端对其它模式按类型错误拒绝。关掉后玩家界面只显示「抽一次」按钮。
 */
data class SetCustomShopTenPullPayload(
    val id: String,
    val allow: Boolean
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SetCustomShopTenPullPayload>(CobbleMarket.id("set_custom_shop_ten_pull"))
        val CODEC: PacketCodec<PacketByteBuf, SetCustomShopTenPullPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeBoolean(p.allow) },
            { b -> SetCustomShopTenPullPayload(b.readString(ADMIN_MAX_TEXT), b.readBoolean()) }
        )
    }
}

/**
 * 设置一家商店的**卡片购买折扣覆盖**（2026-10-28 管理界面「优惠」输入框）。
 *
 * 语义：`-1` = 跟随卡配置、`0` = 本店不给折扣、`0~1` = 覆盖值（如 0.05 = 5%）。
 * ⚠ 与手续费减免是两件事：这只影响本店的**商品价格**。
 */
data class SetCustomShopDiscountPayload(
    val id: String,
    /** 紫卡折扣覆盖（-1 / 0~1） */
    val purple: Double,
    /** 黑卡折扣覆盖（-1 / 0~1） */
    val black: Double
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SetCustomShopDiscountPayload>(CobbleMarket.id("set_custom_shop_discount"))
        val CODEC: PacketCodec<PacketByteBuf, SetCustomShopDiscountPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeDouble(p.purple); b.writeDouble(p.black) },
            { b -> SetCustomShopDiscountPayload(b.readString(ADMIN_MAX_TEXT), b.readDouble(), b.readDouble()) }
        )
    }
}

/**
 * 清空一家商店**所有玩家的冷却记录**（整店 + 各格），立即生效（2026-10-27 用户要求，方便服主测试）。
 *
 * ⚠ 只清**运行时记录**，不动商店设置值；清完要给在线玩家补发冷却状态包，否则客户端缓存还显示倒计时。
 */
data class ResetCustomShopCooldownPayload(val id: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<ResetCustomShopCooldownPayload>(CobbleMarket.id("reset_custom_shop_cooldown"))
        val CODEC: PacketCodec<PacketByteBuf, ResetCustomShopCooldownPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT) },
            { b -> ResetCustomShopCooldownPayload(b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

/**
 * 清空一家**领取店**所有玩家的领取周期，立即生效（2026-11-09）。
 *
 * 领取按钮旁倒计时来自 `CustomShopClaimState`，购买冷却重置不碰它 —— 以前领取店没有任何
 * 「立即重置」入口，只能删店重建。⚠ 只清运行时记录、不动领取周期设置；清完要给在线玩家补发
 * 领取状态包，否则客户端缓存还显示倒计时。
 */
data class ResetCustomShopClaimPayload(val id: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<ResetCustomShopClaimPayload>(CobbleMarket.id("reset_custom_shop_claim"))
        val CODEC: PacketCodec<PacketByteBuf, ResetCustomShopClaimPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT) },
            { b -> ResetCustomShopClaimPayload(b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

data class SetCustomShopEnabledPayload(val id: String, val enabled: Boolean) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SetCustomShopEnabledPayload>(CobbleMarket.id("set_custom_shop_enabled"))
        val CODEC: PacketCodec<PacketByteBuf, SetCustomShopEnabledPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT); b.writeBoolean(p.enabled) },
            { b -> SetCustomShopEnabledPayload(b.readString(ADMIN_MAX_TEXT), b.readBoolean()) }
        )
    }
}

data class DeleteCustomShopPayload(val id: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<DeleteCustomShopPayload>(CobbleMarket.id("delete_custom_shop"))
        val CODEC: PacketCodec<PacketByteBuf, DeleteCustomShopPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.id, ADMIN_MAX_TEXT) },
            { b -> DeleteCustomShopPayload(b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

data class BindCustomShopNpcPayload(val shopId: String, val npcUuid: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<BindCustomShopNpcPayload>(CobbleMarket.id("bind_custom_shop_npc"))
        val CODEC: PacketCodec<PacketByteBuf, BindCustomShopNpcPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.shopId, ADMIN_MAX_TEXT); b.writeString(p.npcUuid, ADMIN_MAX_TEXT) },
            { b -> BindCustomShopNpcPayload(b.readString(ADMIN_MAX_TEXT), b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

data class UnbindCustomShopNpcPayload(val npcUuid: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<UnbindCustomShopNpcPayload>(CobbleMarket.id("unbind_custom_shop_npc"))
        val CODEC: PacketCodec<PacketByteBuf, UnbindCustomShopNpcPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.npcUuid, ADMIN_MAX_TEXT) },
            { b -> UnbindCustomShopNpcPayload(b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

data class RequestOpenCustomShopPayload(val shopId: String) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestOpenCustomShopPayload>(CobbleMarket.id("request_open_custom_shop"))
        val CODEC: PacketCodec<PacketByteBuf, RequestOpenCustomShopPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.shopId, ADMIN_MAX_TEXT) },
            { b -> RequestOpenCustomShopPayload(b.readString(ADMIN_MAX_TEXT)) }
        )
    }
}

/**
 * **自定义商店管理界面的服务端**（2026-10-21）。
 *
 * 全部操作判 `points.shop`（不认 OP；控制台不是玩家，进不了这个界面）。
 * 管理端的写操作**不要求距离**（与上架 / 补货一致）；只有**绑定 NPC**要复核 16 格，
 * 防伪造包远程把实体绑走。
 */
object CustomShopAdminNetwork {

    fun register() {
        registerS2CType(CustomShopAdminListPayload.ID, CustomShopAdminListPayload.CODEC)

        registerC2S(RequestCustomShopAdminPayload.ID, RequestCustomShopAdminPayload.CODEC) { _, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allow(player.uuid, "custom_shop_admin_list", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute { sendToPlayer(player, buildList(player)) }
        }

        registerC2S(CreateCustomShopPayload.ID, CreateCustomShopPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_create", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val type = parseType(payload.type)
                if (type == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_TYPE, payload.type))
                    return@execute
                }
                // 币种来自创建请求 ⇒ 用**严格版**解析（非法值必须拒绝，防篡改）
                val currency = MarketCurrency.fromRequest(payload.currency)
                if (currency == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_CURRENCY, payload.currency))
                    return@execute
                }
                val mode = CustomShopMode.fromRequest(payload.mode)
                if (mode == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_MODE, payload.mode))
                    return@execute
                }
                // 0 = 每个玩家只能领取一次（新手礼包，2026-11-29 用户拍板）⇒ 与 create 的校验一致
                if (payload.claimHours !in 0..MAX_CLAIM_HOURS) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_PERIOD, payload.claimHours))
                    return@execute
                }
                if (payload.cooldownHours !in 0..MAX_COOLDOWN_HOURS) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_COOLDOWN, payload.cooldownHours))
                    return@execute
                }
                if (payload.itemCooldownHours !in 0..MAX_COOLDOWN_HOURS) {
                    sendResult(
                        player, false,
                        customShopErrorText(CustomShopError.INVALID_COOLDOWN, payload.itemCooldownHours)
                    )
                    return@execute
                }
                if (payload.gachaPrice !in 0L..MAX_GACHA_PRICE) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_PRICE))
                    return@execute
                }
                val state = CustomShopState.get(player.server)
                val error = state.create(
                    payload.id, payload.name, type, currency, mode, payload.claimHours, payload.cooldownHours,
                    payload.itemCooldownHours, payload.gachaPrice, payload.allowTenPull
                )
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                val shop = state.find(payload.id.trim().lowercase())
                sendResult(
                    player,
                    true,
                    Text.translatable("cobblemarket.shop.created", shop?.id.orEmpty(), shop?.name.orEmpty())
                )
                sendToPlayer(player, buildList(player))
            }
        }

        registerC2S(RenameCustomShopPayload.ID, RenameCustomShopPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_rename", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val error = state.rename(payload.id, payload.name)
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                sendResult(
                    player,
                    true,
                    Text.translatable(
                        "cobblemarket.shop.renamed", payload.id,
                        state.find(payload.id)?.name.orEmpty()
                    )
                )
                sendToPlayer(player, buildList(player))
            }
        }

        // 抽奖店：修改「每次抽奖价格」（管理端详情页；创建窗只在建店时设一次）
        registerC2S(SetCustomShopGachaPricePayload.ID, SetCustomShopGachaPricePayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_gacha_price", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                if (payload.price !in 0L..MAX_GACHA_PRICE) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_PRICE))
                    return@execute
                }
                val state = CustomShopState.get(player.server)
                val error = state.setGachaPrice(payload.id, payload.price)
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                sendResult(
                    player,
                    true,
                    Text.translatable("cobblemarket.gacha.price_set", payload.price)
                )
                sendToPlayer(player, buildList(player))
            }
        }

        // 抽奖店：切换「是否提供十连抽」（管理端详情页；服务端最终判据在 GachaService.roll）
        registerC2S(SetCustomShopTenPullPayload.ID, SetCustomShopTenPullPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_ten_pull", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val error = state.setAllowTenPull(payload.id, payload.allow)
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                sendResult(
                    player,
                    true,
                    Text.translatable(
                        if (payload.allow) "cobblemarket.shop_admin.detail.ten_pull_set_on"
                        else "cobblemarket.shop_admin.detail.ten_pull_set_off"
                    )
                )
                sendToPlayer(player, buildList(player))
            }
        }

        registerC2S(SetCustomShopTypePayload.ID, SetCustomShopTypePayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_type", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val type = parseType(payload.type)
                if (type == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.INVALID_TYPE, payload.type))
                    return@execute
                }
                val state = CustomShopState.get(player.server)
                val error = state.setType(payload.id, type)
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                // 回执文案按模式分：抽奖店不说「出售」（2026-11-29 用户指出 —— 抽奖模式的提示还是出售）
                val msgKey = if (state.find(payload.id)?.mode == com.shusheng.cobblemarket.currency.CustomShopMode.GACHA) {
                    "cobblemarket.shop.type_set_gacha"
                } else "cobblemarket.shop.type_set"
                sendResult(
                    player,
                    true,
                    Text.translatable(
                        msgKey, payload.id,
                        com.shusheng.cobblemarket.currency.customShopTypeText(type)
                    )
                )
                sendToPlayer(player, buildList(player))
            }
        }

        // 设置已有商店的整店冷却（管理界面「设置冷却」）
        registerC2S(SetCustomShopCooldownPayload.ID, SetCustomShopCooldownPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_cooldown", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val shopErr = state.setCooldownHours(payload.id, payload.hours)
                val itemErr = if (shopErr == null) state.setItemCooldownHours(payload.id, payload.itemHours) else null
                val error = shopErr ?: itemErr
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                // 回执按模式分：抽奖店没有「商品各自冷却」，别带上后半句（2026-11-30 排查）
                val gacha = state.find(payload.id)?.mode == CustomShopMode.GACHA
                sendResult(
                    player,
                    true,
                    if (gacha) {
                        Text.translatable(
                            "cobblemarket.shop.cooldown_set_gacha", payload.id, payload.hours
                        )
                    } else {
                        Text.translatable(
                            "cobblemarket.shop.cooldown_set", payload.id, payload.hours, payload.itemHours
                        )
                    }
                )
                sendToPlayer(player, buildList(player))
            }
        }

        // 设置商店的卡片购买折扣覆盖（管理界面「优惠」输入框；-1 = 跟随卡配置）
        registerC2S(SetCustomShopDiscountPayload.ID, SetCustomShopDiscountPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(
                    player, "custom_shop_admin_discount", RequestThrottle.WRITE_INTERVAL_MS
                )
            ) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val error = state.setShopCardDiscounts(payload.id, payload.purple, payload.black)
                // 诊断（2026-10-28）：确认服务端收到并写入成功
                CobbleMarket.LOGGER.info(
                    "[ShopDiscount] set shop={} purple={} black={} err={}",
                    payload.id, payload.purple, payload.black, error?.name ?: "ok"
                )
                if (error != null) {
                    sendResult(player, false, customShopErrorText(error, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                sendResult(player, true, Text.translatable("cobblemarket.shop.discount_set", payload.id))
                // 管理界面要立刻显示新值；正在看这家店的买家也该刷新折扣提示
                sendToPlayer(player, buildList(player))
                PointMarketNetwork.refreshCardDiscountForViewers(player.server, payload.id)
            }
        }

        // 清空一家商店**所有玩家**的冷却记录（整店 + 各格），立即生效（服主测试用）
        registerC2S(ResetCustomShopCooldownPayload.ID, ResetCustomShopCooldownPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(
                    player, "custom_shop_admin_cooldown_reset", RequestThrottle.WRITE_INTERVAL_MS
                )
            ) {
                return@registerC2S
            }
            player.server.execute {
                val shop = CustomShopState.get(player.server).find(payload.id) ?: run {
                    sendResult(player, false, customShopErrorText(CustomShopError.NOT_FOUND, payload.id))
                    return@execute
                }
                // ⚠ 只有真的清掉记录才 requestSave：什么都没清时状态不脏、不会写盘，
                //   空跑会让 PersistHelper 的 mtime 验证误报「保存失败」（2026-11-09 实测踩到）
                val changed = CustomShopCooldownState.get(player.server).clearShop(shop.id)
                if (changed) PersistHelper.requestSave(player.server)
                // 在线玩家补发冷却状态：否则客户端缓存还显示倒计时（重置了却看不出来）
                player.server.playerManager.playerList.forEach { online ->
                    sendToPlayer(online, PointMarketNetwork.buildCooldownStatus(online, shop))
                }
                // 回执按模式分：抽奖店不说「可立即购买」（2026-11-30 排查）
                val resetKey = if (shop.mode == CustomShopMode.GACHA) {
                    "cobblemarket.shop.cooldown_reset_gacha"
                } else {
                    "cobblemarket.shop.cooldown_reset"
                }
                sendResult(player, true, Text.translatable(resetKey, shop.id))
                sendToPlayer(player, buildList(player))
            }
        }

        // 清空一家**领取店**所有玩家的领取周期，立即生效（服主测试 / 手动刷新）
        registerC2S(ResetCustomShopClaimPayload.ID, ResetCustomShopClaimPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(
                    player, "custom_shop_admin_claim_reset", RequestThrottle.WRITE_INTERVAL_MS
                )
            ) {
                return@registerC2S
            }
            player.server.execute {
                val shop = CustomShopState.get(player.server).find(payload.id) ?: run {
                    sendResult(player, false, customShopErrorText(CustomShopError.NOT_FOUND, payload.id))
                    return@execute
                }
                val changed = CustomShopClaimState.get(player.server).clearShop(shop.id)
                if (changed) PersistHelper.requestSave(player.server)
                // 在线玩家补发领取状态：否则客户端缓存还显示倒计时（重置了却看不出来）
                player.server.playerManager.playerList.forEach { online ->
                    sendToPlayer(online, PointMarketNetwork.buildClaimStatus(online, shop))
                }
                sendResult(player, true, Text.translatable("cobblemarket.shop.claim_reset", shop.id))
                sendToPlayer(player, buildList(player))
            }
        }

        registerC2S(SetCustomShopEnabledPayload.ID, SetCustomShopEnabledPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_enabled", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                if (!CustomShopState.get(player.server).setEnabled(payload.id, payload.enabled)) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NOT_FOUND, payload.id))
                    return@execute
                }
                PersistHelper.requestSave(player.server)
                sendResult(
                    player,
                    true,
                    Text.translatable(
                        if (payload.enabled) "cobblemarket.shop.opened" else "cobblemarket.shop.closed_admin",
                        payload.id
                    )
                )
                sendToPlayer(player, buildList(player))
            }
        }

        registerC2S(DeleteCustomShopPayload.ID, DeleteCustomShopPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_delete", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val shop = state.find(payload.id)
                if (shop == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NOT_FOUND, payload.id))
                    return@execute
                }
                val name = shop.name
                val entries = shop.entryCount()
                // 抽奖店没有格子商品，回执改成「奖池一并清除」（2026-11-30 排查）
                val gacha = shop.mode == CustomShopMode.GACHA
                state.delete(payload.id)
                // 同 id 重建的店不能继承旧冷却 / 领取周期：删店时一并清掉
                CustomShopCooldownState.get(player.server).clearShop(payload.id.trim().lowercase())
                CustomShopClaimState.get(player.server).clearShop(payload.id.trim().lowercase())
                PersistHelper.requestSave(player.server)
                sendResult(
                    player,
                    true,
                    if (gacha) {
                        Text.translatable("cobblemarket.shop.deleted_gacha", payload.id, name)
                    } else {
                        Text.translatable("cobblemarket.shop.deleted", payload.id, name, entries)
                    }
                )
                sendToPlayer(player, buildList(player))
            }
        }

        registerC2S(BindCustomShopNpcPayload.ID, BindCustomShopNpcPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_bind", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val shop = state.find(payload.shopId)
                if (shop == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NOT_FOUND, payload.shopId))
                    return@execute
                }
                val uuid = runCatching { UUID.fromString(payload.npcUuid) }.getOrNull()
                if (uuid == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NPC_NOT_FOUND))
                    return@execute
                }
                val entity = player.serverWorld.getEntity(uuid)
                if (entity == null || !entity.isAlive) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NPC_NOT_FOUND))
                    return@execute
                }
                if (entity is ServerPlayerEntity) {
                    sendResult(player, false, Text.translatable("cobblemarket.shop.err.bind_player"))
                    return@execute
                }
                if (entity.squaredDistanceTo(player) > ADMIN_BIND_RADIUS * ADMIN_BIND_RADIUS) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NPC_TOO_FAR))
                    return@execute
                }
                val typeId = Registries.ENTITY_TYPE.getId(entity.type).toString()
                val customName = entity.customName?.string.orEmpty()
                val species = NpcDisplayMeta.speciesOf(entity)
                val aspects = NpcDisplayMeta.aspectsOf(entity)
                when (val error = state.bind(payload.shopId, uuid, typeId, customName, species, aspects)) {
                    null -> {
                        PersistHelper.requestSave(player.server)
                        sendResult(player, true, Text.translatable("cobblemarket.shop.bound", shop.name, entity.name))
                        sendToPlayer(player, buildList(player))
                    }
                    CustomShopError.ALREADY_BOUND -> {
                        val owner = state.shopForNpc(uuid)?.name.orEmpty()
                        sendResult(
                            player,
                            false,
                            customShopErrorText(CustomShopError.ALREADY_BOUND, entity.name, owner)
                        )
                    }
                    else -> sendResult(player, false, customShopErrorText(error))
                }
            }
        }

        registerC2S(UnbindCustomShopNpcPayload.ID, UnbindCustomShopNpcPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "custom_shop_admin_unbind", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val state = CustomShopState.get(player.server)
                val uuid = runCatching { UUID.fromString(payload.npcUuid) }.getOrNull()
                if (uuid == null) {
                    sendResult(player, false, customShopErrorText(CustomShopError.NPC_NOT_FOUND))
                    return@execute
                }
                val shop = state.shopForNpc(uuid)
                if (shop == null) {
                    sendResult(player, false, Text.translatable("cobblemarket.shop.err.not_bound_generic"))
                    return@execute
                }
                val entity = player.serverWorld.getEntity(uuid)
                val label = entity?.name ?: shop.npcMetaOf(uuid)?.customName?.takeIf { it.isNotEmpty() }
                    ?.let { Text.literal(it) } ?: Text.literal(uuid.toString())
                val shopName = shop.name
                state.unbind(uuid)
                PersistHelper.requestSave(player.server)
                sendResult(player, true, Text.translatable("cobblemarket.shop.unbound", label, shopName))
                sendToPlayer(player, buildList(player))
            }
        }

        registerC2S(RequestOpenCustomShopPayload.ID, RequestOpenCustomShopPayload.CODEC) { payload, player ->
            if (!MarketPermissions.has(player, MarketPermissions.POINTS_SHOP)) return@registerC2S
            if (!RequestThrottle.allow(player.uuid, "custom_shop_admin_open", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val shop = CustomShopState.get(player.server).find(payload.shopId) ?: return@execute
                // returnToAdmin = true：商品编辑界面的「返回」回到这个管理界面，而不是回游戏
                PointMarketNetwork.openCustomShop(player, shop, returnToAdmin = true)
            }
        }
    }

    // ── 数据组装 ──

    private fun parseType(raw: String): CustomShopType? {
        val id = raw.trim().lowercase()
        return CustomShopType.values().firstOrNull { it.id == id }
    }

    private fun sendResult(player: ServerPlayerEntity, success: Boolean, message: Text) {
        sendToPlayer(player, MarketResultPayload(success, message))
    }

    private fun buildList(player: ServerPlayerEntity): CustomShopAdminListPayload {
        val state = CustomShopState.get(player.server)
        val shops = state.all().map { shop ->
            val npcEntries = shop.npcMetaEntries()
            val npcs = npcEntries.take(ADMIN_MAX_NPCS_PER_SHOP).map { (uuid, meta) ->
                val entity = player.serverWorld.getEntity(uuid)
                val typeId = meta?.typeId?.takeIf { it.isNotEmpty() }
                    ?: entity?.let { Registries.ENTITY_TYPE.getId(it.type).toString() }.orEmpty()
                val customName = meta?.customName?.takeIf { it.isNotEmpty() }
                    ?: entity?.customName?.string.orEmpty()
                // 物种 / aspects：旧绑定没有，实体还在就现场解析（不在 = 空，客户端画通用图标）
                val species = meta?.species?.takeIf { it.isNotEmpty() } ?: NpcDisplayMeta.speciesOf(entity)
                val aspects = meta?.aspects?.takeIf { it.isNotEmpty() } ?: NpcDisplayMeta.aspectsOf(entity)
                val distance = entity?.let { sqrt(it.squaredDistanceTo(player)).toInt() } ?: -1
                CustomShopNpcInfo(uuid.toString(), typeId, customName, distance, species, aspects)
            }
            CustomShopAdminInfo(
                id = shop.id,
                name = shop.name,
                type = shop.type.id,
                enabled = shop.enabled,
                pokemonCount = shop.pokemonCount(),
                itemCount = shop.itemCount(),
                npcCount = shop.npcCount(),
                npcs = npcs,
                currency = shop.currency.name,
                mode = shop.mode.id,
                claimHours = shop.claimHours,
                cooldownHours = shop.cooldownHours,
                itemCooldownHours = shop.itemCooldownHours,
                purpleCardShopDiscount = shop.purpleCardShopDiscount,
                blackCardShopDiscount = shop.blackCardShopDiscount,
                gachaPrice = shop.gachaPrice,
                allowTenPull = shop.allowTenPull
            )
        }

        val nearby = player.serverWorld
            .getOtherEntities(player, player.boundingBox.expand(ADMIN_NEARBY_RADIUS)) { e ->
                e.isAlive && e !is ServerPlayerEntity && e is net.minecraft.entity.LivingEntity
            }
            .sortedBy { it.squaredDistanceTo(player) }
            .take(ADMIN_MAX_NEARBY)
            .map { entity ->
                val bound = state.shopForNpc(entity.uuid)
                CustomShopNearbyInfo(
                    uuid = entity.uuid.toString(),
                    typeId = Registries.ENTITY_TYPE.getId(entity.type).toString(),
                    customName = entity.customName?.string.orEmpty(),
                    distance = sqrt(entity.squaredDistanceTo(player)).toInt(),
                    boundShopId = bound?.id.orEmpty(),
                    boundShopName = bound?.name.orEmpty(),
                    species = NpcDisplayMeta.speciesOf(entity),
                    aspects = NpcDisplayMeta.aspectsOf(entity)
                )
            }

        return CustomShopAdminListPayload(shops, nearby)
    }
}
