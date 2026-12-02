package com.shusheng.cobblemarket.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.platform.configDir
import java.io.File
import java.util.UUID

/**
 * **照片署名登记**（2026-11-25）—— 决定「这张照片属于谁、打赏归谁」。
 *
 * ## 为什么是服务端登记，而不是信任客户端传的署名
 *
 * 客户端上传时声明的署名可以被随意篡改（收藏者把自己的 uuid 填进去再上传）。
 * 要真正防住「拿别人的照片赚打赏」，归属必须由服务端按**照片内容哈希**记住：
 *
 * - 同一张照片内容第一次**由本人在场**带署名上传时登记 `hash → (uuid, name)`
 * - 之后任何上传这张内容（别人收藏后再展示 / 改客户端签名声明）一律**以登记为准**
 * - 唯一的例外：**登记本人**、在**未锁定**的情况下声明"去掉署名" → 撤销登记（照片变无主，
 *   谁展示谁收 —— 因为没有被打赏过，不会有任何人的实际收益受损）
 *
 * ## 锁定（用户 2026-11-25 拍板）
 *
 * 照片**收到过任意一次打赏**（主货币或 RP）后即锁定：
 * - 拍摄者本人也**不能**再取消署名（客户端置灰 + 失败音提示；服务端同样拒绝）
 * - 收藏者的副本永远归原拍摄者 —— 这正是防「用别人的照片赚打赏」的核心
 *
 * ⚠ 文件 `config/cobblemarket/photo_signatures.json`，**独立于照片文件**（照片 7 天清理后登记仍保留）。
 * ⚠ 数据层：新文件、逐条容错读取、缺字段落默认；与 [PhotoTipLedger] 一样是服务端权威账本。
 */
object PhotoSignatureLedger {

    /** 一条署名登记：[locked] = 已收到过打赏、不可撤销 */
    data class Entry(val uuid: UUID, val name: String, val locked: Boolean)

    /** 键 = 照片内容 SHA-256；null = 还没读过盘 */
    private var entries: MutableMap<String, Entry>? = null

    /**
     * **追加式日志（JSONL）**：每次修改只**追加一行**（O(1)，与文件多大无关），
     * 启动时读一遍按哈希合并（后写覆盖先写），读完**压缩成精简版**。
     * ⚠ 旧的全量重写在账本变大后，每次上传照片都要重写整个文件（大服一年几十 MB
     *   ⇒ 主线程每次卡几十~上百毫秒），2026-11-26 改掉。
     */
    private fun file(): File = configDir().resolve("cobblemarket/photo_signatures.jsonl").toFile()

    /** 查这张内容的署名登记（没有 = 无主内容） */
    fun get(contentHash: String): Entry? = load()[contentHash]

    /** 启动时预热：读盘 + 压缩（把上次运行到重启期间的重复行合并掉，避免懒加载时卡在触发操作上） */
    fun warmUp() {
        runCatching { load() }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to warm up photo signature ledger: {}", it.message)
        }
    }

    /** 首次登记（只能是上传者本人，调用方负责校验） */
    fun register(contentHash: String, uuid: UUID, name: String) {
        val map = load()
        if (map.containsKey(contentHash)) return
        val entry = Entry(uuid, name, locked = false)
        map[contentHash] = entry
        append(entryLine(contentHash, entry))
    }

    /** 打赏成功后锁定（未登记的内容——无主照片——不产生登记，自然也不用锁） */
    fun lock(contentHash: String) {
        val map = load()
        val entry = map[contentHash] ?: return
        if (entry.locked) return
        val updated = entry.copy(locked = true)
        map[contentHash] = updated
        append(entryLine(contentHash, updated))
    }

    /**
     * 撤销登记（照片变无主）。**只有署名本人、且尚未锁定**才允许 —— 其余一律拒绝。
     * @return true = 已撤销
     */
    fun revoke(contentHash: String, by: UUID): Boolean {
        val map = load()
        val entry = map[contentHash] ?: return false
        if (entry.locked || entry.uuid != by) return false
        map.remove(contentHash)
        append(JsonObject().apply {
            addProperty("h", contentHash)
            addProperty("op", "del")
        })
        return true
    }

    /** 读盘（一次）：JSONL 逐行合并，后写覆盖先写；损坏行逐条跳过（数据层铁律） */
    private fun load(): MutableMap<String, Entry> {
        entries?.let { return it }
        val map = mutableMapOf<String, Entry>()
        val f = file()
        var lineCount = 0
        if (f.isFile) {
            runCatching {
                f.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    lineCount++
                    try {
                        val obj = JsonParser.parseString(line).asJsonObject
                        val hash = obj.get("h").asString
                        if (obj.get("op")?.asString == "del") {
                            map.remove(hash)
                        } else {
                            map[hash] = Entry(
                                UUID.fromString(obj.get("u").asString),
                                obj.get("n")?.takeIf { !it.isJsonNull }?.asString ?: "",
                                obj.get("l")?.asBoolean ?: false
                            )
                        }
                    } catch (e: Exception) {
                        CobbleMarket.LOGGER.warn(
                            "Skipping corrupted photo signature log line: {}", e.message
                        )
                    }
                }
            }.onFailure {
                CobbleMarket.LOGGER.warn("Failed to read photo signature ledger: {}", it.message)
            }
        }
        entries = map
        // 有重复 / 删除行才需要压缩；压缩是**重写精简版**（每哈希一行），只在读盘时做一次
        if (lineCount > map.size) compact(map)
        return map
    }

    /** 追加一行（O(1)）：新登记 / 锁定 / 撤销都只写这一行，不碰文件其余内容 */
    private fun append(obj: JsonObject) {
        runCatching {
            file().parentFile?.mkdirs()
            file().appendText(obj.toString() + "\n")
        }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to append photo signature ledger: {}", it.message)
        }
    }

    /** 压缩：把内存账本重写成「每哈希一行」的精简日志（启动时一次，运行期不做） */
    private fun compact(map: MutableMap<String, Entry>) {
        runCatching {
            file().parentFile?.mkdirs()
            file().writeText(map.entries.joinToString("") { (k, e) ->
                entryLine(k, e).toString() + "\n"
            })
        }.onFailure {
            CobbleMarket.LOGGER.warn("Failed to compact photo signature ledger: {}", it.message)
        }
    }

    private fun entryLine(contentHash: String, entry: Entry) = JsonObject().apply {
        addProperty("h", contentHash)
        addProperty("u", entry.uuid.toString())
        addProperty("n", entry.name)
        addProperty("l", entry.locked)
    }
}
