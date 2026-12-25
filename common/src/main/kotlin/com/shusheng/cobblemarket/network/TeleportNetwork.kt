package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_APPLICANT_NAME_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_APPLICATIONS
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_COMMAND_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_COOLDOWN_SECONDS
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_DISABLED_DIMENSIONS
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_DIMENSION_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_ENTRIES_PER_TAB
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_ICON_BYTES
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_ICON_FILE_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_ID_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_NAME_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_TABS
import com.shusheng.cobblemarket.teleport.TELEPORT_APP_KIND_EDIT
import com.shusheng.cobblemarket.teleport.TELEPORT_APP_KIND_NEW
import com.shusheng.cobblemarket.teleport.TeleportApplication
import com.shusheng.cobblemarket.teleport.TeleportEntry
import com.shusheng.cobblemarket.teleport.TeleportModes
import com.shusheng.cobblemarket.teleport.TeleportService
import com.shusheng.cobblemarket.teleport.TeleportState
import com.shusheng.cobblemarket.teleport.TeleportTab
import com.shusheng.cobblemarket.ui.TeleportIconImage
import com.shusheng.cobblemarket.util.RequestThrottle
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.text.Text
import net.minecraft.util.Formatting

/** 图标批量请求的单包上限（当前只有三个按钮；留余量给未来自定义 tab） */
private const val MAX_TELEPORT_ICON_BATCH = 8

/** 申请人 UUID 字符串的长度（标准 UUID = 36；留余量给异常值截断） */
private const val MAX_TELEPORT_UUID_STRING_LENGTH = 64

// ── C2S：请求全量快照 ──

/** 打开传送界面时请求 tab/条目（含每点冷却）的全量快照（小包，每次打开都拉一次） */
class RequestTeleportDataPayload : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RequestTeleportDataPayload>(CobbleMarket.id("request_teleport_data"))
        val CODEC: PacketCodec<PacketByteBuf, RequestTeleportDataPayload> = PacketCodec.of(
            { _, b -> b.writeInt(0) },
            { b -> b.readInt(); RequestTeleportDataPayload() }
        )
    }
}

/**
 * S2C：传送快照（revision 单调递增，客户端据此忽略乱序旧包）。
 *
 * [worldIds] = 服务器上**所有维度/世界**的 id（2026-11-29，tab 编辑弹窗的「维度限制」
 * 多选列表用；服务端 `server.worlds` 的 registry key，含模组 / 数据包维度）。
 * 对所有玩家下发无隐私问题（维度列表不算秘密）。
 */
data class TeleportDataPayload(
    val revision: Int,
    val tabs: List<TeleportTab>,
    val worldIds: List<String> = emptyList(),
) : CustomPayload {
    override fun getId() = ID

    companion object {
        /** 协议上限：维度列表（防坏包）；正常服务器远小于这个数 */
        const val MAX_WORLD_IDS = 256
        val ID = CustomPayload.Id<TeleportDataPayload>(CobbleMarket.id("teleport_data"))
        val CODEC: PacketCodec<PacketByteBuf, TeleportDataPayload> = PacketCodec.of(
            { p, b ->
                b.writeInt(p.revision)
                b.writeInt(p.tabs.size)
                p.tabs.forEach { tab -> b.writeTeleportTab(tab) }
                // 末尾追加（2026-11-29）：服务器维度列表
                b.writeInt(p.worldIds.size)
                p.worldIds.forEach { b.writeString(it, MAX_TELEPORT_DIMENSION_LENGTH) }
            },
            { b ->
                val revision = b.readInt()
                val tabCount = b.readInt()
                if (tabCount < 0 || tabCount > MAX_TELEPORT_TABS) {
                    throw IllegalArgumentException("teleport tab count out of range: $tabCount")
                }
                val tabs = List(tabCount) { b.readTeleportTab() }
                val worldCount = b.readInt()
                if (worldCount < 0 || worldCount > MAX_WORLD_IDS) {
                    throw IllegalArgumentException("teleport world count out of range: $worldCount")
                }
                TeleportDataPayload(
                    revision, tabs,
                    List(worldCount) { b.readString(MAX_TELEPORT_DIMENSION_LENGTH) }
                )
            }
        )
    }
}

// ── C2S / S2C：图标 ──

/**
 * 批量请求图标（按文件名）。**必须批量**：服务端每个玩家同一 key 有 500ms 读节流，
 * 一个文件一个包的话同时请求 3 张只有第一张能过闸。
 */
