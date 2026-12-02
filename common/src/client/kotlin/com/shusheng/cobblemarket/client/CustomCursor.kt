package com.shusheng.cobblemarket.client

import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW

/**
 * 自定义鼠标光标：进入本模组的界面时，用模组自带的图标代替系统鼠标箭头。
 *
 * **只在本模组的界面里生效**（判据是 [isMarketScreen] 那份全界面白名单，新增界面按老规矩加进去即可）。
 * 不做全局替换——GLFW 的光标是**整个窗口**的，全局换会连原版界面和游戏内无界面时一起改掉。
 *
 * 开关见 [ClientConfig.customCursor]（默认开）：用系统光标主题的玩家可以关掉。
 */
object CustomCursor {

    private val TEXTURE = Identifier.of("cobblemarket", "textures/gui/cursor/cursor.png")

    /** 源图边长（是张方图） */
    private const val SRC_SIZE = 128

    /** 显示边长 —— **物理像素**（⚠ 不是逻辑像素，所以它不随任何「界面尺寸」变化）。
     *
     *  源图是满幅的（图形铺满整张 128×128，不像系统箭头那样四周留白），所以同样尺寸下视觉上会大一圈，
     *  取值要比系统光标保守。**嫌大/嫌小直接调这个数**（它就是屏幕上的实际像素数）。
     *
     *  ⚠ 用户 2026-10-04 定：**定死**，既不跟随游戏的「界面尺寸」、也不跟随本模组界面的档位。
     *  原先它是按**逻辑像素**定的（12）⇒ 会被原版倍数放大：玩家把游戏「界面尺寸」调大，
     *  或者用「自动」在大屏上（自动档会算到 4~5），光标就跟着变粗，与我们的界面档位脱节
     *  （用户原话：「我们鼠标图标本来就比 window 的大一些，如果再跟随游戏尺寸放大，就很大了」）。
     *  改成物理像素后，不管玩家怎么设界面尺寸，光标在屏幕上的粗细都恒定、可预期。
     *
     *  ⚠ 取 **36** = 12（原逻辑边长）× 3（用户习惯的游戏「界面尺寸」）—— 也就是**他改动前看到的大小**，
     *  所以他这边逐像素无变化。⚠ **有意破例**：游戏尺寸不是 3 的玩家（如 2K 屏自动档算出 4~5）
     *  会看到光标比改动前**小**一些；这与「跟随原版 = 逐像素一致」那条判据在**光标**这一项上是有意破的。 */
    private const val DISPLAY_PHYSICAL_SIZE = 36f

    /** 热点：源图里「真正被点击的那个点」的像素坐标。
     *  自绘时把它对准鼠标坐标，否则会出现「明明指着按钮却点不中」的偏移感。
     *  这张图的闪电尖就在左上角、离边缘约 2~4px（读图确认），故取 (4, 5)：
     *  取太远会让整张图往左上飘，视觉上变成「光标没跟在鼠标上」。 */
    private const val HOTSPOT_X = 4f
    private const val HOTSPOT_Y = 5f

    /**
     * 我们当前是否处于「把系统光标藏起来」的状态。见 [render] 里为什么需要它。
     */
    private var hiddenByUs = false

