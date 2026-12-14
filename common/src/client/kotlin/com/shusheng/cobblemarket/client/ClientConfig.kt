package com.shusheng.cobblemarket.client

import com.google.gson.GsonBuilder
import com.shusheng.cobblemarket.network.QuickCommandSlotData
import com.shusheng.cobblemarket.network.SaveQuickCommandsPayload
import com.shusheng.cobblemarket.platform.configDir
import com.shusheng.cobblemarket.platform.sendToServer
import net.minecraft.client.MinecraftClient
import java.io.File

/**
 * 客户端个人设置（观感偏好，每个玩家自己一份，与服务端 CobbleMarketConfig 各管各的）。
 *
 * 与服务端总开关的关系：服务端关掉是**压根不发包**（全服都没有），这里的开关只决定
 * “收到包之后播不播”。两层互不依赖，服主能一刀切，玩家也能自己关。
 *
 * 庆祝动画开关按**精灵 / 物品**分两组，每组内再按频率分两个：市场直购随时可买、最高频，
 * 拍卖成交与求购单接受都是低频事件，合用一个开关。两组各自独立——玩家关掉精灵动画，
 * 本意是「我买精灵别弹」，不该波及物品。
 */
/** 精灵图标展示模式 */
enum class IconAnimMode {
    /** 完全静态：固定姿势 + 固定旋转角（视觉偏好选项，性能与浮动无差别） */
    STATIC,
    /** 动态（默认）：播放 idle 待机动画（与 Cobblemon 队伍界面同款），几乎零开销 */
    FLOAT
}

/** 余额 HUD 显示模式 */
enum class BalanceHudMode {
    /** 一直显示 */
    ALWAYS,
    /** 余额变动后显示 5 秒 */
    ON_CHANGE,
    /** 关闭 */
    OFF
}

/**
 * 快速功能界面（按住快速展示键）里 ID 卡两侧 8 个槽位的一条**快捷指令绑定**。
 *
 * 纯客户端数据：点击按钮等价于在聊天框输入 [command] 并按回车 —— 走原版聊天命令通道，
 * **权限判定全在服务端**，模组不额外放行任何东西，也**不占用展示冷却**（这不算展示）。
 *
 * [name] 是按钮上显示的短名（可留空）：小按钮放不下整条指令，留空时退回指令首词。
 */
data class QuickCommandBind(val name: String, val command: String) {
    /** 按钮上显示的文字：短名优先，留空则取指令首词（如 `home tp x` → `home`） */
    fun displayLabel(): String =
        name.ifBlank { command.trim().substringBefore(' ', command.trim()) }
}

/**
 * 本模组界面的尺寸档位（个人设置，设置弹窗循环：跟随原版 → 1 → 2 → 3 → 4 → 5 → 跟随原版）。
 *
 * 原版「界面尺寸」是**全局**的，而我们 35 个界面都是按 3 档（1080p = 逻辑 640×360）设计的
 * ⇒ 默认的「自动」档在小窗口/大屏幕上会把界面压扁。【s1】..【s5】就是只在我们自己的界面内
 * 生效的固定档位（口径与原版一致：档位 N ⇒ 逻辑屏 = 窗口物理宽 ÷ N）。
 */
enum class GuiScaleMode {
    /** 跟随原版：界面完全按原版全局倍数渲染（与没有这个功能时逐像素一致）—— 也是 4K / 视力需求的退路 */
    VANILLA,
    S1,
    S2,
    S3,
    S4,
    S5;

    /** 实际档位：0 = 跟随原版（调用方据此**整段短路**，不做任何缩放），1..5 = 固定档位 */
    val scale: Int get() = ordinal

    companion object {
        /** 默认档位 = 3（我们界面的设计基准；老配置无此字段时也落这里） */
        val DEFAULT = S3

        /** 按存盘序号还原，越界/非法值落默认（数据层容错铁律） */
        fun fromOrdinal(v: Int?): GuiScaleMode =
            entries.getOrElse(v ?: DEFAULT.ordinal) { DEFAULT }
    }
}

object ClientConfig {
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val configFile: File
        get() = configDir().resolve("cobblemarket-client.json").toFile()

    /** 市场直接购买精灵时的庆祝动画 */
    var celebrationOnMarketBuy: Boolean = true
        private set

    /** 拍卖成交、求购单接受交付时的庆祝动画 */
    var celebrationOnAuctionAndOrder: Boolean = true
        private set

