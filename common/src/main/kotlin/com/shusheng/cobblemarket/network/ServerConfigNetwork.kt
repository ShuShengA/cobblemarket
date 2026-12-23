package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload

/**
 * 服务器配置可视化编辑（入口界面「服务器配置」按钮 / 服务器配置节点）：
 * 打开界面请求快照 → 数字输入框失焦提交 / 开关即时提交 → 服务端钳制 + 落盘 + 回发新快照。
 * 货币配置不在此列（运行时切换账本错乱，需重启生效，见 /market reload）；
 * auctionDurationOptions 列表项也不在此列（保留 json 编辑）。
 */

// ── C2S: 打开配置界面时请求快照 ──

data class RequestServerConfigPayload(val dummy: Int = 0) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<RequestServerConfigPayload>(CobbleMarket.id("request_server_config"))
        // 不用 PacketCodec.unit：unit 校验发送对象与注册实例 identity 一致，
        // 每次 sendToServer 都是新实例会直接抛 "Can't encode" 断连（neoforge 实测踩坑）
        val CODEC: PacketCodec<PacketByteBuf, RequestServerConfigPayload> = PacketCodec.of(
            { p, b -> b.writeInt(p.dummy) },
            { b -> RequestServerConfigPayload(b.readInt()) }
        )
    }
}

// ── S2C: 配置快照 ──

