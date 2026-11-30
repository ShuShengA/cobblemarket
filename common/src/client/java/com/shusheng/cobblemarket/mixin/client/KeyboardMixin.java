package com.shusheng.cobblemarket.mixin.client;

import com.shusheng.cobblemarket.client.ChatPhotoTip;
import net.minecraft.client.Keyboard;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 聊天照片打赏条（2026-11-25）：输入框聚焦时在 **GLFW 字符回调**里截走字符。
 *
 * ⚠ 为什么不注入 `ChatScreen.charTyped`：那个方法是 `Element` 接口的**默认方法**，
 *   `ChatScreen` 里没有实现，mixin 注入不进去（APT 会报 "Unable to determine descriptor"）。
 *   字符在 `Keyboard.onChar` 进来、再分发到界面的 `charTyped`，在这一层截最稳。
 */
@Mixin(Keyboard.class)
public abstract class KeyboardMixin {

    @Inject(method = "onChar", at = @At("HEAD"), cancellable = true)
    private void cobblemarket$chatTipChar(long window, int codepoint, int modifiers, CallbackInfo ci) {
        if (!(MinecraftClient.getInstance().currentScreen instanceof ChatScreen)) return;
        if (codepoint < 0 || codepoint > 0xFFFF) return;
        if (ChatPhotoTip.INSTANCE.handleChar((char) codepoint)) {
            ci.cancel();
        }
    }
}