    /** 市场上直接购买物品时的庆祝动画（物品侧，与精灵侧各自独立；默认开） */
    var celebrationItemOnMarketBuy: Boolean = true
        private set

    /** 拍卖成交、求购单接受交付（物品侧）时的庆祝动画（默认开） */
    var celebrationItemOnAuctionAndOrder: Boolean = true
        private set

    /**
     * **市场、拍卖场通知**（2026-10-07 新增）：别人在市场挂单 / 拍卖场上架时，屏幕顶部弹一个圆形气泡。
     * 关掉则**既不显示、也不响**（它与 [marketNoticeSound] 是「总开关 + 音效」的关系）。
     */
    var marketNotice: Boolean = true
        private set

    /** 上面那个通知的**提示音**（只在 [marketNotice] 开着时才有意义；默认开） */
    var marketNoticeSound: Boolean = true
        private set

    /** 市场动画总开关：控制进入市场动画（入口掉落）与关闭市场动画（界面整体上滑出屏） */
    var marketAnimation: Boolean = true
        private set

    /** 皮卡丘跑酷：开启后皮卡丘绕入口/管理面板背景边缘环绕跑（默认直线顶部跑） */
    var pikachuRunLoop: Boolean = false
        private set

    /** 固拉多飞行：开启后在精灵市场/上架选择界面穿梭飞行（默认关） */
    var groudonFly: Boolean = false
        private set

    /** 领取待领取物品时装不下的部分掉落在地（默认关=留在待领取，下次再领） */
    var dropOverflowOnClaim: Boolean = false
        private set

    /**
     * 余额 HUD 显示模式（个人设置，设置弹窗三态循环）：ALWAYS 一直显示 / ON_CHANGE 余额变动后显示 5 秒 / OFF 关闭。
     *
     * ⚠ **管的是整个 HUD**（含下面 RP 那一行）—— 两行共用同一个背景框，所以同显同隐、一起淡出。
     * 2026-09-28 合并：原先 RP 行有自己的 `pointsHudMode`，但那个开关**没有任何界面入口**
     *（只能手改 json），而一个框挂两个开关本身也说不通。ON_CHANGE 的判据是**任一行**余额变动 ——
     * 主货币变了、或 RP 变了，都会把整框唤出来
     */
    var balanceHudMode: BalanceHudMode = BalanceHudMode.ALWAYS
        private set

    /**
     * 余额 HUD 是否显示**喵喵银行存款余额**（个人设置，设置弹窗开关，默认开）。
     *
     * 只有存款 > 0 时才显示（0 不占一行）；位置在**主货币与 RP 之间**。
     * 存款余额含未结算利息，靠余额包的 2 秒兜底轮询刷新。
     */
    var showDepositBalance: Boolean = true
        private set

    /** 精灵图标展示模式（个人设置，设置弹窗两态循环）：STATIC 静态 / FLOAT 动态（默认） */
    var iconAnimMode: IconAnimMode = IconAnimMode.FLOAT
        private set

    /** 本模组界面的尺寸档位（个人设置，设置弹窗六态循环；见 [GuiScaleMode]）。默认 3 = 我们的设计基准 */
    var guiScaleMode: GuiScaleMode = GuiScaleMode.DEFAULT
        private set

    /** 悬停精灵行时，在屏幕左侧显示该精灵的放大预览（个人设置，设置弹窗开关，默认开） */
    var hoverPreview: Boolean = true
        private set

    /** 悬停物品格时，在屏幕左侧显示该物品的放大预览（与精灵侧各自独立，默认开） */
    var hoverPreviewItem: Boolean = true
        private set

    /** 自定义鼠标光标：在本模组的界面里用模组自带的图标代替系统箭头（默认开）。
     *  默认开是因为绝大多数玩家用的是 Windows 默认箭头；但用系统光标主题的玩家会看着别扭，故留开关 */
    var customCursor: Boolean = true
        private set

    /**
     * 快速展示键的行为（个人设置，设置弹窗两态循环）：
     * - `false` = **按住**（默认）：按住 X 显示三个框，松开时展示鼠标悬停的那个；
     * - `true` = **按一下**：按一下 X 打开，松开不关；点框展示，再按一次 X（或 Esc / 点框外）关闭。
     */
    var quickShowcasePressOnce: Boolean = false
        private set

