package com.shusheng.cobblemarket.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.platform.configDir
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * **照片累计打赏账本**（2026-11-25）—— 相册详情里显示「这张照片一共收到多少打赏」。
 *
 * ## 为什么不能存在单张照片的 meta 里
 *
 * 每次「发送到聊天」服务端都会**新建一个照片 id**（`PhotoNetwork` 上传处），同一张相册照片
 * 反复展示在服务端是多个文件 / 多个 id；而照片文件本身 7 天后会被清理。
 * ⇒ 金额必须挂在**跨上传、跨清理**的身份上：**照片内容的 SHA-256**。
 *
 * - 客户端相册索引里本来就有同一算法算出的 `sha256`（`PhotoGallery.Entry.sha256`，校验用）
 * - 发送的字节与它校验一致 ⇒ 同一张照片怎么发都落到同一个键
 * - 键 = `<内容哈希>:<上传者 uuid>` —— 带上上传者，玩家只能查到自己名下照片的累计
 *   （打赏收款人本来就是照片文件名里的上传者，见 `PhotoNetwork.handlePhotoTip`）
 *
 * ⚠ **在编辑器里改图并保存 = 新内容 = 新哈希**，打赏从 0 重新累计（用户 2026-11-25 拍板的语义）；
 *   只改名字 / 坐标不影响字节，照旧累计。
 * ⚠ 主货币与 RP **分开累计**（用户要求「普通货币在前，RP 在后」）；照片被清理后账本条目**保留**，
 *   所以隔很久再从相册展示、又收到打赏时能接着累加。
 * ⚠ 文件 `config/cobblemarket/photo_tips.json`：**独立于 `photos/` 目录**，不随照片清理走。
 *   体积很小（每张几十字节），暂不做自动清理。
 */
object PhotoTipLedger {

    /** 一张照片的累计打赏（两种币种分开） */
    data class Totals(val primary: Long, val points: Long) {
        operator fun plus(other: Totals) =
            Totals(primary + other.primary, points + other.points)
    }

    private val ZERO = Totals(0, 0)

    /** 键 = `<内容哈希>:<上传者 uuid>`；null = 还没读过盘 */
    private var totals: MutableMap<String, Totals>? = null

    /**
     * **追加式日志（JSONL）**：每次打赏只**追加一行**（O(1)，与文件多大无关），
     * 启动时读一遍按键合并（后写覆盖先写，所以行里存的是**全量累计值**而不是增量），
     * 读完压缩成精简版。⚠ 旧的全量重写会让大文件在每次打赏时卡主线程，2026-11-26 改掉。
     */
    private fun file(): File = configDir().resolve("cobblemarket/photo_tips.jsonl").toFile()

    private fun key(owner: UUID, contentHash: String) = "$contentHash:$owner"

    /** 启动时预热：读盘 + 压缩（避免懒加载时卡在第一次打赏上） */
    fun warmUp() {
        runCatching { load() }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to warm up photo tip ledger: {}", it.message)
        }
    }

    /** 累加一笔打赏（服务端主线程调用：打赏 handler 都在 `server.execute` 里） */
    fun add(owner: UUID, contentHash: String, currency: MarketCurrency, amount: Long) {
        if (amount <= 0) return
        val map = load()
        val k = key(owner, contentHash)
        val delta = when (currency) {
            MarketCurrency.PRIMARY -> Totals(amount, 0)
            MarketCurrency.POINTS -> Totals(0, amount)
        }
        val updated = (map[k] ?: ZERO) + delta
        map[k] = updated
        append(JsonObject().apply {
            addProperty("k", k)
            addProperty("p", updated.primary)
            addProperty("r", updated.points)
        })
    }

    /** 查累计（没有记录 = 0/0；玩家只能查自己上传的照片 —— 键里带 owner） */
    fun get(owner: UUID, contentHash: String): Totals = load()[key(owner, contentHash)] ?: ZERO

    /** 照片内容的 SHA-256（小写 hex，与客户端 `PhotoGallery` 的算法一致） */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** 读盘（一次）：JSONL 逐行合并，后写覆盖先写；损坏行逐条跳过（数据层铁律） */
    private fun load(): MutableMap<String, Totals> {
        totals?.let { return it }
        val map = mutableMapOf<String, Totals>()
        val f = file()
        var lineCount = 0
        if (f.isFile) {
            runCatching {
                f.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    lineCount++
                    try {
                        val obj = JsonParser.parseString(line).asJsonObject
                        map[obj.get("k").asString] = Totals(
                            obj.get("p")?.asLong ?: 0L,
                            obj.get("r")?.asLong ?: 0L
                        )
                    } catch (e: Exception) {
                        CobbleMarket.LOGGER.warn(
                            "Skipping corrupted photo tip log line: {}", e.message
                        )
                    }
                }
            }.onFailure {
                CobbleMarket.LOGGER.warn("Failed to read photo tip ledger: {}", it.message)
            }
        }
        totals = map
        // 有重复行才需要压缩（每键一行），只在读盘时做一次
        if (lineCount > map.size) compact(map)
        return map
    }

    /** 追加一行（O(1)）：只写这次打赏后的全量累计值，不碰文件其余内容 */
    private fun append(obj: JsonObject) {
        runCatching {
            file().parentFile?.mkdirs()
            file().appendText(obj.toString() + "\n")
        }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to append photo tip ledger: {}", it.message)
        }
    }

    /** 压缩：把内存账本重写成「每键一行」的精简日志（启动时一次，运行期不做） */
    private fun compact(map: MutableMap<String, Totals>) {
        runCatching {
            file().parentFile?.mkdirs()
            file().writeText(map.entries.joinToString("") { (k, t) ->
                JsonObject().apply {
                    addProperty("k", k)
                    addProperty("p", t.primary)
                    addProperty("r", t.points)
                }.toString() + "\n"
            })
        }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to compact photo tip ledger: {}", it.message)
        }
    }
}
