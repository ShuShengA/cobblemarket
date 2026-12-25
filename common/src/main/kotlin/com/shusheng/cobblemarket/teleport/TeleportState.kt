package com.shusheng.cobblemarket.teleport

import com.shusheng.cobblemarket.CobbleMarket
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList
import net.minecraft.nbt.NbtString
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.world.PersistentState

/**
 * 位置传送的服务端状态（世界存档内，照 [com.shusheng.cobblemarket.permission.PermissionState]）。
 *
 * - **数据只增不改**：NBT 读不到的新字段一律落默认；逐条 try/catch 跳过损坏条目，绝不整体抛。
 * - 默认「维度传送」tab 与主世界/下界/末地三条在状态为空（或条目被损坏吃掉）时补齐。
 * - [revision] 每次改动自增（内存内即可）：客户端拿它丢弃乱序回包。
 * - 落盘：改动处由 [TeleportService] 调 `PersistHelper.requestSave`（立即保存，缩小崩溃窗口；
 *   `StateBackup` 会自动把 `world/data/cobblemarket_teleport.dat` 纳入 `.bak` 备份）。
 */
class TeleportState private constructor() : PersistentState() {

    private val tabs = mutableListOf<TeleportTab>()

    /**
     * 待审核的传送点申请（自增列表，按提交顺序）。
     * ⚠ 不进 [revision]（主快照不含申请），申请列表单独下发、只发给权限者。
     */
    private val applications = mutableListOf<TeleportApplication>()

    /** 单调递增的改动版本：网络快照用，客户端据此忽略旧包 */
    var revision: Int = 0
        private set

    /**
     * 默认 tab/三条是否已经初始化过（NBT 持久化）。
     * ⚠ 只初始化一次 ⇒ 服主删掉内置维度后**重启不会重新生成**；tab 容器始终保留。
     */
    private var seeded: Boolean = false

    /** 全部 tab（副本，外部改不动内部状态） */
    fun allTabs(): List<TeleportTab> = tabs.toList()

    /** 按 id 找条目（现在只可能命中默认三条；未来自定义条目同样适用） */
    fun findEntry(entryId: String): TeleportEntry? {
        tabs.forEach { tab ->
            tab.entries.firstOrNull { it.id == entryId }?.let { return it }
        }
        return null
    }

    /**
     * 修改一个条目。
     *
     * ⚠ 只允许改目的地/图标等字段（[transform] 由 [TeleportService] 构造）；
     * `id/tabId/name` 由客户端提交的数据永远改不到（服务端不允许新建条目/改 tab）。
     * 返回 false = 条目不存在。
     */
    fun updateEntry(entryId: String, transform: (TeleportEntry) -> TeleportEntry): Boolean {
        for ((tabIndex, tab) in tabs.withIndex()) {
            val entryIndex = tab.entries.indexOfFirst { it.id == entryId }
            if (entryIndex < 0) continue
            val updated = transform(tab.entries[entryIndex])
            val newEntries = tab.entries.toMutableList().also { it[entryIndex] = updated }
            tabs[tabIndex] = tab.copy(entries = newEntries)
            revision++
            markDirty()
            return true
        }
        return false
    }