    /**
     * **聊天展示预览的点击常驻时长**（秒，个人设置，设置弹窗循环档位，默认 5）。
     *
     * 悬停聊天里的展示播报时，原版悬停窗提示「点击常驻屏幕 X 秒」；点击后大图固定显示这么久，
     * 聊天继续刷屏 / 鼠标移开都不会消失。档位见 [CHAT_PREVIEW_PIN_CHOICES]。
     */
    var chatPreviewPinSeconds: Int = 5
        private set

    /** 聊天预览常驻时长的可选档位（秒）—— 设置弹窗循环切换 */
    val CHAT_PREVIEW_PIN_CHOICES = listOf(3, 5, 10, 15, 30)

    /** 余额 HUD 位置（归一化 0~1：x 是 HUD 左缘在「屏宽 − HUD 宽」中的占比，0=贴左、1=贴右；y 同理按高度）。
     *  默认 (0, 0) = 左上角（老配置无此字段即保持原行为）。由「设置 → 余额HUD位置设置 → 自定义」拖动写入 */
    var balanceHudX: Float = 0f
        private set
    var balanceHudY: Float = 0f
        private set

    /**
     * 「有新版本可用」提示（默认开）：关掉后客户端**既不查也不提**。
     * 查的是官网的一个版本文件，不带任何玩家标识（见 `client/UpdateNotice.kt`）。
     * ⚠ 不记录「提过哪个版本」—— 提示口径是**每次进世界提一次**（要提醒到玩家真的更新为止）
     */
    var updateNotice: Boolean = true
        private set

    /**
     * 市场 ID 卡的玩家模型是否**原地旋转**（默认关 = 跟随鼠标）。
     * 由 ID 卡界面模型右下角的小按钮切换；分享到聊天栏的 ID 卡**始终旋转**，不受此项影响。
     */
    var idCardSpin: Boolean = false
        private set

    /**
     * 快速功能界面里 ID 卡左右两侧的 8 个**快捷指令槽**（默认全空 = 显示加号按钮）。
     *
     * 绑定/修改入口就在快速功能界面里（左键空槽绑定、右键已有绑定编辑），不走设置界面。
     * 纯客户端：指令由客户端直接以聊天命令发出，权限与冷却都由服务端/原版命令系统决定，
     * **不受模组展示冷却影响**（那个冷却只管精灵 / 物品 / ID 卡展示与照片）。
     */
    var quickCommands: List<QuickCommandBind?> = List(QUICK_COMMAND_SLOTS) { null }
        private set

    /**
     * 照片编辑器贴图窗口的隐藏「玩家头颅」tab 是否已解锁（2026-11-25 彩蛋：
     * 在贴图窗口连点置灰的下一页箭头 3 次）。解锁后**永久保留**、没有撤回入口。
     *
     * ⚠ 彩蛋性质：不在设置界面出现，`save()` 的 `_comments` 里也**不写**这一项的说明。
     */
    var photoSecretTabUnlocked: Boolean = false
        private set

    /** 快捷指令槽位数：ID 卡左右两侧各 2×2 */
    const val QUICK_COMMAND_SLOTS = 8

