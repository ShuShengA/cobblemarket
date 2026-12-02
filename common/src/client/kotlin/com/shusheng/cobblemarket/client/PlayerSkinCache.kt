package com.shusheng.cobblemarket.client

import com.mojang.authlib.GameProfile
import com.shusheng.cobblemarket.platform.configDir
import net.minecraft.client.MinecraftClient
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.util.Identifier
import java.awt.image.BufferedImage
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

/**
 * **玩家头像纹理缓存（全项目共用）**。
 *
 * 各交易界面（精灵市场 / 拍卖场 / 求购单 / 喵喵银行 / 两个管理端）都要画卖家头像。
 * 原实现是「在线走 tab 列表皮肤，离线走 `skinProvider.getSkinTextures`，失败拿默认皮肤」，
 * 而且**把默认皮肤也写进了缓存** —— 一旦某次查到默认（卖家不在线、皮肤还没加载），
 * 这个 UUID 就永远是 Steve（2026-10-27 用户报：卖家下线后头像全变原版）。
 *
 * 现在（2026-11-30，链路顺序 = 用户拍板「服务端脸档案首选、其余兜底」）：
 *  1. **在线玩家 tab 列表**（实时最新，在线时永远以它为准；UUID 查不到按名字兜底）
 *  2. **服务端脸档案**（`PlayerFaceCache`：任何上报过脸的玩家，全服客户端可显示 —— 离线服核心解法）
 *  3. 内存缓存（在线/磁盘/服务端拿到的真实纹理）
 *  4. **本地持久化 PNG**（`config/cobblemarket/skins/<uuid>.png`，在线时存，只在纹理变化时重写）
 *  5. Mojang 会话服务（正版 UUID 兜底；离线服 v3 UUID 查不到）
 *  6. 默认皮肤
 *  - 只缓存**真实纹理**，默认皮肤不落缓存；
 *  - 2 之外还会**按需请求**服务端脸（去重 + 60 秒冷却，见 [PlayerFaceCache.request]）；
 *  - Mojang 请求按 UUID 去重，失败 30 秒后才重试（避免每帧狂发请求）。
 *
 * ⚠⚠ **离线服务器的玩家（v3 离线 UUID）在 Mojang 查不到皮肤** —— 之前「异步拉取 Mojang」
 *   这条修复对离线服无效（用户 2026-11-30 报「离线玩家头像还是原版」）。所以在线时
 *   必须把皮肤**存下来**。存盘时机 = tab 列表拿到真实纹理（含按名字兜底命中的）。
 * ⚠ 仍有一个无解边界：**从未在任何使用本模组的客户端在线出现过的玩家**（比如刚进服就看到的
 *   历史挂单卖家）本地没有文件、Mojang 也查不到 ⇒ 只能默认皮肤。要彻底解决需要服务端
 *   把卖家的皮肤属性（textures value/signature）随列表数据下发，那是更大的改动。
 */
object PlayerSkinCache {

    /** 默认皮肤（宽/瘦两种模型）；`fetchSkinTextures` 对「没有皮肤」的玩家也会返回它们 */
    private val DEFAULT_WIDE = Identifier.of("minecraft", "textures/entity/player/wide/steve.png")
    private val DEFAULT_SLIM = Identifier.of("minecraft", "textures/entity/player/slim/alex.png")

    /** 真实纹理缓存：UUID → 皮肤纹理 */
    private val cache = ConcurrentHashMap<UUID, Identifier>()

    /** 已经发过请求的 UUID → 上次请求时间（去重 + 失败冷却） */
    private val pending = ConcurrentHashMap<UUID, Long>()

    /** 最近一次存盘的纹理：换皮肤（Identifier 变）时才重写本地 PNG */
    private val savedTex = ConcurrentHashMap<UUID, Identifier>()

    /** 本地 PNG 读取中的 UUID（防每帧重复起线程） */
    private val loading = ConcurrentHashMap.newKeySet<UUID>()

    /** 本次会话确认「本地没有文件 / 读失败」的 UUID —— 之后不再碰磁盘（重启后重试） */
    private val diskMiss = ConcurrentHashMap.newKeySet<UUID>()

