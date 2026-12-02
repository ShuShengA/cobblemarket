package com.shusheng.cobblemarket.mixin.client;

import com.shusheng.cobblemarket.client.ChatPhotoTip;
import net.minecraft.client.gui.screen.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 聊天照片打赏条（2026-11-25）：金额输入框聚焦时，**回车 / 退格 / Esc 截走**，
 * 免得同时作用在聊天输入框上（字符在 `KeyboardMixin` 的 GLFW 字符回调里截，
 * `charTyped` 是 `Element` 的接口默认方法，注入不到 `ChatScreen` 类上）。
 */
@Mixin(ChatScreen.class)
public abstract class ChatScreenMixin {

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void cobblemarket$tipKey(int keyCode, int scanCode, int modifiers, CallbackInfoReturnable<Boolean> cir) {
        if (ChatPhotoTip.INSTANCE.handleKey(keyCode)) {
            cir.setReturnValue(true);
        }
    }
}
