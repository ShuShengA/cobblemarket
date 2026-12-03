package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.BroadcastPeekInvitePayload
import com.shusheng.cobblemarket.network.PossessPeekTargetPayload
import com.shusheng.cobblemarket.network.SetPeekNightVisionPayload
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.screen.BUTTON_TEX_H
import com.shusheng.cobblemarket.screen.BUTTON_TEXTURE
import com.shusheng.cobblemarket.screen.DIALOG_BACKGROUND_TEX_H
import com.shusheng.cobblemarket.screen.DIALOG_BACKGROUND_TEXTURE
import com.shusheng.cobblemarket.screen.drawNineSlice
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.util.InputUtil
import net.minecraft.text.Text
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import java.util.UUID

/**
 * 监视（Peek）的客户端状态 + 「按 X 退出监视」HUD 提示 + 提示上方的**功能按钮排**。
 *
 * - [active] 完全由服务端的 `PeekActivePayload` 驱动，**客户端不本地伪造**；
 *   断线 / 换世界时由 [CobbleMarketClient] 的 tick 清掉。
 * - 位置照 CobbleKit 的追踪 / 热力图 HUD（用户指定参考）：屏幕底部居中、快捷栏上方 `h - 62`；
 *   F1 隐藏 HUD、有界面、未进世界时不画。
 * - 键位可改、可解绑：解绑时**整条提示不显示**（显示「按 未知」只会误导）。
 *
 * ## 功能按钮排（1.4.0）
 *
 * 提示**正下方**居中排一行按钮（当前 1 个：夜视开关）。⚠ 放下方是因为**旁观模式没有快捷栏**，
 * 提示下方的空间是空的（2026-11-21 用户指定）。**按住左 / 右 Alt 解锁光标**后
 * 才能点击（[tickAlt]）；松开 Alt 光标自动锁定回准心。
 *
 * ⚠ 光标解锁期间，`Mouse.onMouseButton` / `onMouseScroll` 由 [MouseMixin] 全部吞掉
 *   （[shouldCaptureMouse]）—— 否则点击空白会触发「附身目标」、点按钮会变成攻击。
 * ⚠ 按钮矩形按**渲染时**的 GUI 逻辑坐标缓存，点击由 mixin 换算成同一坐标系后判定。
 */
object PeekHud {

    /** 是否正在监视（服务端下发；false = 不显示提示、退出键不做事） */
    var active: Boolean = false
        set(value) {
            val wasActive = field
            field = value
            if (value && !wasActive) {
                // 每次进入监视：夜视默认关（与服务端会话一致），光标状态复位
                nightVisionOn = false
                altUnlocked = false
            } else if (!value && wasActive) {
                // 退出监视：若正按住 Alt 解锁着光标，立即恢复锁定（按钮排已不可见）
                if (altUnlocked) {
                    altUnlocked = false
                    MinecraftClient.getInstance().mouse.lockCursor()
                }
                nightVisionOn = false
            }
            if (!value) targetUuid = null
        }

    /** 正在监视的目标玩家 UUID（服务端下发；「附身」按钮用。null = 未知 / 未监视） */
    var targetUuid: UUID? = null
        private set

    /** 服务端状态更新（S2C 回调）：active 与目标一起更新 */
    fun updateFromServer(value: Boolean, target: UUID?) {
        active = value
        targetUuid = if (value) target else null
    }

    /** 夜视开关（本次监视会话内；默认关，切按钮时同步给服务端） */
    var nightVisionOn: Boolean = false
        private set

    /** 是否正按住 Alt 解锁了光标（只在本监视 HUD 上使用） */
    var altUnlocked: Boolean = false
        private set

    /** 离屏幕底部的距离：与 CobbleKit 的「按 H 取消追踪」提示一致（`h - 62`） */
    private const val BOTTOM_OFFSET = 62

    // ── 按钮排几何 ──
    private const val BTN_SIZE = 20
    private const val BTN_GAP = 4              // 按钮之间的间距
    private const val BTN_ROW_GAP = 6          // 背景条与上方提示文字的间距
    private const val BAR_PAD_V = 6            // 背景条上下留白（条高 = 按钮高 + 2×此值）
    private const val BAR_MIN_W = 56           // 背景条最小宽（单按钮时也是长方形，不是小方块）
    private const val ICON_SIZE = 16

    /** 按钮悬停窗：左右内边距 / 高度 / 与按钮的间距 */
    private const val TIP_PAD_X = 6
    private const val TIP_H = 16
    private const val TIP_GAP = 4