    /**
     * 在指定 tab 末尾追加一个条目（服务端已校验权限/字段；[entry] 的 tabId 由调用方设好）。
     * 返回 false = tab 不存在 / 已满（每 tab ≤ [MAX_TELEPORT_ENTRIES_PER_TAB]）/ id 重复。
     */
    fun addEntry(tabId: String, entry: TeleportEntry): Boolean {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0 || tabs[index].entries.size >= MAX_TELEPORT_ENTRIES_PER_TAB) return false
        if (tabs[index].entries.any { it.id == entry.id }) return false
        tabs[index] = tabs[index].copy(entries = tabs[index].entries + entry)
        revision++
        markDirty()
        return true
    }

    /** 删除指定条目（按 id 跨 tab 查找）；返回 false = 不存在 */
    fun removeEntry(entryId: String): Boolean {
        for ((tabIndex, tab) in tabs.withIndex()) {
            val entryIndex = tab.entries.indexOfFirst { it.id == entryId }
            if (entryIndex < 0) continue
            val newEntries = tab.entries.toMutableList().also { it.removeAt(entryIndex) }
            tabs[tabIndex] = tab.copy(entries = newEntries)
            revision++
            markDirty()
            return true
        }
        return false
    }

    /**
     * 追加一个自定义 tab（id/名称由 [TeleportService] 校验后传进来）。
     * 返回 false = 数量已到上限 [MAX_TELEPORT_TABS] / id 重复。
     */
    fun addTab(id: String, name: String): Boolean {
        if (tabs.size >= MAX_TELEPORT_TABS) return false
        if (tabs.any { it.id == id }) return false
        tabs += TeleportTab(id = id, name = name)
        revision++
        markDirty()
        return true
    }

    /**
     * 修改一个 tab 的名称（空串 = 内置「维度传送」恢复默认词条名）。
     * 返回 false = tab 不存在。
     */
    fun renameTab(tabId: String, name: String): Boolean {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return false
        tabs[index] = tabs[index].copy(name = name)
        revision++
        markDirty()
        return true
    }

    /**
     * 改一个 tab 的**禁用维度**（2026-11-29 用户要求；空列表 = 不限制）。
     * 列表由 [TeleportService.editTab] 校验（合法 id / 去重 / 上限）后传进来。
     * 返回 false = tab 不存在。
     */
    fun setTabDisabledDimensions(tabId: String, dimensions: List<String>): Boolean {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return false
        tabs[index] = tabs[index].copy(
            disabledDimensions = dimensions.take(MAX_TELEPORT_DISABLED_DIMENSIONS)
        )
        revision++
        markDirty()
        return true
    }

    /**
     * 改一个 tab 的**分类冷却**（秒；0 = 不启用；2026-12-25 用户要求）。
     * 已由 [TeleportService.editTab] clamp 到 0~[MAX_TELEPORT_COOLDOWN_SECONDS] 后传进来。
     * 返回 false = tab 不存在。
     */
    fun setTabCooldown(tabId: String, seconds: Int): Boolean {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return false
        tabs[index] = tabs[index].copy(cooldownSeconds = seconds)
        revision++
        markDirty()
        return true
    }

    /**
     * 删除一个 tab（**连同其中的全部条目**，2026-11-27 用户要求）。
     * 内置「维度传送」由 [TeleportService] 拦下（[ensureDefaults] 启动时会把它补回来），
     * 这里不做特判。返回 false = tab 不存在。
     */
    fun removeTab(tabId: String): Boolean {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return false
        tabs.removeAt(index)
        revision++
        markDirty()
        return true
    }

    // ── 申请 ──

    /** 全部待审核申请（副本）：只有限权者能拿到（网络层负责判权限） */
    fun allApplications(): List<TeleportApplication> = applications.toList()

    /** 该玩家是否已有一条待审核申请（一个玩家同时只能申请一个） */
    fun hasPendingApplication(applicantUuid: String): Boolean =
        applications.any { it.applicantUuid == applicantUuid }

    fun findApplication(applicationId: String): TeleportApplication? =
        applications.firstOrNull { it.id == applicationId }

    /** 追加申请；返回 false = 列表已满 / id 重复 */
    fun addApplication(application: TeleportApplication): Boolean {
        if (applications.size >= MAX_TELEPORT_APPLICATIONS) return false
        if (applications.any { it.id == application.id }) return false
        applications += application
        markDirty()
        return true
    }

    /** 移除一条申请（同意 / 拒绝都走这里）；返回 false = 不存在 */
    fun removeApplication(applicationId: String): Boolean {
        val removed = applications.removeAll { it.id == applicationId }
        if (removed) markDirty()
        return removed
    }

    /**
     * 默认 tab 与三条维度只在**第一次**初始化时生成（[seeded] 落盘）。
     *
     * ⚠ 这样服主删掉内置维度后重启不会重新长出来；tab 容器本身始终保留
     *   （用户可能把条目删光，界面上给「暂无传送点」，添加按钮仍可用）。
     */
    fun ensureDefaults() {
        val defaultTab = tabs.firstOrNull { it.id == DIMENSIONS_TAB_ID }
        if (!seeded) {
            if (defaultTab == null) {
                tabs += defaultDimensionsTab()
            } else {
                val existing = defaultTab.entries.map { it.id }.toSet()
                val missing = defaultEntries().filter { it.id !in existing }
                if (missing.isNotEmpty()) {
                    val index = tabs.indexOfFirst { it.id == DIMENSIONS_TAB_ID }
                    if (index >= 0) tabs[index] = defaultTab.copy(entries = defaultTab.entries + missing)
                }
            }
            seeded = true
            return
        }
        // 已初始化过：只保证 tab 容器存在（条目可以删光；tab 本身不可删）
        if (defaultTab == null) tabs += TeleportTab(DIMENSIONS_TAB_ID, entries = emptyList())
    }

    override fun writeNbt(nbt: NbtCompound, registryLookup: RegistryWrapper.WrapperLookup): NbtCompound {
        nbt.putBoolean("seeded", seeded)
        val tabList = NbtList()
        tabs.forEach { tab ->
            val tabNbt = NbtCompound()
            tabNbt.putString("id", tab.id)
            tabNbt.putString("name", tab.name)
            // 禁用维度（2026-11-29 新键；空列表不写省空间，旧档缺键 = 不限制）
            if (tab.disabledDimensions.isNotEmpty()) {
                val dimsList = NbtList()
                tab.disabledDimensions.forEach { dimsList.add(NbtString.of(it)) }
                tabNbt.put("disabledDimensions", dimsList)
            }
            // 分类冷却（2026-12-25 新键；0 不写省空间，旧档缺键 = 0）
            if (tab.cooldownSeconds > 0) tabNbt.putInt("cooldownSeconds", tab.cooldownSeconds)
            val entryList = NbtList()
            tab.entries.forEach { entry ->
                val e = NbtCompound()
                e.putString("id", entry.id)
                e.putString("tabId", entry.tabId)
                e.putString("name", entry.name)
                e.putString("iconFile", entry.iconFile)
                e.putInt("mode", entry.mode)
                e.putString("dimension", entry.dimension)
                e.putDouble("x", entry.x)
                e.putDouble("y", entry.y)
                e.putDouble("z", entry.z)
                e.putFloat("yaw", entry.yaw)
                e.putFloat("pitch", entry.pitch)
                e.putString("command", entry.command)
                e.putInt("cooldownSeconds", entry.cooldownSeconds)
                // 申请者 uuid（2026-11-30 新键；空不写省空间，旧档缺键 = 服主创建的条目）
                if (entry.ownerUuid.isNotEmpty()) e.putString("ownerUuid", entry.ownerUuid)
                // 访问次数（2026-12-25 新键；0 不写省空间，旧档缺键 = 0）
                if (entry.visitCount > 0) e.putInt("visitCount", entry.visitCount)
                entryList.add(e)
            }
            tabNbt.put("entries", entryList)
            tabList.add(tabNbt)
        }
        nbt.put("tabs", tabList)

        val appList = NbtList()
        applications.forEach { app ->
            val a = NbtCompound()
            a.putString("id", app.id)
            a.putString("applicantUuid", app.applicantUuid)
            a.putString("applicantName", app.applicantName)
            a.putString("tabId", app.tabId)
            a.putString("name", app.name)
            a.putString("iconFile", app.iconFile)
            a.putInt("mode", app.mode)
            a.putString("dimension", app.dimension)
            a.putDouble("x", app.x)
            a.putDouble("y", app.y)
            a.putDouble("z", app.z)
            a.putFloat("yaw", app.yaw)
            a.putFloat("pitch", app.pitch)
            a.putString("command", app.command)
            a.putLong("createdAt", app.createdAt)
            // 申请类型 / 目标条目（2026-11-30 新键；new / 空不写，旧档缺键 = 新申请）
            if (app.kind != TELEPORT_APP_KIND_NEW) a.putString("kind", app.kind)
            if (app.targetEntryId.isNotEmpty()) a.putString("targetEntryId", app.targetEntryId)
            appList.add(a)
        }
        nbt.put("applications", appList)
        return nbt
    }

    /**
     * 读档（容错铁律）：
     * - 逐 tab / 逐 entry `try/catch`，坏条目 warn 后跳过；
     * - 缺字段落默认；`mode` 只认 0/1/2，其它落 UNSET；NaN/Infinity 坐标归 0；
     * - 冷却 clamp 到 0~[MAX_TELEPORT_COOLDOWN_SECONDS]；
     * - 字符串截到协议上限；重复 id 只留第一条；
     * - tab ≤ [MAX_TELEPORT_TABS]、每 tab 条目 ≤ [MAX_TELEPORT_ENTRIES_PER_TAB]。
     */
    private fun readFrom(nbt: NbtCompound) {
        // 无字段（这个功能刚加时的旧世界）= false ⇒ 第一次打开补默认三条（只补这一次）
        seeded = nbt.getBoolean("seeded")
        val tabList = nbt.getList("tabs", NbtList.COMPOUND_TYPE.toInt())
        for (tabIndex in 0 until minOf(tabList.size, MAX_TELEPORT_TABS)) {
            try {
                val tabNbt = tabList.getCompound(tabIndex)
                val tabId = tabNbt.getString("id").take(MAX_TELEPORT_ID_LENGTH)
                if (tabId.isBlank()) continue
                if (tabs.any { it.id == tabId }) continue
                val entries = mutableListOf<TeleportEntry>()
                val entryList = tabNbt.getList("entries", NbtList.COMPOUND_TYPE.toInt())
                for (entryIndex in 0 until minOf(entryList.size, MAX_TELEPORT_ENTRIES_PER_TAB)) {
                    try {
                        val e = entryList.getCompound(entryIndex)
                        val entryId = e.getString("id").take(MAX_TELEPORT_ID_LENGTH)
                        if (entryId.isBlank() || entries.any { it.id == entryId }) continue
                        entries += TeleportEntry(
                            id = entryId,
                            tabId = tabId,
                            name = e.getString("name").take(MAX_TELEPORT_NAME_LENGTH),
                            iconFile = e.getString("iconFile").take(MAX_TELEPORT_ICON_FILE_LENGTH),
                            mode = e.getInt("mode").takeIf { it in 0..2 } ?: TeleportModes.UNSET,
                            dimension = e.getString("dimension").take(MAX_TELEPORT_DIMENSION_LENGTH),
                            x = e.getDouble("x").takeIf { it.isFinite() } ?: 0.0,
                            y = e.getDouble("y").takeIf { it.isFinite() } ?: 0.0,
                            z = e.getDouble("z").takeIf { it.isFinite() } ?: 0.0,
                            yaw = e.getFloat("yaw").takeIf { it.isFinite() } ?: 0f,
                            pitch = e.getFloat("pitch").takeIf { it.isFinite() } ?: 0f,
                            command = e.getString("command").take(MAX_TELEPORT_COMMAND_LENGTH),
                            cooldownSeconds = e.getInt("cooldownSeconds")
                                .coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS),
                            // 申请者 uuid（新键；旧档缺键 = 空 = 服主创建的条目）
                            ownerUuid = e.getString("ownerUuid").take(64),
                            // 访问次数（2026-12-25 新键；读档容错：负数当 0，旧档缺键 = 0）
                            visitCount = e.getInt("visitCount").coerceAtLeast(0)
                        )
                    } catch (ex: Exception) {
                        CobbleMarket.LOGGER.warn("Skipping corrupted teleport entry: {}", ex.message)
                    }
                }
                // 禁用维度（2026-11-29 新键；读档容错：非法 id 跳过、去重、上限）
                val disabled = mutableListOf<String>()
                val dimsList = tabNbt.getList("disabledDimensions", NbtList.STRING_TYPE.toInt())
                for (d in 0 until minOf(dimsList.size, MAX_TELEPORT_DISABLED_DIMENSIONS)) {
                    try {
                        val dim = dimsList.getString(d).take(MAX_TELEPORT_DIMENSION_LENGTH)
                        if (dim.isEmpty() || dim in disabled) continue
                        if (net.minecraft.util.Identifier.tryParse(dim) == null) continue
                        disabled += dim
                        // ⚠ 在循环里 try/catch：单个坏条目只跳过自己（读档容错铁律）
                    } catch (ex: Exception) {
                        CobbleMarket.LOGGER.warn("Skipping corrupted teleport tab dimension: {}", ex.message)
                    }
                }
                tabs += TeleportTab(
                    id = tabId,
                    name = tabNbt.getString("name").take(MAX_TELEPORT_NAME_LENGTH),
                    entries = entries,
                    disabledDimensions = disabled,
                    // 分类冷却（2026-12-25 新键；读档容错：clamp 到 0~上限，旧档缺键 = 0）
                    cooldownSeconds = tabNbt.getInt("cooldownSeconds")
                        .coerceIn(0, MAX_TELEPORT_COOLDOWN_SECONDS)
                )
            } catch (ex: Exception) {
                CobbleMarket.LOGGER.warn("Skipping corrupted teleport tab: {}", ex.message)
            }
        }

        // 待审核申请（新键；旧世界没有 = 空表）
        val appList = nbt.getList("applications", NbtList.COMPOUND_TYPE.toInt())
        for (appIndex in 0 until minOf(appList.size, MAX_TELEPORT_APPLICATIONS)) {
            try {
                val a = appList.getCompound(appIndex)
                val appId = a.getString("id").take(MAX_TELEPORT_ID_LENGTH)
                val applicantUuid = a.getString("applicantUuid")
                if (appId.isBlank() || applicantUuid.isBlank()) continue
                if (applications.any { it.id == appId }) continue
                applications += TeleportApplication(
                    id = appId,
                    applicantUuid = applicantUuid,
                    applicantName = a.getString("applicantName")
                        .take(MAX_TELEPORT_APPLICANT_NAME_LENGTH),
                    tabId = a.getString("tabId").take(MAX_TELEPORT_ID_LENGTH),
                    name = a.getString("name").take(MAX_TELEPORT_NAME_LENGTH),
                    iconFile = a.getString("iconFile").take(MAX_TELEPORT_ICON_FILE_LENGTH),
                    mode = a.getInt("mode").takeIf { it in 1..2 } ?: TeleportModes.UNSET,
                    dimension = a.getString("dimension").take(MAX_TELEPORT_DIMENSION_LENGTH),
                    x = a.getDouble("x").takeIf { it.isFinite() } ?: 0.0,
                    y = a.getDouble("y").takeIf { it.isFinite() } ?: 0.0,
                    z = a.getDouble("z").takeIf { it.isFinite() } ?: 0.0,
                    yaw = a.getFloat("yaw").takeIf { it.isFinite() } ?: 0f,
                    pitch = a.getFloat("pitch").takeIf { it.isFinite() } ?: 0f,
                    command = a.getString("command").take(MAX_TELEPORT_COMMAND_LENGTH),
                    createdAt = a.getLong("createdAt"),
                    // 申请类型（新键；旧档缺键 = 新申请；只认 new / edit）
                    kind = a.getString("kind").takeIf { it == TELEPORT_APP_KIND_EDIT }
                        ?: TELEPORT_APP_KIND_NEW,
                    targetEntryId = a.getString("targetEntryId").take(MAX_TELEPORT_ID_LENGTH)
                )
            } catch (ex: Exception) {
                CobbleMarket.LOGGER.warn("Skipping corrupted teleport application: {}", ex.message)
            }
        }
    }

    companion object {
        private fun defaultEntries(): List<TeleportEntry> = listOf(
            defaultEntry("overworld", "minecraft:overworld"),
            defaultEntry("nether", "minecraft:the_nether"),
            defaultEntry("end", "minecraft:the_end")
        )

        private fun defaultEntry(id: String, dimension: String) =
            TeleportEntry(id = id, tabId = DIMENSIONS_TAB_ID, dimension = dimension)

        private fun defaultDimensionsTab() = TeleportTab(
            id = DIMENSIONS_TAB_ID,
            entries = defaultEntries()
        )

        private val TYPE = PersistentState.Type(
            { TeleportState() },
            { nbt, _ ->
                TeleportState().apply { readFrom(nbt) }
            },
            null
        )

        fun get(server: MinecraftServer): TeleportState =
            server.overworld.persistentStateManager
                .getOrCreate(TYPE, "${CobbleMarket.MOD_ID}_teleport")
                .also { it.ensureDefaults() }
    }
}
