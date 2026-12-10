package com.shusheng.cobblemarket.client

import net.minecraft.text.Text

/**
 * 「本服累计在线时长」的显示格式（2026-11-26）。
 *
 * 数据 = **原版统计** `minecraft:play_time`（tick，每个服务端 tick +1 = 20/秒）——
 * 进服时由 `ServerStatHandler` 从 `stats/<uuid>.json` 载入 ⇒ **历史数据都在**，不是某个版本才开始记。
 *
 * - [full]：悬停窗用 —— 小时 / 分（**不用「天」**：用户 2026-12-06 要求统一按小时显示，
 *   如 3 天 = 72 小时，避免被误读成「几天前加入游戏」）
 * - [compact]：总览行右侧「当前排序字段的值」用 —— 小时 / 分钟（一行放得下）
 *
 * ⚠ **「游戏时长」标签是绿色**（与「在线」同色，用户 2026-11-27 要求）；分隔冒号与数值不设色
 *   （吃行色）—— 颜色写在标签段自己身上、各段平级挂在空 Text 下（项目文案约定：带色文字不能当父节点）。
 * ⚠ 冒号走**独立词条**（中文全角「：」、英文「: 」）—— 别在代码里拼，否则中英无法分叉。
 */
object PlayTimeText {

    /** 标签颜色：绿色（与「在线」的 0x55FF55 同色） */
    private const val LABEL_COLOR = 0x55FF55

    /**
     * 组装「绿色标签 + 冒号 + 数值（不设色）」。
     * ⚠ `Text.empty()` 当父节点、三段平级 —— 标签自己带绿，冒号/数值吃调用方的行色。
     */
    private fun labelLine(value: Text): Text =
        Text.empty()
            .append(Text.translatable("cobblemarket.playtime.label").styled { it.withColor(LABEL_COLOR) })
            .append(Text.translatable("cobblemarket.playtime.separator"))
            .append(value)

    /** 悬停窗的完整格式：≥1 小时 → `X 小时 Y 分`（整点只显示小时，小时数带千分位）；不足 1 小时 → `X 分钟` */
    fun full(ticks: Int): Text {
        val totalMinutes = ticks.coerceAtLeast(0) / (20 * 60)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return labelLine(
            when {
                hours > 0 && minutes > 0 -> Text.translatable(
                    "cobblemarket.playtime.hours",
                    formatPriceLong(hours.toLong()),
                    minutes.toString()
                )
                hours > 0 -> Text.translatable(
                    "cobblemarket.playtime.hours_only",
                    formatPriceLong(hours.toLong())
                )
                else -> Text.translatable("cobblemarket.playtime.minutes", minutes.toString())
            }
        )
    }

    /** 时长未知（离线且没有快照 / 旧快照没这个字段）：标签 + 冒号 + 「—」 */
    fun unknown(): Text = labelLine(Text.translatable("cobblemarket.overview.value.none"))

    /** 总览行右侧的紧凑格式（排序字段 = 游戏时长时显示）：小时（带千分位）或分钟 */
    fun compact(ticks: Int): Text {
        val totalMinutes = ticks.coerceAtLeast(0) / (20 * 60)
        return if (totalMinutes >= 60) {
            Text.translatable(
                "cobblemarket.overview.value.play_hours",
                formatPriceLong((totalMinutes / 60).toLong())
            )
        } else {
            Text.translatable("cobblemarket.overview.value.play_minutes", totalMinutes.toString())
        }
    }
}
