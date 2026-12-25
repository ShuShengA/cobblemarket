package com.shusheng.cobblemarket.teleport

/**
 * 位置传送的**纯数据模型**（服务端、客户端、网络包共用）。
 *
 * ⚠ 本文件刻意不 import 任何服务端专用类（MinecraftServer / PersistentState）——
 * 客户端也要读这些类，混进服务端类型会让客户端类加载碰到不该碰的东西。
 * 持久化在 [TeleportState]，业务在 [TeleportService]。
 */

/** 传送条目的目的地类型。存储/协议一律用 Int，未来扩展只加值，旧档缺字段落 [UNSET]。 */
object TeleportModes {
    /** 尚未设置：点击给「未设置」提示，服务端拒绝伪造的使用包 */
    const val UNSET = 0

    /** 坐标传送：服务端按保存的维度/坐标执行 */
    const val COORDS = 1

    /** 指令传送：客户端以玩家本人身份发送指令（与 8 个快捷指令完全同一路径） */
    const val COMMAND = 2
}

/** 默认 tab（维度传送）的稳定 id；客户端按 `cobblemarket.teleport.tab.<id>` 取名字 */
const val DIMENSIONS_TAB_ID = "dimensions"

/** 冷却上限（秒）：与编辑弹窗的输入上限一致 */
const val MAX_TELEPORT_COOLDOWN_SECONDS = 3600

/** 数据/协议硬上限：防损坏 NBT 或伪造包撑爆内存 */
const val MAX_TELEPORT_TABS = 8
const val MAX_TELEPORT_ENTRIES_PER_TAB = 32
const val MAX_TELEPORT_APPLICATIONS = 64
const val MAX_TELEPORT_APPLICANT_NAME_LENGTH = 32

/**
 * 玩家上传的申请图标大小上限（2026-11-27）。
 * 客户端裁剪后通常是 256×256 PNG（< 200KB）；与申请包里的其它字段一起远低于 1MB 包上限。
 */
const val MAX_TELEPORT_ICON_BYTES = 512 * 1024
const val MAX_TELEPORT_ID_LENGTH = 64
const val MAX_TELEPORT_NAME_LENGTH = 64
const val MAX_TELEPORT_ICON_FILE_LENGTH = 60
const val MAX_TELEPORT_DIMENSION_LENGTH = 128
const val MAX_TELEPORT_COMMAND_LENGTH = 256

/** 每个 tab 最多能禁用的维度数（2026-11-29；服务器世界数量有限，32 足够） */
const val MAX_TELEPORT_DISABLED_DIMENSIONS = 32

/** 申请类型（2026-11-30）：新传送点申请 / 修改已有传送点（玩家本人提交、需重新审核） */
const val TELEPORT_APP_KIND_NEW = "new"
const val TELEPORT_APP_KIND_EDIT = "edit"

/**
 * 内置的三个维度条目 id：它们的名称走词条、图标走内置图，名称不可改；
 * 服主「添加」的新条目必须有字面名称（[TeleportEntry.name]），图标可自定义或走通用图钉。
 */
val DEFAULT_ENTRY_IDS: Set<String> = setOf("overworld", "nether", "end")

/**
 * 一个传送 tab（目前只有「维度传送」）。
 *
 * [name] 为空 = 客户端按 [id] 取默认词条；未来服主自定义 tab 时写字面名。
 * [entries] 的顺序就是按钮的显示顺序。
 */
data class TeleportTab(
    val id: String,
    val name: String = "",
    val entries: List<TeleportEntry> = emptyList(),
    /**
     * **禁用的维度**（维度 id 如 `minecraft:overworld`；2026-11-29 用户要求）：
     * 玩家所在维度命中列表时，该分类下的**传送按钮不可用**（客户端隐藏），
     * 服务端 [TeleportService.usePosition] 也会拦截。空列表 = 不限制。
     * 新 NBT 键 `disabledDimensions`，旧档缺键 = 空（行为不变）。
     */
    val disabledDimensions: List<String> = emptyList(),
    /**
     * **分类冷却**（秒；2026-12-25 用户要求）：**该分类的共用冷却** —— 分类里任意传送点使用后，
     * 计时按「玩家 + 分类」刷新，同分类的其它点从这一刻起重新计（服务端 / 客户端都是）。
     * 每个点要等多久 = 它的**生效冷却**（[effectiveTeleportCooldown]：点自己的局部 > 0 优先，
     * 否则用这里的分类冷却）；0 = 不启用，上限 [MAX_TELEPORT_COOLDOWN_SECONDS]。
     * 新 NBT 键 `cooldownSeconds`，旧档缺键 = 0（行为不变）。
     */
    val cooldownSeconds: Int = 0
)