data class ServerConfigDataPayload(
    val pokemonFee: Double,
    val itemFee: Double,
    val maxPokemonListings: Int,
    val maxItemListings: Int,
    val listingDays: Int,
    val pendingDays: Int,
    val auctionFee: Double,
    val auctionMinBid: Int,
    val antiSnipe: Int,
    val maxAuctions: Int,
    val buyOrderFee: Double,
    val buyOrderExpiry: Int,
    val maxBuyOrders: Int,
    val eggTrading: Boolean,
    /** 拍卖时长选项，逗号分隔（分钟）；服务端解析为 List<Int> */
    val auctionDurations: String,
    /** 市场 ID 卡的背景图文件名（空 = 用内置图）；图放 `config/cobblemarket/idcard/` */
    val idCardBackground: String,
    // ── 金融系统（喵喵银行）配置 ──
    val financeEnabled: Boolean,
    val cashLoanEnabled: Boolean,
    val consumerLoanEnabled: Boolean,
    /** 分期方案文本（"3:0.005,6:0.008,12:0.012"） */
    val loanPlans: String,
    val creditRecent30: Double,
    val creditHistory: Double,
    val creditDebt: Double,
    val creditMin: Long,
    val creditMax: Long,
    /** 额度冷却时长（小时，0=不冷却） */
    val creditCooldown: Long,
    /** 活期存款日利率 */
    val dailyDepositRate: Double,
    val tradePairWindowDays: Long,
    val tradePairMaxTrades: Long,
    val purpleCardCount: Long,
    val purpleCardCreditLimit: Long,
    val purpleCardSelfApply: Boolean,
    val purpleCardApplyAsset: Long,
    val purpleCardApplyVolume: Long,
    val purpleCardApplyCredit: Long,
    val purpleCardApplyDeposit: Long,
    val purpleCardApplyNoOverdue: Boolean,
    val purpleCardApplySeen: Long,
    val purpleCardApplyDex: Long,
    val purpleCardApplyFee: Long,
    val purpleCardRedoFee: Long,
    val purpleCardFeeDiscount: Double,
    /** 紫卡官方商店购买折扣比例（0~1；0 = 无折扣） */
    val purpleCardShopDiscount: Double,
    val blackCardCount: Long,
    val blackCardCreditLimit: Long,
    val blackCardSelfApply: Boolean,
    val blackCardApplyAsset: Long,
    val blackCardApplyVolume: Long,
    val blackCardApplyDeposit: Long,
    val blackCardApplyNoOverdue: Boolean,
    val blackCardApplySeen: Long,
    val blackCardApplyDex: Long,
    val blackCardApplyFee: Long,
    val blackCardRedoFee: Long,
    val blackCardFeeDiscount: Double,
    /** 黑卡官方商店购买折扣比例（0~1；0 = 无折扣） */
    val blackCardShopDiscount: Double,
    val autoRepayMinBalance: Long,
    val ipDebtLimit: Long,
    val overdueFeeDouble: Int,
    val overdueFreeze: Int,
    val overdueBadDebt: Int,
    /** 展示冷却（秒）：精灵 / ID 卡 / 物品三种展示共用；1~3600，默认 10（2026-10-18） */
    val shareCooldownSeconds: Int,
    /** 精灵市场开关（默认开）：关闭后不能上架 / 购买精灵，存量挂单也不可交易 */
    val pokemonMarketEnabled: Boolean,
    /** 物品市场开关（默认开），语义同上 */
    val itemMarketEnabled: Boolean,
    /** 拍卖场开关（默认开）：关闭后不能创建拍卖 / 出价 */
    val auctionEnabled: Boolean,
    /** 拍卖场的精灵子开关（默认开） */
    val auctionPokemonEnabled: Boolean,
    /** 拍卖场的物品子开关（默认开） */
    val auctionItemEnabled: Boolean,
    /** 求购单开关（默认开）：关闭后不能创建求购 / 交付 */
    val buyOrderEnabled: Boolean,
    /** 求购单的精灵子开关（默认开） */
    val buyOrderPokemonEnabled: Boolean,
    /** 求购单的物品子开关（默认开） */
    val buyOrderItemEnabled: Boolean,
    /** 悬停窗口显示能力值（默认关，服主配置；2026-11-05） */
    val hoverStatsChart: Boolean,
    /** 照片展示开关（默认开，2026-11-20）：关闭后仍可拍照 / 预览，只是「发送到聊天」置灰 */
    val photoEnabled: Boolean,
    /** 拍照 / 相册总开关（默认开，2026-11-29）：关闭时快速功能界面隐藏相机 + 相册入口 */
    val photoCaptureEnabled: Boolean,
    /** 位置传送开关（默认开，2026-11-29）：关闭时隐藏传送入口 + 服务端拦截一切传送请求 */
    val teleportEnabled: Boolean,
    /** 单笔计入额上限（0 = 不限制，默认 200000）：单笔成交计入借款额度的封顶（防高价对刷刷额度） */
    val tradeCountedCap: Long,
    /** 照片展示冷却（秒）：独立于 shareCooldownSeconds；1~3600，默认 60（2026-12-24） */
    val photoCooldownSeconds: Int,
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<ServerConfigDataPayload>(CobbleMarket.id("server_config_data"))
        val CODEC: PacketCodec<PacketByteBuf, ServerConfigDataPayload> = PacketCodec.of(
            { p, b ->
                b.writeDouble(p.pokemonFee)
                b.writeDouble(p.itemFee)
                b.writeInt(p.maxPokemonListings)
                b.writeInt(p.maxItemListings)
                b.writeInt(p.listingDays)
                b.writeInt(p.pendingDays)
                b.writeDouble(p.auctionFee)
                b.writeInt(p.auctionMinBid)
                b.writeInt(p.antiSnipe)
                b.writeInt(p.maxAuctions)
                b.writeDouble(p.buyOrderFee)
                b.writeInt(p.buyOrderExpiry)
                b.writeInt(p.maxBuyOrders)
                b.writeBoolean(p.eggTrading)
                b.writeString(p.auctionDurations)
                b.writeString(p.idCardBackground)
                b.writeBoolean(p.financeEnabled)
                b.writeBoolean(p.cashLoanEnabled)
                b.writeBoolean(p.consumerLoanEnabled)
                b.writeString(p.loanPlans)
                b.writeDouble(p.creditRecent30)
                b.writeDouble(p.creditHistory)
                b.writeDouble(p.creditDebt)
                b.writeLong(p.creditCooldown)
                b.writeDouble(p.dailyDepositRate)
                b.writeLong(p.tradePairWindowDays)
                b.writeLong(p.tradePairMaxTrades)
                b.writeLong(p.purpleCardCount)
                b.writeLong(p.purpleCardCreditLimit)
                b.writeBoolean(p.purpleCardSelfApply)
                b.writeLong(p.purpleCardApplyAsset)
                b.writeLong(p.purpleCardApplyVolume)
                b.writeLong(p.purpleCardApplyCredit)
                b.writeLong(p.purpleCardApplyDeposit)
                b.writeBoolean(p.purpleCardApplyNoOverdue)
                b.writeLong(p.purpleCardApplySeen)
                b.writeLong(p.purpleCardApplyDex)
                b.writeLong(p.purpleCardApplyFee)
                b.writeLong(p.purpleCardRedoFee)
                b.writeDouble(p.purpleCardFeeDiscount)
                b.writeDouble(p.purpleCardShopDiscount)
                b.writeLong(p.blackCardCount)
                b.writeLong(p.blackCardCreditLimit)
                b.writeBoolean(p.blackCardSelfApply)
                b.writeLong(p.blackCardApplyAsset)
                b.writeLong(p.blackCardApplyVolume)
                b.writeLong(p.blackCardApplyDeposit)
                b.writeBoolean(p.blackCardApplyNoOverdue)
                b.writeLong(p.blackCardApplySeen)
                b.writeLong(p.blackCardApplyDex)
                b.writeLong(p.blackCardApplyFee)
                b.writeLong(p.blackCardRedoFee)
                b.writeDouble(p.blackCardFeeDiscount)
                b.writeDouble(p.blackCardShopDiscount)
                b.writeLong(p.creditMin)
                b.writeLong(p.creditMax)
                b.writeLong(p.autoRepayMinBalance)
                b.writeLong(p.ipDebtLimit)
                b.writeInt(p.overdueFeeDouble)
                b.writeInt(p.overdueFreeze)
                b.writeInt(p.overdueBadDebt)
                b.writeInt(p.shareCooldownSeconds)
                b.writeBoolean(p.pokemonMarketEnabled)
                b.writeBoolean(p.itemMarketEnabled)
                b.writeBoolean(p.auctionEnabled)
                b.writeBoolean(p.buyOrderEnabled)
                b.writeBoolean(p.auctionPokemonEnabled)
                b.writeBoolean(p.auctionItemEnabled)
                b.writeBoolean(p.buyOrderPokemonEnabled)
                b.writeBoolean(p.buyOrderItemEnabled)
                b.writeBoolean(p.hoverStatsChart)
                b.writeBoolean(p.photoEnabled)
                b.writeBoolean(p.photoCaptureEnabled)
                b.writeBoolean(p.teleportEnabled)
                b.writeLong(p.tradeCountedCap)
                b.writeInt(p.photoCooldownSeconds)
            },
            // 读端用具名参数，读写字段顺序必须一致
            { b -> ServerConfigDataPayload(
                pokemonFee = b.readDouble(),
                itemFee = b.readDouble(),
                maxPokemonListings = b.readInt(),
                maxItemListings = b.readInt(),
                listingDays = b.readInt(),
                pendingDays = b.readInt(),
                auctionFee = b.readDouble(),
                auctionMinBid = b.readInt(),
                antiSnipe = b.readInt(),
                maxAuctions = b.readInt(),
                buyOrderFee = b.readDouble(),
                buyOrderExpiry = b.readInt(),
                maxBuyOrders = b.readInt(),
                eggTrading = b.readBoolean(),
                auctionDurations = b.readString(),
                idCardBackground = b.readString(),
                financeEnabled = b.readBoolean(),
                cashLoanEnabled = b.readBoolean(),
                consumerLoanEnabled = b.readBoolean(),
                loanPlans = b.readString(),
                creditRecent30 = b.readDouble(),
                creditHistory = b.readDouble(),
                creditDebt = b.readDouble(),
                creditCooldown = b.readLong(),
                dailyDepositRate = b.readDouble(),
                tradePairWindowDays = b.readLong(),
                tradePairMaxTrades = b.readLong(),
                purpleCardCount = b.readLong(),
                purpleCardCreditLimit = b.readLong(),
                purpleCardSelfApply = b.readBoolean(),
                purpleCardApplyAsset = b.readLong(),
                purpleCardApplyVolume = b.readLong(),
                purpleCardApplyCredit = b.readLong(),
                purpleCardApplyDeposit = b.readLong(),
                purpleCardApplyNoOverdue = b.readBoolean(),
                purpleCardApplySeen = b.readLong(),
                purpleCardApplyDex = b.readLong(),
                purpleCardApplyFee = b.readLong(),
                purpleCardRedoFee = b.readLong(),
                purpleCardFeeDiscount = b.readDouble(),
                purpleCardShopDiscount = b.readDouble(),
                blackCardCount = b.readLong(),
                blackCardCreditLimit = b.readLong(),
                blackCardSelfApply = b.readBoolean(),
                blackCardApplyAsset = b.readLong(),
                blackCardApplyVolume = b.readLong(),
                blackCardApplyDeposit = b.readLong(),
                blackCardApplyNoOverdue = b.readBoolean(),
                blackCardApplySeen = b.readLong(),
                blackCardApplyDex = b.readLong(),
                blackCardApplyFee = b.readLong(),
                blackCardRedoFee = b.readLong(),
                blackCardFeeDiscount = b.readDouble(),
                blackCardShopDiscount = b.readDouble(),
                creditMin = b.readLong(),
                creditMax = b.readLong(),
                autoRepayMinBalance = b.readLong(),
                ipDebtLimit = b.readLong(),
                overdueFeeDouble = b.readInt(),
                overdueFreeze = b.readInt(),
                overdueBadDebt = b.readInt(),
                shareCooldownSeconds = b.readInt(),
                pokemonMarketEnabled = b.readBoolean(),
                itemMarketEnabled = b.readBoolean(),
                auctionEnabled = b.readBoolean(),
                buyOrderEnabled = b.readBoolean(),
                auctionPokemonEnabled = b.readBoolean(),
                auctionItemEnabled = b.readBoolean(),
                buyOrderPokemonEnabled = b.readBoolean(),
                buyOrderItemEnabled = b.readBoolean(),
                hoverStatsChart = b.readBoolean(),
                photoEnabled = b.readBoolean(),
                photoCaptureEnabled = b.readBoolean(),
                teleportEnabled = b.readBoolean(),
                tradeCountedCap = b.readLong(),
                photoCooldownSeconds = b.readInt(),
            ) }
        )
    }
}

