package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.currency.GachaBan
import com.shusheng.cobblemarket.currency.GachaTier
import com.shusheng.cobblemarket.currency.readGachaBan
import com.shusheng.cobblemarket.currency.readGachaTier
import com.shusheng.cobblemarket.currency.writeGachaBan
import com.shusheng.cobblemarket.currency.writeGachaTier
import com.shusheng.cobblemarket.network.GachaLabelsPayload
import com.shusheng.cobblemarket.network.GachaTiersPayload
import com.shusheng.cobblemarket.network.RequestGachaLabelsPayload
import com.shusheng.cobblemarket.network.RequestGachaTiersPayload
import com.shusheng.cobblemarket.network.SaveGachaTiersPayload
import com.shusheng.cobblemarket.platform.sendToServer
import net.minecraft.nbt.StringNbtReader

/**
 * **抽奖店奖池的客户端缓存**（2026-11-28，P1b）。
 *
 * 档位结构与服务端同一个模型（`currency/GachaShopModels.kt`）：网络用 SNBT 字符串传，
 * 这里解析成 [GachaTier] / [GachaBan] 给界面用。
 *
 * ⚠ 断开连接 / 换服时 [clear]（等复用时才重建，别跨店串数据）。
 */
object GachaTierCache {

    var shopId: String = ""
        private set
    var tiers: List<GachaTier> = emptyList()
        private set
    var bans: List<GachaBan> = emptyList()
        private set

    /** 物品禁止名单（itemId 列表；2026-11-28 与精灵禁止名单对称） */
    var itemBans: List<String> = emptyList()
        private set

    /** 每次 accept / clear 自增；界面据此判断"新数据到了"（不必自己维护时间戳） */
    var version: Int = 0
        private set

    /** 全服物种标签候选（服务端收集，按出现物种数降序） */
    var labels: List<String> = emptyList()
        private set
    var labelsVersion: Int = 0
        private set

    /** 打开抽奖店 / 进入档位管理界面时请求一次 */
    fun request(shopId: String) {
        sendToServer(RequestGachaTiersPayload(shopId))
    }

    /** 请求全服标签候选（标签按钮展开前调一次即可，服务端有节流） */
    fun requestLabels() {
        sendToServer(RequestGachaLabelsPayload())
    }

    fun acceptLabels(payload: GachaLabelsPayload) {
        labels = payload.labels
        labelsVersion++
    }

    fun accept(payload: GachaTiersPayload) {
        shopId = payload.shopId
        tiers = payload.tiers.mapNotNull { raw ->
            runCatching { StringNbtReader.parse(raw) }.getOrNull()
                ?.let { nbt -> runCatching { readGachaTier(nbt) }.getOrNull() }
        }
        bans = payload.bans.mapNotNull { raw ->
            runCatching { StringNbtReader.parse(raw) }.getOrNull()
                ?.let { nbt -> runCatching { readGachaBan(nbt) }.getOrNull() }
        }
        itemBans = payload.itemBans
        version++
    }

    /**
     * 保存整份奖池（服务端校验后回 [GachaTiersPayload] 刷新缓存）。
     *
     * [itemBans] 默认 = 缓存里的当前值 —— 只改档位 / 精灵禁止名单的调用方不用管它；
     * 物品禁止名单界面显式传草稿。
     */
    fun save(
        shopId: String,
        tiers: List<GachaTier>,
        bans: List<GachaBan>,
        itemBans: List<String> = this.itemBans,
    ) {
        sendToServer(
            SaveGachaTiersPayload(
                shopId,
                tiers.map { writeGachaTier(it).toString() },
                bans.map { writeGachaBan(it).toString() },
                itemBans
            )
        )
    }

    fun clear() {
        shopId = ""
        tiers = emptyList()
        bans = emptyList()
        itemBans = emptyList()
        version++
    }
}
