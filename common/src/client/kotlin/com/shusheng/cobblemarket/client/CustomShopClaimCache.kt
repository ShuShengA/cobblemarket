package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.CustomShopClaimStatusPayload

/**
 * **定期领取店的玩家周期状态缓存**（S2C 先落地，界面在不在都不丢）。
 *
 * 服务端在「打开领取店」与「每次领取后」下发；界面每帧读它来画「可领 N」与刷新倒计时。
 * ⚠ 按店 id 存：玩家可能先后看两家领取店，旧包不能串到新店上。
 */
object CustomShopClaimCache {

    private var shopId: String = ""
    private var nextResetAt: Long = 0L
    private var remaining: Map<String, Int> = emptyMap()
    /** 一次性店（claimHours = 0，新手礼包）：领过的进度永不过期 */
    private var claimOnce: Boolean = false

    fun accept(payload: CustomShopClaimStatusPayload) {
        shopId = payload.shopId
        nextResetAt = payload.nextResetAt
        remaining = payload.remaining
        claimOnce = payload.claimOnce
    }

    /** 清掉旧店的状态（换店 / 重新打开时用） */
    fun clear() {
        shopId = ""
        nextResetAt = 0L
        remaining = emptyMap()
        claimOnce = false
    }

    /**
     * 这家店某一格还能领几个；没有状态（未收到 / 非领取店）返回 -1 = 未知。
     *
     * ⚠ 状态里查不到这个 entryId 时**按满额 [quota] 算**，不是 0：
     *   状态是打开商店那一刻拍的，之后服主新加的格子不在里面 —— 按 0 显示会变成
     *   「刚加的商品可领 0」（2026-10-23 用户报）。
     */
    fun remainingOf(shop: String, entryId: String, quota: Int): Int =
        if (shop == shopId) remaining[entryId] ?: quota else -1

    fun nextResetAtOf(shop: String): Long = if (shop == shopId) nextResetAt else 0L

    /**
     * 这家店是不是**一次性店**（`claimHours = 0`）——
     * 已领过时 [nextResetAtOf] 返回首次领取时间（> 0），界面要按「已领取」处理、
     * **不能**当成"周期到了、补满配额"（服务端永不过期）。
     */
    fun claimOnceOf(shop: String): Boolean = shop == shopId && claimOnce

    /**
     * 这家店还有**任意**格子能领吗 ——「领取」按钮置灰的判据。
     *
     * 周期开始 ≠ 没东西可领：玩家领了部分（或背包放不下剩了一部分）时，剩余本期还能继续领，
     * 按钮必须保持可用（2026-11-02 用户报「领了部分就置灰」）。
     *
     * [remaining] 是**整店全部格子**（服务端 `buildClaimStatus` 遍历 `shop.all(kind)`，
     * 不是当前页 / 当前 tab）⇒ 直接看有没有 > 0 的值即可。
     * ⚠ 没收到状态（店 id 不匹配）返回 true —— 宁可让按钮可点、由服务端兜底，也别误置灰。
     */
    fun hasClaimable(shop: String): Boolean =
        shop != shopId || remaining.values.any { it > 0 }
}