    fun load() {
        if (!configFile.exists()) {
            save()
            return
        }
        try {
            val data = gson.fromJson(configFile.readText(), Map::class.java) as? Map<*, *> ?: emptyMap<Any?, Any?>()
            // 兼容早期只有单个总开关的配置：拿它当两个新开关的初值，随后落盘换成新字段
            val legacy = data["celebrationAnimationEnabled"] as? Boolean
            celebrationOnMarketBuy = data["celebrationOnMarketBuy"] as? Boolean ?: legacy ?: true
            celebrationOnAuctionAndOrder = data["celebrationOnAuctionAndOrder"] as? Boolean ?: legacy ?: true
            // 物品侧两组与精灵侧各自独立，**不继承** legacy/精灵侧的取值：老玩家关掉精灵动画，
            // 本意是「我买精灵别弹」，不该波及物品；物品侧给默认「开」是新增功能该有的默认值
            celebrationItemOnMarketBuy = data["celebrationItemOnMarketBuy"] as? Boolean ?: true
            celebrationItemOnAuctionAndOrder = data["celebrationItemOnAuctionAndOrder"] as? Boolean ?: true
            dropOverflowOnClaim = data["dropOverflowOnClaim"] as? Boolean ?: false
            marketAnimation = data["marketAnimation"] as? Boolean ?: data["entryDropAnimation"] as? Boolean ?: true
            pikachuRunLoop = data["pikachuRunLoop"] as? Boolean ?: false
            groudonFly = data["groudonFly"] as? Boolean ?: false
            // 旧布尔开关升级映射：true → ALWAYS，false → OFF；新配置存三态 Int
            balanceHudMode = when (data["balanceHudMode"] as? Double) {
                1.0 -> BalanceHudMode.ON_CHANGE
                2.0 -> BalanceHudMode.OFF
                else -> if (data["showBalanceHud"] as? Boolean == false) BalanceHudMode.OFF else BalanceHudMode.ALWAYS
            }
            // 只有显式存过 0（静态）才保持静态；无字段（旧版本升级）、1（浮动）、2（已砍掉的完整动画占位）一律按新默认浮动
            iconAnimMode = if (data["iconAnimMode"] as? Double == 0.0) IconAnimMode.STATIC else IconAnimMode.FLOAT
            // 界面尺寸档位：无字段（旧版本升级）落默认 3；越界/非法值同样落默认
            guiScaleMode = GuiScaleMode.fromOrdinal((data["guiScaleMode"] as? Double)?.toInt())
            // 无字段（旧版本升级）按新默认「开」
            hoverPreview = data["hoverPreview"] as? Boolean ?: true
            // 物品侧独立开关：无字段（旧版本升级）同样按新默认「开」
            hoverPreviewItem = data["hoverPreviewItem"] as? Boolean ?: true
            customCursor = data["customCursor"] as? Boolean ?: true
            // 快速展示键：无字段（旧版本升级）按默认「按住」
            quickShowcasePressOnce = data["quickShowcasePressOnce"] as? Boolean ?: false
            // 余额 HUD 的存款余额行：无字段（旧版本升级）按新默认「开」
            showDepositBalance = data["showDepositBalance"] as? Boolean ?: true
            // 聊天预览常驻时长：无字段（旧版本升级）默认 5 秒；非法值同样落默认
            chatPreviewPinSeconds = ((data["chatPreviewPinSeconds"] as? Double)?.toInt() ?: 5)
                .takeIf { it in CHAT_PREVIEW_PIN_CHOICES } ?: 5
            // 位置：无字段（旧版本升级）按左上角；越界值钳回 0~1
            balanceHudX = ((data["balanceHudX"] as? Double)?.toFloat() ?: 0f).coerceIn(0f, 1f)
            balanceHudY = ((data["balanceHudY"] as? Double)?.toFloat() ?: 0f).coerceIn(0f, 1f)
            // 无字段（旧版本升级）按新默认「开」
            updateNotice = data["updateNotice"] as? Boolean ?: true
            // ID 卡模型旋转：无字段（旧版本升级）按默认「关」= 跟随鼠标
            idCardSpin = data["idCardSpin"] as? Boolean ?: false
            // 快速指令绑定：无字段（旧版本升级）⇒ 8 个空槽；**逐槽容错** ——
            // 缺项 / 类型不对 / command 为空的条目一律落空槽，绝不整体失败（数据层铁律）
            val quickBinds = data["quickCommands"] as? List<*>
            quickCommands = List(QUICK_COMMAND_SLOTS) { i ->
                val entry = quickBinds?.getOrNull(i) as? Map<*, *>
                val command = (entry?.get("command") as? String)?.trim().orEmpty()
                if (command.isEmpty()) null
                else QuickCommandBind((entry?.get("name") as? String)?.trim().orEmpty(), command)
            }
            // 通知（2026-10-07 新增）：无字段（旧版本升级）同样按新默认「开」
            marketNotice = data["marketNotice"] as? Boolean ?: true
            marketNoticeSound = data["marketNoticeSound"] as? Boolean ?: true
            // 彩蛋：贴图窗口隐藏 tab 的解锁状态（无字段 = 未解锁）
            photoSecretTabUnlocked = data["photoSecretTabUnlocked"] as? Boolean ?: false
            if (legacy != null) save()
        } catch (e: Exception) {
            CobbleMarketClient.LOGGER.warn("Failed to load client config: ${e.message}")
            save()
        }
    }

    fun setCelebrationOnMarketBuy(v: Boolean) {
        celebrationOnMarketBuy = v
        save()
    }

    fun setMarketNotice(v: Boolean) {
        marketNotice = v
        save()
    }

    fun setMarketNoticeSound(v: Boolean) {
        marketNoticeSound = v
        save()
    }

    /** 照片编辑器隐藏 tab 解锁（彩蛋，解锁后永久保留） */
    fun setPhotoSecretTabUnlocked(v: Boolean) {
        photoSecretTabUnlocked = v
        save()
    }