// ── C2S: 批量保存（点击「保存」时提交全部字段；服务端钳制 + 落盘 + 回发快照，效果等价于改文件后 /market reload） ──

data class SaveServerConfigPayload(
    val pokemonFee: Double,
    val itemFee: Double,
    val maxPokemonListings: Int,
    val maxItemListings: Int,
    val listingDays: Int,
    val pendingDays: Int,
    val auctionFee: Double,
    val auctionMinBid: Int,
    val antiSnipe: Int,
    val maxAuctions: Int,
    val buyOrderFee: Double,
    val buyOrderExpiry: Int,
    val maxBuyOrders: Int,
    val eggTrading: Boolean,
    /** 拍卖时长选项，逗号分隔（分钟）；服务端解析为 List<Int>，解析失败保持旧值 */
    val auctionDurations: String,
    /** 市场 ID 卡的背景图文件名（空 = 用内置图） */
    val idCardBackground: String,
    // ── 金融系统（喵喵银行）配置 ──
    val financeEnabled: Boolean,
    val cashLoanEnabled: Boolean,
    val consumerLoanEnabled: Boolean,
    /** 分期方案文本（"3:0.005,6:0.008,12:0.012"）；解析失败保持旧值 */
    val loanPlans: String,
    val creditRecent30: Double,
    val creditHistory: Double,
    val creditDebt: Double,
    val creditCooldown: Long,
    val dailyDepositRate: Double,
    val tradePairWindowDays: Long,
    val tradePairMaxTrades: Long,
    val purpleCardCount: Long,
    val purpleCardCreditLimit: Long,
    val purpleCardSelfApply: Boolean,
    val purpleCardApplyAsset: Long,
    val purpleCardApplyVolume: Long,
    val purpleCardApplyCredit: Long,
    val purpleCardApplyDeposit: Long,
    val purpleCardApplyNoOverdue: Boolean,
    val purpleCardApplySeen: Long,
    val purpleCardApplyDex: Long,
    val purpleCardApplyFee: Long,
    val purpleCardRedoFee: Long,
    val purpleCardFeeDiscount: Double,
    /** 紫卡官方商店购买折扣比例（0~1；0 = 无折扣） */
    val purpleCardShopDiscount: Double,
    val blackCardCount: Long,
    val blackCardCreditLimit: Long,
    val blackCardSelfApply: Boolean,
    val blackCardApplyAsset: Long,
    val blackCardApplyVolume: Long,
    val blackCardApplyDeposit: Long,
    val blackCardApplyNoOverdue: Boolean,
    val blackCardApplySeen: Long,
    val blackCardApplyDex: Long,
    val blackCardApplyFee: Long,
    val blackCardRedoFee: Long,
    val blackCardFeeDiscount: Double,
    /** 黑卡官方商店购买折扣比例（0~1；0 = 无折扣） */
    val blackCardShopDiscount: Double,
    val creditMin: Long,
    val creditMax: Long,
    val autoRepayMinBalance: Long,
    val ipDebtLimit: Long,
    val overdueFeeDouble: Int,
    val overdueFreeze: Int,
    val overdueBadDebt: Int,
    /** 展示冷却（秒）：精灵 / ID 卡 / 物品三种展示共用；1~3600，默认 10（2026-10-18） */
    val shareCooldownSeconds: Int,
    /** 精灵市场开关（默认开）：关闭后不能上架 / 购买精灵，存量挂单也不可交易 */
    val pokemonMarketEnabled: Boolean,
    /** 物品市场开关（默认开），语义同上 */
    val itemMarketEnabled: Boolean,
    /** 拍卖场开关（默认开）：关闭后不能创建拍卖 / 出价 */
    val auctionEnabled: Boolean,
    /** 拍卖场的精灵子开关（默认开） */
    val auctionPokemonEnabled: Boolean,
    /** 拍卖场的物品子开关（默认开） */
    val auctionItemEnabled: Boolean,
    /** 求购单开关（默认开）：关闭后不能创建求购 / 交付 */
    val buyOrderEnabled: Boolean,
    /** 求购单的精灵子开关（默认开） */
    val buyOrderPokemonEnabled: Boolean,
    /** 求购单的物品子开关（默认开） */
    val buyOrderItemEnabled: Boolean,
    /** 悬停窗口显示能力值（默认关，服主配置；2026-11-05） */
    val hoverStatsChart: Boolean,
    /** 照片展示开关（默认开，2026-11-20）：关闭后仍可拍照 / 预览，只是「发送到聊天」置灰 */
    val photoEnabled: Boolean,
    /** 拍照 / 相册总开关（默认开，2026-11-29）：关闭时快速功能界面隐藏相机 + 相册入口 */
    val photoCaptureEnabled: Boolean,
    /** 位置传送开关（默认开，2026-11-29）：关闭时隐藏传送入口 + 服务端拦截一切传送请求 */
    val teleportEnabled: Boolean,
    /** 单笔计入额上限（0 = 不限制，默认 200000）：单笔成交计入借款额度的封顶（防高价对刷刷额度） */
    val tradeCountedCap: Long,
    /** 照片展示冷却（秒）：独立于 shareCooldownSeconds；1~3600，默认 60（2026-12-24） */
    val photoCooldownSeconds: Int,
) : CustomPayload {
    override fun getId() = ID
    companion object {
        val ID = CustomPayload.Id<SaveServerConfigPayload>(CobbleMarket.id("save_server_config"))
        val CODEC: PacketCodec<PacketByteBuf, SaveServerConfigPayload> = PacketCodec.of(
            { p, b ->
                b.writeDouble(p.pokemonFee)
                b.writeDouble(p.itemFee)
                b.writeInt(p.maxPokemonListings)
                b.writeInt(p.maxItemListings)
                b.writeInt(p.listingDays)
                b.writeInt(p.pendingDays)
                b.writeDouble(p.auctionFee)
                b.writeInt(p.auctionMinBid)
                b.writeInt(p.antiSnipe)
                b.writeInt(p.maxAuctions)
                b.writeDouble(p.buyOrderFee)
                b.writeInt(p.buyOrderExpiry)
                b.writeInt(p.maxBuyOrders)
                b.writeBoolean(p.eggTrading)
                b.writeString(p.auctionDurations)
                b.writeString(p.idCardBackground)
                b.writeBoolean(p.financeEnabled)
                b.writeBoolean(p.cashLoanEnabled)
                b.writeBoolean(p.consumerLoanEnabled)
                b.writeString(p.loanPlans)
                b.writeDouble(p.creditRecent30)
                b.writeDouble(p.creditHistory)
                b.writeDouble(p.creditDebt)
                b.writeLong(p.creditCooldown)
                b.writeDouble(p.dailyDepositRate)
                b.writeLong(p.tradePairWindowDays)
                b.writeLong(p.tradePairMaxTrades)
                b.writeLong(p.purpleCardCount)
                b.writeLong(p.purpleCardCreditLimit)
                b.writeBoolean(p.purpleCardSelfApply)
                b.writeLong(p.purpleCardApplyAsset)
                b.writeLong(p.purpleCardApplyVolume)
                b.writeLong(p.purpleCardApplyCredit)
                b.writeLong(p.purpleCardApplyDeposit)
                b.writeBoolean(p.purpleCardApplyNoOverdue)
                b.writeLong(p.purpleCardApplySeen)
                b.writeLong(p.purpleCardApplyDex)
                b.writeLong(p.purpleCardApplyFee)
                b.writeLong(p.purpleCardRedoFee)
                b.writeDouble(p.purpleCardFeeDiscount)
                b.writeDouble(p.purpleCardShopDiscount)
                b.writeLong(p.blackCardCount)
                b.writeLong(p.blackCardCreditLimit)
                b.writeBoolean(p.blackCardSelfApply)
                b.writeLong(p.blackCardApplyAsset)
                b.writeLong(p.blackCardApplyVolume)
                b.writeLong(p.blackCardApplyDeposit)
                b.writeBoolean(p.blackCardApplyNoOverdue)
                b.writeLong(p.blackCardApplySeen)
                b.writeLong(p.blackCardApplyDex)
                b.writeLong(p.blackCardApplyFee)
                b.writeLong(p.blackCardRedoFee)
                b.writeDouble(p.blackCardFeeDiscount)
                b.writeDouble(p.blackCardShopDiscount)
                b.writeLong(p.creditMin)
                b.writeLong(p.creditMax)
                b.writeLong(p.autoRepayMinBalance)
                b.writeLong(p.ipDebtLimit)
                b.writeInt(p.overdueFeeDouble)
                b.writeInt(p.overdueFreeze)
                b.writeInt(p.overdueBadDebt)
                b.writeInt(p.shareCooldownSeconds)
                b.writeBoolean(p.pokemonMarketEnabled)
                b.writeBoolean(p.itemMarketEnabled)
                b.writeBoolean(p.auctionEnabled)
                b.writeBoolean(p.buyOrderEnabled)
                b.writeBoolean(p.auctionPokemonEnabled)
                b.writeBoolean(p.auctionItemEnabled)
                b.writeBoolean(p.buyOrderPokemonEnabled)
                b.writeBoolean(p.buyOrderItemEnabled)
                b.writeBoolean(p.hoverStatsChart)
                b.writeBoolean(p.photoEnabled)
                b.writeBoolean(p.photoCaptureEnabled)
                b.writeBoolean(p.teleportEnabled)
                b.writeLong(p.tradeCountedCap)
                b.writeInt(p.photoCooldownSeconds)
            },
            // 读端用具名参数，读写字段顺序必须一致
            { b -> SaveServerConfigPayload(
                pokemonFee = b.readDouble(),
                itemFee = b.readDouble(),
                maxPokemonListings = b.readInt(),
                maxItemListings = b.readInt(),
                listingDays = b.readInt(),
                pendingDays = b.readInt(),
                auctionFee = b.readDouble(),
                auctionMinBid = b.readInt(),
                antiSnipe = b.readInt(),
                maxAuctions = b.readInt(),
                buyOrderFee = b.readDouble(),
                buyOrderExpiry = b.readInt(),
                maxBuyOrders = b.readInt(),
                eggTrading = b.readBoolean(),
                auctionDurations = b.readString(),
                idCardBackground = b.readString(),
                financeEnabled = b.readBoolean(),
                cashLoanEnabled = b.readBoolean(),
                consumerLoanEnabled = b.readBoolean(),
                loanPlans = b.readString(),
                creditRecent30 = b.readDouble(),
                creditHistory = b.readDouble(),
                creditDebt = b.readDouble(),
                creditCooldown = b.readLong(),
                dailyDepositRate = b.readDouble(),
                tradePairWindowDays = b.readLong(),
                tradePairMaxTrades = b.readLong(),
                purpleCardCount = b.readLong(),
                purpleCardCreditLimit = b.readLong(),
                purpleCardSelfApply = b.readBoolean(),
                purpleCardApplyAsset = b.readLong(),
                purpleCardApplyVolume = b.readLong(),
                purpleCardApplyCredit = b.readLong(),
                purpleCardApplyDeposit = b.readLong(),
                purpleCardApplyNoOverdue = b.readBoolean(),
                purpleCardApplySeen = b.readLong(),
                purpleCardApplyDex = b.readLong(),
                purpleCardApplyFee = b.readLong(),
                purpleCardRedoFee = b.readLong(),
                purpleCardFeeDiscount = b.readDouble(),
                purpleCardShopDiscount = b.readDouble(),
                blackCardCount = b.readLong(),
                blackCardCreditLimit = b.readLong(),
                blackCardSelfApply = b.readBoolean(),
                blackCardApplyAsset = b.readLong(),
                blackCardApplyVolume = b.readLong(),
                blackCardApplyDeposit = b.readLong(),
                blackCardApplyNoOverdue = b.readBoolean(),
                blackCardApplySeen = b.readLong(),
                blackCardApplyDex = b.readLong(),
                blackCardApplyFee = b.readLong(),
                blackCardRedoFee = b.readLong(),
                blackCardFeeDiscount = b.readDouble(),
                blackCardShopDiscount = b.readDouble(),
                creditMin = b.readLong(),
                creditMax = b.readLong(),
                autoRepayMinBalance = b.readLong(),
                ipDebtLimit = b.readLong(),
                overdueFeeDouble = b.readInt(),
                overdueFreeze = b.readInt(),
                overdueBadDebt = b.readInt(),
                shareCooldownSeconds = b.readInt(),
                pokemonMarketEnabled = b.readBoolean(),
                itemMarketEnabled = b.readBoolean(),
                auctionEnabled = b.readBoolean(),
                buyOrderEnabled = b.readBoolean(),
                auctionPokemonEnabled = b.readBoolean(),
                auctionItemEnabled = b.readBoolean(),
                buyOrderPokemonEnabled = b.readBoolean(),
                buyOrderItemEnabled = b.readBoolean(),
                hoverStatsChart = b.readBoolean(),
                photoEnabled = b.readBoolean(),
                photoCaptureEnabled = b.readBoolean(),
                teleportEnabled = b.readBoolean(),
                tradeCountedCap = b.readLong(),
                photoCooldownSeconds = b.readInt(),
            ) }
        )
    }
}