    /** 失败后至少隔这么久才重试（Mojang 拉取） */
    private const val RETRY_MS = 30_000L

    private fun skinsDir(): File = configDir().resolve("cobblemarket").resolve("skins").toFile()

    private fun skinFile(uuid: UUID): File = File(skinsDir(), "$uuid.png")

    /**
     * 取某个玩家头像的纹理；拿不到时返回默认皮肤。
     *
     * 首次遇到本客户端没见过的离线玩家会**异步**读本地缓存 / 拉 Mojang（不阻塞渲染），
     * 完成后的下一次渲染即生效。
     */
    fun skinFor(uuid: UUID, name: String): Identifier {
        val client = MinecraftClient.getInstance()

        // 1) 在线玩家：**先查 tab 列表，再读缓存**。
        //
        // ⚠ 顺序不能反（2026-11-19 用户报「换皮肤重进后，在线玩家面板还显示旧头像」）：
        //   之前是「缓存命中直接 return」，玩家重登换了皮肤后 tab 列表已是新纹理，
        //   但缓存里存着旧纹理 ⇒ **一直显示旧的，直到客户端重启**（面板每 2 秒刷新名单也没用，
        //   因为皮肤根本不从名单里取）。
        //   现在每次渲染都以 tab 列表为准并**回写缓存 / 本地 PNG** ⇒ 在线玩家的皮肤变化下一帧就生效。
        //   tab 查询只是一次 map 查找，开销可以忽略。
        //
        // ⚠ **默认皮肤不能落缓存**：tab 条目刚建/皮肤还没加载时 texture 可能是 Steve/Alex，
        //   写进 cache 就永远默认了。
        val handler = client.networkHandler
        handler?.getPlayerListEntry(uuid)?.skinTextures?.texture()?.let { tex ->
            if (tex != DEFAULT_WIDE && tex != DEFAULT_SLIM) {
                cache[uuid] = tex
                rememberSkin(uuid, tex, client)
                return tex
            }
        }
        // 1b) UUID 对不上时按**名字**再查一次 tab 列表：正版服务器 + 离线登录模组（EasyAuth 等）
        //     可能让服务端实体的 UUID 与客户端 tab 条目的 UUID 不同（离线注册玩家尤其明显），
        //     只按 UUID 查会落到 Mojang 异步拉取，离线 UUID 查不到 ⇒ 错误显示默认 Steve；
        //     而 tab 列表里其实有这名玩家的正确皮肤（世界里也显示正常）。按名字兜底即可。
        handler?.getPlayerListEntry(name)?.skinTextures?.texture()?.let { tex ->
            if (tex != DEFAULT_WIDE && tex != DEFAULT_SLIM) {
                cache[uuid] = tex
                rememberSkin(uuid, tex, client)
                return tex
            }
        }

        // 2) **服务端脸档案**（首选兜底，2026-11-30）：只要该玩家在服务端上报过脸，
        //    任何客户端都能显示（不依赖本地历史）—— 离线服的核心解法。
        PlayerFaceCache.textureFor(uuid)?.let { return it }

        // 3) 内存缓存
        cache[uuid]?.let { return it }

        // 4) 本地持久化缓存（在线时存下的整张皮肤；异步加载，下一帧生效）
        loadFromDiskAsync(uuid)

        // 5) 按需向服务端要脸（去重 + 60 秒冷却；没档案回空包）——
        //    服务端档案优先于本地缓存：同一玩家换过皮肤时，以服务端最新上报为准
        PlayerFaceCache.request(uuid)

        // 3) 兜底：Mojang 会话服务（只对正版 UUID 有效；离线服的 v3 UUID 查不到）
        val now = System.currentTimeMillis()
        val last = pending[uuid]
        if (last == null || now - last > RETRY_MS) {
            pending[uuid] = now
            try {
                client.skinProvider.fetchSkinTextures(GameProfile(uuid, name)).thenAccept { textures ->
                    val tex = textures?.texture()
                    // ⚠ 拉到的若是**默认皮肤**（没有皮肤的玩家 / 离线 UUID 查不到），
                    //   不能当真实纹理缓存 —— 否则又回到「永远是 Steve」的老毛病
                    if (tex != null && tex != DEFAULT_WIDE && tex != DEFAULT_SLIM) {
                        cache[uuid] = tex
                        pending.remove(uuid)
                        rememberSkin(uuid, tex, client)
                    }
                }
            } catch (_: Throwable) {
                // 拉取失败：保留 pending 时间戳，冷却后再试
            }
        }

        return DEFAULT_WIDE
    }

