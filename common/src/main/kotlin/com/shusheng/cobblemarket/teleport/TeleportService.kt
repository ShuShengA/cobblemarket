package com.shusheng.cobblemarket.teleport

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.market.OfflineMessageState
import com.shusheng.cobblemarket.network.AddTeleportEntryPayload
import com.shusheng.cobblemarket.network.ApplyTeleportPayload
import com.shusheng.cobblemarket.network.EditTeleportTabPayload
import com.shusheng.cobblemarket.network.SaveTeleportEntryPayload
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.ui.TeleportIconImage
import com.shusheng.cobblemarket.util.ConfigImage
import com.shusheng.cobblemarket.util.PersistHelper
import net.minecraft.registry.RegistryKey
import net.minecraft.registry.RegistryKeys
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.server.world.ServerWorld
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 位置传送的服务端业务：坐标传送、编辑保存。
 *
 * 安全边界：
 * - **使用侧只收 entryId**（[com.shusheng.cobblemarket.network.UseTeleportPayload]），坐标永远由服务端从
 *   [TeleportState] 读；客户端改包最多换一个已配置好的目标，不能传送到任意坐标。
 * - 编辑侧每个写包都重判 `MarketPermissions.has(player, TELEPORT)`（**不认 OP**，服主恒真），
 *   并校验维度存在、坐标有限/世界高度范围、指令/文件名长度。
 * - 指令条目不在这里执行：它由客户端 `sendChatCommand` 以玩家本人身份发出（与快捷指令完全一致），
 *   服务端绝不把保存的指令文本当命令跑。
 */
object TeleportService {

    /**
     * 保存类操作的返回：文本由网络层装进 `TeleportSaveResultPayload`，客户端直接显示。
     * [entryId] = 新条目 id（只在「添加」成功时有值；编辑为空）。
     */
    data class SaveOutcome(
        val success: Boolean,
        val message: Text,
        val entryId: String = ""
    )

    /**
     * 坐标传送的**分类共用**冷却起点，按「玩家 + 分类 id」记（内存，不落盘；重启/换世界清空）。
     * 2026-12-25 用户拍板：一个 tab 只有一个共用计时 —— 分类里任意一点使用都刷新它；
     * 每个点只是「从上次使用起要等多久」不同：局部 > 0 用局部，否则用分类冷却
     * （[effectiveTeleportCooldown]）。
     * ⚠ 指令条目在客户端拦截、服务端不知道那次“传送”，所以这里只服务坐标模式。
     */
    private val lastUse = ConcurrentHashMap<Pair<UUID, String>, Long>()

    fun reset() {
        lastUse.clear()
    }

    // ── 使用：坐标传送 ──

    /**
     * 执行一个**坐标**条目。指令条目被伪造的 Use 包打进来时直接拒绝。
     * 成功/失败都发私聊（无前缀，成功绿、失败红）。
     */
    fun usePosition(player: ServerPlayerEntity, entryId: String) {
        val state = TeleportState.get(player.server)
        val entry = state.findEntry(entryId)
        if (entry == null || entry.mode != TeleportModes.COORDS) {
            red(player, Text.translatable("cobblemarket.teleport.not_set"))
            return
        }
        // 该分类在当前维度被禁用（2026-11-29 用户要求）：客户端会隐藏按钮，
        // 这里再兜一道（旧客户端 / 改包）——按**玩家当前所在维度**判，与客户端隐藏同一判据
        val ownerTab = state.allTabs().firstOrNull { it.id == entry.tabId }
        if (ownerTab != null && player.world.registryKey.value.toString() in ownerTab.disabledDimensions) {
            red(player, Text.translatable("cobblemarket.teleport.tab_disabled_here"))
            return
        }

        // 共用冷却（2026-12-25）：计时按「玩家 + 分类」共用（分类里任意一点的使用都刷新它）；
        // 该点要等多久 = 生效冷却（局部 > 0 用局部，否则用分类冷却）——
        // 「还需 X 秒」的提示也按这个时长算（分全局 / 局部了，别搞混）
        val cooldown = effectiveTeleportCooldown(entry, ownerTab)
        if (cooldown > 0) {
            val last = lastUse[player.uuid to entry.tabId]
            if (last != null) {
                val left = last + cooldown * 1000L - System.currentTimeMillis()
                if (left > 0) {
                    val seconds = ((left + 999) / 1000).toInt().coerceAtLeast(1)
                    red(player, Text.translatable("cobblemarket.teleport.cooldown_wait", seconds))
                    return
                }
            }
        }

        val world = resolveWorld(player, entry.dimension)
        if (world == null) {
            red(player, Text.translatable("cobblemarket.teleport.dimension_missing"))
            return
        }
        if (!validPosition(world, entry.x, entry.y, entry.z)) {
            red(player, Text.translatable("cobblemarket.teleport.invalid_destination"))
            return
        }

        try {
            // 照 PeekService 的做法：骑乘先下马、清掉未确认的传送门状态，避免这次传送被原版流程吞掉
            if (player.hasVehicle()) player.stopRiding()
            if (player.isInTeleportationState()) player.onTeleportationDone()
            player.teleport(world, entry.x, entry.y, entry.z, entry.yaw, entry.pitch)
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn(
                "Teleport failed for {} (entry {}): {}", player.gameProfile.name, entry.id, e.message
            )
            red(player, Text.translatable("cobblemarket.teleport.teleport_failed"))
            return
        }

        // 刷新分类共用计时（任意一点的使用都算 —— 同分类其它点从这一刻起重新计）
        lastUse[player.uuid to entry.tabId] = System.currentTimeMillis()
        // 访问次数（2026-12-25）：坐标传送**成功**才 +1（冷却 / 校验拦下的都在上面 return 了）。
        // 指令传送是客户端直接发指令、服务端看不见 ⇒ 这里统计不到
        state.updateEntry(entry.id) {
            it.copy(visitCount = if (it.visitCount < Int.MAX_VALUE) it.visitCount + 1 else it.visitCount)
        }
        PersistHelper.requestSave(player.server)
        player.sendMessage(
            Text.translatable("cobblemarket.teleport.teleported", displayName(entry))
                .formatted(Formatting.GREEN),
            false
        )
    }