    /**
     * 夜视按钮图标：**原版「夜视」状态效果图标**（现成素材，16×16）。
     * 开 / 关状态靠按钮的选中态区分，不需要单独的开/关两张图（2026-11-21 用户指定）。
     */
    private val NIGHT_VISION_ICON =
        Identifier.of("minecraft", "textures/mob_effect/night_vision.png")

    /** 附身按钮图标（用户提供，48×48 源图）——**只点击、无选中态** */
    private val POSSESS_ICON =
        Identifier.of("cobblemarket", "textures/gui/icon/possess.png")
    private const val POSSESS_TEX = 48

    /** 广播按钮图标（用户提供，48×48 源图）—— 邀请其他在线 staff 一起监视当前目标 */
    private val BROADCAST_ICON =
        Identifier.of("cobblemarket", "textures/gui/icon/broadcast.png")
    private const val BROADCAST_TEX = 48

    /** 按钮的 GUI 逻辑坐标（渲染时缓存，供点击判定；未显示时为 -1） */
    private var nightVisionButtonX = -1
    private var nightVisionButtonY = -1
    private var possessButtonX = -1
    private var possessButtonY = -1
    private var broadcastButtonX = -1
    private var broadcastButtonY = -1

    fun render(context: DrawContext) {
        nightVisionButtonX = -1
        nightVisionButtonY = -1
        possessButtonX = -1
        possessButtonY = -1
        broadcastButtonX = -1
        broadcastButtonY = -1
        if (!active) return
        val client = MinecraftClient.getInstance()
        // 照 CobbleKit：F1 隐藏 HUD / 有界面（Esc、背包等）时不画
        if (client.player == null || client.options.hudHidden || client.currentScreen != null) return
        // 键位可改、可解绑：取当前绑定；解绑时整条不显示
        val keyName = CobbleMarketClient.peekExitKeyText() ?: return

        val centerX = context.scaledWindowWidth / 2
        val hintY = context.scaledWindowHeight - BOTTOM_OFFSET
        // ⚠ 按住 Alt（按钮排交互模式）时不画退出提示：部分客户端模组（如 ImmediatelyFast 的
        //   HUD 批处理）会让先画的文字穿过按钮悬停窗，z 抬升也压不住；直接隐藏是通用修法。
        //   松开 Alt 立即恢复；U 键在按住 Alt 时仍可用（退出键不经过 Alt 判定）。
        if (!altUnlocked) {
            context.drawCenteredTextWithShadow(
                client.textRenderer,
                Text.translatable("cobblemarket.peek.exit_hint", keyName),
                centerX, hintY, 0xFFFFFF
            )
        }

        // 按钮排：提示正下方居中（当前 1 个：夜视）。
        // ⚠ 下方而不是上方：旁观模式没有快捷栏，屏幕底部那一段是空的（2026-11-21 用户指定）。
        // 布局：**长条背景优先按屏幕中心居中**（2026-11-21 用户指定），文字挂在条左侧。
        // 文字随 Alt 状态切换：未解锁 = 「按住 Alt 解锁鼠标」；解锁后 = 「松开 Alt 锁定鼠标」
        //（没有这条提示玩家根本不知道按钮能点）。
        val altHint = Text.translatable(
            if (altUnlocked) "cobblemarket.peek.alt_release_hint"
            else "cobblemarket.peek.alt_unlock_hint"
        )
        val barH = BTN_SIZE + BAR_PAD_V * 2
        // 条内按钮排：夜视 + 附身 + 广播（从左到右），内容整体居中
        val contentW = BTN_SIZE * 3 + BTN_GAP * 2
        val barW = maxOf(BAR_MIN_W, contentW + BAR_PAD_V * 2)
        val barY = hintY + 9 + BTN_ROW_GAP
        val barX = centerX - barW / 2
        // 文字右对齐到条左缘（不参与居中计算 —— 条的居中是主轴）
        val textW = client.textRenderer.getWidth(altHint)
        context.drawTextWithShadow(
            client.textRenderer, altHint,
            barX - BTN_ROW_GAP - textW, barY + (barH - 8) / 2, 0xAAAAAA
        )
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, barX, barY, barW, barH, 0, DIALOG_BACKGROUND_TEX_H)
        val rowY = barY + BAR_PAD_V
        val startX = barX + (barW - contentW) / 2