data class RequestTeleportIconsPayload(val fileNames: List<String>) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RequestTeleportIconsPayload>(CobbleMarket.id("request_teleport_icons"))
        val CODEC: PacketCodec<PacketByteBuf, RequestTeleportIconsPayload> = PacketCodec.of(
            { p, b ->
                b.writeInt(p.fileNames.size)
                p.fileNames.forEach { b.writeString(it, MAX_TELEPORT_ICON_FILE_LENGTH) }
            },
            { b ->
                val count = b.readInt()
                if (count < 0 || count > MAX_TELEPORT_ICON_BATCH) {
                    throw IllegalArgumentException("teleport icon batch out of range: $count")
                }
                RequestTeleportIconsPayload(List(count) { b.readString(MAX_TELEPORT_ICON_FILE_LENGTH) })
            }
        )
    }
}

/**
 * 图标字节（S2C）。**空数组 = 读不出来**（文件不存在 / 不是 PNG / 太大）：客户端据此回退默认图标。
 * ⚠ 用普通 class 而非 data class：`byte[]` 的 equals/hashCode 是引用比较。
 */
class TeleportIconPayload(val fileName: String, val bytes: ByteArray) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<TeleportIconPayload>(CobbleMarket.id("teleport_icon"))
        val CODEC: PacketCodec<PacketByteBuf, TeleportIconPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.fileName, MAX_TELEPORT_ICON_FILE_LENGTH)
                b.writeByteArray(p.bytes)
            },
            { b -> TeleportIconPayload(b.readString(MAX_TELEPORT_ICON_FILE_LENGTH), b.readByteArray()) }
        )
    }
}

// ── C2S：使用 / 保存 ──

/** 使用一个**坐标**条目。⚠ 只有 entryId —— 客户端绝不能提交坐标。 */
data class UseTeleportPayload(val entryId: String) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<UseTeleportPayload>(CobbleMarket.id("use_teleport"))
        val CODEC: PacketCodec<PacketByteBuf, UseTeleportPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.entryId, MAX_TELEPORT_ID_LENGTH) },
            { b -> UseTeleportPayload(b.readString(MAX_TELEPORT_ID_LENGTH)) }
        )
    }
}

/**
 * 保存一个条目的名称/目的地/图标（权限与校验都在服务端）。
 *
 * 图标两种来源**二选一**：`iconBytes` 非空 = 客户端从相册选图裁剪后上传（服务端写成新的图标文件，
 * 优先于 [iconFile]）；为空 = 用 [iconFile] 指向服务端图标目录里的现成文件。
 * ⚠ 含 `ByteArray` ⇒ 用普通 class（data class 的 equals 是引用比较）。
 */
class SaveTeleportEntryPayload(
    val entryId: String,
    val iconFile: String,
    val mode: Int,
    val dimension: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
    val command: String,
    /** 新加条目的字面名称；内置三条忽略此字段（服务端按 id 判） */
    val name: String = "",
    /** 本条目的冷却（秒，0 = 不启用；服务端重新 clamp） */
    val cooldownSeconds: Int = 0,
    /** 相册选图裁剪后的 PNG 字节（空 = 用 [iconFile]） */
    val iconBytes: ByteArray = ByteArray(0)
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<SaveTeleportEntryPayload>(CobbleMarket.id("save_teleport_entry"))
        val CODEC: PacketCodec<PacketByteBuf, SaveTeleportEntryPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.entryId, MAX_TELEPORT_ID_LENGTH)
                b.writeString(p.iconFile, MAX_TELEPORT_ICON_FILE_LENGTH)
                b.writeInt(p.mode)
                b.writeString(p.dimension, MAX_TELEPORT_DIMENSION_LENGTH)
                b.writeDouble(p.x); b.writeDouble(p.y); b.writeDouble(p.z)
                b.writeFloat(p.yaw); b.writeFloat(p.pitch)
                b.writeString(p.command, MAX_TELEPORT_COMMAND_LENGTH)
                b.writeString(p.name, MAX_TELEPORT_NAME_LENGTH)
                b.writeInt(p.cooldownSeconds)
                b.writeByteArray(p.iconBytes)
            },
            { b ->
                SaveTeleportEntryPayload(
                    entryId = b.readString(MAX_TELEPORT_ID_LENGTH),
                    iconFile = b.readString(MAX_TELEPORT_ICON_FILE_LENGTH),
                    mode = b.readInt(),
                    dimension = b.readString(MAX_TELEPORT_DIMENSION_LENGTH),
                    x = b.readDouble(),
                    y = b.readDouble(),
                    z = b.readDouble(),
                    yaw = b.readFloat(),
                    pitch = b.readFloat(),
                    command = b.readString(MAX_TELEPORT_COMMAND_LENGTH),
                    name = b.readString(MAX_TELEPORT_NAME_LENGTH),
                    cooldownSeconds = b.readInt(),
                    iconBytes = b.readByteArray(MAX_TELEPORT_ICON_BYTES)
                )
            }
        )
    }
}