    /**
     * 每帧调用（由 ScreenMixin 注入在 `Screen.renderWithTooltip` 的 TAIL，即全部界面内容与
     * 动画都画完之后）。
     *
     * **恢复光标不能替 MC 猜**（2026-09-15 修正）：早先这里是个 else 分支，每帧无条件重设成
     * 「有界面 → 普通箭头、无界面 → 捕获锁定」。但 MC 的规则**并不是**「有界面就一定解锁」——
     * Cobblemon 的战斗界面开着时仍要保持捕获锁定（要转视角），而 MC 只在**状态切换时**设一次 GLFW，
     * 于是我们每帧的强设每次都赢，把光标放了出来：玩家看到「鼠标能自由移动、准心却还在跟着转」
     * （用户实测的「鼠标和准心分离」，跟 Cobblemon 版本无关）。
     *
     * 现在只在**自己藏过之后**恢复一次，且恢复成 **MC 自己的锁定状态**（`mouse.isCursorLocked`），
     * 之后完全不碰光标 —— 交还给 MC 与其它模组。
     *
     * 仍然保留「每帧调用」而不是「进入隐藏 / 离开恢复」的配对写法：配对写法一旦漏掉任意一条路径
     * （崩溃、切屏、断线回主菜单），光标就会永久藏起来。这里的 [hiddenByUs] 只是个「我们动过没有」
     * 的标记，任何异常路径回到任意界面后的第一帧就会清掉它并恢复。
     */
    fun render(context: DrawContext, mouseX: Int, mouseY: Int, screen: Screen?) {
        val client = MinecraftClient.getInstance()
        // ⚠ 照片编辑器：画笔 / 橡皮悬停在照片上时，指针是界面自绘的笔尖图标（系统光标已被界面隐藏）——
        //   这里既不再画模组光标（否则笔尖旁边多出一个「鼠标」），也不要恢复系统光标（交给编辑器自己管）
        if ((screen as? com.shusheng.cobblemarket.screen.PhotoEditScreen)?.hidesCustomCursor() == true) {
            hiddenByUs = false
            return
        }
        if (ClientConfig.customCursor && isMarketScreen(screen) && isWindowHovered(client)) {
            hiddenByUs = true
            setGlfwCursor(client, GLFW.GLFW_CURSOR_HIDDEN)
            draw(context, mouseX, mouseY, client)
        } else if (hiddenByUs) {
            hiddenByUs = false
            setGlfwCursor(
                client,
                if (client.mouse.isCursorLocked) GLFW.GLFW_CURSOR_DISABLED else GLFW.GLFW_CURSOR_NORMAL
            )
        }
    }

    /**
     * 鼠标是否真的悬停在游戏窗口上。
     *
     * 鼠标移出窗口后，MC 的 `mouseX`/`mouseY` 就不再更新、停在被夹到窗口边缘的最后那个值上——
     * 不做这个判断的话，窗口外会留下一个「紧贴屏幕边缘不动的假光标」，加上系统真正显示的光标，
     * 看起来就是两个鼠标（2026-09-12 用户实测）。移出时不画、并恢复系统光标即可。
     */
    private fun isWindowHovered(client: MinecraftClient): Boolean =
        GLFW.glfwGetWindowAttrib(client.window.handle, GLFW.GLFW_HOVERED) == GLFW.GLFW_TRUE

    /**
     * 把系统光标设成 [mode]。
     *
     * **每次都读一下 GLFW 里的实际值再决定要不要设，不缓存"上次设过什么"**：
     * MC 自己会在一些时机改光标模式（切屏、拖动等），缓存会让我们误以为「已经是 HIDDEN 了」
     * 从而跳过重设 → 系统光标露出来、和自绘的图叠成两个鼠标（2026-09-12 用户实测）。
     * `glfwGetInputMode` 只是一次取值，每帧调用没有负担。
     */
    private fun setGlfwCursor(client: MinecraftClient, mode: Int) {
        if (GLFW.glfwGetInputMode(client.window.handle, GLFW.GLFW_CURSOR) == mode) return
        GLFW.glfwSetInputMode(client.window.handle, GLFW.GLFW_CURSOR, mode)
    }

    private fun draw(context: DrawContext, mouseX: Int, mouseY: Int, client: MinecraftClient) {
        // 物理像素 → 逻辑像素：画多粗由 DISPLAY_PHYSICAL_SIZE 按**物理像素**定死，
        // 而绘制走的是逻辑坐标系 ⇒ 除掉原版倍数换算过去（玩家改游戏「界面尺寸」时光标粗细不变）
        val logicalSize = DISPLAY_PHYSICAL_SIZE / client.window.scaleFactor.toFloat()
        val scale = logicalSize / SRC_SIZE
        val matrices = context.matrices
        matrices.push()
        // 热点对准鼠标坐标；z 拉高，保证盖在所有界面内容之上
        matrices.translate(
            (mouseX - HOTSPOT_X * scale).toDouble(),
            (mouseY - HOTSPOT_Y * scale).toDouble(),
            400.0
        )
        matrices.scale(scale, scale, 1f)
        context.drawTexture(TEXTURE, 0, 0, 0f, 0f, SRC_SIZE, SRC_SIZE, SRC_SIZE, SRC_SIZE)
        matrices.pop()
    }
}