        // ① 夜视（开关，有选中态）
        val nvX = startX
        nightVisionButtonX = nvX
        nightVisionButtonY = rowY
        val nvHovered = altUnlocked && isOverButton(client, nvX, rowY)
        // 选中态 = 纹理第三段（与 NineSliceButton 的 selectedVisual 同款）；
        // 悬停时才显示悬停段，避免锁定光标时也亮着
        val nvState = when {
            nightVisionOn -> 2
            nvHovered -> 1
            else -> 0
        }
        drawNineSlice(context, BUTTON_TEXTURE, nvX, rowY, BTN_SIZE, BTN_SIZE, nvState, BUTTON_TEX_H)
        val nvIconX = nvX + (BTN_SIZE - ICON_SIZE) / 2
        val nvIconY = rowY + (BTN_SIZE - ICON_SIZE) / 2
        context.drawTexture(NIGHT_VISION_ICON, nvIconX, nvIconY, 0f, 0f, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE)

        // ② 附身（只点击、**无选中态**：一直吸附在会话目标身上，没有开/关语义）
        val psX = startX + BTN_SIZE + BTN_GAP
        possessButtonX = psX
        possessButtonY = rowY
        val psHovered = altUnlocked && isOverButton(client, psX, rowY)
        drawNineSlice(
            context, BUTTON_TEXTURE, psX, rowY, BTN_SIZE, BTN_SIZE,
            if (psHovered) 1 else 0, BUTTON_TEX_H
        )
        val psIconX = psX + (BTN_SIZE - ICON_SIZE) / 2
        val psIconY = rowY + (BTN_SIZE - ICON_SIZE) / 2
        context.matrices.push()
        context.matrices.translate(psIconX.toDouble(), psIconY.toDouble(), 0.0)
        val psScale = ICON_SIZE / POSSESS_TEX.toFloat()
        context.matrices.scale(psScale, psScale, 1f)
        context.drawTexture(POSSESS_ICON, 0, 0, 0f, 0f, POSSESS_TEX, POSSESS_TEX, POSSESS_TEX, POSSESS_TEX)
        context.matrices.pop()

        // ③ 广播（只点击、无选中态）：邀请其他在线 staff 一起监视当前目标
        val bdX = psX + BTN_SIZE + BTN_GAP
        broadcastButtonX = bdX
        broadcastButtonY = rowY
        val bdHovered = altUnlocked && isOverButton(client, bdX, rowY)
        drawNineSlice(
            context, BUTTON_TEXTURE, bdX, rowY, BTN_SIZE, BTN_SIZE,
            if (bdHovered) 1 else 0, BUTTON_TEX_H
        )
        val bdIconX = bdX + (BTN_SIZE - ICON_SIZE) / 2
        val bdIconY = rowY + (BTN_SIZE - ICON_SIZE) / 2
        context.matrices.push()
        context.matrices.translate(bdIconX.toDouble(), bdIconY.toDouble(), 0.0)
        val bdScale = ICON_SIZE / BROADCAST_TEX.toFloat()
        context.matrices.scale(bdScale, bdScale, 1f)
        context.drawTexture(BROADCAST_ICON, 0, 0, 0f, 0f, BROADCAST_TEX, BROADCAST_TEX, BROADCAST_TEX, BROADCAST_TEX)
        context.matrices.pop()