/**
 * 在指定 tab 新增一个条目；id 由服务端生成，成功结果走 `TeleportSaveResultPayload`（entryId = 新 id）。
 * 图标两种来源同 [SaveTeleportEntryPayload]：`iconBytes` 非空优先，否则用 [iconFile]。
 */
class AddTeleportEntryPayload(
    val tabId: String,
    val name: String,
    val iconFile: String,
    val mode: Int,
    val dimension: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
    val command: String,
    /** 本条目的冷却（秒，0 = 不启用；服务端重新 clamp） */
    val cooldownSeconds: Int = 0,
    /** 相册选图裁剪后的 PNG 字节（空 = 用 [iconFile]） */
    val iconBytes: ByteArray = ByteArray(0)
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<AddTeleportEntryPayload>(CobbleMarket.id("add_teleport_entry"))
        val CODEC: PacketCodec<PacketByteBuf, AddTeleportEntryPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.tabId, MAX_TELEPORT_ID_LENGTH)
                b.writeString(p.name, MAX_TELEPORT_NAME_LENGTH)
                b.writeString(p.iconFile, MAX_TELEPORT_ICON_FILE_LENGTH)
                b.writeInt(p.mode)
                b.writeString(p.dimension, MAX_TELEPORT_DIMENSION_LENGTH)
                b.writeDouble(p.x); b.writeDouble(p.y); b.writeDouble(p.z)
                b.writeFloat(p.yaw); b.writeFloat(p.pitch)
                b.writeString(p.command, MAX_TELEPORT_COMMAND_LENGTH)
                b.writeInt(p.cooldownSeconds)
                b.writeByteArray(p.iconBytes)
            },
            { b ->
                AddTeleportEntryPayload(
                    tabId = b.readString(MAX_TELEPORT_ID_LENGTH),
                    name = b.readString(MAX_TELEPORT_NAME_LENGTH),
                    iconFile = b.readString(MAX_TELEPORT_ICON_FILE_LENGTH),
                    mode = b.readInt(),
                    dimension = b.readString(MAX_TELEPORT_DIMENSION_LENGTH),
                    x = b.readDouble(),
                    y = b.readDouble(),
                    z = b.readDouble(),
                    yaw = b.readFloat(),
                    pitch = b.readFloat(),
                    command = b.readString(MAX_TELEPORT_COMMAND_LENGTH),
                    cooldownSeconds = b.readInt(),
                    iconBytes = b.readByteArray(MAX_TELEPORT_ICON_BYTES)
                )
            }
        )
    }
}

/** 删除一个自定义条目（内置三个维度由服务端拒绝） */
data class RemoveTeleportEntryPayload(val entryId: String) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RemoveTeleportEntryPayload>(CobbleMarket.id("remove_teleport_entry"))
        val CODEC: PacketCodec<PacketByteBuf, RemoveTeleportEntryPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.entryId, MAX_TELEPORT_ID_LENGTH) },
            { b -> RemoveTeleportEntryPayload(b.readString(MAX_TELEPORT_ID_LENGTH)) }
        )
    }
}

/** 新增一个自定义 tab（名称必填；id 由服务端生成，成功结果经 `TeleportSaveResultPayload.entryId` 带回） */
data class AddTeleportTabPayload(val name: String) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<AddTeleportTabPayload>(CobbleMarket.id("add_teleport_tab"))
        val CODEC: PacketCodec<PacketByteBuf, AddTeleportTabPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.name, MAX_TELEPORT_NAME_LENGTH) },
            { b -> AddTeleportTabPayload(b.readString(MAX_TELEPORT_NAME_LENGTH)) }
        )
    }
}

/**
 * 编辑一个分类（tab）：改名（[delete]=false）或删除（[delete]=true）。
 *
 * - 删除 = **连同该分类里的所有传送点一起移除**；指向它的待审核申请由服务端一并取消并通知申请者
 * - 内置「维度传送」分类**不可删除**（服务端拒绝）；改名时 [name] 为空 = 恢复默认词条名
 */
