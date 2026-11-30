package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.screen.QuickShowcaseScreen
import com.shusheng.cobblemarket.screen.TeleportScreen
import net.minecraft.client.MinecraftClient
import org.lwjgl.glfw.GLFW

/**
 * 点 X 界面「位置传送」按钮后的**延迟开界面**时序（照 `PhotoGalleryUi`，`client/PhotoGallery.kt`）。
 *
 * 快速功能界面的关闭是 180ms 的收起动画，动画期间 `currentScreen` 仍是它 ——
 * 直接 `setScreen(TeleportScreen())` 会把关闭动画吃掉。这里等它真正消失再开；
 * 期间玩家若又开了别的界面（背包/聊天），放弃，别过一会儿把传送界面硬塞出来。
 */
object TeleportUi {

    private var pendingOpen = false

    /**
     * 点按钮那一刻的**物理**光标坐标。
     * 延迟开界面必须经过一帧回游戏（原版锁鼠标），下一 tick 开界面时原版解锁鼠标
     * 会把它挪到窗口中心 —— 观感像"被拉走"（2026-11-27 用户反馈）⇒ 打开后立刻挪回去。
     */
    private var cursorX = -1.0
    private var cursorY = -1.0

    fun requestOpen() {
        pendingOpen = true
        val client = MinecraftClient.getInstance()
        cursorX = client.mouse.x
        cursorY = client.mouse.y
    }

    /** 断开连接 / 换服时取消待打开 */
    fun cancel() {
        pendingOpen = false
        cursorX = -1.0
        cursorY = -1.0
    }

    /** 由 `CobbleMarketClient` 每 tick 调用 */
    fun tick(client: MinecraftClient) {
        if (!pendingOpen) return
        if (client.player == null) {
            pendingOpen = false
            return
        }
        val screen = client.currentScreen
        // 还在等快速功能界面收起（关闭动画期间 currentScreen 仍是它）
        if (screen is QuickShowcaseScreen) return
        // 收起之后玩家又开了别的界面：放弃
        if (screen != null) {
            pendingOpen = false
            return
        }
        pendingOpen = false
        client.setScreen(TeleportScreen())
        // ⚠ setScreen 解锁鼠标时原版会把光标挪到窗口中心 —— 挪回点击按钮时的位置
        if (cursorX >= 0 && cursorY >= 0) {
            GLFW.glfwSetCursorPos(client.window.handle, cursorX, cursorY)
            cursorX = -1.0
            cursorY = -1.0
        }
    }
}
