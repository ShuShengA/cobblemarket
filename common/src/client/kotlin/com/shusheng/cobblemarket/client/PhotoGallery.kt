package com.shusheng.cobblemarket.client

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.shusheng.cobblemarket.platform.configDir
import net.minecraft.client.MinecraftClient
import org.lwjgl.glfw.GLFW
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/**
 * **本地相册**（2026-11-25）：照片确认界面的「存入相册」把照片写到这里，
 * 之后在相册界面随时查看 / 保存到本地 / 发送到聊天。
 *
 * ## 只认索引、不扫描目录（用户 2026-11-25 要求「拒收塞进来的图片，连同名替换」）
 *
 * - 目录 `config/cobblemarket/gallery/<账号 uuid>/`（2026-12-08 起按账号分层，见 [dir]），
 *   图片文件名 = `<id>.jpg`（id 是模组生成的 UUID）
 * - `gallery.json` 索引记录每张照片的 **SHA-256 / 字节数 / 尺寸 / 名字 / 拍摄时间 / 坐标**
 * - **没有索引条目的文件一律忽略**（把外部图片放进目录不会出现在相册里）
 * - 读取时校验 SHA-256：**同名替换会被认出来**，按「损坏」剔除（不显示、不可分享）
 * - 索引缺失/损坏 → 空相册 + warn，**绝不扫描目录重建**
 *
 * ⚠ 这是**数据完整性**，不是安全边界：相册在玩家本机，改索引/改客户端都能绕过。
 * ⚠ 纯客户端，不发网络包；发送到聊天时把字节交给现有的 `UploadPhotoPayload`（服务端无改动）。
 */
object PhotoGallery {

    /** 一张相册照片（索引条目） */
    data class Entry(
        val id: UUID,
        val file: String,
        val sha256: String,
        val size: Int,
        val width: Int,
        val height: Int,
        val name: String,
        /** 拍摄时间（epoch 毫秒；**本地元数据**，只用于相册里按时间查找，不上传） */
        val capturedAt: Long,
        /** 入库时是否记下了拍摄坐标（记下了才能在相册里查看 / 开关「分享拍摄位置」） */
        val hasCoords: Boolean,
        /** 「分享拍摄位置」开关的当前状态（从相册发到聊天时是否带坐标） */
        val shareLocation: Boolean,
        val x: Int,
        val y: Int,
        val z: Int,
        /**
         * 这张照片当前是否启用**署名**（2026-11-25）：开启时照片左上角显示署名者的头像 + 名字。
         * 旧条目缺字段 = false（1.4.0 之前存进来的照片没有署名数据）。
         */
        val signatureOn: Boolean = false,
        /** 署名者 uuid（空 = 这张照片无主）；打赏归属/锁定都按它 */
        val signatureUuid: String = "",
        /** 署名者名字快照（照片上显示用；归属永远看 uuid，改名不影响收钱） */
        val signatureName: String = "",
        /**
         * 是不是**从聊天里收藏来的**照片（2026-11-26）：相册缩略图右上角显示收藏星标，
         * 自己拍的 / 从确认界面存入的不显示。⚠ 只是本地标记，按内容哈希收藏时才有。
         */
        val imported: Boolean = false,
    )

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /**
     * 当前账号的相册目录（2026-12-08：按账号 UUID 分层）。
     *
     * 同一客户端可能存在多个正版账号（启动器切换账号后共用同一个配置目录）——
     * 不分层时两个账号的照片会混在同一份相册里。现在按**客户端会话 UUID**（`session.uuidOrNull`，
     * 拿不到时退回当前玩家 UUID）分子目录：`gallery/<uuid>/`。
     *
     * ⚠ 用**会话** UUID 而不是服务器玩家 UUID：同一账号进正版服 / 离线服相册是同一份
     *   （离线服给的是离线 UUID，按它分会把同一账号拆成两份相册）。
     *
     * 旧版本（≤1.4.1）的相册直接放在 `gallery/` 根目录：首次访问且当前账号目录不存在时，
     * 把根目录的 `gallery.json` 与照片**整体移动**到当前账号目录（对多账号玩家 = 归给
     * 升级后第一个打开相册的账号 —— 旧数据没有账号信息，只能这样）。
     */
    private var accountDirCache: File? = null