// ── 注册与处理（照 MarketNetwork 主线程读写约定） ──

object ServerConfigNetwork {

    fun register() {
        // 服务端 S2C 类型注册：neoforge 协商要求双端集合一致，缺了会直接断连
        registerS2CType(ServerConfigDataPayload.ID, ServerConfigDataPayload.CODEC)

        // ⚠ 服务器配置是**服主专属**（2026-09-23 改制）：OP 能给自己分配节点，若这里认 OP 或认节点，
        // 整套权限体系就是纸糊的 —— 只有服主能改「服主的经济参数」
        registerC2S(RequestServerConfigPayload.ID, RequestServerConfigPayload.CODEC) { _, player ->
            if (!MarketPermissions.isServerOwner(player)) return@registerC2S
            val server = player.server
            server.execute { sendToPlayer(player, snapshot()) }
        }

        registerC2S(SaveServerConfigPayload.ID, SaveServerConfigPayload.CODEC) { payload, player ->
            if (!MarketPermissions.isServerOwner(player)) return@registerC2S
            val server = player.server
            server.execute {
                applyAll(payload)
                CobbleMarketConfig.save()
                // ⚠ ID 卡背景图：配了文件名却**读不出来**（不存在 / 不是 PNG / 超限）⇒ 当场给服主一句红字。
                //   图的问题必须让配的人立刻知道 —— 否则他只会看到"界面没变化"，以为配置没生效
                //   （2026-10-16 用户实测报「填了错误的名字也不提示」）。
                //   「没配」（空串）是正常状态，不提示。
                val bgName = payload.idCardBackground.trim()
                if (bgName.isNotEmpty() &&
                    com.shusheng.cobblemarket.ui.IdCardBackgroundImage.loadVersioned(bgName) == null
                ) {
                    player.sendMessage(
                        net.minecraft.text.Text.translatable("cobblemarket.op.scfg_id_card_bg_bad", bgName)
                            .formatted(net.minecraft.util.Formatting.RED),
                        false
                    )
                }
                // 保存成功反馈音（管理操作不回 MarketResultPayload，避免刷聊天栏，只给一声结果音）
                sendResultSound(player)
                sendToPlayer(player, snapshot())
                // 四个分项开关可能变了：把新状态广播给所有在线玩家，入口按钮据此置灰
                server.playerManager.playerList.forEach { sendToPlayer(it, marketStatePayload()) }
            }
        }
    }

