package com.shusheng.cobblemarket.mixin.client;

import com.shusheng.cobblemarket.client.ChatObjectPreview;
import com.shusheng.cobblemarket.client.ChatPhotoTip;
import com.shusheng.cobblemarket.client.PeekHud;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.Mouse;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.Window;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 界面尺寸（见 `GuiScale` 顶部说明）的**输入侧**：让发给界面的鼠标坐标落在**虚拟坐标系**里。
 *
 * 为什么在这而**不在 `Screen` 上**注入：`Screen.mouseClicked` / `mouseReleased` / `mouseMoved` /
 * `mouseDragged` / `mouseScrolled` **都不在 `Screen` 类里**（是 `net.minecraft.client.gui.Element`
 * 接口的默认方法），而我们的 35 个界面**个个都重写了它们** ——
 * 注入基类只会被子类绕过（静默失效）。故只能从原版的分发源头改。
 *
 * 做法：原版把坐标算成 `mouse.x × Window.getScaledWidth() ÷ Window.getWidth()`（= 原版逻辑坐标）
 * 再喂给 `currentScreen`。我们把这 8 处 `getScaledWidth/Height()` 换成**界面自己的宽高**
 * （`screen.width/height`）——
 * - 界面被缩放时，它就是**虚拟宽**（物理宽 ÷ 档位）⇒ 喂过去的正好是虚拟坐标 ✓
 * - 没缩放时它 = `getScaledWidth()` ⇒ **恰好等于原值**，等价于没做任何事 ✓
 *
 * ⚠ 这 8 处**全部**是坐标/位移计算（`onMouseButton` 2 处、`onMouseScroll` 2 处、`tick` 4 处），
 * 所以整方法重定向是安全的。⚠ `onMouseScroll` 的后两个参数是**滚动量**（不是坐标），
 * 它们由鼠标滚轮选项算出、不走这两个调用 ⇒ 天然不受影响。
 */
@Mixin(Mouse.class)
public abstract class MouseMixin {

    @Shadow
    @Final
    private MinecraftClient client;

    /** 分发给界面用的"逻辑宽"：界面被本模组缩放时是虚拟宽，否则与原值相同 */
    private int cobblemarket$screenScopedWidth(Window window) {
        Screen screen = this.client.currentScreen;
        return screen != null ? screen.width : window.getScaledWidth();
    }

    /** 分发给界面用的"逻辑高"（同 {@link #cobblemarket$screenScopedWidth}） */
    private int cobblemarket$screenScopedHeight(Window window) {
        Screen screen = this.client.currentScreen;
        return screen != null ? screen.height : window.getScaledHeight();
    }

    // ── onMouseButton：mouseClicked / mouseReleased 的 (mouseX, mouseY) ──

    /**
     * 监视 HUD 的按钮排（1.4.0）：按住 Alt 解锁光标期间，**所有鼠标点击都由 HUD 吞掉** ——
     * 命中夜视按钮则切换，否则什么都不做；绝不交给原版（否则点到空白会「附身目标」、
     * 点按钮会变成攻击）。坐标换算成与原版界面相同的 GUI 逻辑坐标再判定。
     */
    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void cobblemarket$peekHudClick(long window, int button, int action, int mods, CallbackInfo ci) {
        Window w = this.client.getWindow();
        double mx = this.client.mouse.getX() * (double) w.getScaledWidth() / (double) w.getWidth();
        double my = this.client.mouse.getY() * (double) w.getScaledHeight() / (double) w.getHeight();
        if (PeekHud.INSTANCE.handleMouseClick(mx, my, button, action)) {
            ci.cancel();
        }
    }

    /** 解锁光标期间滚轮同样吞掉（避免误触快捷栏切换等原版行为） */
    @Inject(method = "onMouseScroll", at = @At("HEAD"), cancellable = true)
    private void cobblemarket$peekHudScroll(long window, double x, double y, CallbackInfo ci) {
        if (PeekHud.INSTANCE.shouldCaptureMouse()) {
            ci.cancel();
        }
    }

    /**
     * 聊天里点左键 → 转发给聊天展示预览（点击常驻，见 `ChatObjectPreview.onMouseClick`）。
     *
     * **只转发、不消费**：原版照常处理这次点击；预览没在显示（数据没到 / 展示已过期）时
     * `onMouseClick` 自己会直接返回（点了也不该有任何反应）。
     * ⚠ action：GLFW_PRESS = 1、GLFW_RELEASE = 0 —— 只认按下沿，避免按住时反复切换。
     */
    @Inject(method = "onMouseButton", at = @At("HEAD"))
    private void cobblemarket$chatPreviewClick(long window, int button, int action, int mods, CallbackInfo ci) {
        if (button == 0 && action == 1) {
            ChatObjectPreview.onMouseClick();
        }
    }

    /**
     * 聊天照片打赏条（2026-11-25）：命中长条（输入框 / 货币按钮 / 打赏按钮）时**吞掉这次点击**，
     * 别让聊天输入框抢走焦点。坐标按与界面一致的虚拟坐标系换算（含本模组界面尺寸档位）。
     */
    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void cobblemarket$chatTipClick(long window, int button, int action, int mods, CallbackInfo ci) {
        if (button != 0 || action != 1) return;
        Window w = this.client.getWindow();
        double mx = this.client.mouse.getX() * (double) cobblemarket$screenScopedWidth(w) / (double) w.getWidth();
        double my = this.client.mouse.getY() * (double) cobblemarket$screenScopedHeight(w) / (double) w.getHeight();
        if (ChatPhotoTip.INSTANCE.handleMouseClick(mx, my)) {
            ci.cancel();
        }
    }

    @Redirect(method = "onMouseButton", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;getScaledWidth()I"))
    private int cobblemarket$clickX(Window window) {
        return cobblemarket$screenScopedWidth(window);
    }

    @Redirect(method = "onMouseButton", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;getScaledHeight()I"))
    private int cobblemarket$clickY(Window window) {
        return cobblemarket$screenScopedHeight(window);
    }

    // ── onMouseScroll：mouseScrolled 的 (mouseX, mouseY)（滚动量不走这两个调用） ──

    @Redirect(method = "onMouseScroll", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;getScaledWidth()I"))
    private int cobblemarket$scrollX(Window window) {
        return cobblemarket$screenScopedWidth(window);
    }

    @Redirect(method = "onMouseScroll", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;getScaledHeight()I"))
    private int cobblemarket$scrollY(Window window) {
        return cobblemarket$screenScopedHeight(window);
    }

    // ── tick：mouseMoved 的坐标 + mouseDragged 的坐标与位移（一个方法里两组，各自都会被重定向） ──

    @Redirect(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;getScaledWidth()I"))
    private int cobblemarket$tickX(Window window) {
        return cobblemarket$screenScopedWidth(window);
    }

    @Redirect(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/Window;getScaledHeight()I"))
    private int cobblemarket$tickY(Window window) {
        return cobblemarket$screenScopedHeight(window);
    }
}