    /** 当前缓存属于哪个账号（游戏内切账号检测用；见 [syncAccount]） */
    private var accountUuidCache: UUID? = null

    /**
     * 账号变了就作废缓存 —— 游戏内切账号（如 IAS 模组）会改 `session`，但客户端不会重启，
     * 不清的话会继续用上一个账号的目录 / 索引 / 损坏表（还会写进上一个账号的目录）。
     */
    private fun syncAccount() {
        val uuid = currentAccountUuid()
        if (uuid == accountUuidCache) return
        accountUuidCache = uuid
        accountDirCache = null
        entries = null
        broken.clear()
    }

    private fun dir(): File {
        syncAccount()
        accountDirCache?.let { return it }
        val root = configDir().resolve("cobblemarket/gallery").toFile()
        val uuid = accountUuidCache
        val target = if (uuid != null) File(root, uuid.toString()) else root
        if (uuid != null) migrateLegacyGallery(root, target)
        accountDirCache = target
        return target
    }

    /** 客户端会话 UUID（启动器当前登录的账号）；拿不到时退回当前玩家 UUID，再不行 null */
    private fun currentAccountUuid(): UUID? {
        val client = MinecraftClient.getInstance()
        return runCatching { client.session.uuidOrNull }.getOrNull() ?: client.player?.uuid
    }

    /**
     * 旧版根目录相册 → 当前账号子目录（移动文件；幂等：目标目录已存在就直接跳过）。
     * ⚠ 只搬根目录下的 `gallery.json` 与 `.jpg/.png` 文件，**不碰**其它账号的子目录。
     */
    private fun migrateLegacyGallery(root: File, target: File) {
        if (target.exists()) return
        val legacyIndex = File(root, "gallery.json")
        val legacyPhotos = root.listFiles { f ->
            f.isFile && (f.name.endsWith(".jpg") || f.name.endsWith(".png"))
        }.orEmpty()
        if (!legacyIndex.isFile && legacyPhotos.isEmpty()) return
        runCatching {
            target.mkdirs()
            if (legacyIndex.isFile) moveFile(legacyIndex, File(target, legacyIndex.name))
            legacyPhotos.forEach { moveFile(it, File(target, it.name)) }
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to migrate legacy photo gallery into account folder", it)
        }
    }

    /** 优先 rename（同盘原子）；失败退回 copy + delete */
    private fun moveFile(from: File, to: File): Boolean {
        if (from.renameTo(to)) return true
        return runCatching {
            from.copyTo(to, overwrite = true)
            from.delete()
        }.isSuccess
    }

    /** 相册目录的展示路径（相对游戏目录；相册界面 info 悬停用，2026-12-08 起带账号子目录） */
    fun displayPath(): String {
        val root = configDir().resolve("cobblemarket/gallery")
        val current = dir()
        return if (current == root.toFile()) "config/cobblemarket/gallery"
        else "config/cobblemarket/gallery/${current.name}"
    }

    private fun indexFile(): File = File(dir(), "gallery.json")

    /** 索引条目（新→旧）；第一次访问时读盘 */
    private var entries: MutableList<Entry>? = null

    /** 本次运行内已确认损坏（哈希不符 / 文件丢失）的 id —— 不再显示 */
    private val broken = HashSet<UUID>()

    /** 可见条目（已排除损坏的）；界面按它排版 */
    fun all(): List<Entry> {
        val list = load()
        return list.filter { it.id !in broken }
    }