data class EditTeleportTabPayload(
    val tabId: String,
    val name: String,
    val delete: Boolean,
    /**
     * tab 的**禁用维度**（维度 id 列表；2026-11-29 用户要求）：
     * 玩家所在维度命中时，该分类下的传送按钮不可用（客户端隐藏 + 服务端拦截）。
     * 协议**末尾追加**字段；[delete] = true 时忽略。
     */
    val disabledDimensions: List<String> = emptyList(),
    /**
     * tab 的**分类冷却**（秒；2026-12-25 用户要求；0 = 不启用）：
     * 该分类下传送点的默认冷却，传送点自己的局部冷却 > 0 时优先。
     * 协议**末尾追加**字段（服务端重新 clamp）；[delete] = true 时忽略。
     */
    val cooldownSeconds: Int = 0,
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<EditTeleportTabPayload>(CobbleMarket.id("edit_teleport_tab"))
        val CODEC: PacketCodec<PacketByteBuf, EditTeleportTabPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.tabId, MAX_TELEPORT_ID_LENGTH)
                b.writeString(p.name, MAX_TELEPORT_NAME_LENGTH)
                b.writeBoolean(p.delete)
                b.writeInt(p.disabledDimensions.size)
                p.disabledDimensions.forEach { b.writeString(it, MAX_TELEPORT_DIMENSION_LENGTH) }
                b.writeInt(p.cooldownSeconds)
            },
            { b ->
                val tabId = b.readString(MAX_TELEPORT_ID_LENGTH)
                val name = b.readString(MAX_TELEPORT_NAME_LENGTH)
                val delete = b.readBoolean()
                val dimCount = b.readInt()
                if (dimCount < 0 || dimCount > MAX_TELEPORT_DISABLED_DIMENSIONS) {
                    throw IllegalArgumentException("teleport disabled dimension count out of range: $dimCount")
                }
                EditTeleportTabPayload(
                    tabId, name, delete,
                    List(dimCount) { b.readString(MAX_TELEPORT_DIMENSION_LENGTH) },
                    b.readInt()
                )
            }
        )
    }
}

/**
 * 玩家提交传送点申请（内容同「添加」，**不含冷却**；tabId = 提交时所在的 tab）。
 *
 * 图标改为**本地相册选图 → 方形裁剪 → PNG 字节**随包上传（2026-11-27 用户要求），
 * 服务端校验后写成 `apply_<申请 id>.png`（图标目录），审核通过即作为该条目的图标。
 * 空数组 = 用默认图标。
 * ⚠ 含 `ByteArray` 的包用普通 class（data class 的 equals/hashCode 是引用比较）。
 */
class ApplyTeleportPayload(
    val tabId: String,
    val name: String,
    val mode: Int,
    val dimension: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
    val command: String,
    val iconBytes: ByteArray,
    /**
     * 申请类型（2026-11-30 **末尾追加**）：[TELEPORT_APP_KIND_NEW] = 新传送点申请；
     * [TELEPORT_APP_KIND_EDIT] = **修改已有传送点**（玩家本人右键提交，目标为 [targetEntryId]，
     * 名称 / 图标 / 坐标可改、分类不可改，需重新审核）。
     */
    val kind: String = TELEPORT_APP_KIND_NEW,
    /** 修改申请指向的**目标条目 id**（kind = edit 时有效） */
    val targetEntryId: String = "",
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<ApplyTeleportPayload>(CobbleMarket.id("apply_teleport"))
        val CODEC: PacketCodec<PacketByteBuf, ApplyTeleportPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.tabId, MAX_TELEPORT_ID_LENGTH)
                b.writeString(p.name, MAX_TELEPORT_NAME_LENGTH)
                b.writeInt(p.mode)
                b.writeString(p.dimension, MAX_TELEPORT_DIMENSION_LENGTH)
                b.writeDouble(p.x); b.writeDouble(p.y); b.writeDouble(p.z)
                b.writeFloat(p.yaw); b.writeFloat(p.pitch)
                b.writeString(p.command, MAX_TELEPORT_COMMAND_LENGTH)
                b.writeByteArray(p.iconBytes)
                b.writeString(p.kind, 16)
                b.writeString(p.targetEntryId, MAX_TELEPORT_ID_LENGTH)
            },
            { b ->
                ApplyTeleportPayload(
                    tabId = b.readString(MAX_TELEPORT_ID_LENGTH),
                    name = b.readString(MAX_TELEPORT_NAME_LENGTH),
                    mode = b.readInt(),
                    dimension = b.readString(MAX_TELEPORT_DIMENSION_LENGTH),
                    x = b.readDouble(),
                    y = b.readDouble(),
                    z = b.readDouble(),
                    yaw = b.readFloat(),
                    pitch = b.readFloat(),
                    command = b.readString(MAX_TELEPORT_COMMAND_LENGTH),
                    iconBytes = b.readByteArray(MAX_TELEPORT_ICON_BYTES),
                    kind = b.readString(16).takeIf { it == TELEPORT_APP_KIND_EDIT }
                        ?: TELEPORT_APP_KIND_NEW,
                    targetEntryId = b.readString(MAX_TELEPORT_ID_LENGTH)
                )
            }
        )
    }
}