    /** 快速展示键：按住 / 按一下（设置弹窗两态循环调用） */
    fun setQuickShowcasePressOnce(v: Boolean) {
        quickShowcasePressOnce = v
        save()
    }

    /** 聊天展示预览的点击常驻时长（设置弹窗循环档位调用；非法值落默认 5 秒） */
    fun setChatPreviewPinSeconds(v: Int) {
        chatPreviewPinSeconds = v.takeIf { it in CHAT_PREVIEW_PIN_CHOICES } ?: 5
        save()
    }

    /** 余额 HUD 是否显示存款余额（设置弹窗开关调用） */
    fun setShowDepositBalance(v: Boolean) {
        showDepositBalance = v
        save()
    }

    fun setCelebrationOnAuctionAndOrder(v: Boolean) {
        celebrationOnAuctionAndOrder = v
        save()
    }

    fun setCelebrationItemOnMarketBuy(v: Boolean) {
        celebrationItemOnMarketBuy = v
        save()
    }

    fun setCelebrationItemOnAuctionAndOrder(v: Boolean) {
        celebrationItemOnAuctionAndOrder = v
        save()
    }

    fun setDropOverflowOnClaim(v: Boolean) {
        dropOverflowOnClaim = v
        save()
    }

    fun setMarketAnimation(v: Boolean) {
        marketAnimation = v
        save()
    }

    fun setPikachuRunLoop(v: Boolean) {
        pikachuRunLoop = v
        save()
    }

    fun setGroudonFly(v: Boolean) {
        groudonFly = v
        save()
    }

    fun setHoverPreview(v: Boolean) {
        hoverPreview = v
        save()
    }

    fun setHoverPreviewItem(v: Boolean) {
        hoverPreviewItem = v
        save()
    }

    fun setCustomCursor(v: Boolean) {
        customCursor = v
        save()
    }

    /** ID 卡模型旋转模式（ID 卡界面里模型右下角的小按钮切换） */
    fun setIdCardSpin(v: Boolean) {
        idCardSpin = v
        save()
    }

    /**
     * 写入 / 清除某个快捷指令槽（快速功能界面的绑定弹窗调用）。
     * [bind] = null 表示清除该槽（按钮回到加号）。
     */
    fun setQuickCommand(slot: Int, bind: QuickCommandBind?) {
        if (slot !in 0 until QUICK_COMMAND_SLOTS) return
        quickCommands = quickCommands.toMutableList().also { it[slot] = bind }
        save()
        // 1.4.2：快捷指令按玩家存服务端（本地仍保存，作断线/单机兜底）
        pushQuickCommandsToServer()
    }

    /**
     * 把当前 8 槽上传到服务端（1.4.2：快捷指令以服务端为准，更新客户端/换设备不丢）。
     * 未连接服务器（主菜单）时静默跳过；上传失败不影响本地保存。
     */
    fun pushQuickCommandsToServer() {
        if (MinecraftClient.getInstance().player == null) return
        runCatching {
            sendToServer(
                SaveQuickCommandsPayload(
                    quickCommands.map { q -> q?.let { QuickCommandSlotData(it.name, it.command) } }
                )
            )
        }
    }

    /**
     * 服务端下发（1.4.2）：
     * - `present = true` ⇒ **以服务端为准**覆盖本地并落盘（不再回传，防循环）
     * - `present = false` 且本地有绑定 ⇒ 上传本地（老玩家首次连接自动迁移；服务端保存后即有记录）
     */
    fun applyServerQuickCommands(present: Boolean, slots: List<QuickCommandSlotData?>) {
        if (present) {
            quickCommands = List(QUICK_COMMAND_SLOTS) { i ->
                slots.getOrNull(i)?.takeIf { it.command.isNotBlank() }
                    ?.let { QuickCommandBind(it.name, it.command) }
            }
            save()
        } else if (quickCommands.any { it != null }) {
            pushQuickCommandsToServer()
        }
    }

    fun setBalanceHudMode(v: BalanceHudMode) {
        balanceHudMode = v
        save()
    }

    /** 两态循环：STATIC ↔ FLOAT */
    fun cycleIconAnimMode(): IconAnimMode {
        iconAnimMode = when (iconAnimMode) {
            IconAnimMode.STATIC -> IconAnimMode.FLOAT
            IconAnimMode.FLOAT -> IconAnimMode.STATIC
        }
        save()
        return iconAnimMode
    }