    /**
     * 存入相册：写图片文件 + 追加索引。失败返回 null。
     * 只有模组自己的保存流程会调用（确认界面的「存入相册」、聊天照片的收藏）。
     *
     * ⚠ **不设张数上限**（2026-11-26 用户拍板取消）：相册在玩家本机、不占服务器；
     *   缩略图只加载可见窗口（[PhotoGalleryScreen] 滚出即释放），张数再多也不吃显存；
     *   索引文件每条约 200 字节（1 万张 ≈ 2MB），启动读一次即可。磁盘由玩家自行管理。
     *
     * [coords] **无论分享开关开没开都会记下来**（本地元数据，之后在相册里可以再开关）；
     * [shareLocation] 只是「从相册发到聊天时是否带坐标」的初始状态。
     */
    fun save(
        bytes: ByteArray,
        name: String,
        width: Int,
        height: Int,
        capturedAt: Long,
        coords: Triple<Int, Int, Int>?,
        shareLocation: Boolean,
        signatureOn: Boolean = false,
        signatureUuid: String = "",
        signatureName: String = "",
        imported: Boolean = false,
    ): Entry? {
        val list = load()
        val id = UUID.randomUUID()
        val fileName = "$id.jpg"
        val written = runCatching {
            dir().mkdirs()
            File(dir(), fileName).writeBytes(bytes)
        }.isSuccess
        if (!written) return null
        val entry = Entry(
            id = id,
            file = fileName,
            sha256 = sha256(bytes),
            size = bytes.size,
            width = width,
            height = height,
            name = displayName(name),
            capturedAt = capturedAt,
            hasCoords = coords != null,
            shareLocation = shareLocation && coords != null,
            x = coords?.first ?: 0,
            y = coords?.second ?: 0,
            z = coords?.third ?: 0,
            signatureOn = signatureOn && signatureUuid.isNotBlank(),
            signatureUuid = signatureUuid,
            signatureName = signatureName,
            imported = imported,
        )
        list.add(0, entry)
        saveIndex()
        return entry
    }

    /**
     * 更新一条已有照片（相册详情里改名 / 切换位置开关 / 编辑后「保存」）：
     * 重写图片文件与哈希、更新索引。失败 / 条目不存在返回 false。
     */
    fun update(
        id: UUID,
        bytes: ByteArray,
        name: String,
        shareLocation: Boolean,
        width: Int,
        height: Int,
        signatureOn: Boolean = false,
    ): Boolean {
        val list = load()
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return false
        val entry = list[index]
        val written = runCatching {
            dir().mkdirs()
            File(dir(), entry.file).writeBytes(bytes)
        }.isSuccess
        if (!written) return false
        list[index] = entry.copy(
            sha256 = sha256(bytes),
            size = bytes.size,
            width = width,
            height = height,
            name = displayName(name),
            shareLocation = shareLocation && entry.hasCoords,
            // 署名开关可改；署名者身份（uuid / 名字）不在这里改 —— 那是拍照时定下的
            signatureOn = signatureOn && entry.signatureUuid.isNotBlank(),
        )
        saveIndex()
        return true
    }

    /**
     * 当前编辑状态是否与相册索引（**磁盘上的真实状态**）完全一致（2026-12-01）。
     *
     * 一致时「保存」是空操作 —— 不重写图片、不重写索引（避免连点「保存」反复同步写盘、
     * 弹「已保存」刷屏，以及非原子覆盖放大"写一半崩溃"的窗口）。
     *
     * ⚠ 比对对象是**索引**，不是"打开界面时的快照"：从 [com.shusheng.cobblemarket.screen.PhotoEditScreen]
     * 改完图返回时会用**新字节**重建确认界面（初始字节已变、索引里还是旧图），
     * 这时必须判断出"确实改了"才能保存。
     *
     * 比较口径与 [update] 实际会写入的字段一一对应：名字走 [displayName] 规整；
     * 位置 / 署名先过条目自身的 `hasCoords` / `signatureUuid` 门槛；字节按大小 + SHA-256 比（不读文件）。
     */
    fun isUnchanged(
        id: UUID,
        bytes: ByteArray,
        name: String,
        shareLocation: Boolean,
        width: Int,
        height: Int,
        signatureOn: Boolean,
    ): Boolean {
        val entry = load().firstOrNull { it.id == id } ?: return false
        return entry.size == bytes.size &&
            entry.sha256 == sha256(bytes) &&
            entry.width == width &&
            entry.height == height &&
            entry.name == displayName(name) &&
            entry.shareLocation == (shareLocation && entry.hasCoords) &&
            entry.signatureOn == (signatureOn && entry.signatureUuid.isNotBlank())
    }

