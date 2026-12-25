package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.RequestTeleportApplicationsPayload
import com.shusheng.cobblemarket.network.RequestTeleportDataPayload
import com.shusheng.cobblemarket.network.TeleportApplicationsPayload
import com.shusheng.cobblemarket.network.TeleportDataPayload
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.teleport.TeleportApplication
import com.shusheng.cobblemarket.teleport.TeleportEntry
import com.shusheng.cobblemarket.teleport.TeleportTab
import com.shusheng.cobblemarket.teleport.effectiveTeleportCooldown

/**
 * 位置传送的客户端快照缓存（打开界面时拉一次，服务端编辑成功后会广播刷新）。
 *
 * - [revision] 单调：旧请求的回包（revision 更小）直接丢弃，不会把界面打回旧数据。
 * - [lastUseAt] 是**分类共用**的客户端冷却起点（2026-12-25）：按分类 id 记，分类里任意一点
 *   使用都刷新它；该点要不要冷却 / 要等多久取**生效冷却**（[effectiveTeleportCooldown]：
 *   条目局部 > 0 优先，否则跟随所属分类的 [TeleportTab.cooldownSeconds]）。
 *   坐标与指令模式在点击时都调 [startCooldown]。
 *   ⚠ 指令模式走 `sendChatCommand`，服务端不知道这次“传送”；该冷却只是客户端 UX，
 *     坐标模式另有服务端兜底（改包也绕不过服务端的冷却判定）。
 */
object TeleportDataCache {

    var tabs: List<TeleportTab> = emptyList()
        private set

    var revision: Int = -1
        private set

    var loaded: Boolean = false
        private set

    /** 待审核申请（只对权限者下发；申请列表弹窗每帧读这里） */
    var applications: List<TeleportApplication> = emptyList()
        private set

    /** 申请列表是否至少收到过一次（区分「加载中」与「暂无申请」） */
    var applicationsLoaded: Boolean = false
        private set

    /**
     * 分类 id → 上次点击时间（**分类共用冷却**计时；2026-12-25 用户拍板：一个 tab 只有一个共用计时，
     * 分类里任意一点使用都刷新它；每个点要等多久按各自的生效冷却算）。
     * 只在内存，重连清空。
     */
    private val lastUseAt = mutableMapOf<String, Long>()

    /**
     * 服务器上**所有维度/世界**的 id（2026-11-29）：tab 编辑弹窗的「维度限制」
     * 多选列表用。服务端随快照下发（`server.worlds` 的 registry key，含模组维度）。
     */
    var worldIds: List<String> = emptyList()
        private set

    fun accept(payload: TeleportDataPayload) {
        if (payload.revision < revision) return
        revision = payload.revision
        tabs = payload.tabs
        worldIds = payload.worldIds
        loaded = true
    }

    fun requestRefresh() {
        sendToServer(RequestTeleportDataPayload())
    }

    fun acceptApplications(payload: TeleportApplicationsPayload) {
        applications = payload.applications
        applicationsLoaded = true
    }

    fun requestApplications() {
        sendToServer(RequestTeleportApplicationsPayload())
    }

    fun findEntry(id: String): TeleportEntry? {
        tabs.forEach { tab -> tab.entries.firstOrNull { it.id == id }?.let { return it } }
        return null
    }

    fun entriesFor(tabId: String): List<TeleportEntry> =
        tabs.firstOrNull { it.id == tabId }?.entries ?: emptyList()

    /** 两种传送方式共用：点击某点后刷新**所属分类的共用计时**（同分类其它点也重新计） */
    fun startCooldown(tabId: String) {
        lastUseAt[tabId] = System.currentTimeMillis()
    }

    /**
     * 该条目剩余冷却秒数（向上取整；0 = 不在冷却 / 没配冷却）。
     * 计时看**分类共用**的上次使用时间，时长按该点**生效冷却**算（局部 > 0 优先，否则分类冷却）。
     */
    fun remainingSeconds(entry: TeleportEntry): Int {
        val tab = tabs.firstOrNull { it.id == entry.tabId }
        val cooldown = effectiveTeleportCooldown(entry, tab)
        if (cooldown <= 0) return 0
        val last = lastUseAt[entry.tabId] ?: return 0
        val left = last + cooldown * 1000L - System.currentTimeMillis()
        return if (left <= 0) 0 else ((left + 999) / 1000).toInt().coerceAtLeast(1)
    }

    /** 断开连接 / 换服：清空快照与冷却（下次打开界面重新拉） */
    fun reset() {
        tabs = emptyList()
        revision = -1
        loaded = false
        applications = emptyList()
        applicationsLoaded = false
        lastUseAt.clear()
    }
}
