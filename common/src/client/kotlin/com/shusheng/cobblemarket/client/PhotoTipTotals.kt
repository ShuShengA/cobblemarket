package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.network.PhotoTipsPayload
import com.shusheng.cobblemarket.network.RequestPhotoTipsPayload
import com.shusheng.cobblemarket.platform.sendToServer

/**
 * **照片累计打赏的客户端缓存**（2026-11-25）：相册详情左上角显示「收到打赏 N ₽ M Ⓟ」。
 *
 * 打赏发生在服务端、按**照片内容哈希**累计（见 `PhotoTipLedger`），相册照片是本地的，
 * 所以每次打开相册详情按 `sha256` 问一次服务端，回包进这里；界面每帧读 [get]，
 * 数据没到 / 从没被做过打赏时返回 null（不画任何东西）。
 *
 * ⚠ 掉线要清（[reset]）：换服后键空间完全不同，留着旧服务器的金额只会张冠李戴。
 */
object PhotoTipTotals {

    data class Totals(val primary: Long, val points: Long) {
        val isEmpty: Boolean get() = primary <= 0 && points <= 0
    }

    private val cache = HashMap<String, Totals>()

    /** 上次发请求的时刻（同一张照片短时间重复请求时让开；服务端另有 500ms 限流） */
    private val lastRequest = HashMap<String, Long>()

    private const val REQUEST_MIN_INTERVAL_MS = 2_000L

    /**
     * 按内容哈希请求一次累计打赏。
     * ⚠ 界面 `init` 可能反复调用（resize），这里做 2 秒节流，不会每次重建都发包。
     */
    fun request(contentHash: String) {
        val now = System.currentTimeMillis()
        lastRequest[contentHash]?.let { if (now - it < REQUEST_MIN_INTERVAL_MS) return }
        lastRequest[contentHash] = now
        sendToServer(RequestPhotoTipsPayload(contentHash))
    }

    /** 服务端回包（`CobbleMarketClient` 分发到主线程） */
    fun onData(payload: PhotoTipsPayload) {
        cache[payload.contentHash] = Totals(payload.primary, payload.points)
    }

    /** 已拿到的累计；null = 还没回包 */
    fun get(contentHash: String): Totals? = cache[contentHash]

    /** 断开连接 / 换世界：清空缓存与节流记录 */
    fun reset() {
        cache.clear()
        lastRequest.clear()
    }
}
