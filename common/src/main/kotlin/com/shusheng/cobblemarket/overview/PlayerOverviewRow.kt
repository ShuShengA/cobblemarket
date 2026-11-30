package com.shusheng.cobblemarket.overview

import net.minecraft.nbt.NbtCompound
import java.util.UUID

/**
 * 全服玩家总览的一行 = **悬停窗的完整内容**（方案第二节那张表）。
 *
 * 界面上的「行」只画名字 + 当前排序字段的值，其余字段全部在悬停窗里展开
 * （照「悬停窗 = 行的完整版」那条既有约定）。
 *
 * ⚠ **加了字段必须同步改 `PlayerOverviewNetwork` 的 codec 读写两端**（照 `BanChangesPayload` 的写法，
 * 读端一律具名传参）—— 顺序写错会静默串位，编译不报。本功能随 1.2.2 首发，两端同版。
 */
data class PlayerOverviewRow(
    val uuid: UUID,
    val name: String,
    val online: Boolean,

    // ── 市场 ──
    val pokemonListings: Int,
    val itemListings: Int,
    val activeAuctions: Int,
    val openBuyOrders: Int,
    val pendingPokemon: Int,
    val pendingItems: Int,
    val pendingBalance: Long,

    // ── 钱 ──
    /** 主货币余额；**null = 拿不到**（离线且还没记过快照 —— 老存档升级后第一次看到就是这样，界面显示「—」） */
    val balance: Long?,
    /**
     * **PCO 余额**（Cobblemon Economy 的 PokeCoins —— 与 PokeDollars 是**两套独立账本**）。
     * null = 没装 CE / 主货币本来就是 PCO（那行会重复）/ 读不到。
     * ⚠ CE 的接口收 **UUID** ⇒ **离线也能实时读**，不走快照。
     */
    val pcoBalance: Long?,
    /**
     * true = **余额与图鉴读的是离线快照**（界面给这两行标一句灰字「离线时记录」）。
     * 其余字段走的都是按 UUID 存的 State，离线也准 —— 只有这两个需要特殊处理。
     */
    val fromSnapshot: Boolean,

    // ── 金融 ──
    /** 可用额度（含人工修正，已扣欠款 —— 与金融管理界面同口径） */
    val creditLimit: Long,
    /** 未还本金（坏账不计） */
    val debt: Long,
    /** 未还利息（未结算部分）；界面上的「已借」= [debt] + [debtInterest] */
    val debtInterest: Long,
    val depositPrincipal: Long,
    val depositInterest: Long,
    val netDeposit: Long,
    val overdue: Boolean,
    val badDebt: Boolean,
    val purpleCard: Boolean,
    val blackCard: Boolean,

    // ── 状态 ──
    val banned: Boolean,
    /** 封禁到期时刻；null = 永久（没封禁时无意义，看 [banned]） */
    val banUntil: Long?,
    val loanBlocked: Boolean,
    val totalVolume: Long,

    // ── 图鉴 ──
    /** 图鉴遇见数；**null = 拿不到**（同 [balance]） */
    val dexSeen: Int?,
    val dexCaught: Int?,

    // ── RP（1.3.x 独有）──
    /**
     * RP 余额 —— **恒显示**（RP 总开关关着也照画，显示 0）：用户 2026-10-17 拍板「0 也显示」。
     * ⚠ 别按 [pcoBalance] 那种「没这个概念就整行不画」处理 —— 这一行总是要在的。
     *
     * ⚠ 与 [balance] **正好相反**：RP **永远实时**（在线的、离线的都准）—— 它存在自己的
     *   PersistentState 里、玩家离线期间不会有任何东西动它（主货币那套才会被别的模组改）
     *   ⇒ **不进快照**，也不区分在线离线。
     */
    val pointsBalance: Long,

    // ── 装备 / 经验（2026-10-28，**只用于分享到聊天栏的 ID 卡**）──
    /**
     * 身上四件装备的 NBT（`ItemStack.encode` 原样保真）；null = 没穿 / 拿不到。
     * ⚠ 只有「分享 ID 卡」那一刻由分享者的在线数据填充 —— 全服总览列表不填（省流量），
     *   老客户端 / 老数据的默认值同样是 null。
     */
    val headItem: NbtCompound? = null,
    val chestItem: NbtCompound? = null,
    val legsItem: NbtCompound? = null,
    val feetItem: NbtCompound? = null,
    /** 经验等级 / 进度（0~1）；分享卡底部画经验条用 */
    val experienceLevel: Int = 0,
    val experienceProgress: Float = 0f,

    /**
     * 玩家的**皮肤层设置**位掩码（`PlayerModelPart`：披风 / 外套 / 左右袖 / 左右裤腿 / 帽子），
     * 分享 ID 卡时给假玩家用 —— 尊重分享者自己的设置（关了披风就不画披风）。
     * 0x7F = 全开；离线 / 未知时也给 0x7F（总览列表本身不画模型，不影响）。
     */
    val modelParts: Int = 0x7F,

    /**
     * 可疑标记（2026-11-15 多标记）：总览**按玩家名排序**时行尾「监视」按钮左侧显示警示图标
     * （≥2 人标记时角标显示数量）；悬停窗逐条列出所有标记（标记者 / 时间 / 理由）。
     *
     * ⚠ 末尾追加 + 默认值：payload 顺序铁律，两端同版。
     */
    val marks: List<PlayerMarkInfo> = emptyList(),

    /**
     * **本服累计在线时长**（tick，原版统计 `minecraft:play_time`；2026-11-26）。
     *
     * - 在线玩家 = 实时读（`ServerPlayerEntity.statHandler`）
     * - 离线玩家 = 读下线快照（[com.shusheng.cobblemarket.overview.PlayerSnapshotState]）
     * - **null = 未知**（离线且没有快照 / 老快照还没补上）—— 界面显示「—」、排序时恒排最后
     *
     * ⚠ 与主货币余额**同一条口径**：在线实时、离线读快照（离线期间不会再涨，快照即真实值）。
     * ⚠ 追加在末尾 + 默认 null：payload 顺序铁律，两端同版。
     */
    val playTimeTicks: Int? = null,
)

/** 一条可疑标记（总览行用的精简版；与快速功能面板共用同一份服务端数据） */
data class PlayerMarkInfo(
    /** 标记者名字 */
    val byName: String,
    /** 标记时间（epoch ms） */
    val at: Long,
    /** 理由（未填为空） */
    val reason: String,
)