    /**
     * 把真实皮肤纹理**存到本地**（离线后唯一来源）。
     * 只在纹理变化时写盘（换皮肤后 Identifier 变 ⇒ 重新存）；像素副本在主线程取，写盘在后台。
     */
    private fun rememberSkin(uuid: UUID, tex: Identifier, client: MinecraftClient) {
        if (savedTex[uuid] == tex) return
        savedTex[uuid] = tex
        val image = runCatching {
            (client.textureManager.getTexture(tex) as? NativeImageBackedTexture)?.image
        }.getOrNull() ?: run {
            savedTex.remove(uuid) // 纹理类型不对（不是本地 PNG 纹理）：下次再试
            return
        }
        val pixels = runCatching { image.copyPixelsRgba() }.getOrNull() ?: run {
            savedTex.remove(uuid)
            return
        }
        val w = image.width
        val h = image.height
        Thread({
            try {
                val buffered = abgrToBufferedArgb(pixels, w, h)
                val dir = skinsDir()
                dir.mkdirs()
                // 先写临时文件再替换（Windows 上 renameTo 目标存在会失败 ⇒ 先删旧的）
                val tmp = File(dir, "$uuid.png.tmp")
                ImageIO.write(buffered, "png", tmp)
                val target = skinFile(uuid)
                if (target.exists() && !target.delete()) {
                    tmp.delete()
                    return@Thread
                }
                if (!tmp.renameTo(target)) tmp.delete()
            } catch (_: Throwable) {
                savedTex.remove(uuid) // 存盘失败：允许下次命中时重试
            }
        }, "cobblemarket-skin-save").apply { isDaemon = true }.start()
    }

    /** 异步读本地 PNG → 注册纹理 → 写内存缓存（下一帧头像就生效了） */
    private fun loadFromDiskAsync(uuid: UUID) {
        if (diskMiss.contains(uuid)) return
        if (!loading.add(uuid)) return
        val file = skinFile(uuid)
        if (!file.isFile) {
            loading.remove(uuid)
            diskMiss.add(uuid)
            return
        }
        Thread({
            var buffered: BufferedImage? = null
            try {
                buffered = ImageIO.read(file)
            } catch (_: Throwable) {
            }
            val native: NativeImage? = buffered?.let {
                runCatching { PhotoImageCodec.toNativeImage(it) }.getOrNull()
            }
            MinecraftClient.getInstance().execute {
                loading.remove(uuid)
                if (native == null) {
                    diskMiss.add(uuid) // 坏文件：本次会话别再试
                    return@execute
                }
                val id = Identifier.of("cobblemarket", "skins/$uuid")
                MinecraftClient.getInstance().textureManager.registerTexture(
                    id, NativeImageBackedTexture(native)
                )
                cache[uuid] = id
            }
        }, "cobblemarket-skin-load").apply { isDaemon = true }.start()
    }

    /**
     * `NativeImage.copyPixelsRgba()` 的 ABGR 打包 → BufferedImage（TYPE_INT_ARGB，**保留透明**——
     * 皮肤 PNG 的未使用区域是透明的，不能用 `PhotoImageCodec.nativeToBufferedRgb` 那种丢 alpha 的版本）。
     */
    private fun abgrToBufferedArgb(pixels: IntArray, w: Int, h: Int): BufferedImage {
        val argb = IntArray(w * h)
        for (i in argb.indices) {
            val v = pixels[i]
            val a = (v ushr 24) and 0xFF
            val r = v and 0xFF
            val g = (v ushr 8) and 0xFF
            val b = (v ushr 16) and 0xFF
            argb[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, w, h, argb, 0, w)
        return img
    }
}