    // ── 编辑：保存条目 ──

    /**
     * 保存一个条目的目的地/图标。返回给客户端的文本（成功绿 / 失败红由调用方装包）。
     *
     * 坐标模式保留旧的指令文本、指令模式保留旧的坐标 —— 编辑弹窗两个字段都带着，
     * 切换模式再切回来不会丢数据。
     */
    fun saveEntry(player: ServerPlayerEntity, payload: SaveTeleportEntryPayload): SaveOutcome {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            return failure("cobblemarket.teleport.no_permission")
        }
        val state = TeleportState.get(player.server)
        val old = state.findEntry(payload.entryId)
            ?: return failure("cobblemarket.teleport.invalid_destination")
        if (payload.mode != TeleportModes.COORDS && payload.mode != TeleportModes.COMMAND) {
            return failure("cobblemarket.teleport.invalid_destination")
        }

        // 名称：内置三个维度固定用词条名（忽略客户端提交的名字）；新加条目必须填字面名
        var name = old.name
        if (old.id !in DEFAULT_ENTRY_IDS) {
            name = payload.name.trim().filterNot { it.isISOControl() }
            if (name.isEmpty()) return failure("cobblemarket.teleport.need_name")
            if (name.length > MAX_TELEPORT_NAME_LENGTH) {
                return failure("cobblemarket.teleport.name_too_long")
            }
        }

        var iconFile = payload.iconFile.trim()
        if (iconFile.length > MAX_TELEPORT_ICON_FILE_LENGTH ||
            iconFile.contains('/') || iconFile.contains('\\') || iconFile.startsWith(".")
        ) {
            return failure("cobblemarket.teleport.invalid_icon")
        }
        val uploadedIcon = payload.iconBytes.isNotEmpty()

        var command = payload.command.trim()
        if (command.startsWith("/")) command = command.substring(1).trim()
        command = command.filterNot { it.isISOControl() }
        if (command.length > MAX_TELEPORT_COMMAND_LENGTH) {
            return failure("cobblemarket.teleport.command_too_long")
        }
        if (payload.mode == TeleportModes.COMMAND && command.isEmpty()) {
            return failure("cobblemarket.teleport.need_command")
        }