    /**
     * 读取并**校验**：哈希对不上（文件被替换 / 被改）或文件丢失 ⇒ 记为损坏并返回 null。
     * 相册显示缩略图、保存到本地、发送到聊天之前都要先过这一步。
     */
    fun readVerified(entry: Entry): ByteArray? {
        val bytes = runCatching { File(dir(), entry.file).readBytes() }.getOrNull()
        if (bytes == null || bytes.size != entry.size || sha256(bytes) != entry.sha256) {
            if (broken.add(entry.id)) {
                CobbleMarketClient.LOGGER.warn(
                    "Photo gallery entry {} failed its integrity check; hidden", entry.file
                )
            }
            return null
        }
        return bytes
    }

    /**
     * 用系统文件管理器打开相册目录（相册界面 info 按钮点击，2026-11-27 用户要求）。
     * 相册在**玩家本机**，打开是有意义的（交易历史那份 CSV 在服务端，所以那边只做纯信息展示）。
     */
    fun openFolder() {
        runCatching {
            val d = dir()
            d.mkdirs()
            net.minecraft.util.Util.getOperatingSystem().open(d)
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to open photo gallery folder", it)
        }
    }

    /** 从相册删除（图片文件 + 索引条目） */
    fun delete(entry: Entry): Boolean {
        val list = load()
        val removed = list.removeIf { it.id == entry.id }
        if (!removed) return false
        runCatching { File(dir(), entry.file).delete() }
        saveIndex()
        return true
    }

    // ── 索引读写 ──

    private fun load(): MutableList<Entry> {
        syncAccount()
        entries?.let { return it }
        val out = ArrayList<Entry>()
        val file = indexFile()
        if (file.exists()) {
            runCatching {
                val root = gson.fromJson(file.readText(), JsonObject::class.java) ?: return@runCatching
                val photos = root.getAsJsonArray("photos") ?: return@runCatching
                for (raw in photos) {
                    val obj = raw as? JsonObject ?: continue
                    // 逐条容错：缺字段 / 非法值只跳过这一条（数据层铁律）
                    runCatching { parseEntry(obj) }.getOrNull()?.let { out += it }
                }
            }.onFailure {
                CobbleMarketClient.LOGGER.warn("Failed to load photo gallery index", it)
            }
        }
        entries = out
        return out
    }

    private fun parseEntry(obj: JsonObject): Entry? {
        val id = UUID.fromString(obj.get("id").asString)
        val file = obj.get("file").asString
        // 文件名必须就是 <id>.jpg：手改索引也指不到目录里的其它文件
        if (file != "$id.jpg") return null
        return Entry(
            id = id,
            file = file,
            sha256 = obj.get("sha256").asString,
            size = obj.get("size").asInt,
            width = obj.get("width")?.asInt ?: 0,
            height = obj.get("height")?.asInt ?: 0,
            // ⚠ 早期（未发布）版本存名字时把空名写成了英文占位 "photo"
            //   —— 现在空名保持空，读到旧条目时把 "photo" 当空白处理（否则名字框里会莫名其妙有英文）
            name = obj.get("name")?.asString?.let { if (it == "photo") "" else it } ?: "",
            capturedAt = obj.get("capturedAt")?.asLong ?: 0L,
            // 兼容早期测试把开关与坐标合一的 "location" 字段
            hasCoords = obj.get("coords")?.asBoolean
                ?: (obj.get("location")?.asBoolean ?: false),
            shareLocation = obj.get("share")?.asBoolean
                ?: (obj.get("location")?.asBoolean ?: false),
            x = obj.get("x")?.asInt ?: 0,
            y = obj.get("y")?.asInt ?: 0,
            z = obj.get("z")?.asInt ?: 0,
            // 旧条目没有署名字段 = 未署名（只增字段，不写迁移）
            signatureOn = obj.get("signatureOn")?.asBoolean ?: false,
            signatureUuid = obj.get("signatureUuid")?.asString ?: "",
            signatureName = obj.get("signatureName")?.asString ?: "",
            imported = obj.get("imported")?.asBoolean ?: false,
        )
    }

    /** 相册里的显示名：只去控制字符 / 截断；**留空保持空**（界面回退成「照片」，不写英文占位） */
    private fun displayName(raw: String): String =
        raw.filter { !it.isISOControl() }.trim().take(32)

