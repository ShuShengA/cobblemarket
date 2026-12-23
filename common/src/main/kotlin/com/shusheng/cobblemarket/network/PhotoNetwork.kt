package com.shusheng.cobblemarket.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.currency.CurrencyService
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.currency.PointsAuditLogger
import com.shusheng.cobblemarket.event.TransactionCategory
import com.shusheng.cobblemarket.event.TransactionHistory
import com.shusheng.cobblemarket.event.TransactionRecord
import com.shusheng.cobblemarket.event.TransactionType
import com.shusheng.cobblemarket.market.BanState
import com.shusheng.cobblemarket.platform.configDir
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import com.shusheng.cobblemarket.util.PlayerNameText
import com.shusheng.cobblemarket.util.RequestThrottle
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.text.ClickEvent
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import java.io.File
import java.util.UUID

/** 照片 id 字符串上限（UUID 为 36） */
private const val PHOTO_ID_MAX_LENGTH = 40

/** 照片名字长度上限（服务端截断；留空时聊天里回退成「照片」/ "Photo"） */
private const val PHOTO_NAME_MAX_LENGTH = 32

/** 名字在协议里的读取上限（比实际长一点，防解码期无界字符串） */
private const val PHOTO_NAME_PACKET_MAX = 64

// ── C2S：上传一张照片 ──

/**
 * 客户端把**已经裁剪、缩放、压缩好的 JPEG 字节**发上来（相框内框比例、宽 1280 起步，≤256KB）。
 *
 * ⚠ 读端带最大长度 —— 防止恶意客户端发一个超大长度让服务端分配巨量内存。
 * ⚠ 用普通 class 而非 data class：`byte[]` 的 equals/hashCode 是引用比较，data class 会误导。
 */
class UploadPhotoPayload(
    val bytes: ByteArray,
    /** 照片名字（玩家在确认界面填，可留空）；服务端会清洗与截断 */
    val name: String,
    /** 是否随照片分享拍摄位置（确认界面的位置按钮选中） */
    val locationEnabled: Boolean,
    /** 拍摄位置（[locationEnabled] 为 false 时忽略） */
    val x: Int,
    val y: Int,
    val z: Int,
    /**
     * **署名者 uuid**（空串 = 这张照片不署名）。
     *
     * ⚠ 客户端声明**不可信**：服务端按内容哈希登记为准（见 [PhotoSignatureLedger]）——
     * 只有「首次由本人带署名上传」才会真正登记；之后别人改声明也改不掉归属。
     */
    val signatureUuid: String = "",
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<UploadPhotoPayload>(CobbleMarket.id("upload_photo"))
        private const val SIG_UUID_MAX = 40
        val CODEC: PacketCodec<PacketByteBuf, UploadPhotoPayload> = PacketCodec.of(
            { p, b ->
                b.writeByteArray(p.bytes)
                b.writeString(p.name, PHOTO_NAME_PACKET_MAX)
                b.writeBoolean(p.locationEnabled)
                b.writeInt(p.x)
                b.writeInt(p.y)
                b.writeInt(p.z)
                b.writeString(p.signatureUuid, SIG_UUID_MAX)
            },
            // +1：超限的包也要能读出来再统一走「过大」的失败提示（而不是解码期断连）
            { b ->
                UploadPhotoPayload(
                    b.readByteArray(PhotoNetwork.MAX_PHOTO_BYTES + 1),
                    b.readString(PHOTO_NAME_PACKET_MAX),
                    b.readBoolean(),
                    b.readInt(),
                    b.readInt(),
                    b.readInt(),
                    b.readString(SIG_UUID_MAX)
                )
            }
        )
    }
}

// ── C2S：请求一张照片（聊天悬停时发） ──

data class RequestPhotoPayload(val photoId: String) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RequestPhotoPayload>(CobbleMarket.id("request_photo"))
        val CODEC: PacketCodec<PacketByteBuf, RequestPhotoPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.photoId, PHOTO_ID_MAX_LENGTH) },
            { b -> RequestPhotoPayload(b.readString(PHOTO_ID_MAX_LENGTH)) }
        )
    }
}

// ── C2S：给聊天里的一张照片打赏（2026-11-25） ──

/**
 * 打赏即玩家间的钱款转移：服务端按**照片文件名里的上传者**找收款人（客户端伪造不了），
 * 转账走 [CurrencyService]（与市场同一条门面），记录进交易历史 / RP 审计账本。
 *
 * [currency] 是币种名（`PRIMARY` / `POINTS`）—— 用 [MarketCurrency.fromRequest] **严格**校验，
 * 非法值直接拒绝（别拿容错版当默认值用）。
 */
class TipPhotoPayload(
    val photoId: String,
    val amount: Long,
    val currency: String,
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<TipPhotoPayload>(CobbleMarket.id("tip_photo"))
        private const val CURRENCY_MAX = 16
        val CODEC: PacketCodec<PacketByteBuf, TipPhotoPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.photoId, PHOTO_ID_MAX_LENGTH)
                b.writeLong(p.amount)
                b.writeString(p.currency, CURRENCY_MAX)
            },
            { b ->
                TipPhotoPayload(
                    b.readString(PHOTO_ID_MAX_LENGTH),
                    b.readLong(),
                    b.readString(CURRENCY_MAX)
                )
            }
        )
    }
}

