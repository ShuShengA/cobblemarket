package com.shusheng.cobblemarket.ui

import com.shusheng.cobblemarket.util.ConfigImage

/**
 * **位置传送按钮的自定义图标**（`config/cobblemarket/teleport_icons/<文件名>`，2026-11-27）。
 *
 * 与 RP 券图（`currency/TierIconImage`）同一套链路：服务端读盘 → S2C 下发字节 →
 * 客户端动态纹理缓存（`client/TeleportIconTextures`）。
 *
 * - 每个条目的图标文件名为空 = 走客户端内置的默认维度图标（再兜底原版方块）。
 * - 读取、安全校验（防路径穿越 / PNG 魔数 / 1MB / 2048×2048）与缓存都在 [ConfigImage]。
 */
object TeleportIconImage {

    /** 图标子目录名（在 `config/cobblemarket/` 下，与 `icons/`、`idcard/` 平级） */
    const val ICON_DIR = "teleport_icons"

    /** 目录说明（随版本覆盖，别改成"只写一次"—— 限制变了要让老服主也看到） */
    private val README_TEXT = """
        CobbleMarket - Teleport icons
        =============================

        Put teleport button icons HERE (plain file name, no path), then fill the file name
        into the teleport edit dialog in game:
        X quick showcase -> Teleport -> Edit -> Icon.

        - PNG only. Max 1MB and max 2048x2048 pixels per image.
        - Recommended: 256x256 or larger, square, transparent background. The icon is
          scaled to fit a 112x112 area inside the 128x128 button.
        - Buttons without an icon use the mod's built-in dimension icon (or a vanilla
          block fallback while the built-in art is not installed).
        - Files are read on demand (no restart needed); replacing an image takes effect
          the next time a player opens the teleport screen.
        - Overwriting the SAME file name only updates after the client reconnects (same
          as the RP coupon icons). Use a new file name for an immediate refresh.

        位置传送图标目录
        ================
        把传送按钮的图标放在这里（只写文件名，不带路径），然后在游戏里填：
        X 快速展示界面 -> 位置传送 -> 编辑 -> 图标。

        - 只认 PNG，单张不超过 1MB、像素不超过 2048×2048。
        - 建议 256×256 或更大、正方形、透明底；图标会等比缩放画进按钮内 112×112 的区域。
        - 没配的按钮走模组内置的维度图标（内置图未安装时先用原版方块兜底）。
        - 读图是按需的（改图不用重启），换图对下一次打开传送界面生效。
        - **同名覆盖**要等客户端重连后才更新（与 RP 券图同机制）；想立刻刷新请换文件名。
        - **玩家申请上传的图标**（apply_*.png）会自动出现在这里：审核中/已通过都在用，
          请不要删除 —— 删掉后对应申请或传送点的图标就没了。

        Player uploads
        --------------
        Icons uploaded with teleport-point applications are stored here automatically as
        apply_<id>.png. Do not delete them: pending requests and approved points use them.
    """.trimIndent()

    /** 确保图标目录存在（顺手放一份说明）。服务端启动时调一次 */
    fun ensureDir() {
        ConfigImage.writeReadmeIfAbsent(ICON_DIR, README_TEXT)
    }

    /** 读指定文件名的图标；null = 没配 / 读不了 / 不合法（客户端回退默认图标） */
    fun load(fileName: String): ByteArray? = ConfigImage.load(ICON_DIR, fileName)
}