/** 权限者请求待审核申请列表（非权限者的请求在服务端被静默丢弃） */
class RequestTeleportApplicationsPayload : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RequestTeleportApplicationsPayload>(
            CobbleMarket.id("request_teleport_applications")
        )
        val CODEC: PacketCodec<PacketByteBuf, RequestTeleportApplicationsPayload> = PacketCodec.of(
            { _, b -> b.writeInt(0) },
            { b -> b.readInt(); RequestTeleportApplicationsPayload() }
        )
    }
}

/**
 * 审核前勘察：把权限者传送到**申请的坐标**（只在坐标类申请时由客户端提供入口）。
 * ⚠ 只发 applicationId —— 坐标永远由服务端从申请数据里读，客户端不能指定落点。
 */
data class TeleportToApplicationPayload(val applicationId: String) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<TeleportToApplicationPayload>(
            CobbleMarket.id("teleport_to_application")
        )
        val CODEC: PacketCodec<PacketByteBuf, TeleportToApplicationPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.applicationId, MAX_TELEPORT_ID_LENGTH) },
            { b -> TeleportToApplicationPayload(b.readString(MAX_TELEPORT_ID_LENGTH)) }
        )
    }
}

/** 审核一条申请：同意 = 建条目；拒绝 = 直接移除（申请者可重新申请） */
data class ReviewTeleportApplicationPayload(
    val applicationId: String,
    val approve: Boolean
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<ReviewTeleportApplicationPayload>(
            CobbleMarket.id("review_teleport_application")
        )
        val CODEC: PacketCodec<PacketByteBuf, ReviewTeleportApplicationPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.applicationId, MAX_TELEPORT_ID_LENGTH)
                b.writeBoolean(p.approve)
            },
            { b -> ReviewTeleportApplicationPayload(b.readString(MAX_TELEPORT_ID_LENGTH), b.readBoolean()) }
        )
    }
}

/**
 * S2C：待审核申请全量列表。**只发给服主 / 位置传送权限者**（申请含玩家名与提议的目的地，
 * 不能广播给所有人）。
 */
data class TeleportApplicationsPayload(val applications: List<TeleportApplication>) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<TeleportApplicationsPayload>(CobbleMarket.id("teleport_applications"))
        val CODEC: PacketCodec<PacketByteBuf, TeleportApplicationsPayload> = PacketCodec.of(
            { p, b ->
                b.writeInt(p.applications.size)
                p.applications.forEach { b.writeTeleportApplication(it) }
            },
            { b ->
                val count = b.readInt()
                if (count < 0 || count > MAX_TELEPORT_APPLICATIONS) {
                    throw IllegalArgumentException("teleport application count out of range: $count")
                }
                TeleportApplicationsPayload(List(count) { b.readTeleportApplication() })
            }
        )
    }
}

/**
 * 保存结果（S2C）。
 * - [entryId] = 新条目 / 新 tab 的 id（添加、新建分类成功时带回）；
 * - [entryId] 为空 = 添加失败 / 申请提交的结果（客户端按当前打开的弹窗分辨）。
 * [message] 是服务端构造好的 `Text.translatable`（成功绿 / 失败红），客户端原样显示。
 */
data class TeleportSaveResultPayload(
    val entryId: String,
    val success: Boolean,
    val message: Text
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<TeleportSaveResultPayload>(CobbleMarket.id("teleport_save_result"))
        val CODEC: PacketCodec<PacketByteBuf, TeleportSaveResultPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.entryId, MAX_TELEPORT_ID_LENGTH)
                b.writeBoolean(p.success)
                net.minecraft.text.TextCodecs.PACKET_CODEC.encode(b, p.message)
            },
            { b ->
                TeleportSaveResultPayload(
                    b.readString(MAX_TELEPORT_ID_LENGTH),
                    b.readBoolean(),
                    net.minecraft.text.TextCodecs.PACKET_CODEC.decode(b)
                )
            }
        )
    }
}

// ── 注册 ──

/**
 * 位置传送的网络通道。
 *
 * ⚠ S2C 两步注册（common 这里 + 客户端 `CobbleMarketClient.init`），缺一不可；
 * C2S 的 `registerC2S` 必须写在本函数体内。
 * ⚠ NeoForge 还要在 `C2SClientRegistration.kt` 对 11 个 C2S 做空注册，漏了协商直接断连。
 */
object TeleportNetwork {