// ── C2S / S2C：照片累计打赏（相册详情左上角；2026-11-25） ──

/**
 * 查一张照片的**累计打赏**（主货币 + RP）。
 *
 * [contentHash] = 照片内容的 SHA-256 —— 相册索引里已有同一算法算出的值
 * （同一张照片反复展示 / 照片被清理后重建都指向同一个键，见 [PhotoTipLedger]）。
 */
class RequestPhotoTipsPayload(val contentHash: String) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RequestPhotoTipsPayload>(CobbleMarket.id("request_photo_tips"))
        private const val HASH_MAX = 64
        val CODEC: PacketCodec<PacketByteBuf, RequestPhotoTipsPayload> = PacketCodec.of(
            { p, b -> b.writeString(p.contentHash, HASH_MAX) },
            { b -> RequestPhotoTipsPayload(b.readString(HASH_MAX)) }
        )
    }
}

class PhotoTipsPayload(
    val contentHash: String,
    /** 主货币累计（普通货币在前） */
    val primary: Long,
    /** RP 累计 */
    val points: Long,
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<PhotoTipsPayload>(CobbleMarket.id("photo_tips"))
        private const val HASH_MAX = 64
        val CODEC: PacketCodec<PacketByteBuf, PhotoTipsPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.contentHash, HASH_MAX)
                b.writeLong(p.primary)
                b.writeLong(p.points)
            },
            { b ->
                PhotoTipsPayload(
                    b.readString(HASH_MAX),
                    b.readLong(),
                    b.readLong()
                )
            }
        )
    }
}

// ── S2C：照片数据（客户端解码成动态纹理后画进相框） ──

/**
 * [bytes] 为空 = 照片不存在（被清理 / 服务端重启后丢失 / 伪造 id）——
 * 客户端据此画空相框 + 「照片已失效」，而不是一直等待。
 */
class PhotoDataPayload(
    val photoId: String,
    val bytes: ByteArray,
    /** 署名者 uuid（空串 = 无署名）；客户端据此在照片左上角画头像 + 名字 */
    val signatureUuid: String = "",
    /** 署名者名字快照（空串 = 无署名；改名后照片上仍显示拍摄时的名字，归属看 uuid） */
    val signatureName: String = "",
    /** 照片名字（空 = 没起名）：收藏进本地相册时作为条目名字 */
    val name: String = "",
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<PhotoDataPayload>(CobbleMarket.id("photo_data"))
        private const val SIG_UUID_MAX = 40
        private const val SIG_NAME_MAX = 64
        private const val PHOTO_DATA_NAME_MAX = PHOTO_NAME_PACKET_MAX
        val CODEC: PacketCodec<PacketByteBuf, PhotoDataPayload> = PacketCodec.of(
            { p, b ->
                b.writeString(p.photoId, PHOTO_ID_MAX_LENGTH)
                b.writeByteArray(p.bytes)
                b.writeString(p.signatureUuid, SIG_UUID_MAX)
                b.writeString(p.signatureName, SIG_NAME_MAX)
                b.writeString(p.name, PHOTO_DATA_NAME_MAX)
            },
            { b ->
                PhotoDataPayload(
                    b.readString(PHOTO_ID_MAX_LENGTH),
                    b.readByteArray(PhotoNetwork.MAX_PHOTO_BYTES),
                    b.readString(SIG_UUID_MAX),
                    b.readString(SIG_NAME_MAX),
                    b.readString(PHOTO_DATA_NAME_MAX)
                )
            }
        )
    }
}

/**
 * **照片分享**（2026-11-20）：玩家在快速功能界面点相机按钮拍下当前画面，
 * 确认后发到全服聊天；其他玩家在聊天里悬停那条播报即可看到相框里的照片。
 *
 * 与精灵 / 物品展示的关系：
 * - **照片算「展示」**（用户 2026-11-20 定）⇒ 共用 [CobbleMarketConfig.shareEnabled] 开关；
 *   冷却自 2026-12-24 起**独立**：[CobbleMarketConfig.photoCooldownSeconds] + 自己的节流 key `photo_share`
 *   （此前与精灵 / 物品 / ID 卡展示共用 shareCooldownSeconds / key `share`、互相占用）
 * - ⚠ 照片**打赏**仍与普通展示共用 `shareCooldownSeconds` / key `share`（只拆了照片展示）
 * - 数据不走聊天消息本身：消息只挂一个 `/cobblemarket photo <id>` 的 clickEvent 供客户端识别，
 *   照片字节由客户端悬停时按需向服务端请求（与拍卖 / 分享大图同一条路）
 *
 * ⚠ 照片是**玩家生成内容**：服务端只校验「是合法大小范围内的 JPEG」与冷却，内容本身由服主开关负责。
 *   文件统一放 `config/cobblemarket/photos/`，文件名 `<照片id>_<上传者id>.jpg`；
 *   请求时用照片 id 前缀匹配（id 经过 UUID 解析，不会成为路径）。
 *
 * 坐标元数据（2026-11-21）：玩家开启「分享拍摄位置」时，坐标**另存**为同名 sidecar
 * `<照片id>_<上传者id>.json`（`{"x":…,"y":…,"z":…}`），不烧进照片像素 ——
 * 以后相册要显示坐标时从这里读，可以选择加 / 不加。老照片没有 sidecar = 没有坐标。
 */