    /** 当前配置快照（S2C 回发用） */
    fun snapshot(): ServerConfigDataPayload = ServerConfigDataPayload(
        pokemonFee = CobbleMarketConfig.pokemonListingFeePercent,
        itemFee = CobbleMarketConfig.itemListingFeePercent,
        maxPokemonListings = CobbleMarketConfig.maxPokemonListingsPerPlayer,
        maxItemListings = CobbleMarketConfig.maxItemListingsPerPlayer,
        listingDays = CobbleMarketConfig.listingDurationDays,
        pendingDays = CobbleMarketConfig.pendingReturnRetentionDays,
        auctionFee = CobbleMarketConfig.auctionFeePercent,
        auctionMinBid = CobbleMarketConfig.auctionMinBidIncrement,
        antiSnipe = CobbleMarketConfig.auctionAntiSnipeSeconds,
        maxAuctions = CobbleMarketConfig.maxAuctionsPerPlayer,
        buyOrderFee = CobbleMarketConfig.buyOrderFeePercent,
        buyOrderExpiry = CobbleMarketConfig.buyOrderExpiryDays,
        maxBuyOrders = CobbleMarketConfig.maxBuyOrdersPerPlayer,
        eggTrading = CobbleMarketConfig.eggTradingEnabled,
        auctionDurations = CobbleMarketConfig.auctionDurationOptions.joinToString(","),
        idCardBackground = CobbleMarketConfig.idCardBackground,
        financeEnabled = CobbleMarketConfig.financeEnabled,
        cashLoanEnabled = CobbleMarketConfig.cashLoanEnabled,
        creditCooldown = CobbleMarketConfig.creditLimitCooldownHours,
        dailyDepositRate = CobbleMarketConfig.dailyDepositRate,
        tradePairWindowDays = CobbleMarketConfig.tradePairWindowDays,
        tradePairMaxTrades = CobbleMarketConfig.tradePairMaxTrades,
        purpleCardCount = CobbleMarketConfig.purpleCardCount,
        purpleCardCreditLimit = CobbleMarketConfig.purpleCardCreditLimit,
        purpleCardSelfApply = CobbleMarketConfig.purpleCardSelfApply,
        purpleCardApplyAsset = CobbleMarketConfig.purpleCardApplyAsset,
        purpleCardApplyVolume = CobbleMarketConfig.purpleCardApplyVolume,
        purpleCardApplyCredit = CobbleMarketConfig.purpleCardApplyCredit,
        purpleCardApplyDeposit = CobbleMarketConfig.purpleCardApplyDeposit,
        purpleCardApplyNoOverdue = CobbleMarketConfig.purpleCardApplyNoOverdue,
        purpleCardApplySeen = CobbleMarketConfig.purpleCardApplySeen,
        purpleCardApplyDex = CobbleMarketConfig.purpleCardApplyDex,
        purpleCardApplyFee = CobbleMarketConfig.purpleCardApplyFee,
        purpleCardRedoFee = CobbleMarketConfig.purpleCardRedoFee,
        purpleCardFeeDiscount = CobbleMarketConfig.purpleCardFeeDiscount,
        purpleCardShopDiscount = CobbleMarketConfig.purpleCardShopDiscount,
        blackCardCount = CobbleMarketConfig.blackCardCount,
        blackCardCreditLimit = CobbleMarketConfig.blackCardCreditLimit,
        blackCardSelfApply = CobbleMarketConfig.blackCardSelfApply,
        blackCardApplyAsset = CobbleMarketConfig.blackCardApplyAsset,
        blackCardApplyVolume = CobbleMarketConfig.blackCardApplyVolume,
        blackCardApplyDeposit = CobbleMarketConfig.blackCardApplyDeposit,
        blackCardApplyNoOverdue = CobbleMarketConfig.blackCardApplyNoOverdue,
        blackCardApplySeen = CobbleMarketConfig.blackCardApplySeen,
        blackCardApplyDex = CobbleMarketConfig.blackCardApplyDex,
        blackCardApplyFee = CobbleMarketConfig.blackCardApplyFee,
        blackCardRedoFee = CobbleMarketConfig.blackCardRedoFee,
        blackCardFeeDiscount = CobbleMarketConfig.blackCardFeeDiscount,
        blackCardShopDiscount = CobbleMarketConfig.blackCardShopDiscount,
        consumerLoanEnabled = CobbleMarketConfig.consumerLoanEnabled,
        loanPlans = CobbleMarketConfig.loanPlansText(),
        creditRecent30 = CobbleMarketConfig.creditLimitRecent30Weight,
        creditHistory = CobbleMarketConfig.creditLimitHistoryWeight,
        creditDebt = CobbleMarketConfig.creditLimitDebtWeight,
        creditMin = CobbleMarketConfig.creditLimitMin,
        creditMax = CobbleMarketConfig.creditLimitMax,
        autoRepayMinBalance = CobbleMarketConfig.autoRepayMinBalance,
        ipDebtLimit = CobbleMarketConfig.ipDebtLimit,
        overdueFeeDouble = CobbleMarketConfig.overdueFeeDoubleDays,
        overdueFreeze = CobbleMarketConfig.overdueFreezeDays,
        overdueBadDebt = CobbleMarketConfig.overdueBadDebtDays,
        shareCooldownSeconds = CobbleMarketConfig.shareCooldownSeconds,
        pokemonMarketEnabled = CobbleMarketConfig.pokemonMarketEnabled,
        itemMarketEnabled = CobbleMarketConfig.itemMarketEnabled,
        auctionEnabled = CobbleMarketConfig.auctionEnabled,
        auctionPokemonEnabled = CobbleMarketConfig.auctionPokemonEnabled,
        auctionItemEnabled = CobbleMarketConfig.auctionItemEnabled,
        buyOrderEnabled = CobbleMarketConfig.buyOrderEnabled,
        buyOrderPokemonEnabled = CobbleMarketConfig.buyOrderPokemonEnabled,
        buyOrderItemEnabled = CobbleMarketConfig.buyOrderItemEnabled,
        hoverStatsChart = CobbleMarketConfig.hoverStatsChart,
        photoEnabled = CobbleMarketConfig.photoEnabled,
        photoCaptureEnabled = CobbleMarketConfig.photoCaptureEnabled,
        teleportEnabled = CobbleMarketConfig.teleportEnabled,
        tradeCountedCap = CobbleMarketConfig.tradeCountedCap,
        photoCooldownSeconds = CobbleMarketConfig.photoCooldownSeconds,
    )