    /** 六态循环：跟随原版 → 1 → 2 → 3 → 4 → 5 → 跟随原版 */
    fun cycleGuiScaleMode(): GuiScaleMode {
        guiScaleMode = when (guiScaleMode) {
            GuiScaleMode.VANILLA -> GuiScaleMode.S1
            GuiScaleMode.S1 -> GuiScaleMode.S2
            GuiScaleMode.S2 -> GuiScaleMode.S3
            GuiScaleMode.S3 -> GuiScaleMode.S4
            GuiScaleMode.S4 -> GuiScaleMode.S5
            GuiScaleMode.S5 -> GuiScaleMode.VANILLA
        }
        save()
        return guiScaleMode
    }

    /** 保存余额 HUD 位置（归一化坐标，越界自动钳制）：位置编辑界面点「确定」时调用 */
    fun setBalanceHudPosition(x: Float, y: Float) {
        balanceHudX = x.coerceIn(0f, 1f)
        balanceHudY = y.coerceIn(0f, 1f)
        save()
    }

    /** 「有新版本可用」提示开关（设置面板里的开关调它） */
    fun setUpdateNotice(v: Boolean) {
        updateNotice = v
        save()
    }

    /** 三态循环：ALWAYS → ON_CHANGE → OFF → ALWAYS */
    fun cycleBalanceHudMode(): BalanceHudMode {
        balanceHudMode = when (balanceHudMode) {
            BalanceHudMode.ALWAYS -> BalanceHudMode.ON_CHANGE
            BalanceHudMode.ON_CHANGE -> BalanceHudMode.OFF
            BalanceHudMode.OFF -> BalanceHudMode.ALWAYS
        }
        save()
        return balanceHudMode
    }

