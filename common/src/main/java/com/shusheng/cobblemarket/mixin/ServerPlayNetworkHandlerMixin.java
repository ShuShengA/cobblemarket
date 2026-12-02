package com.shusheng.cobblemarket.mixin;

import com.shusheng.cobblemarket.peek.PeekService;
import net.minecraft.entity.Entity;
import net.minecraft.network.packet.s2c.play.PositionFlag;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * 「附身中的监视者被外部传送」的检测点（2026-11-26 用户实测）。
 *
 * ## 为什么注入这里
 * `/tp`（`TeleportCommand` → `Entity.teleport(...)`，同维度分支）以及其他模组 / 插件的同维度传送，
 * 最终都会走 {@link ServerPlayNetworkHandler#requestTeleport} —— 这是服务端**所有**同维度传送的
 * 共同入口（`ServerPlayerEntity.teleport` / `teleportTo` 的同世界分支也调用它）。
 *
 * ## 注意
 * - 本 mixin **只做检测**，不改传送本身；是否处理由 {@link PeekService#onPeekerTeleport} 判定
 *   （它会忽略「目的地≈当前位置」的调用，所以我们自己发的同步包不会递归）。
 * - 监视者未附身（相机实体 = 自己）时直接放过，避免每条传送都去查监视会话。
 * - ⚠ 新加 common 的 mixin 时，`cobblemarket.mixins.json` 和 `cobblemarket.neoforge.mixins.json`
 *   **两个配置都要登记**（NeoForge 那份不带 refmap，见 docs / memory 的 remap 坑）。
 */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class ServerPlayNetworkHandlerMixin {

    @Shadow
    public ServerPlayerEntity player;

    @Inject(
            method = "requestTeleport(DDDFFLjava/util/Set;)V",
            at = @At("HEAD")
    )
    private void cobblemarket$onRequestTeleport(
            double x, double y, double z, float yaw, float pitch,
            Set<PositionFlag> flags, CallbackInfo ci) {
        ServerPlayerEntity peeker = this.player;
        if (peeker == null) return;
        Entity camera = peeker.getCameraEntity();
        if (camera == peeker) return;
        PeekService.onPeekerTeleport(peeker, x, y, z);
    }
}