    /** 拍摄时间显示（`yyyy-MM-dd HH:mm`，按客户端时区）—— 相册与确认界面共用 */
    fun formatCapturedAt(ms: Long): String =
        if (ms <= 0L) "—" else TIME_FORMAT.format(Instant.ofEpochMilli(ms))

    private fun saveIndex() {
        runCatching {
            dir().mkdirs()
            val root = JsonObject()
            val photos = JsonArray()
            for (e in load()) {
                photos.add(JsonObject().apply {
                    addProperty("id", e.id.toString())
                    addProperty("file", e.file)
                    addProperty("sha256", e.sha256)
                    addProperty("size", e.size)
                    addProperty("width", e.width)
                    addProperty("height", e.height)
                    addProperty("name", e.name)
                    addProperty("capturedAt", e.capturedAt)
                    addProperty("coords", e.hasCoords)
                    addProperty("share", e.shareLocation)
                    addProperty("x", e.x)
                    addProperty("y", e.y)
                    addProperty("z", e.z)
                    addProperty("signatureOn", e.signatureOn)
                    addProperty("signatureUuid", e.signatureUuid)
                    addProperty("signatureName", e.signatureName)
                    addProperty("imported", e.imported)
                })
            }
            root.add("photos", photos)
            indexFile().writeText(gson.toJson(root))
        }.onFailure {
            CobbleMarketClient.LOGGER.warn("Failed to save photo gallery index", it)
        }
    }

    private fun sha256(bytes: ByteArray): String = sha256Hex(bytes)

    private val TIME_FORMAT: java.time.format.DateTimeFormatter =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
            .withZone(java.time.ZoneId.systemDefault())
}

/**
 * 照片内容的 SHA-256（小写 hex）。
 *
 * 与**服务端累计打赏账本**（`PhotoTipLedger.sha256Hex`）同一口径：同一张照片反复展示
 * （每次上传都是新照片 id）都指向同一个累计键 —— 相册详情用它向服务端查累计打赏
 * （见 `PhotoTipTotals`），索引校验（[PhotoGallery.Entry.sha256]）也用它。
 */
fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

/**
 * **打开相册的时序**（2026-11-25）：与取景界面同一套 —— 先收起快速功能界面（关窗动画），
 * 等界面真正消失后再打开相册，避免两个界面叠在一起。
 */
object PhotoGalleryUi {

    private var pendingOpen = false

    /**
     * 点相册按钮那一刻的**物理**光标坐标。
     * 延迟开界面必须经过一帧回游戏（原版锁鼠标），下一 tick 开界面时原版解锁鼠标
     * 会把它挪到窗口中心 —— 观感像"被拉走"（2026-11-27 用户反馈）⇒ 打开后立刻挪回去。
     */
    private var cursorX = -1.0
    private var cursorY = -1.0

    fun requestOpen() {
        pendingOpen = true
        val client = MinecraftClient.getInstance()
        cursorX = client.mouse.x
        cursorY = client.mouse.y
    }

    /** 由 `CobbleMarketClient` 每 tick 调用 */
    fun tick(client: MinecraftClient) {
        if (!pendingOpen) return
        if (client.player == null) {
            pendingOpen = false
            return
        }
        val screen = client.currentScreen
        // 还在等快速功能界面收起（关闭动画期间 currentScreen 仍是它）
        if (screen is com.shusheng.cobblemarket.screen.QuickShowcaseScreen) return
        // 收起之后玩家又开了别的界面（背包 / 命令界面）：放弃，别过一会儿把相册硬塞出来
        if (screen != null) {
            pendingOpen = false
            return
        }
        pendingOpen = false
        client.setScreen(com.shusheng.cobblemarket.screen.PhotoGalleryScreen())
        // ⚠ setScreen 解锁鼠标时原版会把光标挪到窗口中心 —— 挪回点击按钮时的位置
        if (cursorX >= 0 && cursorY >= 0) {
            GLFW.glfwSetCursorPos(client.window.handle, cursorX, cursorY)
            cursorX = -1.0
            cursorY = -1.0
        }
    }
}