    fun register() {
        registerS2CType(TeleportDataPayload.ID, TeleportDataPayload.CODEC)
        registerS2CType(TeleportIconPayload.ID, TeleportIconPayload.CODEC)
        registerS2CType(TeleportSaveResultPayload.ID, TeleportSaveResultPayload.CODEC)
        registerS2CType(TeleportApplicationsPayload.ID, TeleportApplicationsPayload.CODEC)

        registerC2S(RequestTeleportDataPayload.ID, RequestTeleportDataPayload.CODEC) { _, player ->
            if (denyWhenDisabled(player, notify = false)) return@registerC2S
            // 只读快照：静默节流（客户端没加载时每 2 秒补发一次，被丢是常态）
            if (!RequestThrottle.allow(player.uuid, "teleport_data", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            sendToPlayer(player, snapshot(player.server))
        }

        registerC2S(RequestTeleportIconsPayload.ID, RequestTeleportIconsPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player, notify = false)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_icons", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                // ⚠ **先去重再截断**：正常客户端的列表已是去重后的（LinkedHashSet），但改包客户端
                //   可以塞 8 个相同文件名 ⇒ 不去重就回 8 份同图（带宽放大，2026-11-27）
                payload.fileNames.distinct().take(MAX_TELEPORT_ICON_BATCH).forEach { fileName ->
                    val bytes = TeleportIconImage.load(fileName) ?: ByteArray(0)
                    sendToPlayer(player, TeleportIconPayload(fileName, bytes))
                }
            }
        }

        registerC2S(UseTeleportPayload.ID, UseTeleportPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            // ⚠ 不加节流：用户明确不加硬冷却；点击成功即关界面本身防连点。
            //   配置了冷却时由 TeleportService 自己按状态判定（服务端兜底，防改包）。
            player.server.execute { TeleportService.usePosition(player, payload.entryId) }
        }

        registerC2S(SaveTeleportEntryPayload.ID, SaveTeleportEntryPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_save", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val outcome = TeleportService.saveEntry(player, payload)
                sendToPlayer(player, TeleportSaveResultPayload(payload.entryId, outcome.success, outcome.message))
                if (outcome.success) broadcast(player.server)
            }
        }