    private fun save() {
        try {
            configFile.writeText(
                gson.toJson(
                    mapOf(
                        "_comments" to mapOf(
                            "celebrationOnMarketBuy" to "市场直接购买精灵时是否播放庆祝动画（含 RP 商城；个人设置，可在市场入口界面右下角的设置里改）/ Whether to play the celebration animation when buying a Pokémon directly from the market (including the RP shop; personal setting, editable via the gear button on the market entry screen)",
                            "celebrationOnAuctionAndOrder" to "拍卖成交、求购单接受交付时是否播放庆祝动画（个人设置，同上）/ Whether to play the celebration animation when winning an auction or accepting a buy order delivery (personal setting, same place)",
                            "celebrationItemOnMarketBuy" to "市场上直接购买物品时是否播放庆祝动画（含 RP 商城；个人设置，与精灵侧各自独立，同上）/ Whether to play the celebration animation when buying an item directly from the market (including the RP shop; personal setting, independent from the Pokemon side, same place)",
                            "celebrationItemOnAuctionAndOrder" to "拍卖成交、求购单接受交付（物品）时是否播放庆祝动画（个人设置，同上）/ Whether to play the celebration animation when winning an auction or accepting a buy order delivery (items) (personal setting, same place)",
                            "dropOverflowOnClaim" to "领取待领取物品时，装不下的部分掉落在地（可能消失或被他人捡走，风险自负）/ When claiming item returns, drop the parts that don't fit into the inventory onto the ground (they may despawn or be picked up by others — at your own risk)",
                            "marketAnimation" to "市场动画总开关：控制进入市场动画（入口掉落）与关闭市场动画（界面整体上滑出屏）（个人设置，可在市场入口界面右下角的设置里改）/ Master switch for market animations: controls the entry animation (drop onto the entry screen) and the close animation (screen slides up and out) (personal setting, editable via the gear button on the market entry screen)",
                            "pikachuRunLoop" to "皮卡丘跑步机：开启后皮卡丘绕入口/管理面板背景边缘环绕跑（默认沿背景顶部直线跑）/ Pikachu Treadmill: when on, Pikachu runs around the border of the entry/admin background instead of the straight top run",
                            "groudonFly" to "据说固拉多一生都在寻找这个按钮：开启后固拉多在精灵市场/上架选择界面穿梭飞行 / It is said Groudon spends its whole life looking for this button: when on, Groudon flies across the pokemon market and sell-select screens",
                            "balanceHudMode" to "余额 HUD 显示模式（含 RP 那一行，两行同显同隐）：0=一直显示（默认），1=余额变动时显示 5 秒，2=关闭；可在市场入口界面右下角的设置里改 / Balance HUD mode (includes the RP row — both rows show and hide together): 0=always show (default), 1=show 5 seconds when the balance changes, 2=off; editable via the gear button on the market entry screen",
                            "iconAnimMode" to "精灵图标展示模式：0=完全静态，1=动态（默认，播放 Cobblemon 内置待机动画）；可在市场入口界面右下角的设置里改 / Pokemon icon mode: 0=static, 1=dynamic (default, plays Cobblemon's built-in idle animation); editable via the gear button on the market entry screen",
                            "guiScaleMode" to "本模组界面的尺寸档位：0=跟随原版（与本模组所有界面的尺寸都不受影响），1~5=固定档位（口径同原版「界面尺寸」：档位 N ⇒ 界面按「窗口物理宽 ÷ N」排布，只影响本模组的界面，聊天框/其他模组界面不受影响），默认 3；可在市场入口界面右下角的设置里改。⚠ 屏幕越大，固定档位下本模组界面占屏比例越小，4K 玩家建议改回 0 / GUI scale of this mod's screens: 0=follow vanilla (this mod's screens are completely unaffected), 1~5=fixed scale (same meaning as vanilla's GUI Scale: scale N lays out the screen as if the window were N× smaller; only affects this mod's screens — the chat, toasts and other mods' screens are unaffected), default 3; editable via the gear button on the market entry screen. Note: on larger monitors a fixed scale makes this mod's screens occupy proportionally less of the screen — 4K players may prefer 0",
                            "hoverPreview" to "悬停精灵行时在屏幕左侧显示该精灵的放大预览（个人设置，可在市场入口界面右下角的设置里改）/ Show a large preview of the Pokemon on the left side of the screen when hovering its row (personal setting, editable via the gear button on the market entry screen)",
                            "hoverPreviewItem" to "悬停物品格时在屏幕左侧显示该物品的放大预览（个人设置，与精灵侧各自独立，同上）/ Show a large preview of the item on the left side of the screen when hovering its slot (personal setting, independent from the Pokemon side, same place)",
                            "customCursor" to "在本模组的界面里用模组自带的图标代替系统鼠标箭头（个人设置，默认开启；用系统光标主题的玩家可关掉）/ Replace the system mouse arrow with the mod's own icon while in this mod's screens (personal setting, on by default; turn off if you use a custom system cursor theme)",
                            "quickShowcasePressOnce" to "快速展示键的行为：false=按住（松开时展示鼠标悬停的框，默认），true=按一下（按键打开、点框展示、再按一次关闭）；可在市场入口界面右下角的设置里改 / Quick showcase key behavior: false=hold (release to showcase the hovered box, default), true=press once (press to open, click a box to showcase, press again to close); editable via the gear button on the market entry screen",
                            "chatPreviewPinSeconds" to "聊天展示预览的点击常驻时长（秒，默认 5，可选 3/5/10/15/30）：悬停聊天里的展示播报时，提示「点击常驻屏幕 X 秒」，点击后大图固定显示这么久；可在市场入口界面右下角的设置里改 / How long a chat showcase preview stays pinned on screen after clicking it, in seconds (default 5; one of 3/5/10/15/30); editable via the gear button on the market entry screen",
                            "showDepositBalance" to "余额 HUD 是否显示喵喵银行存款余额（默认开；存款为 0 时不显示，位置在主货币与 RP 之间）；可在市场入口界面右下角的设置里改 / Whether the balance HUD shows your Meowth Bank deposit balance (on by default; hidden when the deposit is 0, placed between the main currency and RP); editable via the gear button on the market entry screen",
                            "balanceHudX" to "余额 HUD 水平位置（0=贴左，1=贴右，0.5=居中）；由设置里的「余额HUD位置设置 → 自定义」拖动写入，手改请填 0~1 / Balance HUD horizontal position (0=left, 1=right, 0.5=centered); written by dragging in Settings → Balance HUD position → Custom; keep within 0~1 if editing by hand",
                            "balanceHudY" to "余额 HUD 垂直位置（0=贴顶，1=贴底，0.5=居中）；同样由拖动写入 / Balance HUD vertical position (0=top, 1=bottom, 0.5=centered); likewise written by dragging",
                            "updateNotice" to "有新版本可用时是否提示（个人设置，默认开；可在市场入口界面右下角的设置里改）。开启时**每次进入世界后**、第一次打开市场界面会提示一次（退出存档重进、重连服务器都算），直到你更新为止。查的是官网的一个版本文件，不带任何玩家信息 / Whether to show a chat notice when a newer version is available (personal setting, on by default; editable via the gear button on the market entry screen). When on, it shows once per world join — the first time you open a market screen (leaving and re-entering a world counts too) — until you update. It reads a single version file from our website and sends no player information",
                            "marketNotice" to "别人在市场挂单 / 拍卖场上架时，是否在屏幕顶部弹一个圆形气泡通知（个人设置，默认开；可在市场入口界面右下角的设置里改）。关掉则既不显示也不响。⚠ 只管这个气泡 —— 拍卖场原本就有的聊天栏播报不受它影响 / Whether to pop a round on-screen notice at the top of the screen when someone else lists an item or Pokémon on the market or auctions (personal setting, on by default; editable via the gear button on the market entry screen). Off hides the notice and mutes it. ⚠ This covers the bubble only — the auction house's own chat broadcast is unaffected",
                            "marketNoticeSound" to "上面那个通知的提示音（个人设置，默认开；只在通知本身开着时有效）/ The sound played with the market listing notice above (personal setting, on by default; only meaningful while the notice itself is on)",
                            "idCardSpin" to "市场 ID 卡的玩家模型是否原地旋转（false=跟随鼠标，默认；由 ID 卡里模型右下角的小按钮切换；分享到聊天栏的 ID 卡始终旋转）/ Whether the player model on the market ID card spins in place (false=follow the mouse, default; toggled by the small button at the bottom-right of the model; ID cards shared to chat always spin)",
                            "quickCommands" to "快速功能界面（按住快速展示键）里 ID 卡两侧的 8 个快捷指令槽：每槽 {name=按钮短名（可留空）, command=要发送的指令}。点击按钮等价于在聊天框输入指令并回车 —— 权限仍由服务器判定，且**不占用展示冷却**（快捷指令不算展示）。留空的槽显示加号按钮。改绑定请用界面里的右键编辑，不建议手改此段 / The 8 quick-command slots beside the ID card in the quick showcase screen: each entry is {name = short button label (optional), command = the command to send as if typed in chat}. Using a slot does not consume the showcase cooldown, and permissions are still enforced by the server. Empty slots show a plus button. Use right-click in the screen to edit; hand-editing this block is not recommended",
                            "_note" to "服主还可在服务端配置 cobblemarket.json 的 celebrationAnimationEnabled 里全局关闭动画，那种情况下本文件的开关不起作用 / The server owner can also disable animations globally via celebrationAnimationEnabled in the server-side cobblemarket.json, in which case these switches have no effect"
                        ),
                        "celebrationOnMarketBuy" to celebrationOnMarketBuy,
                        "celebrationOnAuctionAndOrder" to celebrationOnAuctionAndOrder,
                        "celebrationItemOnMarketBuy" to celebrationItemOnMarketBuy,
                        "celebrationItemOnAuctionAndOrder" to celebrationItemOnAuctionAndOrder,
                        "dropOverflowOnClaim" to dropOverflowOnClaim,
                        "marketAnimation" to marketAnimation,
                        "pikachuRunLoop" to pikachuRunLoop,
                        "groudonFly" to groudonFly,
                        "balanceHudMode" to balanceHudMode.ordinal,
                        "iconAnimMode" to iconAnimMode.ordinal,
                        "guiScaleMode" to guiScaleMode.ordinal,
                        "hoverPreview" to hoverPreview,
                        "hoverPreviewItem" to hoverPreviewItem,
                        "customCursor" to customCursor,
                        "quickShowcasePressOnce" to quickShowcasePressOnce,
                        "chatPreviewPinSeconds" to chatPreviewPinSeconds,
                        "showDepositBalance" to showDepositBalance,
                        "balanceHudX" to balanceHudX,
                        "balanceHudY" to balanceHudY,
                        "updateNotice" to updateNotice,
                        "marketNotice" to marketNotice,
                        "marketNoticeSound" to marketNoticeSound,
                        "idCardSpin" to idCardSpin,
                        // 空槽写空串（而不是 null）：Gson 的 Map 序列化对 null 值的处理与字段不同，
                        // 空串读回来同样是空槽（见 load），不必依赖序列化细节
                        "quickCommands" to quickCommands.map { bind ->
                            mapOf(
                                "name" to (bind?.name ?: ""),
                                "command" to (bind?.command ?: "")
                            )
                        },
                        // 彩蛋状态：照常落盘，但不在 _comments 里写说明（不剧透）
                        "photoSecretTabUnlocked" to photoSecretTabUnlocked
                    )
                )
            )
        } catch (e: Exception) {
            CobbleMarketClient.LOGGER.warn("Failed to save client config: ${e.message}")
        }
    }
}