/**
 * 一个传送点**实际生效**的冷却（秒）= 该点从「分类共用计时」起要等多久：
 * 局部（[TeleportEntry.cooldownSeconds] > 0）优先，否则用所属分类的 [TeleportTab.cooldownSeconds]。
 * 服务端判定（冷却 + 「还需 X 秒」提示）与客户端点击拦截 / 悬停窗共用这一口径；
 * 计时本身是**按分类共用**的（见 [TeleportTab.cooldownSeconds]）。
 */
fun effectiveTeleportCooldown(entry: TeleportEntry, tab: TeleportTab?): Int =
    if (entry.cooldownSeconds > 0) entry.cooldownSeconds else tab?.cooldownSeconds ?: 0

/**
 * 一个传送按钮。
 *
 * [name] 为空 = 客户端按 [id] 取默认词条（`cobblemarket.teleport.entry.<id>`）；
 * 未来自定义条目写自己的字面名。
 *
 * [mode] = [TeleportModes] 的 0/1/2；[dimension]/[x]/[y]/[z]/[yaw]/[pitch] 只在坐标模式使用，
 * [command] 只在指令模式使用（两者并存，切入另一种模式时不丢已有数据）。
 * [iconFile] 为空 = 用内置默认图标；否则是 `config/cobblemarket/teleport_icons/` 下的文件名。
 * [cooldownSeconds] 是**本条目自己的局部冷却**（> 0 覆盖所属分类的 [TeleportTab.cooldownSeconds]；
 * 0 = 跟随分类，上限 [MAX_TELEPORT_COOLDOWN_SECONDS]；2026-12-25 前 0 的语义是「不启用」）——
 * 它决定的是「这个点从分类共用计时起要等多久」（计时按分类共用，见 [effectiveTeleportCooldown]）。
 */
data class TeleportEntry(
    val id: String,
    val tabId: String,
    val name: String = "",
    val iconFile: String = "",
    val mode: Int = TeleportModes.UNSET,
    val dimension: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val command: String = "",
    val cooldownSeconds: Int = 0,
    /**
     * **申请者 uuid**（2026-11-30）：玩家申请被同意时写入，玩家本人据此可右键
     * 提交「修改申请」（图标 / 名称 / 坐标，需重新审核）。空 = 服主 / 权限者创建的
     * 条目 —— 只有权限者能编辑。新 NBT 键 `ownerUuid`，旧档缺键 = 空（行为不变）。
     */
    val ownerUuid: String = "",
    /**
     * **访问次数**（2026-12-25 用户要求）：坐标传送**成功**一次 +1（全服累计；被冷却 / 校验拦下不算）。
     * ⚠ 指令传送是客户端直接发指令执行，服务端看不见 ⇒ **不统计**（悬停窗对指令条目也不显示这行）。
     * 新 NBT 键 `visitCount`，旧档缺键 = 0（行为不变）。
     */
    val visitCount: Int = 0
)

/**
 * 玩家提交的**传送点申请**（待服主 / 位置传送权限者审核）。
 *
 * - [applicantUuid] 用字符串存（NBT/协议都方便），审核结果只通知在线玩家；
 * - [tabId] = 提交时所在的 tab，审核通过后条目加到那个 tab（tab 不存在则审核失败）；
 * - 申请内容与「添加」表单一致，但**不含冷却**（冷却由服主批准后在编辑窗里设定）；
 * - 每个玩家同时最多一条待审核申请；拒绝 = 直接移除，可重新申请。
 */
data class TeleportApplication(
    val id: String,
    val applicantUuid: String,
    val applicantName: String,
    val tabId: String,
    val name: String,
    val iconFile: String = "",
    val mode: Int = TeleportModes.UNSET,
    val dimension: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val command: String = "",
    val createdAt: Long = 0L,
    /**
     * **申请类型**（2026-11-30）：[TELEPORT_APP_KIND_NEW] = 新传送点申请；
     * [TELEPORT_APP_KIND_EDIT] = 修改已有传送点（玩家本人右键提交、需重新审核）。
     * 新 NBT 键 `kind`，旧档缺键 = new。
     */
    val kind: String = TELEPORT_APP_KIND_NEW,
    /** 修改申请指向的**目标条目 id**（kind = edit 时有效；新 NBT 键） */
    val targetEntryId: String = ""
)