        // 悬停窗（2026-11-30 用户要求）：三枚按钮各一句说明 —— 只在 Alt 解锁光标、
        // 鼠标真正悬停在那枚按钮上时画（锁定光标时指针不可见，谈不上悬停）。
        // ⚠ **相对下方的按钮背景条居中**（用户要求，不是相对单个按钮）。
        if (altUnlocked) {
            val tipKey = when {
                nvHovered -> "cobblemarket.peek.button.night_vision"
                psHovered -> "cobblemarket.peek.button.possess"
                bdHovered -> "cobblemarket.peek.button.broadcast"
                else -> null
            }
            if (tipKey != null) {
                drawButtonTip(context, client, tipKey, barX + barW / 2, rowY)
            }
        }
    }

    /** 按钮悬停窗：弹窗底图小条 + 白字，**以按钮背景条中心线居中**；画在按钮上方（放不下翻到下方） */
    private fun drawButtonTip(
        context: DrawContext,
        client: MinecraftClient,
        key: String,
        centerX: Int,
        btnY: Int,
    ) {
        val text = Text.translatable(key)
        val w = client.textRenderer.getWidth(text) + TIP_PAD_X * 2
        val h = TIP_H
        val tx = (centerX - w / 2)
            .coerceIn(4, (context.scaledWindowWidth - w - 4).coerceAtLeast(4))
        var ty = btnY - h - TIP_GAP
        if (ty < 4) ty = btnY + BTN_SIZE + TIP_GAP
        // ⚠ **必须抬 Z**（与全项目其它悬停窗同一做法，见 `withTooltipLayer`）：
        //   否则「按 U 退出监视」这类**先画的文字**会在文字层里落到悬停窗**上面**——
        //   单靠 flush 不管用（2026-11-30 用户实测）。抬到 400 后文字与贴图都压在它下面。
        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, tx, ty, w, h, 0, DIALOG_BACKGROUND_TEX_H)
        context.drawCenteredTextWithShadow(
            client.textRenderer, text, tx + w / 2, ty + (h - 8) / 2, 0xFFFFFF
        )
        context.matrices.pop()
    }

    /**
     * 每客户端 tick 调用：监视中**按住 Alt 解锁光标**，松开重新锁定回准心（视角不跳）。
     *
     * ⚠ 有界面（Esc / 背包）时交给原版管理，不干预（否则会把界面需要的光标锁住）；
     *   F1 隐藏 HUD 时同样不解锁（按钮不可见）。
     */
    fun tickAlt(client: MinecraftClient) {
        if (!active || client.currentScreen != null || client.options.hudHidden) {
            altUnlocked = false
            return
        }
        val window = client.window.handle
        val alt = InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_LEFT_ALT) ||
            InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_RIGHT_ALT)
        if (alt && !altUnlocked) {
            altUnlocked = true
            client.mouse.unlockCursor()
        } else if (!alt && altUnlocked) {
            altUnlocked = false
            client.mouse.lockCursor()
        }
    }

    /** 光标是否由本 HUD 解锁（`MouseMixin` 据此吞掉所有鼠标点击 / 滚轮） */
    fun shouldCaptureMouse(): Boolean = active && altUnlocked

    /**
     * Alt 解锁期间处理鼠标点击（`MouseMixin` 在 `Mouse.onMouseButton` HEAD 调用）。
     *
     * 返回 true = **事件已被本 HUD 吞掉**（无论是否命中按钮）—— 解锁期间任何点击
     * 都不该落到原版逻辑上（否则点到空白会「附身目标」、按下按钮会变成攻击）。
     */
    fun handleMouseClick(mouseX: Double, mouseY: Double, button: Int, action: Int): Boolean {
        if (!shouldCaptureMouse()) return false
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS) {
            if (inButton(mouseX, mouseY, nightVisionButtonX, nightVisionButtonY)) {
                playButtonClickSound()
                nightVisionOn = !nightVisionOn
                sendToServer(SetPeekNightVisionPayload(nightVisionOn))
            } else if (inButton(mouseX, mouseY, possessButtonX, possessButtonY)) {
                possessTarget(MinecraftClient.getInstance())
            } else if (inButton(mouseX, mouseY, broadcastButtonX, broadcastButtonY)) {
                // 广播邀请：服务端发给所有在线 staff（权限 / 节流 / 目标都在服务端校验）
                playButtonClickSound()
                sendToServer(BroadcastPeekInvitePayload())
            }
        }
        return true
    }

    /**
     * **准确附身到正在监视的那名玩家**（2026-11-21 用户要求）。
     *
     * 监视中仍可用原版功能附身周围的任何生物 —— 所以这里**只认会话目标**（服务端下发的
     * [targetUuid]），绝不"找最近的玩家/实体"。
     *
     * ⚠ **必须发包由服务端执行附身**：原版附身由 `ServerPlayerEntity.setCameraEntity` 驱动，
     *   退出附身（按潜行键）依赖服务端相机状态 —— 只在客户端 `setCameraEntity` 会退不掉附身。
     * 已附身目标时点击**无任何反应**（不播点击音、不发包）。
     */
    private fun possessTarget(client: MinecraftClient) {
        val uuid = targetUuid ?: return
        if (client.cameraEntity?.uuid == uuid) return
        playButtonClickSound()
        sendToServer(PossessPeekTargetPayload())
    }

    private fun inButton(mouseX: Double, mouseY: Double, x: Int, y: Int): Boolean =
        x >= 0 && mouseY >= y && mouseY < y + BTN_SIZE &&
            mouseX >= x && mouseX < x + BTN_SIZE

    /** 鼠标（GUI 逻辑坐标）是否落在按钮上 —— 只用于悬停高亮 */
    private fun isOverButton(client: MinecraftClient, x: Int, y: Int): Boolean {
        val mx = client.mouse.x * client.window.scaledWidth.toDouble() / client.window.width
        val my = client.mouse.y * client.window.scaledHeight.toDouble() / client.window.height
        return mx >= x && mx < x + BTN_SIZE && my >= y && my < y + BTN_SIZE
    }
}
