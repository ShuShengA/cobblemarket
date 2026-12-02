package com.shusheng.cobblemarket.client

import net.minecraft.util.Identifier

/**
 * **照片类动态纹理的统一发号器**（2026-11-21）。
 *
 * ⚠ 此前 `PhotoCapture` 与 `ChatObjectPreview` **各自**用 `dynamic/photo_${自增}` 从 0 开始 ——
 * 两个计数器会撞到同一个 id：`TextureManager.registerTexture` 对同 id 会**关掉旧纹理**，
 * 于是拍照确认界面的预览和聊天悬停的照片可能互相顶掉；确认界面 `removed()` 销毁
 * `dynamic/photo_0` 时还可能误删聊天正在用的那张。照片编辑器会再增加纹理数量，
 * 所以统一收口到这一处发号：**全局自增 + 按用途前缀**，保证任何两张照片纹理 id 都不同。
 *
 * 只在客户端渲染线程调用（纹理注册/销毁本来就有这个约束）。
 */
object PhotoTextureIds {

    private var next = 0

    fun next(prefix: String): Identifier =
        Identifier.of("cobblemarket", "dynamic/${prefix}_${next++}")
}