        registerC2S(AddTeleportEntryPayload.ID, AddTeleportEntryPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_save", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val outcome = TeleportService.addEntry(player, payload)
                sendToPlayer(player, TeleportSaveResultPayload(outcome.entryId, outcome.success, outcome.message))
                if (outcome.success) broadcast(player.server)
            }
        }

        registerC2S(RemoveTeleportEntryPayload.ID, RemoveTeleportEntryPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_save", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                // 失败由 service 直接发红字；成功后广播新快照（照 RP 商城「下架」）
                if (TeleportService.removeEntry(player, payload.entryId)) broadcast(player.server)
            }
        }

        registerC2S(AddTeleportTabPayload.ID, AddTeleportTabPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_save", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val outcome = TeleportService.addTab(player, payload.name)
                // entryId = 新 tab id（成功时客户端据此切过去）
                sendToPlayer(player, TeleportSaveResultPayload(outcome.entryId, outcome.success, outcome.message))
                if (outcome.success) broadcast(player.server)
            }
        }

        registerC2S(EditTeleportTabPayload.ID, EditTeleportTabPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_save", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val outcome = TeleportService.editTab(player, payload)
                sendToPlayer(player, TeleportSaveResultPayload("", outcome.success, outcome.message))
                if (outcome.success) {
                    broadcast(player.server)
                    // 删除分类会连带取消指向它的待审核申请 ⇒ 权限者手里的申请列表要刷新
                    if (payload.delete) broadcastApplications(player.server)
                }
            }
        }

        registerC2S(ApplyTeleportPayload.ID, ApplyTeleportPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_apply", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val outcome = TeleportService.applyForTeleport(player, payload)
                sendToPlayer(player, TeleportSaveResultPayload("", outcome.success, outcome.message))
                // 申请列表变了：只推给权限者（非权限者拿不到申请内容）
                if (outcome.success) broadcastApplications(player.server)
            }
        }

        registerC2S(RequestTeleportApplicationsPayload.ID, RequestTeleportApplicationsPayload.CODEC) { _, player ->
            if (denyWhenDisabled(player, notify = false)) return@registerC2S
            // 申请含玩家名与提议的目的地：非权限者静默不给
            if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) return@registerC2S
            if (!RequestThrottle.allow(player.uuid, "teleport_applications", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                sendToPlayer(player, applicationsSnapshot(player.server))
            }
        }

        registerC2S(TeleportToApplicationPayload.ID, TeleportToApplicationPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            // 审核前勘察：权限 + 坐标校验都在服务端（应用里存的坐标，不接受客户端坐标）
            player.server.execute {
                TeleportService.teleportToApplication(player, payload.applicationId)
            }
        }

        registerC2S(ReviewTeleportApplicationPayload.ID, ReviewTeleportApplicationPayload.CODEC) { payload, player ->
            if (denyWhenDisabled(player)) return@registerC2S
            if (!RequestThrottle.allowNotify(player, "teleport_review", RequestThrottle.WRITE_INTERVAL_MS)) {
                return@registerC2S
            }
            player.server.execute {
                val outcome = TeleportService.reviewApplication(player, payload.applicationId, payload.approve)
                // 审核结果直接发聊天（列表弹窗不关，靠广播刷新）
                player.sendMessage(outcome.message, false)
                if (outcome.success) {
                    broadcastApplications(player.server)
                    // 同意 = 新条目出现，主快照也要广播
                    if (payload.approve) broadcast(player.server)
                }
            }
        }

        // 确保图标目录存在（服主打开 config 就知道图该往哪放；README 随版本更新）
        TeleportIconImage.ensureDir()
    }

    /**
     * **位置传送总开关**（2026-11-29，默认开）：关闭时拒绝一切传送请求 ——
     * 客户端已隐藏入口，这里防旧客户端 / 改包。返回 true = 已拒绝（调用方直接 `return@registerC2S`）。
     * [notify] = false 用于只读请求（快照 / 图标）：静默丢弃，别刷玩家聊天。
     */
    private fun denyWhenDisabled(player: ServerPlayerEntity, notify: Boolean = true): Boolean {
        if (CobbleMarketConfig.teleportEnabled) return false
        if (notify) {
            player.sendMessage(
                Text.translatable("cobblemarket.teleport.err.disabled").formatted(Formatting.RED), false
            )
        }
        return true
    }

    /** 当前全量快照 */
    fun snapshot(server: MinecraftServer): TeleportDataPayload {
        val state = TeleportState.get(server)
        // 服务器上所有维度/世界的 id（tab 编辑弹窗的多选列表用；排序稳定便于界面显示一致）
        val worldIds = server.worlds
            .map { it.registryKey.value.toString() }
            .distinct()
            .sorted()
            .take(TeleportDataPayload.MAX_WORLD_IDS)
        return TeleportDataPayload(state.revision, state.allTabs(), worldIds)
    }

    /** 待审核申请的全量快照 */
    fun applicationsSnapshot(server: MinecraftServer): TeleportApplicationsPayload =
        TeleportApplicationsPayload(TeleportState.get(server).allApplications())

    /** 编辑成功后广播给所有在线玩家：打开着的界面立即更新、各条目冷却值同步 */
    private fun broadcast(server: MinecraftServer) {
        val payload = snapshot(server)
        server.playerManager.playerList.forEach { sendToPlayer(it, payload) }
    }

    /** 申请列表只推给服主 / 位置传送权限者（普通玩家看不到其他人的申请内容） */
    private fun broadcastApplications(server: MinecraftServer) {
        val payload = applicationsSnapshot(server)
        server.playerManager.playerList.forEach { player ->
            if (MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
                sendToPlayer(player, payload)
            }
        }
    }
}

// ── 编解码辅助 ──

private fun PacketByteBuf.writeTeleportTab(tab: TeleportTab) {
    writeString(tab.id, MAX_TELEPORT_ID_LENGTH)
    writeString(tab.name, MAX_TELEPORT_NAME_LENGTH)
    writeInt(tab.entries.size)
    tab.entries.forEach { writeTeleportEntry(it) }
    // 禁用维度（2026-11-29）：末尾追加；空表 = 不限制
    writeInt(tab.disabledDimensions.size)
    tab.disabledDimensions.forEach { writeString(it, MAX_TELEPORT_DIMENSION_LENGTH) }
    // 分类冷却（2026-12-25）：末尾追加
    writeInt(tab.cooldownSeconds)
}

private fun PacketByteBuf.readTeleportTab(): TeleportTab {
    val id = readString(MAX_TELEPORT_ID_LENGTH)
    val name = readString(MAX_TELEPORT_NAME_LENGTH)
    val entryCount = readInt()
    if (entryCount < 0 || entryCount > MAX_TELEPORT_ENTRIES_PER_TAB) {
        throw IllegalArgumentException("teleport entry count out of range: $entryCount")
    }
    val entries = List(entryCount) { readTeleportEntry(id) }
    val dimCount = readInt()
    if (dimCount < 0 || dimCount > MAX_TELEPORT_DISABLED_DIMENSIONS) {
        throw IllegalArgumentException("teleport disabled dimension count out of range: $dimCount")
    }
    val disabled = List(dimCount) { readString(MAX_TELEPORT_DIMENSION_LENGTH) }
    // 分类冷却（2026-12-25 末尾追加）
    val cooldownSeconds = readInt().coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS)
    return TeleportTab(id, name, entries, disabled, cooldownSeconds)
}