    /** 批量应用（钳制规则与各 setter 一致）；eggTrading 走既有 setter（含 save，重复落盘无害） */
    private fun applyAll(p: SaveServerConfigPayload) {
        CobbleMarketConfig.setPokemonListingFeePercent(p.pokemonFee)
        CobbleMarketConfig.setItemListingFeePercent(p.itemFee)
        CobbleMarketConfig.setMaxPokemonListingsPerPlayer(p.maxPokemonListings)
        CobbleMarketConfig.setMaxItemListingsPerPlayer(p.maxItemListings)
        CobbleMarketConfig.setListingDurationDays(p.listingDays)
        CobbleMarketConfig.setPendingReturnRetentionDays(p.pendingDays)
        CobbleMarketConfig.setAuctionFeePercent(p.auctionFee)
        CobbleMarketConfig.setAuctionMinBidIncrement(p.auctionMinBid)
        CobbleMarketConfig.setAuctionAntiSnipeSeconds(p.antiSnipe)
        CobbleMarketConfig.setMaxAuctionsPerPlayer(p.maxAuctions)
        CobbleMarketConfig.setBuyOrderFeePercent(p.buyOrderFee)
        CobbleMarketConfig.setBuyOrderExpiryDays(p.buyOrderExpiry)
        CobbleMarketConfig.setMaxBuyOrdersPerPlayer(p.maxBuyOrders)
        CobbleMarketConfig.setEggTradingEnabled(p.eggTrading)
        CobbleMarketConfig.setAuctionDurationOptions(p.auctionDurations)
        CobbleMarketConfig.setIdCardBackground(p.idCardBackground)
        CobbleMarketConfig.setFinanceEnabled(p.financeEnabled)
        CobbleMarketConfig.setCreditLimitCooldownHours(p.creditCooldown)
        CobbleMarketConfig.setDailyDepositRate(p.dailyDepositRate)
        CobbleMarketConfig.setTradePairWindowDays(p.tradePairWindowDays)
        CobbleMarketConfig.setTradePairMaxTrades(p.tradePairMaxTrades)
        CobbleMarketConfig.setTradeCountedCap(p.tradeCountedCap)
        CobbleMarketConfig.setPhotoCooldownSeconds(p.photoCooldownSeconds)
        CobbleMarketConfig.setPurpleCardCount(p.purpleCardCount)
        CobbleMarketConfig.setPurpleCardCreditLimit(p.purpleCardCreditLimit)
        CobbleMarketConfig.setPurpleCardSelfApply(p.purpleCardSelfApply)
        CobbleMarketConfig.setPurpleCardApplyAsset(p.purpleCardApplyAsset)
        CobbleMarketConfig.setPurpleCardApplyVolume(p.purpleCardApplyVolume)
        CobbleMarketConfig.setPurpleCardApplyCredit(p.purpleCardApplyCredit)
        CobbleMarketConfig.setPurpleCardApplyDeposit(p.purpleCardApplyDeposit)
        CobbleMarketConfig.setPurpleCardApplyNoOverdue(p.purpleCardApplyNoOverdue)
        CobbleMarketConfig.setPurpleCardApplySeen(p.purpleCardApplySeen)
        CobbleMarketConfig.setPurpleCardApplyDex(p.purpleCardApplyDex)
        CobbleMarketConfig.setPurpleCardApplyFee(p.purpleCardApplyFee)
        CobbleMarketConfig.setPurpleCardRedoFee(p.purpleCardRedoFee)
        CobbleMarketConfig.setPurpleCardFeeDiscount(p.purpleCardFeeDiscount)
        CobbleMarketConfig.setPurpleCardShopDiscount(p.purpleCardShopDiscount)
        CobbleMarketConfig.setBlackCardCount(p.blackCardCount)
        CobbleMarketConfig.setBlackCardCreditLimit(p.blackCardCreditLimit)
        CobbleMarketConfig.setBlackCardSelfApply(p.blackCardSelfApply)
        CobbleMarketConfig.setBlackCardApplyAsset(p.blackCardApplyAsset)
        CobbleMarketConfig.setBlackCardApplyVolume(p.blackCardApplyVolume)
        CobbleMarketConfig.setBlackCardApplyDeposit(p.blackCardApplyDeposit)
        CobbleMarketConfig.setBlackCardApplyNoOverdue(p.blackCardApplyNoOverdue)
        CobbleMarketConfig.setBlackCardApplySeen(p.blackCardApplySeen)
        CobbleMarketConfig.setBlackCardApplyDex(p.blackCardApplyDex)
        CobbleMarketConfig.setBlackCardApplyFee(p.blackCardApplyFee)
        CobbleMarketConfig.setBlackCardRedoFee(p.blackCardRedoFee)
        CobbleMarketConfig.setBlackCardFeeDiscount(p.blackCardFeeDiscount)
        CobbleMarketConfig.setBlackCardShopDiscount(p.blackCardShopDiscount)
        CobbleMarketConfig.setCashLoanEnabled(p.cashLoanEnabled)
        CobbleMarketConfig.setConsumerLoanEnabled(p.consumerLoanEnabled)
        CobbleMarketConfig.setLoanPlansText(p.loanPlans)
        CobbleMarketConfig.setCreditLimitRecent30Weight(p.creditRecent30)
        CobbleMarketConfig.setCreditLimitHistoryWeight(p.creditHistory)
        CobbleMarketConfig.setCreditLimitDebtWeight(p.creditDebt)
        CobbleMarketConfig.setCreditLimitMin(p.creditMin)
        CobbleMarketConfig.setCreditLimitMax(p.creditMax)
        CobbleMarketConfig.setAutoRepayMinBalance(p.autoRepayMinBalance)
        CobbleMarketConfig.setIpDebtLimit(p.ipDebtLimit)
        CobbleMarketConfig.setOverdueFeeDoubleDays(p.overdueFeeDouble)
        CobbleMarketConfig.setOverdueFreezeDays(p.overdueFreeze)
        CobbleMarketConfig.setOverdueBadDebtDays(p.overdueBadDebt)
        CobbleMarketConfig.setShareCooldownSeconds(p.shareCooldownSeconds)
        CobbleMarketConfig.setPokemonMarketEnabled(p.pokemonMarketEnabled)
        CobbleMarketConfig.setItemMarketEnabled(p.itemMarketEnabled)
        // 先子后总：子开关打开会把总开关带开，最后由 payload 的总开关值定稿
        CobbleMarketConfig.setAuctionPokemonEnabled(p.auctionPokemonEnabled)
        CobbleMarketConfig.setAuctionItemEnabled(p.auctionItemEnabled)
        CobbleMarketConfig.setAuctionEnabled(p.auctionEnabled)
        CobbleMarketConfig.setBuyOrderPokemonEnabled(p.buyOrderPokemonEnabled)
        CobbleMarketConfig.setBuyOrderItemEnabled(p.buyOrderItemEnabled)
        CobbleMarketConfig.setBuyOrderEnabled(p.buyOrderEnabled)
        // 悬停窗口显示能力值（默认关；只在悬停窗显示，弹窗不加）
        CobbleMarketConfig.setHoverStatsChart(p.hoverStatsChart)
        // 照片展示（默认开；只控制「发送到聊天」，拍照 / 预览不受影响）
        CobbleMarketConfig.setPhotoEnabled(p.photoEnabled)
        // 拍照 / 相册总开关（关闭时快速功能界面隐藏相机 + 相册入口）
        CobbleMarketConfig.setPhotoCaptureEnabled(p.photoCaptureEnabled)
        // 位置传送开关（关闭时隐藏传送入口 + 服务端拦截一切传送请求）
        CobbleMarketConfig.setTeleportEnabled(p.teleportEnabled)
        // 全部字段设完再跑跨项校验：遇见数门槛不得低于捕捉数门槛
        // （保存后回发快照，配置界面的遇见输入框会随之刷新成抬平后的值）
        CobbleMarketConfig.enforceCardApplySeenGuard()
    }
}
