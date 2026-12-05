package com.shusheng.cobblemarket.client

import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext

/**
 * 界面进场动画（[CloseAnimation] 的严格倒放）：聊天可点击按钮（拍品名 / 查看待交付）跳转
 * 打开界面时，界面**从屏幕上方落下并放大**（100ms 缓动）。实现与 CloseAnimation 同款：
 * ScreenMixin 在 renderWithTooltip HEAD/TAIL 包矩阵 + 着色器颜色，整个界面
 * （含弹窗/遮罩/下层内容）作为一个整体同步落下。
 *
 * ⚠ 方向必须与 [CloseAnimation] 互逆（关闭 = 缩小并缩回屏幕顶部）——
 *   早先这里写成了「从底部滑入」，与关闭动画方向相反，看起来像从下面顶上来（2026-12-05 用户报）。
 */
object EnterAnimation {
    const val DURATION_MS = 100L

    private var startAt = 0L

    /** 启动动画；已在动画中返回 false（防重复触发）。播打开市场同款音效 */
    fun start(): Boolean {
        if (isActive()) return false
        startAt = System.currentTimeMillis()
        MinecraftClient.getInstance().soundManager.play(
            net.minecraft.client.sound.PositionedSoundInstance.master(
                net.minecraft.sound.SoundEvent.of(net.minecraft.util.Identifier.of("cobblemarket", "open_entry")),
                1.0f,
                0.5f // 音量（两参重载固定 0.25 太轻，同 playResultSound）
            )
        )
        return true
    }

    fun isActive(): Boolean = startAt != 0L

    /** 0..1 缓动进度（smooth：先快后慢，照入口/关闭动画） */
    private fun progress(): Float {
        val raw = ((System.currentTimeMillis() - startAt).toFloat() / DURATION_MS).coerceIn(0f, 1f)
        return raw * raw * (3f - 2f * raw)
    }

    /** HEAD 注入：动画进行中，整体从**上方**落下并放大（[CloseAnimation] 的倒放）+ 整体淡入 */
    fun pushTransform(context: DrawContext) {
        if (!isActive()) return
        val client = MinecraftClient.getInstance()
        val screen = client.currentScreen ?: return
        val p = progress()
        if (p >= 1f) {
            startAt = 0L
            return
        }
        val h = screen.height.toFloat()
        // 围绕屏幕中心缩放 + 从上方落下（与 CloseAnimation 同一套矩阵，参数取反）：
        // 起点 = 缩小到 0、位于屏幕上方一个屏高；终点 = 原始大小、居中
        val cx = screen.width / 2f
        val cy = screen.height / 2f
        context.matrices.push()
        context.matrices.translate(cx.toDouble(), (cy - (1f - p) * h).toDouble(), 0.0)
        context.matrices.scale(p, p, 1f)
        context.matrices.translate((-cx).toDouble(), (-cy).toDouble(), 0.0)
        // 整体淡入（照庆祝动画/入口淡出的 shader color 手法：作用于背景贴图与文字）
        context.setShaderColor(p, p, p, p)
    }

    /** TAIL 注入：恢复颜色与矩阵（与 pushTransform 配对；动画状态在一帧内不变，配对安全） */
    fun popTransform(context: DrawContext) {
        if (!isActive()) return
        context.setShaderColor(1f, 1f, 1f, 1f)
        context.matrices.pop()
    }
}