private fun PacketByteBuf.writeTeleportEntry(entry: TeleportEntry) {
    writeString(entry.id, MAX_TELEPORT_ID_LENGTH)
    writeString(entry.name, MAX_TELEPORT_NAME_LENGTH)
    writeString(entry.iconFile, MAX_TELEPORT_ICON_FILE_LENGTH)
    writeInt(entry.mode)
    writeString(entry.dimension, MAX_TELEPORT_DIMENSION_LENGTH)
    writeDouble(entry.x); writeDouble(entry.y); writeDouble(entry.z)
    writeFloat(entry.yaw); writeFloat(entry.pitch)
    writeString(entry.command, MAX_TELEPORT_COMMAND_LENGTH)
    writeInt(entry.cooldownSeconds)
    // 申请者 uuid（2026-11-30 末尾追加）
    writeString(entry.ownerUuid, MAX_TELEPORT_UUID_STRING_LENGTH)
    // 访问次数（2026-12-25 末尾追加）
    writeInt(entry.visitCount)
}

private fun PacketByteBuf.readTeleportEntry(tabId: String): TeleportEntry =
    TeleportEntry(
        id = readString(MAX_TELEPORT_ID_LENGTH),
        tabId = tabId,
        name = readString(MAX_TELEPORT_NAME_LENGTH),
        iconFile = readString(MAX_TELEPORT_ICON_FILE_LENGTH),
        mode = readInt().takeIf { it in 0..2 } ?: 0,
        dimension = readString(MAX_TELEPORT_DIMENSION_LENGTH),
        x = readDouble(),
        y = readDouble(),
        z = readDouble(),
        yaw = readFloat(),
        pitch = readFloat(),
        command = readString(MAX_TELEPORT_COMMAND_LENGTH),
        cooldownSeconds = readInt().coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS),
        // 申请者 uuid（2026-11-30 末尾追加；空 = 服主创建的条目）
        ownerUuid = readString(MAX_TELEPORT_UUID_STRING_LENGTH),
        // 访问次数（2026-12-25 末尾追加；负数当 0）
        visitCount = readInt().coerceAtLeast(0)
    )

private fun PacketByteBuf.writeTeleportApplication(app: TeleportApplication) {
    writeString(app.id, MAX_TELEPORT_ID_LENGTH)
    writeString(app.applicantUuid, MAX_TELEPORT_UUID_STRING_LENGTH)
    writeString(app.applicantName, MAX_TELEPORT_APPLICANT_NAME_LENGTH)
    writeString(app.tabId, MAX_TELEPORT_ID_LENGTH)
    writeString(app.name, MAX_TELEPORT_NAME_LENGTH)
    writeString(app.iconFile, MAX_TELEPORT_ICON_FILE_LENGTH)
    writeInt(app.mode)
    writeString(app.dimension, MAX_TELEPORT_DIMENSION_LENGTH)
    writeDouble(app.x); writeDouble(app.y); writeDouble(app.z)
    writeFloat(app.yaw); writeFloat(app.pitch)
    writeString(app.command, MAX_TELEPORT_COMMAND_LENGTH)
    writeLong(app.createdAt)
    // 申请类型 / 目标条目（2026-11-30 末尾追加）
    writeString(app.kind, 16)
    writeString(app.targetEntryId, MAX_TELEPORT_ID_LENGTH)
}

private fun PacketByteBuf.readTeleportApplication(): TeleportApplication =
    TeleportApplication(
        id = readString(MAX_TELEPORT_ID_LENGTH),
        applicantUuid = readString(MAX_TELEPORT_UUID_STRING_LENGTH),
        applicantName = readString(MAX_TELEPORT_APPLICANT_NAME_LENGTH),
        tabId = readString(MAX_TELEPORT_ID_LENGTH),
        name = readString(MAX_TELEPORT_NAME_LENGTH),
        iconFile = readString(MAX_TELEPORT_ICON_FILE_LENGTH),
        mode = readInt().takeIf { it == TeleportModes.COORDS || it == TeleportModes.COMMAND }
            ?: TeleportModes.UNSET,
        dimension = readString(MAX_TELEPORT_DIMENSION_LENGTH),
        x = readDouble(),
        y = readDouble(),
        z = readDouble(),
        yaw = readFloat(),
        pitch = readFloat(),
        command = readString(MAX_TELEPORT_COMMAND_LENGTH),
        createdAt = readLong(),
        kind = readString(16).takeIf { it == TELEPORT_APP_KIND_EDIT } ?: TELEPORT_APP_KIND_NEW,
        targetEntryId = readString(MAX_TELEPORT_ID_LENGTH)
    )