        // 冷却：客户端已校验 0~3600，服务端重新 clamp（改包也塞不进超范围值）
        val cooldownSeconds = payload.cooldownSeconds.coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS)

        var dimension = old.dimension
        var x = old.x
        var y = old.y
        var z = old.z
        var yaw = old.yaw
        var pitch = old.pitch

        if (payload.mode == TeleportModes.COORDS) {
            val dim = payload.dimension.trim()
            if (dim.isEmpty() || dim.length > MAX_TELEPORT_DIMENSION_LENGTH) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            val world = resolveWorld(player, dim)
                ?: return failure("cobblemarket.teleport.dimension_missing")
            if (!validPosition(world, payload.x, payload.y, payload.z) ||
                !payload.yaw.isFinite() || !payload.pitch.isFinite()
            ) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            dimension = dim
            x = payload.x
            y = payload.y
            z = payload.z
            yaw = normalizeYaw(payload.yaw)
            pitch = payload.pitch.coerceIn(-90f, 90f)
        }

        // 相册上传的图标：**优先于文件名**；生成新文件名（同名覆盖在客户端要重连才刷新）
        if (uploadedIcon) {
            if (payload.iconBytes.size > MAX_TELEPORT_ICON_BYTES) {
                return failure("cobblemarket.teleport.icon_too_large")
            }
            val generated = "custom_${UUID.randomUUID()}.png"
            if (!ConfigImage.save(TeleportIconImage.ICON_DIR, generated, payload.iconBytes)) {
                return failure("cobblemarket.teleport.icon_failed")
            }
            iconFile = generated
        }

        val updated = state.updateEntry(payload.entryId) { entry ->
            entry.copy(
                name = name,
                iconFile = iconFile,
                mode = payload.mode,
                dimension = dimension,
                x = x,
                y = y,
                z = z,
                yaw = yaw,
                pitch = pitch,
                command = command,
                cooldownSeconds = cooldownSeconds
            )
        }
        if (!updated) {
            // 条目刚好没了：回收刚写进去的图标
            if (uploadedIcon) ConfigImage.delete(TeleportIconImage.ICON_DIR, iconFile)
            return failure("cobblemarket.teleport.invalid_destination")
        }

        PersistHelper.requestSave(player.server)
        return SaveOutcome(
            true,
            Text.translatable("cobblemarket.teleport.saved").formatted(Formatting.GREEN),
            payload.entryId
        )
    }

    // ── 新增条目 ──

    /**
     * 在指定 tab 末尾追加一个条目（服主/权限者）。新条目的 id 由服务端生成（UUID）；
     * 字段校验与 [saveEntry] 同一套口径（名称必填、图标可选、坐标/指令二选一）。
     */
    fun addEntry(player: ServerPlayerEntity, payload: AddTeleportEntryPayload): SaveOutcome {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            return failure("cobblemarket.teleport.no_permission")
        }
        val state = TeleportState.get(player.server)
        if (state.allTabs().none { it.id == payload.tabId }) {
            return failure("cobblemarket.teleport.invalid_destination")
        }

        val name = payload.name.trim().filterNot { it.isISOControl() }
        if (name.isEmpty()) return failure("cobblemarket.teleport.need_name")
        if (name.length > MAX_TELEPORT_NAME_LENGTH) {
            return failure("cobblemarket.teleport.name_too_long")
        }
        if (payload.mode != TeleportModes.COORDS && payload.mode != TeleportModes.COMMAND) {
            return failure("cobblemarket.teleport.invalid_destination")
        }

        var iconFile = payload.iconFile.trim()
        if (iconFile.length > MAX_TELEPORT_ICON_FILE_LENGTH ||
            iconFile.contains('/') || iconFile.contains('\\') || iconFile.startsWith(".")
        ) {
            return failure("cobblemarket.teleport.invalid_icon")
        }
        val uploadedIcon = payload.iconBytes.isNotEmpty()

        var command = payload.command.trim()
        if (command.startsWith("/")) command = command.substring(1).trim()
        command = command.filterNot { it.isISOControl() }
        if (command.length > MAX_TELEPORT_COMMAND_LENGTH) {
            return failure("cobblemarket.teleport.command_too_long")
        }
        if (payload.mode == TeleportModes.COMMAND && command.isEmpty()) {
            return failure("cobblemarket.teleport.need_command")
        }

        val cooldownSeconds = payload.cooldownSeconds.coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS)

        var dimension = ""
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var yaw = 0f
        var pitch = 0f
        if (payload.mode == TeleportModes.COORDS) {
            val dim = payload.dimension.trim()
            if (dim.isEmpty() || dim.length > MAX_TELEPORT_DIMENSION_LENGTH) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            val world = resolveWorld(player, dim)
                ?: return failure("cobblemarket.teleport.dimension_missing")
            if (!validPosition(world, payload.x, payload.y, payload.z) ||
                !payload.yaw.isFinite() || !payload.pitch.isFinite()
            ) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            dimension = dim
            x = payload.x
            y = payload.y
            z = payload.z
            yaw = normalizeYaw(payload.yaw)
            pitch = payload.pitch.coerceIn(-90f, 90f)
        }

        val id = UUID.randomUUID().toString()
        // 相册上传的图标：**优先于文件名**，用新 id 命名（避免同名覆盖要重连才刷新）
        if (uploadedIcon) {
            if (payload.iconBytes.size > MAX_TELEPORT_ICON_BYTES) {
                return failure("cobblemarket.teleport.icon_too_large")
            }
            val generated = "custom_$id.png"
            if (!ConfigImage.save(TeleportIconImage.ICON_DIR, generated, payload.iconBytes)) {
                return failure("cobblemarket.teleport.icon_failed")
            }
            iconFile = generated
        }
        val entry = TeleportEntry(
            id = id,
            tabId = payload.tabId,
            name = name,
            iconFile = iconFile,
            mode = payload.mode,
            dimension = dimension,
            x = x,
            y = y,
            z = z,
            yaw = yaw,
            pitch = pitch,
            command = command,
            cooldownSeconds = cooldownSeconds
        )
        if (!state.addEntry(payload.tabId, entry)) {
            if (uploadedIcon) ConfigImage.delete(TeleportIconImage.ICON_DIR, iconFile)
            return failure("cobblemarket.teleport.tab_full")
        }

        PersistHelper.requestSave(player.server)
        return SaveOutcome(
            true,
            Text.translatable("cobblemarket.teleport.added").formatted(Formatting.GREEN),
            id
        )
    }

    // ── 删除条目 ──

    /**
     * 删除一个维度条目（内置三个也可以删；默认条目只在第一次初始化时生成，
     * 删掉后重启不会重新长出来 —— 见 [TeleportState.ensureDefaults]）。
     *
     * 与 RP 商城「下架」同一交互：客户端点了立即关窗，服务端成功后广播新快照。
     * 失败（无权限 / 已不存在）直接给玩家红字。
     */
    fun removeEntry(player: ServerPlayerEntity, entryId: String): Boolean {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            red(player, Text.translatable("cobblemarket.teleport.no_permission"))
            return false
        }
        val state = TeleportState.get(player.server)
        if (!state.removeEntry(entryId)) {
            red(player, Text.translatable("cobblemarket.teleport.invalid_destination"))
            return false
        }
        // 冷却计时按分类共用（2026-12-25）⇒ 删条目不用清任何计时
        PersistHelper.requestSave(player.server)
        return true
    }

    // ── 新增分类（tab） ──

    /**
     * 新建一个自定义 tab（服主/权限者）。成功时 [SaveOutcome.entryId] = 新 tab id，
     * 客户端据此切到新分类。
     */
    fun addTab(player: ServerPlayerEntity, rawName: String): SaveOutcome {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            return failure("cobblemarket.teleport.no_permission")
        }
        val name = rawName.trim().filterNot { it.isISOControl() }
        if (name.isEmpty()) return failure("cobblemarket.teleport.need_tab_name")
        if (name.length > MAX_TELEPORT_NAME_LENGTH) {
            return failure("cobblemarket.teleport.name_too_long")
        }
        val state = TeleportState.get(player.server)
        val id = UUID.randomUUID().toString()
        if (!state.addTab(id, name)) {
            return failure("cobblemarket.teleport.tabs_full")
        }
        PersistHelper.requestSave(player.server)
        return SaveOutcome(
            true,
            Text.translatable("cobblemarket.teleport.tab_added").formatted(Formatting.GREEN),
            id
        )
    }

    // ── 编辑分类（改名 / 删除） ──

    /**
     * 编辑一个分类：改名 / 维度限制 / 分类冷却（[EditTeleportTabPayload.delete]=false）或删除（=true）。
     *
     * - 删除 = **连同该分类里的所有传送点一起移除**（2026-11-27 用户要求），该分类的**共用冷却计时**
     *   与**指向该分类的待审核申请**一并清掉（申请者走离线消息机制通知，在线即到、离线登录补发）
     * - 内置「维度传送」分类**不可删除** —— [TeleportState.ensureDefaults] 启动时会把缺失的
     *   dimensions tab 补回来，删了会在重启后以空分类复活，反而怪
     * - 改名：内置分类允许空名（= 恢复默认词条名）；自定义分类不允许空名
     */
    fun editTab(player: ServerPlayerEntity, payload: EditTeleportTabPayload): SaveOutcome {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            return failure("cobblemarket.teleport.no_permission")
        }
        val state = TeleportState.get(player.server)
        val tab = state.allTabs().firstOrNull { it.id == payload.tabId }
            ?: return failure("cobblemarket.teleport.invalid_destination")

        if (payload.delete) {
            if (tab.id == DIMENSIONS_TAB_ID) {
                return failure("cobblemarket.teleport.tab_cannot_delete")
            }
            state.removeTab(tab.id)
            // 分类没了，它的**共用冷却计时**一并丢掉（否则 lastUse 会留下永不回收的键）
            lastUse.keys.removeAll { it.second == tab.id }
            // 指向该分类的待审核申请一并取消 —— 否则服主审核时才失败、申请者白等
            state.allApplications().filter { it.tabId == tab.id }.forEach { app ->
                state.removeApplication(app.id)
                // 与「拒绝」同口径：只删该申请自己上传的图标（apply_<申请 id>.png）——
                // 修改申请没传新图时 iconFile 沿用条目原图标，别删（2026-12-25）
                if (app.iconFile == "apply_${app.id}.png") {
                    ConfigImage.delete(TeleportIconImage.ICON_DIR, app.iconFile)
                }
                notifyApplicantTabDeleted(player.server, app, displayTabName(tab))
            }
            PersistHelper.requestSave(player.server)
            return SaveOutcome(
                true,
                Text.translatable("cobblemarket.teleport.tab_deleted", displayTabName(tab))
                    .formatted(Formatting.GREEN)
            )
        }

        val name = payload.name.trim().filterNot { it.isISOControl() }
        if (name.length > MAX_TELEPORT_NAME_LENGTH) {
            return failure("cobblemarket.teleport.name_too_long")
        }
        if (tab.id != DIMENSIONS_TAB_ID && name.isEmpty()) {
            return failure("cobblemarket.teleport.need_tab_name")
        }
        state.renameTab(tab.id, name)
        // 禁用维度（2026-11-29）：只认合法维度 id、去重、上限；delete 分支已在上方返回
        val dims = payload.disabledDimensions
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= MAX_TELEPORT_DIMENSION_LENGTH }
            .filter { Identifier.tryParse(it) != null }
            .distinct()
            .take(MAX_TELEPORT_DISABLED_DIMENSIONS)
        state.setTabDisabledDimensions(tab.id, dims)
        // 分类冷却（2026-12-25）：客户端已校验 0~3600，服务端重新 clamp（改包也塞不进超范围值）
        state.setTabCooldown(
            tab.id,
            payload.cooldownSeconds.coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS)
        )
        PersistHelper.requestSave(player.server)
        // 文案用「已保存」而不是「已改名」：这次编辑可能只改了维度限制（2026-11-29 用户指出）
        return SaveOutcome(
            true,
            Text.translatable("cobblemarket.teleport.tab_saved", displayTabName(tab.copy(name = name)))
                .formatted(Formatting.GREEN)
        )
    }

    /** 分类的显示名：有字面名用字面名，否则内置分类走词条（服务端只构造 Text，翻译交给客户端） */
    private fun displayTabName(tab: TeleportTab): Text =
        if (tab.name.isNotBlank()) Text.literal(tab.name)
        else Text.translatable("cobblemarket.teleport.tab.${tab.id}")

    /** 申请所在分类被删除 ⇒ 通知申请者（在线即到、离线登录补发；复用全模组通用的离线消息队列） */
    private fun notifyApplicantTabDeleted(
        server: MinecraftServer,
        application: TeleportApplication,
        tabName: Text
    ) {
        val uuid = runCatching { UUID.fromString(application.applicantUuid) }.getOrNull() ?: return
        OfflineMessageState.notify(
            server,
            uuid,
            Text.translatable(
                "cobblemarket.teleport.apply_tab_deleted",
                tabName,
                Text.literal(application.name)
            ).formatted(Formatting.RED)
        )
    }

    // ── 玩家申请 ──

    /**
     * 提交一个传送点申请（**所有玩家**，不需要权限节点）。
     *
     * - 同一玩家同时只能有一条待审核申请（拒绝 = 移除后即可再申请）；
     * - 内容与「添加」同一套校验（名称必填、图标可选、坐标/指令二选一），**不含冷却**；
     * - 只存数据，不创建任何条目 —— 审核通过才由 [reviewApplication] 建条目。
     */
    fun applyForTeleport(player: ServerPlayerEntity, payload: ApplyTeleportPayload): SaveOutcome {
        val state = TeleportState.get(player.server)
        val applicantUuid = player.uuid.toString()
        if (state.hasPendingApplication(applicantUuid)) {
            return failure("cobblemarket.teleport.apply_pending")
        }
        // **修改申请**（2026-11-30）：玩家本人对自己申请来的条目提修改（名称 / 图标 / 坐标），
        // 分类沿用目标条目、**不可改**；与「每人同时只能有一条待审核」共用同一约束。
        val editKind = payload.kind == TELEPORT_APP_KIND_EDIT
        val targetEntry = if (editKind) {
            val target = state.findEntry(payload.targetEntryId)
                ?: return failure("cobblemarket.teleport.invalid_destination")
            // 只有条目所有者（当初申请人）能提修改；服主创建的条目 owner 为空 → 拒绝
            if (target.ownerUuid.isEmpty() || target.ownerUuid != applicantUuid) {
                return failure("cobblemarket.teleport.not_owner")
            }
            target
        } else {
            if (state.allTabs().none { it.id == payload.tabId }) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            null
        }
        if (payload.mode != TeleportModes.COORDS && payload.mode != TeleportModes.COMMAND) {
            return failure("cobblemarket.teleport.invalid_destination")
        }

        val name = payload.name.trim().filterNot { it.isISOControl() }
        if (name.isEmpty()) return failure("cobblemarket.teleport.need_name")
        if (name.length > MAX_TELEPORT_NAME_LENGTH) {
            return failure("cobblemarket.teleport.name_too_long")
        }

        var command = payload.command.trim()
        if (command.startsWith("/")) command = command.substring(1).trim()
        command = command.filterNot { it.isISOControl() }
        if (command.length > MAX_TELEPORT_COMMAND_LENGTH) {
            return failure("cobblemarket.teleport.command_too_long")
        }
        if (payload.mode == TeleportModes.COMMAND && command.isEmpty()) {
            return failure("cobblemarket.teleport.need_command")
        }

        var dimension = ""
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var yaw = 0f
        var pitch = 0f
        if (payload.mode == TeleportModes.COORDS) {
            val dim = payload.dimension.trim()
            if (dim.isEmpty() || dim.length > MAX_TELEPORT_DIMENSION_LENGTH) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            val world = resolveWorld(player, dim)
                ?: return failure("cobblemarket.teleport.dimension_missing")
            if (!validPosition(world, payload.x, payload.y, payload.z) ||
                !payload.yaw.isFinite() || !payload.pitch.isFinite()
            ) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            dimension = dim
            x = payload.x
            y = payload.y
            z = payload.z
            yaw = normalizeYaw(payload.yaw)
            pitch = payload.pitch.coerceIn(-90f, 90f)
        }

        // 上传图标：校验后直接写进图标目录（`apply_<申请 id>.png`），审核窗靠现成的
        // 「服务端读图 → S2C 下发字节」链路显示；拒绝时删掉，同意时文件名原样给新条目用。
        val applicationId = UUID.randomUUID().toString()
        var iconFile = ""
        if (payload.iconBytes.isNotEmpty()) {
            if (payload.iconBytes.size > MAX_TELEPORT_ICON_BYTES) {
                return failure("cobblemarket.teleport.icon_too_large")
            }
            iconFile = "apply_$applicationId.png"
            if (!ConfigImage.save(TeleportIconImage.ICON_DIR, iconFile, payload.iconBytes)) {
                return failure("cobblemarket.teleport.icon_failed")
            }
        } else if (editKind) {
            // 修改申请没传新图 ⇒ 沿用目标条目当前图标（2026-12-25 修：原先留空，同意后图标变回默认；
            // 申请带这个文件名只是为了让审核窗能显示「改后仍是这张图」，拒绝时不会删它 —— 见下方删除护栏）
            iconFile = targetEntry?.iconFile.orEmpty()
        }

        val application = TeleportApplication(
            id = applicationId,
            applicantUuid = applicantUuid,
            applicantName = player.gameProfile.name.take(MAX_TELEPORT_APPLICANT_NAME_LENGTH),
            // 修改申请：分类沿用目标条目的 tab（客户端传的 tabId 不作数）
            tabId = targetEntry?.tabId ?: payload.tabId,
            name = name,
            iconFile = iconFile,
            mode = payload.mode,
            dimension = dimension,
            x = x,
            y = y,
            z = z,
            yaw = yaw,
            pitch = pitch,
            command = command,
            createdAt = System.currentTimeMillis(),
            kind = if (editKind) TELEPORT_APP_KIND_EDIT else TELEPORT_APP_KIND_NEW,
            targetEntryId = targetEntry?.id.orEmpty()
        )
        if (!state.addApplication(application)) {
            // 列表满：刚写进去的图标要回收
            if (iconFile.isNotEmpty()) ConfigImage.delete(TeleportIconImage.ICON_DIR, iconFile)
            return failure("cobblemarket.teleport.apply_full")
        }
        PersistHelper.requestSave(player.server)
        return SaveOutcome(
            true,
            Text.translatable("cobblemarket.teleport.apply_sent").formatted(Formatting.GREEN)
        )
    }

    // ── 审核申请 ──

    /**
     * 同意 / 拒绝一条申请（服主/权限者）。
     *
     * - **同意**：按申请内容建一个普通条目（冷却 0，之后可右键编辑），失败时申请保留；
     * - **拒绝**：直接移除，申请者可以重新申请；
     * - 结果只通知**在线**申请者（用户 2026-11-27 定：离线不补发）。
     */
    /**
     * **登录提醒待处理申请**（2026-11-30 用户要求）：有位置传送权限的玩家上线时，
     * 若「申请 / 修改」两个 tab 有未处理行，各发一条金色聊天提示（照「登录收益」那条的样式）。
     *
     * - 权限 = 审核接口同一判据 [MarketPermissions.TELEPORT]（服主恒真、**不认 OP**）
     * - 总开关关闭时不提醒（功能关了没人能处理）
     */
    fun notifyPendingApplications(player: ServerPlayerEntity) {
        if (!CobbleMarketConfig.teleportEnabled) return
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) return
        val apps = TeleportState.get(player.server).allApplications()
        val newCount = apps.count { it.kind == TELEPORT_APP_KIND_NEW }
        val editCount = apps.count { it.kind == TELEPORT_APP_KIND_EDIT }
        if (newCount > 0) {
            player.sendMessage(
                Text.translatable("cobblemarket.teleport.pending_new", newCount)
                    .formatted(Formatting.GOLD),
                false
            )
        }
        if (editCount > 0) {
            player.sendMessage(
                Text.translatable("cobblemarket.teleport.pending_edit", editCount)
                    .formatted(Formatting.GOLD),
                false
            )
        }
    }

    fun reviewApplication(
        player: ServerPlayerEntity,
        applicationId: String,
        approve: Boolean
    ): SaveOutcome {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            return failure("cobblemarket.teleport.no_permission")
        }
        val state = TeleportState.get(player.server)
        val application = state.findApplication(applicationId)
            ?: return failure("cobblemarket.teleport.invalid_destination")
        val label = Text.literal(application.name)

        if (approve) {
            // 损坏 NBT 可能留下空名/非法模式的申请：拒绝入库，申请保留
            if (application.name.isBlank() ||
                (application.mode != TeleportModes.COORDS && application.mode != TeleportModes.COMMAND)
            ) {
                return failure("cobblemarket.teleport.invalid_destination")
            }
            var dimension = ""
            var x = 0.0
            var y = 0.0
            var z = 0.0
            if (application.mode == TeleportModes.COORDS) {
                // 提交后维度可能已卸载：失败时申请保留，服主可以稍后再点
                val world = resolveWorld(player, application.dimension)
                    ?: return failure("cobblemarket.teleport.dimension_missing")
                if (!validPosition(world, application.x, application.y, application.z)) {
                    return failure("cobblemarket.teleport.invalid_destination")
                }
                dimension = application.dimension
                x = application.x
                y = application.y
                z = application.z
            } else if (application.command.isEmpty()) {
                return failure("cobblemarket.teleport.need_command")
            }

            if (application.kind == TELEPORT_APP_KIND_EDIT) {
                // **修改申请**（2026-11-30）：把新名称 / 图标 / 坐标应用到目标条目。
                // 目标条目已被删（例如分类被删）⇒ 失败、申请保留，服主可以直接拒绝
                val target = state.findEntry(application.targetEntryId)
                    ?: return failure("cobblemarket.teleport.invalid_destination")
                // 目标条目的旧图标若是之前申请上传的 apply_ 图 → 替换后删掉，防服务端文件堆积；
                // 服主手动配置的图标（iconFile 非 apply_ 前缀）不动
                val oldIcon = target.iconFile
                // 图标：申请带了新图用新图；没带（没选新图 / 旧版本留下的空图标申请）沿用原图标
                //（2026-12-25 修：原先直接写 application.iconFile，没传图的修改申请同意后图标变回默认）
                val newIcon = application.iconFile.ifBlank { oldIcon }
                if (oldIcon.isNotBlank() && oldIcon != newIcon &&
                    oldIcon.startsWith("apply_")
                ) {
                    ConfigImage.delete(TeleportIconImage.ICON_DIR, oldIcon)
                }
                state.updateEntry(target.id) {
                    it.copy(
                        name = application.name,
                        iconFile = newIcon,
                        mode = application.mode,
                        dimension = dimension,
                        x = x,
                        y = y,
                        z = z,
                        yaw = application.yaw,
                        pitch = application.pitch,
                        command = application.command
                    )
                }
            } else {
                val entry = TeleportEntry(
                    id = UUID.randomUUID().toString(),
                    tabId = application.tabId,
                    name = application.name,
                    iconFile = application.iconFile,
                    mode = application.mode,
                    dimension = dimension,
                    x = x,
                    y = y,
                    z = z,
                    yaw = application.yaw,
                    pitch = application.pitch,
                    command = application.command,
                    cooldownSeconds = 0,
                    // 记录申请者：玩家本人之后可以右键提交「修改申请」（2026-11-30）
                    ownerUuid = application.applicantUuid
                )
                if (!state.addEntry(application.tabId, entry)) {
                    return failure("cobblemarket.teleport.tab_full")
                }
            }
        }

        // 拒绝：**这次申请自己上传的**图标一并删掉（同意时文件保留给新条目，文件名不变）。
        // ⚠ 只认 `apply_<申请 id>.png` —— 修改申请没传新图时 iconFile 沿用目标条目原图标，
        //   不能当成申请件删掉（2026-12-25）
        if (!approve && application.iconFile == "apply_${application.id}.png") {
            ConfigImage.delete(TeleportIconImage.ICON_DIR, application.iconFile)
        }
        state.removeApplication(applicationId)
        PersistHelper.requestSave(player.server)
        notifyApplicant(player.server, application, approve)
        return SaveOutcome(
            true,
            Text.translatable(
                if (approve) "cobblemarket.teleport.review_approved" else "cobblemarket.teleport.review_rejected",
                label
            ).formatted(Formatting.GREEN)
        )
    }

    // ── 审核前勘察 ──

    /**
     * 把审核者传送到**申请里的坐标**（2026-11-27 用户要求：先去看一眼再决定同意与否）。
     *
     * ⚠ 与使用侧同一安全边界：只收 applicationId，落点永远从申请数据里读，客户端不能指定坐标。
     * ⚠ 只有**坐标类**申请可勘察；指令类没有可传送的落点（返回专门的提示）。
     */
    fun teleportToApplication(player: ServerPlayerEntity, applicationId: String) {
        if (!MarketPermissions.has(player, MarketPermissions.TELEPORT)) {
            red(player, Text.translatable("cobblemarket.teleport.no_permission"))
            return
        }
        val state = TeleportState.get(player.server)
        val application = state.findApplication(applicationId)
        if (application == null) {
            red(player, Text.translatable("cobblemarket.teleport.invalid_destination"))
            return
        }
        if (application.mode != TeleportModes.COORDS) {
            red(player, Text.translatable("cobblemarket.teleport.review_tp_not_coords"))
            return
        }
        val world = resolveWorld(player, application.dimension)
        if (world == null) {
            red(player, Text.translatable("cobblemarket.teleport.dimension_missing"))
            return
        }
        if (!validPosition(world, application.x, application.y, application.z)) {
            red(player, Text.translatable("cobblemarket.teleport.invalid_destination"))
            return
        }
        try {
            if (player.hasVehicle()) player.stopRiding()
            if (player.isInTeleportationState()) player.onTeleportationDone()
            player.teleport(
                world,
                application.x, application.y, application.z,
                application.yaw, application.pitch
            )
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn(
                "Teleport to application failed for {} (app {}): {}",
                player.gameProfile.name, applicationId, e.message
            )
            red(player, Text.translatable("cobblemarket.teleport.teleport_failed"))
            return
        }
        player.sendMessage(
            Text.translatable("cobblemarket.teleport.review_tp_ok", Text.literal(application.name))
                .formatted(Formatting.GREEN),
            false
        )
    }

    /**
     * 审核结果通知申请者：**在线直接发聊天，离线入队、上线时补发**（走全模组通用的
     * `OfflineMessageState.notify`，文本保留 translatable 结构，按客户端语言渲染）。
     *
     * ⚠ 2026-11-27 用户要求改为离线也补提示（此前只在线通知）。
     */
    private fun notifyApplicant(server: MinecraftServer, application: TeleportApplication, approved: Boolean) {
        val uuid = runCatching { UUID.fromString(application.applicantUuid) }.getOrNull() ?: return
        OfflineMessageState.notify(
            server,
            uuid,
            Text.translatable(
                if (approved) "cobblemarket.teleport.apply_approved" else "cobblemarket.teleport.apply_rejected",
                Text.literal(application.name)
            ).formatted(if (approved) Formatting.GREEN else Formatting.RED)
        )
    }

    // ── 工具 ──

    /** 条目显示名：默认条目走词条，自定义条目用字面名 */
    fun displayName(entry: TeleportEntry): Text =
        if (entry.name.isNotBlank()) Text.literal(entry.name)
        else Text.translatable("cobblemarket.teleport.entry.${entry.id}")

    private fun resolveWorld(player: ServerPlayerEntity, dimension: String): ServerWorld? {
        if (dimension.isEmpty() || dimension.length > MAX_TELEPORT_DIMENSION_LENGTH) return null
        val id = Identifier.tryParse(dimension) ?: return null
        return player.server.getWorld(RegistryKey.of(RegistryKeys.WORLD, id))
    }

    private fun validPosition(world: ServerWorld, x: Double, y: Double, z: Double): Boolean =
        x.isFinite() && y.isFinite() && z.isFinite() &&
            abs(x) <= 30_000_000.0 && abs(z) <= 30_000_000.0 &&
            y >= world.bottomY && y < world.topY

    private fun normalizeYaw(yaw: Float): Float {
        if (!yaw.isFinite()) return 0f
        return ((yaw % 360f) + 540f) % 360f - 180f
    }

    private fun failure(key: String): SaveOutcome =
        SaveOutcome(false, Text.translatable(key).formatted(Formatting.RED))

    private fun red(player: ServerPlayerEntity, text: Text) {
        player.sendMessage(text.copy().formatted(Formatting.RED), false)
    }
}