object PhotoNetwork {

    /** 单张照片字节上限（客户端 1280 宽 JPEG 自适应压缩到 256KB 内） */
    const val MAX_PHOTO_BYTES = 256 * 1024

    /** 照片宽高上限（防止恶意客户端塞一张超大解压图；客户端预览也会再限一次） */
    private const val MAX_SIDE = 2048

    /** MC 世界坐标范围（±30,000,000）—— 分享位置时把坐标夹在这里 */
    private const val MAX_COORD = 30_000_000

    /** 照片保留时长：聊天记录里的照片长期可看，但也不能无限堆 */
    private const val TTL_MS = 7L * 24 * 60 * 60 * 1000

    /** 全服最多保留多少张 */
    private const val GLOBAL_MAX = 500

    /** 每个玩家最多保留多少张（超出删该玩家最旧的） */
    private const val PER_PLAYER_MAX = 20

    /**
     * ⚠⚠ **S2C 是两步注册，缺一不可**（项目为此栽过两次）：
     * 1. 这里的 `registerS2CType` —— 漏了**客户端启动即崩**
     * 2. 客户端 `CobbleMarketClient` 里的 `registerS2C` —— 漏了**静默无反应**
     * ⚠ NeoForge 不显形（playToClient 自带类型注册）—— 别拿 NeoForge 跑通当没问题。
     */
    fun register() {
        // 预热两个追加式账本（署名 / 累计打赏）：启动时读盘 + 压缩，
        // 避免懒加载落在第一次上传/打赏上，也保证压缩只发生在启动阶段
        PhotoSignatureLedger.warmUp()
        PhotoTipLedger.warmUp()

        registerS2CType(PhotoDataPayload.ID, PhotoDataPayload.CODEC)
        registerS2CType(PhotoTipsPayload.ID, PhotoTipsPayload.CODEC)

        // ⚠ C2S 必须写在本函数体内：插到别处会编译通过但永不注册，第一次发包直接断连
        registerC2S(UploadPhotoPayload.ID, UploadPhotoPayload.CODEC) { payload, player ->
            val server = player.server
            server.execute {
                // 封禁拦截（与上架同口径）：被封禁的玩家不能再往聊天发新照片展示 ——
                // 照片被人打赏会带来收入，发新照片属于新的交易入口
                val banNow = System.currentTimeMillis()
                BanState.get(server).getBanInfo(player.uuid, banNow)?.let { info ->
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, BanState.noticeText(info.expiresAt, info.reason, banNow))
                    )
                    return@execute
                }
                if (!CobbleMarketConfig.shareEnabled) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.share.disabled")))
                    return@execute
                }
                // 拍照 / 相册**总开关**（2026-11-29）：关闭时客户端已隐藏相机 + 相册入口，
                // 这里再兜一层（防旧客户端 / 改包）—— 连拍照都没有，自然不能再上传
                if (!CobbleMarketConfig.photoCaptureEnabled) {
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.photo.capture_disabled"))
                    )
                    return@execute
                }
                // 照片子开关：客户端会提前把按钮置灰，这里再兜一层（防旧客户端 / 改包）
                if (!CobbleMarketConfig.photoEnabled) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.photo.disabled")))
                    return@execute
                }
                // 照片展示**独立冷却**（2026-12-24，用户定）：photoCooldownSeconds + 自己的节流 key ——
                // 不与精灵 / 物品 / ID 卡展示（shareCooldownSeconds / key `share`）互相占用
                val cooldownMs = CobbleMarketConfig.photoCooldownSeconds.coerceIn(1, 3600) * 1000L
                if (!RequestThrottle.allow(player.uuid, "photo_share", cooldownMs)) {
                    // 括号里给**剩余**秒数（动态），不是配置值 —— 不然玩家以为还要等满额
                    val remain = RequestThrottle.remainingSeconds(player.uuid, "photo_share", cooldownMs)
                    sendToPlayer(
                        player,
                        MarketResultPayload(false, Text.translatable("cobblemarket.share.cooldown", remain))
                    )
                    return@execute
                }
                if (!isValidPhotoJpeg(payload.bytes)) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.photo.invalid")))
                    return@execute
                }
                val photoId = UUID.randomUUID()
                val written = runCatching {
                    photosDir().mkdirs()
                    photoFile(photoId, player.uuid).apply {
                        writeBytes(payload.bytes)
                        // 索引登记：之后按 id 找文件 O(1)，不用再扫目录
                        photoFileIndex[photoId.toString()] = this
                    }
                }.isSuccess
                if (!written) {
                    sendToPlayer(player, MarketResultPayload(false, Text.translatable("cobblemarket.photo.failed")))
                    return@execute
                }
                cleanupPhotos()
                // 坐标只用于显示，服务端夹到 MC 世界坐标范围内（防离谱数字占屏）
                val location = if (payload.locationEnabled) {
                    Triple(
                        payload.x.coerceIn(-MAX_COORD, MAX_COORD),
                        payload.y.coerceIn(-MAX_COORD, MAX_COORD),
                        payload.z.coerceIn(-MAX_COORD, MAX_COORD)
                    )
                } else {
                    null
                }
                val photoName = sanitizePhotoName(payload.name)
                // 内容哈希：打赏累计 / 署名登记都按它当跨上传的身份（见 PhotoTipLedger / PhotoSignatureLedger）。
                // 上传时算一次写进 meta，之后打赏直接读 meta、不用再读照片字节
                val contentHash = PhotoTipLedger.sha256Hex(payload.bytes)
                // 署名：**以服务端登记为准**（客户端声明只在"首次由本人上传"时用于登记，
                // 收藏者改声明也改不掉归属，见 PhotoSignatureLedger）
                val declaredSig = runCatching { UUID.fromString(payload.signatureUuid) }.getOrNull()
                val signature = resolveSignatureRegistration(contentHash, player, declaredSig)
                // 元数据（名字 / 所有者名 / 可选坐标 / 署名）：打赏播报按名字显示，写失败不影响发送
                writePhotoMeta(
                    photoId, player.uuid, player.name.string, photoName, location,
                    contentHash, signature
                )
                val message = photoMessage(player, photoId, photoName, location)
                server.playerManager.playerList.forEach { it.sendMessage(message) }
                sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.photo.sent")))
            }
        }

        // 读请求：与其余悬停预览同一套限流（客户端有 550ms 让路，被拒静默即可）
        registerC2S(RequestPhotoPayload.ID, RequestPhotoPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allow(player.uuid, "photo_read", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            val server = player.server
            server.execute {
                // id 必须是合法 UUID —— 这是路径安全的前提（文件名前缀匹配）
                val id = runCatching { UUID.fromString(payload.photoId) }.getOrNull() ?: return@execute
                val file = findPhotoFile(id)
                val bytes = file?.let { runCatching { it.readBytes() }.getOrNull() } ?: ByteArray(0)
                val meta = file?.let { readPhotoMeta(it) }
                // 署名随照片下发（客户端在照片左上角画头像 + 名字）；老照片没有 = 无署名。
                // 名字也一并下发：聊天里「收藏」进本地相册时作为条目名
                sendToPlayer(
                    player,
                    PhotoDataPayload(
                        id.toString(), bytes,
                        meta?.get("sigUuid")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        meta?.get("sigName")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        meta?.get("name")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    )
                )
            }
        }

        // 打赏：给聊天里的照片打钱（2026-11-25）。转账全走 CurrencyService（与市场同一套门面）
        registerC2S(TipPhotoPayload.ID, TipPhotoPayload.CODEC) { payload, player ->
            val server = player.server
            server.execute { handlePhotoTip(server, player, payload) }
        }

        // 相册详情：查这张照片的累计打赏（按内容哈希 + 本人名下的键，见 PhotoTipLedger）
        registerC2S(RequestPhotoTipsPayload.ID, RequestPhotoTipsPayload.CODEC) { payload, player ->
            if (!RequestThrottle.allow(player.uuid, "photo_tips", RequestThrottle.READ_INTERVAL_MS)) {
                return@registerC2S
            }
            val server = player.server
            server.execute {
                val totals = PhotoTipLedger.get(player.uuid, payload.contentHash)
                sendToPlayer(player, PhotoTipsPayload(payload.contentHash, totals.primary, totals.points))
            }
        }
    }

    /** 单笔打赏上限 —— 主货币后端是 Int 口径，这里给一个明确上限（也防误输入一大串 9） */
    private const val MAX_TIP_AMOUNT = 999_999_999L

    /**
     * 打赏一张聊天里的照片：
     * 校验照片 / 所有者 → 扣款 → `creditSeller` 入账（主货币进待领余额、RP 直接到账，离线也能收）
     * → 交易历史（一条记录带双方）+ RP 审计（钱的铁律）→ 全服播报。
     *
     * ⚠ 冷却与「展示」共用同一个 `share` 计时（用户 2026-11-25 定，配置名已改成展示/打赏冷却）。
     * ⚠ RP 打赏需要 `pointsEnabled` 与 `pointsMarketEnabled` 两个开关都开（玩家间 RP 交易）。
     */
    private fun handlePhotoTip(server: MinecraftServer, player: ServerPlayerEntity, payload: TipPhotoPayload) {
        fun fail(key: String, vararg args: Any) =
            sendToPlayer(player, MarketResultPayload(false, Text.translatable(key, *args)))

        // 封禁拦截（打赏者侧，与市场买 / 上架同口径）：被封禁的玩家不能打赏别人
        val banNow = System.currentTimeMillis()
        BanState.get(server).getBanInfo(player.uuid, banNow)?.let { info ->
            sendToPlayer(player, MarketResultPayload(false, BanState.noticeText(info.expiresAt, info.reason, banNow)))
            return
        }
        if (!CobbleMarketConfig.shareEnabled || !CobbleMarketConfig.photoEnabled) {
            fail("cobblemarket.photo.disabled")
            return
        }
        val currency = MarketCurrency.fromRequest(payload.currency)
            ?: return fail("cobblemarket.photo.invalid")
        if (currency == MarketCurrency.POINTS &&
            (!CobbleMarketConfig.pointsEnabled || !CobbleMarketConfig.pointsMarketEnabled)
        ) {
            return fail("cobblemarket.tip.points_disabled")
        }
        val amount = payload.amount
        if (amount < 1 || amount > MAX_TIP_AMOUNT) return fail("cobblemarket.photo.invalid")
        val photoId = runCatching { UUID.fromString(payload.photoId) }.getOrNull()
            ?: return fail("cobblemarket.photo.invalid")
        val file = findPhotoFile(photoId) ?: return fail("cobblemarket.photo.expired")
        val meta = readPhotoMeta(file)
        // 上传者 = 文件名 `<id>_<uploader>.<ext>` 里的那段（落盘时写的，客户端伪造不了）
        val uploader = runCatching {
            UUID.fromString(file.name.removePrefix("${photoId}_").substringBeforeLast('.'))
        }.getOrNull() ?: return fail("cobblemarket.photo.expired")
        // **收款人 = 署名者**（上传时由服务端登记后写进 meta 的，客户端改不了）；
        // 无署名的照片归上传者 —— 收藏别人的署名照片再展示，打赏仍进原拍摄者口袋
        val owner = meta?.get("sigUuid")?.takeIf { !it.isJsonNull }?.asString
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: uploader
        if (owner == player.uuid) return fail("cobblemarket.tip.self")
        // 封禁拦截（被打赏者侧，用户 2026-11-25 拍板）：**先展示、后封禁**的照片也不能再收打赏 ——
        // 封禁 = 停止一切收入（照片在聊天记录里还看得到，只是打赏被拒）。
        // ⚠ 比「已有挂单仍可被买」更严，是有意的不对称：那张挂单到期就结束，照片播报会一直留在聊天里
        BanState.get(server).getBanInfo(owner, banNow)?.let {
            return fail("cobblemarket.tip.owner_banned")
        }
        // 打赏仍与精灵 / 物品 / ID 卡展示共用 shareCooldownSeconds（key `share`）——
        // 只把**照片展示**（发到聊天）拆成独立冷却（photoCooldownSeconds / key `photo_share`）
        val cooldownMs = CobbleMarketConfig.shareCooldownSeconds.coerceIn(1, 3600) * 1000L
        if (!RequestThrottle.allow(player.uuid, "share", cooldownMs)) {
            // 括号里给**剩余**秒数（动态）
            return fail("cobblemarket.share.cooldown", RequestThrottle.remainingSeconds(player.uuid, "share", cooldownMs))
        }
        if (!CurrencyService.remove(player, currency, amount)) {
            return fail("cobblemarket.tip.insufficient")
        }
        CurrencyService.creditSeller(server, owner, currency, amount)
        // 累计打赏：按「内容哈希 + 收款人」记账（相册详情读取）——
        // 同一张照片反复展示（每次上传都是新 id、7 天后文件还会被清理）也累加到同一笔。
        // 哈希走 meta 缓存（上传时已写），不重复读照片字节；老照片现算一次并回写
        photoContentHash(file, meta)?.let { hash ->
            PhotoTipLedger.add(owner, hash, currency, amount)
            // 收到过打赏即**锁定署名**：拍摄者本人也不能再取消（用户 2026-11-25 拍板），
            // 收藏者的副本从此永远归原拍摄者
            PhotoSignatureLedger.lock(hash)
        }

        val photoName = meta?.get("name")?.takeIf { !it.isJsonNull }?.asString ?: ""
        // 收款人名字：署名快照优先（有署名的照片钱给的是署名者，不是上传者）
        val ownerName = meta?.get("sigName")?.takeIf { !it.isJsonNull }?.asString
            ?.takeIf { it.isNotBlank() }
            ?: server.playerManager.getPlayer(owner)?.name?.string.orEmpty()
        val location = runCatching {
            Triple(meta!!.get("x").asInt, meta.get("y").asInt, meta.get("z").asInt)
        }.getOrNull()

        // 交易历史：一条记录带双方（seller = 被打赏者、buyer = 打赏者，与买卖一致：buyer 付钱）；
        // 打赏者 / 被打赏者的个人历史都按 UUID 命中，全部交易历史里一行显示双方
        TransactionHistory.get(server).addRecord(
            TransactionRecord(
                timestamp = System.currentTimeMillis(),
                type = TransactionType.TIP,
                category = TransactionCategory.PHOTO,
                sellerUuid = owner,
                sellerName = ownerName,
                buyerUuid = player.uuid,
                buyerName = player.name.string,
                species = photoName,
                price = amount.toInt(),
                fee = 0,
                detail = "photo:$photoId",
                currency = currency,
            )
        )
        // RP 铁律：每一笔变动都进审计账本（打赏方一笔消费、被打赏方一笔收入）
        if (currency == MarketCurrency.POINTS) {
            PointsAuditLogger.logMarketTrade(
                server,
                player.uuid, player.name.string,
                owner, ownerName.ifEmpty { "?" },
                amount, amount,
                "照片打赏 $photoId", "Photo tip $photoId"
            )
        }

        val message = tipMessage(player, photoId, photoName, location, amount, currency)
        server.playerManager.playerList.forEach { it.sendMessage(message) }
        sendToPlayer(player, MarketResultPayload(true, Text.translatable("cobblemarket.tip.sent")))
    }

    /** 打赏播报：`[打赏] <玩家名> 打赏了 [<照片名>] <金额+单位>`；照片名挂同一个照片链接（点/悬停看照片） */
    private fun tipMessage(
        tipper: ServerPlayerEntity,
        photoId: UUID,
        name: String,
        location: Triple<Int, Int, Int>?,
        amount: Long,
        currency: MarketCurrency,
    ): Text {
        val linkText = if (name.isEmpty()) {
            Text.translatable("cobblemarket.chat.photo_link")
        } else {
            Text.literal(name)
        }
        val command = if (location != null) {
            "/cobblemarket photo $photoId ${location.first} ${location.second} ${location.third}"
        } else {
            "/cobblemarket photo $photoId"
        }
        val link = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            .append(linkText.formatted(Formatting.GOLD))
            .append(Text.literal("]").formatted(Formatting.GRAY))
            .styled { it.withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, command)) }
        return Text.translatable("cobblemarket.chat.tip_prefix").formatted(Formatting.GOLD)
            .append(" ")
            .append(
                Text.translatable(
                    "cobblemarket.chat.tip_announce",
                    PlayerNameText.of(tipper.name.string),
                    link,
                    CurrencyService.amountText(amount, currency)
                ).formatted(Formatting.BLUE)
            )
    }

    /** 照片目录：`config/cobblemarket/photos/`（与其余运行数据同级，不随存档走） */
    private fun photosDir(): File = configDir().resolve("cobblemarket/photos").toFile()

    /** 文件名 = `<照片id>_<上传者id>.jpg`；上传者 id 用于「每人最多 N 张」的清理 */
    private fun photoFile(photoId: UUID, owner: UUID): File =
        File(photosDir(), "${photoId}_${owner}.jpg")

    /**
     * 照片 id → 文件的内存索引（2026-11-26）：
     *
     * 之前每次悬停看照片都要 `listFiles` 扫一遍整个照片目录（最多 500 个文件、每个都 stat），
     * 悬停请求虽然限流，但全服并发悬停时是主线程的固定开销。现在：
     * - 上传时登记；清理时移除
     * - 未命中（重启后的首次 / 索引被清）才扫描一次目录，结果入索引
     * - 文件被外部删掉时 `isFile` 检查会失效 → 移除索引并重新扫描兜底
     *
     * ⚠ 所有访问都在服务端主线程（上传 / 请求 / 清理 handler 都在 `server.execute` 里），
     *   用普通 `HashMap` 即可；万一将来有跨线程调用，换 ConcurrentHashMap。
     */
    private val photoFileIndex = HashMap<String, File>()

    /**
     * 按照片 id 前缀找文件（id 已校验为 UUID，不会成为路径穿越；兼容早期测试留下的 .png）。
     * ⚠ **必须只认图片扩展名** —— 同名 `.json` 是元数据，当照片字节读回来客户端会解码失败。
     */
    private fun findPhotoFile(photoId: UUID): File? {
        val key = photoId.toString()
        photoFileIndex[key]?.let { cached ->
            if (cached.isFile) return cached
            photoFileIndex.remove(key)   // 被外部删掉了：失效后重新扫描
        }
        val found = photosDir()
            .listFiles { _, name ->
                name.startsWith("${key}_") && (name.endsWith(".jpg") || name.endsWith(".png"))
            }
            ?.firstOrNull() ?: return null
        photoFileIndex[key] = found
        return found
    }

    /** 从照片文件名里取 id（`<id>_<owner>.jpg` → `<id>`），用于清理索引 */
    private fun photoIdOfFileName(name: String): String = name.substringBefore('_')

    private fun readPhoto(photoId: UUID): ByteArray {
        val file = findPhotoFile(photoId) ?: return ByteArray(0)
        return runCatching { file.readBytes() }.getOrElse { ByteArray(0) }
    }

    /** 读照片元数据（名字 / 所有者名 / 可选坐标）；文件不存在或损坏返回 null（打赏时按兜底处理） */
    private fun readPhotoMeta(image: File): JsonObject? = runCatching {
        val meta = metaFileFor(image)
        if (!meta.isFile) return@runCatching null
        JsonParser.parseString(meta.readText()).asJsonObject
    }.getOrNull()

    /** 与照片同名的坐标元数据文件：`<照片id>_<上传者id>.json` */
    private fun photoMetaFile(photoId: UUID, owner: UUID): File =
        File(photosDir(), "${photoId}_${owner}.json")

    /** 照片文件对应的 sidecar（`xxx.jpg` → `xxx.json`） */
    private fun metaFileFor(image: File): File =
        File(image.parentFile, image.name.substringBeforeLast('.') + ".json")

    /**
     * 写照片元数据：**名字 / 所有者名**（打赏播报要用）+ 可选坐标（仅玩家开启「分享拍摄位置」时）
     * + 照片内容的 SHA-256（累计打赏的跨上传身份，见 [PhotoTipLedger]）。
     * 失败只 warn：元数据是附加信息，不能挡住照片发送。老照片没有元数据 ⇒ 播报回退「照片」。
     *
     * ⚠ [contentHash] 是**追加**的字段：老照片的 meta 里没有它，打赏时现算并回写
     *   （[backfillPhotoMetaHash]），旧版本读 meta 时忽略这个字段 —— 数据层「只增不改」。
     */
    private fun writePhotoMeta(
        photoId: UUID,
        owner: UUID,
        ownerName: String,
        name: String,
        location: Triple<Int, Int, Int>?,
        contentHash: String? = null,
        signature: PhotoSignatureLedger.Entry? = null,
    ) {
        runCatching {
            val meta = JsonObject().apply {
                addProperty("name", name)
                addProperty("owner", ownerName)
                location?.let {
                    addProperty("x", it.first)
                    addProperty("y", it.second)
                    addProperty("z", it.third)
                }
                contentHash?.let { addProperty("hash", it) }
                signature?.let {
                    addProperty("sigUuid", it.uuid.toString())
                    addProperty("sigName", it.name)
                }
            }
            photoMetaFile(photoId, owner).writeText(meta.toString())
        }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to write photo metadata for {}", photoId, it)
        }
    }

    /**
     * 解析这次上传**实际生效**的署名（服务端权威，见 [PhotoSignatureLedger]）。
     *
     * - 已有登记：一般以登记为准；唯一例外 = **登记本人** + **未锁定** + 声明去掉署名 → 撤销登记
     *   （照片变无主，谁展示谁收）；已锁定的照片，本人也撤销不了（用户 2026-11-25 拍板）
     * - 无登记：只有「上传者本人声明署名自己的 uuid」才登记 —— 防止 A 把照片署成 B
     * @return 生效的署名（null = 无主照片）
     */
    private fun resolveSignatureRegistration(
        contentHash: String,
        player: ServerPlayerEntity,
        declared: UUID?,
    ): PhotoSignatureLedger.Entry? {
        val existing = PhotoSignatureLedger.get(contentHash)
        if (existing != null) {
            if (!existing.locked && existing.uuid == player.uuid && declared == null) {
                PhotoSignatureLedger.revoke(contentHash, player.uuid)
                return null
            }
            return existing
        }
        if (declared != null && declared == player.uuid) {
            PhotoSignatureLedger.register(contentHash, player.uuid, player.name.string)
            return PhotoSignatureLedger.get(contentHash)
        }
        return null
    }

    /**
     * 打赏时取照片内容哈希：**优先读 meta 里上传时写好的**（不碰照片字节）；
     * 老照片（上传时还没有这个字段）现算一次并**回写 meta** —— 之后同一张照片打赏不再重算。
     */
    private fun photoContentHash(image: File, meta: JsonObject?): String? =
        meta?.get("hash")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
            ?: runCatching { image.readBytes() }.getOrNull()?.let { bytes ->
                PhotoTipLedger.sha256Hex(bytes).also { hash ->
                    runCatching {
                        val updated = readPhotoMeta(image) ?: JsonObject()
                        updated.addProperty("hash", hash)
                        metaFileFor(image).writeText(updated.toString())
                    }.onFailure {
                        CobbleMarket.LOGGER.warn(
                            "Failed to backfill photo content hash for {}: {}", image.name, it.message
                        )
                    }
                }
            }

    /** 删照片时连带删同名 sidecar（坐标元数据），并移除内存文件索引 */
    private fun deletePhotoWithMeta(file: File) {
        runCatching { file.delete() }
        runCatching { metaFileFor(file).delete() }
        photoFileIndex.remove(photoIdOfFileName(file.name))
    }

    /** 清掉没有对应图片的孤儿 sidecar（例如崩溃 / 手动删图留下） */
    private fun cleanupOrphanMeta() {
        val dir = photosDir()
        dir.listFiles { _, name -> name.endsWith(".json") }?.forEach { meta ->
            val base = meta.name.removeSuffix(".json")
            val hasImage = File(dir, "$base.jpg").exists() || File(dir, "$base.png").exists()
            if (!hasImage) runCatching { meta.delete() }
        }
    }

    /**
     * JPEG 校验：SOI 魔数 + SOF 段里的宽高。
     *
     * 服务端**不解码图片内容**（不需要 AWT / ImageIO），只看文件头 ——
     * 既挡住「根本不是 JPEG」的垃圾，也挡住解压后尺寸离谱的图（客户端解纹理时会再按 [MAX_SIDE] 检查一次）。
     */
    private fun isValidPhotoJpeg(bytes: ByteArray): Boolean {
        if (bytes.size < 24 || bytes.size > MAX_PHOTO_BYTES) return false
        // JPEG 以 FF D8 开头（FF D8 FF 的第三个字节是第一个段标记）
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return false
        val (width, height) = jpegDimensions(bytes) ?: return false
        return width in 1..MAX_SIDE && height in 1..MAX_SIDE
    }

    /**
     * 扫描 JPEG 的段结构，在 SOF 段里取宽高；损坏 / 找不到（例如流式 JPEG）返回 null。
     * ⚠ 碰到 SOS（0xDA）还没找到 SOF 就放弃 —— 后面是压缩数据，继续扫只会误判。
     */
    private fun jpegDimensions(bytes: ByteArray): Pair<Int, Int>? {
        var i = 2
        while (i + 3 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) {
                i++
                continue
            }
            // 跳过连续的 0xFF 填充字节
            var markerIndex = i + 1
            while (markerIndex < bytes.size && bytes[markerIndex] == 0xFF.toByte()) markerIndex++
            if (markerIndex >= bytes.size) return null
            val marker = bytes[markerIndex].toInt() and 0xFF

            // 无长度字段的标记
            if (marker == 0xD8 || marker == 0xD9 || marker in 0xD0..0xD7) {
                i = markerIndex + 1
                continue
            }
            if (markerIndex + 2 >= bytes.size) return null
            val length = ((bytes[markerIndex + 1].toInt() and 0xFF) shl 8) or
                (bytes[markerIndex + 2].toInt() and 0xFF)
            if (length < 2) return null

            // SOF0..SOF15（排除 DHT=0xC4 / JPG=0xC8 / DAC=0xCC）
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof) {
                if (markerIndex + 7 >= bytes.size) return null
                val height = ((bytes[markerIndex + 4].toInt() and 0xFF) shl 8) or
                    (bytes[markerIndex + 5].toInt() and 0xFF)
                val width = ((bytes[markerIndex + 6].toInt() and 0xFF) shl 8) or
                    (bytes[markerIndex + 7].toInt() and 0xFF)
                return width to height
            }
            if (marker == 0xDA) return null
            i = markerIndex + 1 + length
        }
        return null
    }

    /**
     * 上传后顺带清理（上传是低频操作，不必起定时任务）：
     * ① 超过 [TTL_MS] 的；② 每人超过 [PER_PLAYER_MAX] 的最旧几张；③ 全服超过 [GLOBAL_MAX] 的最旧几张。
     */
    /** 上次执行清理的时刻：连续上传（多人同时发照片）时不必每次都扫一遍目录 */
    private var lastCleanupAt = 0L
    private const val CLEANUP_MIN_INTERVAL_MS = 30_000L

    private fun cleanupPhotos() {
        val now = System.currentTimeMillis()
        if (now - lastCleanupAt < CLEANUP_MIN_INTERVAL_MS) return
        lastCleanupAt = now
        val dir = photosDir()
        // 兼容早期测试留下的 .png；新文件一律 .jpg
        fun listPhotos(): List<File> =
            dir.listFiles { _, name -> name.endsWith(".jpg") || name.endsWith(".png") }
                ?.toList().orEmpty()

        listPhotos().filter { now - it.lastModified() > TTL_MS }
            .forEach { deletePhotoWithMeta(it) }

        listPhotos()
            .groupBy { it.name.substringBeforeLast('.').substringAfterLast('_') }
            .forEach { (_, files) ->
                if (files.size > PER_PLAYER_MAX) {
                    files.sortedBy { it.lastModified() }
                        .take(files.size - PER_PLAYER_MAX)
                        .forEach { deletePhotoWithMeta(it) }
                }
            }

        val remaining = listPhotos()
        if (remaining.size > GLOBAL_MAX) {
            remaining.sortedBy { it.lastModified() }
                .take(remaining.size - GLOBAL_MAX)
                .forEach { deletePhotoWithMeta(it) }
        }
        cleanupOrphanMeta()
    }

    /**
     * 照片名字清洗：去掉控制字符与 `§`（防聊天格式注入），截到 [PHOTO_NAME_MAX_LENGTH]。
     * 结果为空 ⇒ 聊天里回退成词条「照片」/ "Photo"。
     */
    private fun sanitizePhotoName(raw: String): String =
        raw.filter { !it.isISOControl() && it != '§' }.trim().take(PHOTO_NAME_MAX_LENGTH)

    /**
     * 全服播报：`[分享] <玩家名> 分享了 [<照片名字>]` —— **与精灵 / 物品分享播报同一套结构**
     * （2026-11-20 用户反馈旧格式「[照片] … [照片]」重复别扭）。
     * 名字留空时方括号里显示「照片」/ "Photo"（[cobblemarket.chat.photo_link]）。
     * 末尾那个链接挂 `/cobblemarket photo <id>` —— 客户端据此认出「鼠标下是哪个照片」，
     * 点击本身是客户端命令里的空分支（点了不做事，只做悬停）。
     */
    private fun photoMessage(
        player: ServerPlayerEntity,
        photoId: UUID,
        name: String,
        /** 启用「分享拍摄位置」时：坐标附在识别指令后面，客户端解析后画在照片右下角 */
        location: Triple<Int, Int, Int>?,
    ): Text {
        val linkText = if (name.isEmpty()) {
            Text.translatable("cobblemarket.chat.photo_link")
        } else {
            Text.literal(name)
        }
        // 客户端只拿这个 clickEvent 做识别（点击是空分支），坐标顺带传过去；
        // 坐标同时存了 sidecar（见 writePhotoMeta），聊天记录只是即时显示用的载体
        val command = if (location != null) {
            "/cobblemarket photo $photoId ${location.first} ${location.second} ${location.third}"
        } else {
            "/cobblemarket photo $photoId"
        }
        val link = Text.literal("")
            .append(Text.literal("[").formatted(Formatting.GRAY))
            .append(linkText.formatted(Formatting.GOLD))
            .append(Text.literal("]").formatted(Formatting.GRAY))
            .styled {
                it.withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
            }
        return Text.translatable("cobblemarket.chat.share_prefix").formatted(Formatting.GOLD)
            .append(" ")
            .append(
                Text.translatable(
                    "cobblemarket.chat.photo_announce",
                    PlayerNameText.of(player.name.string),
                    link
                ).formatted(Formatting.BLUE)
            )
    }
}
