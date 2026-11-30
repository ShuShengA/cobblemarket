package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.market.MarketState
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import java.util.UUID

/**
 * **玩家头像脸档案**（2026-11-30）：解决「离线玩家头像变回原版」。
 *
 * 背景：交易界面（市场 / 拍卖 / 求购 / 卡片申请）的画卖家头像走 `PlayerSkinCache`，
 * 离线玩家在**离线服务器**（v3 UUID）上 Mojang 查不到皮肤、客户端本地也没缓存 ⇒ 永远默认。
 *
 * 方案（服务端脸档案 = **首选**，本地缓存 / Mojang 依次兜底）：
 *  1. 客户端进服后（皮肤就绪）把自己皮肤的 8×8 脸部裁出来，[ReportPlayerFacePayload] 上报
 *  2. 服务端存进 `MarketState.playerFaces`（uuid → PNG 字节，独立新 NBT 键，**挂单结构不动**）
 *  3. 客户端画头像时本地没有 → [RequestPlayerFacePayload] 按需要一次 → [PlayerFacePayload] 下发
 *
 * 体积：8×8 ARGB PNG 约 200~400 字节/人 —— 2000 人上限也就几百 KB。
 * ⚠ 脸是**客户端自报**（报的是它当前显示的自己），理论上可伪造假头像 —— 无实际危害，不校验内容。
 */

/** 上报自己的脸（C2S）：服务端按**实际发送者**的 uuid 存（payload 不带 uuid，防伪造他人）。 */
class ReportPlayerFacePayload(val face: ByteArray = ByteArray(0)) : CustomPayload {
    override fun getId() = ID

    companion object {
        /** 8×8 PNG 几百字节；上限放宽防异常，解码正常性由客户端负责 */
        const val MAX_FACE_BYTES = 4096

        val ID = CustomPayload.Id<ReportPlayerFacePayload>(CobbleMarket.id("report_player_face"))
        val CODEC: PacketCodec<PacketByteBuf, ReportPlayerFacePayload> = PacketCodec.of(
            { p, b -> b.writeByteArray(p.face) },
            { b -> ReportPlayerFacePayload(b.readByteArray(MAX_FACE_BYTES)) }
        )
    }
}

/** 请求某人的脸（C2S）：客户端本地没有时按需问一次（带冷却去重）。 */
class RequestPlayerFacePayload(val uuid: UUID = UUID(0, 0)) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<RequestPlayerFacePayload>(CobbleMarket.id("request_player_face"))
        val CODEC: PacketCodec<PacketByteBuf, RequestPlayerFacePayload> = PacketCodec.of(
            { p, b -> b.writeUuid(p.uuid) },
            { b -> RequestPlayerFacePayload(b.readUuid()) }
        )
    }
}

/** 某人的脸（S2C）：8×8 PNG 字节；空数组 = 服务端没有这份档案（客户端回退兜底链路）。 */
class PlayerFacePayload(
    val uuid: UUID = UUID(0, 0),
    val face: ByteArray = ByteArray(0),
) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<PlayerFacePayload>(CobbleMarket.id("player_face"))
        val CODEC: PacketCodec<PacketByteBuf, PlayerFacePayload> = PacketCodec.of(
            { p, b ->
                b.writeUuid(p.uuid)
                b.writeByteArray(p.face)
            },
            { b ->
                val uuid = b.readUuid()
                PlayerFacePayload(uuid, b.readByteArray(ReportPlayerFacePayload.MAX_FACE_BYTES))
            }
        )
    }
}

object PlayerFaceNetwork {

    /** 在 common 的 [CobbleMarket] 初始化里调用（registerC2S + registerS2CType）。 */
    fun register() {
        // 上报自己的脸：一律按**发送者本人**的 uuid 存，客户端的字段只当图像内容
        registerC2S(ReportPlayerFacePayload.ID, ReportPlayerFacePayload.CODEC) { payload, player ->
            if (payload.face.isNotEmpty() && payload.face.size <= ReportPlayerFacePayload.MAX_FACE_BYTES) {
                MarketState.get(player.server).setPlayerFace(player.uuid, payload.face)
            }
        }
        // 按需索要某人的脸：没档案回空包（客户端据此走本地缓存兜底）
        registerC2S(RequestPlayerFacePayload.ID, RequestPlayerFacePayload.CODEC) { payload, player ->
            val face = MarketState.get(player.server).playerFace(payload.uuid) ?: ByteArray(0)
            sendToPlayer(player, PlayerFacePayload(payload.uuid, face))
        }
        registerS2CType(PlayerFacePayload.ID, PlayerFacePayload.CODEC)
    }
}
