package com.shusheng.cobblemarket.screen

import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState
import com.cobblemon.mod.common.pokemon.RenderablePokemon
import com.shusheng.cobblemarket.client.BalanceCache
import com.shusheng.cobblemarket.client.ClientConfig
import com.shusheng.cobblemarket.client.ClientPermissionCache
import com.shusheng.cobblemarket.client.CloseAnimation
import com.shusheng.cobblemarket.client.CobbleMarketClient
import com.shusheng.cobblemarket.client.CustomCloseAnimationScreen
import com.shusheng.cobblemarket.client.CustomShopCooldownCache
import com.shusheng.cobblemarket.client.GuiColors
import com.shusheng.cobblemarket.client.ShopCardDiscountCache
import com.shusheng.cobblemarket.client.drawShopCardIcon
import com.shusheng.cobblemarket.client.ItemCelebrationAnimation
import com.shusheng.cobblemarket.client.PokemonCelebrationAnimation
import com.shusheng.cobblemarket.client.amountWithUnit
import com.shusheng.cobblemarket.client.formatPriceLong
import com.shusheng.cobblemarket.client.icon.IconRegistry
import com.shusheng.cobblemarket.client.icon.PokemonIconRenderer
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.client.playSpinTickSound
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.currency.ShopEntry
import com.shusheng.cobblemarket.network.AnnounceGachaShinyPayload
import com.shusheng.cobblemarket.network.CelebrationSource
import com.shusheng.cobblemarket.network.RequestShopCardDiscountPayload
import com.shusheng.cobblemarket.network.ConfirmGachaDeliveryPayload
import com.shusheng.cobblemarket.network.GachaRollResultPayload
import com.shusheng.cobblemarket.network.RollGachaPayload
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.util.RemainingTime
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.StringNbtReader
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * **抽奖店界面**（2026-11-27，P2 骨架 + 开关动画）。
 *
 * 与普通购买店 / 领取店的小网格完全不同：沿用同一张商店背景，但中部是一条
 * **横向滚动抽奖带**（中间格最大、左右两侧递减，CSGO 开箱式），底部是「抽一次 / 十连」
 * 两个按钮。没有精灵/物品 tab、没有「出售记录」——抽奖店只有一条奖池。
 *
 * 打开 / 关闭动画与标题 / 返回按钮位置照搬 [PointsMarketScreen] 的自定义商店：
 * - 打开：从**首帧鼠标位置**（≈右键 NPC 的点击点）的一小块放大到全屏（220ms ease-out，
 *   内容最后 20% 淡入）
 * - 关闭：打开动画的严格反向，缩回同一个点（100ms，动画播完在 [tick] 里切界面）
 *
 * 当前进度（P2）：静态骨架。奖池数据（档位）与抽取在 P1b/P3 接入；
 * 现在点击按钮给「奖池尚未配置」提示。
 *
 * ⚠ 必须在 `isMarketScreen` 白名单里（E 键关闭 / 自定义光标）。
 */
class GachaShopScreen(
    val shopId: String,
    private val shopName: String,
    /** 从管理界面打开的：Esc 返回管理界面，而不是回游戏 */
    private val returnToAdmin: Boolean = false,
    /** 结算币种（整店一个）：抽奖价格与扣费都用它 */
    val shopCurrency: MarketCurrency = MarketCurrency.POINTS,
    /** 每次抽奖价格（0 = 免费）；十连 = ×10（卡片折扣在服务端结算） */
    val gachaPrice: Long = 0L,
    /**
     * 空闲展示带（服务端按奖池真实规则采样的展示用奖品 SNBT）。
     * 奖池区平时**循环滚动展示**这些内容；空 = 没配奖池 / 采样失败，退回占位空槽。
     */
    private val displayBandRaw: List<String> = emptyList(),
    /** 本店**是否提供十连抽**（默认 false = 只建「抽一次」按钮并居中；服务端 roll 是最终判据，2026-11-29） */
    private val allowTenPull: Boolean = false,
    /** 各档位颜色（0xRRGGBB，0 = 不覆盖）与权重 —— 顶部档位概率一览行（2026-11-30 追加） */
    private val gachaTierColors: List<Int> = emptyList(),
    private val gachaTierWeights: List<Int> = emptyList(),
) : Screen(Text.literal(shopName.ifEmpty { shopId })), CustomCloseAnimationScreen {

    private data class BgRect(val x: Int, val y: Int, val w: Int, val h: Int)

    private var backButton: NineSliceButton? = null

    /** 「编辑奖池」「查看抽奖记录」按钮 —— 与返回按钮一起跟随抽奖按钮置灰（见 [applyRollButtonState]） */
    private var editPoolButton: NineSliceButton? = null
    private var historyButton: NineSliceButton? = null
    private var drawOnceButton: NineSliceButton? = null
    private var drawTenButton: NineSliceButton? = null

    // ── 抽取（2026-11-28，P3）──
    /** 抽奖结果弹窗（null = 关闭）；单抽 1 个、十连 10 个 */
    private var resultItems: List<ResultItem>? = null
    /** 请求在途（防连点；收到回执或超时后复位） */
    private var rollInFlight = false
    private var rollSentAt = 0L

    /**
     * 本次抽奖的奖品还在服务端**待领取**里等发放（2026-11-29 用户拍板：先写待领取，
     * 展示结束才发放）。客户端在「展示结束」时发确认包：
     * 单抽庆祝动画播完 / 单抽或十连结果窗打开。提前关界面 ⇒ 不发，奖品留待领取手动领。
     */
    private var awaitingDelivery = false

    /** 结果弹窗的一个奖品：图标渲染对象在这里一次性建好（render 每帧只读） */
    private class ResultItem(
        val kind: String,
        val tierName: String,
        val name: Text,
        val shiny: Boolean = false,
        /** 精灵：物种 id / aspects（**不含 shiny**，庆祝动画按 [shiny] 单独叠加）—— 单抽庆祝动画用 */
        val speciesId: String = "",
        val aspects: List<String> = emptyList(),
        val stack: ItemStack? = null,
        val renderable: RenderablePokemon? = null,
        val state: FloatingState? = null,
        /** 档位颜色（0xRRGGBB；0 = 不覆盖）—— 奖池格子的九宫格内部区填色（2026-11-30） */
        val tierColor: Int = 0,
    )

    /** 空闲展示带（懒解析，renderable 只建一次；空 = 奖池没配 / 采样失败 ⇒ 退回占位空槽） */
    private val idleBand: List<ResultItem> by lazy {
        displayBandRaw.mapNotNull { parseReward(it) }
    }

    /**
     * **顶部档位概率一览**（2026-11-30）：(颜色, 概率百分比)，按概率**从大到小**排序
     * （稳定排序 ⇒ 同概率保持服务端配置顺序）。概率口径与档位管理列表一致 =
     * 档位权重 / 全部档位权重和。颜色与权重两表等长（服务端同源同序），zip 取短防御。
     */
    private val tierStats: List<Pair<Int, Double>> by lazy {
        val total = gachaTierWeights.sum().coerceAtLeast(1)
        gachaTierColors.zip(gachaTierWeights) { c, w -> c to w * 100.0 / total }
            .sortedByDescending { it.second }
    }

    // ── 滚动动画（CSGO 式）：单抽 1 条带、十连每条奖品 1 条、依次连滚（2026-11-29）──
    /** 滚动带（非空 = 动画播放中；播完转 [resultItems]） */
    private var spinBands: List<List<ResultItem>>? = null
    /** 当前正在播第几条带（十连连滚）；单抽恒 0 */
    private var spinBandIndex = 0
    private var spinStopIndex = 0
    private var spinStartAt = 0L
    /** 动画结束后要展示的结果（动画中先存这里） */
    private var spinResult: List<ResultItem>? = null

    /**
     * 单抽庆祝动画播放期间的**冻结带**：停格后动画从中央槽放大起飞，这期间奖池带必须
     * **停在停格画面**（结果精灵留在中央槽），动画播完才恢复空闲流动 ——
     * 否则 [finishSpin] 一切回空闲展示带，中央格立刻换成别的精灵（2026-11-29 用户报）。
     * 同时保留中央槽的金色高亮（这就是本次抽中的结果）。
     */
    private var frozenBand: List<ResultItem>? = null
    /** 冻结带的停格下标（结果格位于 [frozenStop]） */
    private var frozenStop = 0

    // ── 滚动滴答音（2026-11-29）──
    /** 累计已划过的格数余量：满 1 格响一声（快 → 密、慢 → 稀，停格即停） */
    private var spinTickAccum = 0f
    /** 上一次结算时已划过的格数（按当前这条带的缓动进度算，单调递增） */
    private var spinTickCells = 0f

    // ── 打开动画（照 PointsMarketScreen 的自定义商店） ──
    /** 一个界面实例只播一次；resize 重跑 init 不重播 */
    private var openAnimStarted = false
    private var openAnimStart = 0L
    private var openAnimOriginX = 0f
    private var openAnimOriginY = 0f
    private var openAnimOriginCaptured = false

    private val openAnimMs = 220L

    /** 起手缩放（相对最终背景）：从鼠标位置的一小块长到全屏 */
    private val openAnimStartScale = 0.06f

    private fun openAnimRaw(): Float =
        ((System.currentTimeMillis() - openAnimStart).toFloat() / openAnimMs).coerceIn(0f, 1f)

    private fun openAnimActive(): Boolean = openAnimStarted && openAnimRaw() < 1f

    // ── 关闭动画（打开动画的严格反向） ──
    private var closeAnimStarted = false
    private var closeAnimStart = 0L
    private var closeAnimTarget: Screen? = null

    /** 关闭时长对齐入口界面的关闭动画（[CloseAnimation.DURATION_MS] = 100ms） */
    private val closeAnimMs = CloseAnimation.DURATION_MS

    private fun closeAnimRaw(): Float =
        ((System.currentTimeMillis() - closeAnimStart).toFloat() / closeAnimMs).coerceIn(0f, 1f)

    override fun isCustomCloseActive(): Boolean = closeAnimStarted

    override fun startCustomClose(target: Screen?): Boolean {
        if (closeAnimStarted) return false
        closeAnimStarted = true
        closeAnimStart = System.currentTimeMillis()
        closeAnimTarget = target
        return true
    }

    private fun finishCustomClose() {
        closeAnimStarted = false
        val to = closeAnimTarget
        closeAnimTarget = null
        client?.setScreen(to)
    }

    private fun bgScale(): Float = min(
        width * (1f - MARGIN_RATIO * 2f) / TEX_W,
        height * (1f - MARGIN_RATIO * 2f) / TEX_H
    )

    private fun bgRect(): BgRect {
        val scale = bgScale()
        val w = (TEX_W * scale).roundToInt()
        val h = (TEX_H * scale).roundToInt()
        return BgRect((width - w) / 2, (height - h) / 2, w, h)
    }

    private fun borderInset(): Int = (TEX_BORDER * bgScale()).roundToInt()

    /** 原图坐标（1280×720 口径）→ 当前缩放下的逻辑像素 */
    private fun texPx(value: Int): Int = (value * bgScale()).roundToInt()

    /** 返回按钮行（自定义商店右上角）：与购买店同一个位置口径 */
    private fun redeemRowY(bg: BgRect): Int = bg.y + borderInset() + ROW_TOP_OFFSET

    override fun init() {
        super.init()
        // 打开动画只在**界面实例第一次 init** 时启动；resize 会重跑 init，别让动画重播
        if (!openAnimStarted) {
            openAnimStarted = true
            openAnimStart = System.currentTimeMillis()
        }

        val bg = bgRect()
        val inset = borderInset()

        // 返回按钮：右上角（与自定义购买店同款 50×16、同一位置）
        backButton = NineSliceButton(
            bg.x + bg.w - inset - BACK_W, redeemRowY(bg), BACK_W, BACK_H,
            Text.literal(""),
            {
                // 滚动动画播完前不许离开界面（2026-11-30 用户拍板，见 [isSpinActive]）
                if (!isSpinActive()) {
                    val target: Screen? = if (returnToAdmin) CustomShopAdminScreen() else null
                    CloseAnimation.start(target)
                }
            },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        )
        addDrawableChild(backButton!!)

        // 「编辑奖池」：仅权限者，放在返回按钮左侧（与返回按钮同一行）
        if (canManage()) {
            val label = Text.translatable("cobblemarket.gacha.admin.edit_pool")
            val w = (textRenderer.getWidth(label) + 12).coerceAtLeast(60)
            val editButton = NineSliceButton(
                bg.x + bg.w - inset - BACK_W - 8 - w, redeemRowY(bg), w, 16, label,
                {
                    // 滚动动画播完前不许离开界面（见 [isSpinActive]；置灰期间 active=false 本就点不到，这里双保险）
                    if (!isSpinActive()) {
                        client?.setScreen(
                            GachaTierAdminScreen(shopId, shopName, returnScreen = this@GachaShopScreen)
                        )
                    }
                }
            )
            editPoolButton = editButton
            addDrawableChild(editButton)
        }

        // 「查看抽奖记录」：仅服主 / 持 `points.shop` 的人（与购买店的记录入口同判据、同位置）
        if (canManage()) {
            val label = Text.translatable("cobblemarket.shop_history.gacha_button")
            val w = (textRenderer.getWidth(label) + 12).coerceAtLeast(76)
            val historyBtn = NineSliceButton(
                bg.x + inset, redeemRowY(bg), w, 16, label,
                {
                    // 滚动动画播完前不许离开界面（见 [isSpinActive]；置灰期间 active=false 本就点不到，这里双保险）
                    if (!isSpinActive()) {
                        client?.setScreen(
                            HistoryScreen(
                                showAll = true,
                                shopId = shopId,
                                gachaOnly = true,
                                shopTitle = Text.literal(shopName.ifEmpty { shopId }),
                                returnScreen = this@GachaShopScreen
                            )
                        )
                    }
                }
            )
            historyButton = historyBtn
            addDrawableChild(historyBtn)
        }

        // 底部：抽一次 / 十连（P3：已接通真实抽取）
        // 位置对齐购买店的底栏（距背景底 BACK_BOTTOM 原图px）——别落在面板中间
        val by = bg.y + bg.h - texPx(BACK_BOTTOM) - DRAW_BTN_H
        if (allowTenPull) {
            val bx = bg.x + bg.w / 2 - (DRAW_BTN_W * 2 + DRAW_BTN_GAP) / 2
            drawOnceButton = NineSliceButton(
                bx, by, DRAW_BTN_W, DRAW_BTN_H,
                drawButtonLabel(1),
                { startRoll(tenPull = false) }
            )
            drawTenButton = NineSliceButton(
                bx + DRAW_BTN_W + DRAW_BTN_GAP, by, DRAW_BTN_W, DRAW_BTN_H,
                drawButtonLabel(10),
                { startRoll(tenPull = true) }
            )
            addDrawableChild(drawOnceButton!!)
            addDrawableChild(drawTenButton!!)
        } else {
            // 本店不提供十连：只建「抽一次」、单键居中（2026-11-29 用户口径）
            val bx = bg.x + bg.w / 2 - DRAW_BTN_W / 2
            drawOnceButton = NineSliceButton(
                bx, by, DRAW_BTN_W, DRAW_BTN_H,
                drawButtonLabel(1),
                { startRoll(tenPull = false) }
            )
            addDrawableChild(drawOnceButton!!)
        }
        // 卡片购买折扣（2026-11-30）：与购买店同款往返 —— 打开界面时问一次，
        // 回包后按钮显示折后价 + 卡片图标（服务端 roll 扣款本来就是折后价，别让界面显示原价）
        sendToServer(RequestShopCardDiscountPayload(shopId))
        applyRollButtonState()
    }

    /** 编辑 / 查看记录入口的判据（与购买店 `canEditShop()` 同口径，不认 OP） */
    private fun canManage(): Boolean =
        ClientPermissionCache.isServerOwner() || ClientPermissionCache.has(MarketPermissions.POINTS_SHOP)

    // ── 抽取（P3）──

    /** 单抽 / 十连：在途 / 结果窗 / 庆祝动画中 / 冷却先挡，再发请求（服务端是最终判据） */
    private fun startRoll(tenPull: Boolean) {
        if (rollInFlight || resultItems != null) return
        // 上一抽的庆祝动画（约 4 秒）还没播完 ⇒ 不开新一轮滚动（2026-11-29 用户要求）。
        // 按钮已置灰，这里再挡一道是逻辑层的兜底
        if (celebrationBusy()) return
        val remaining = CustomShopCooldownCache.shopRemainingOf(shopId)
        if (remaining > 0) {
            playFailSound()
            client?.player?.sendMessage(cooldownText(remaining), false)
            return
        }
        rollInFlight = true
        rollSentAt = System.currentTimeMillis()
        applyRollButtonState()
        sendToServer(RollGachaPayload(shopId, tenPull))
    }

    /** 服务端回执（[com.shusheng.cobblemarket.client.CobbleMarketClient] 转发）：成功播动画 / 开结果窗 */
    fun onRollResult(payload: GachaRollResultPayload) {
        if (payload.shopId != shopId) return
        rollInFlight = false
        if (payload.success) {
            // 奖品已在服务端待领取：等展示结束发确认包再真正发放
            awaitingDelivery = true
            val rewards = payload.rewards.mapNotNull { parseReward(it) }
            // ⚠ 滚动带**必须保持长度**（服务端 stopIndex 按固定 48 格算）：无效格用空占位
            //   而不是丢弃，否则带子变短、停格位置整体错位（2026-11-30）
            val single = payload.spin.map { parseReward(it) ?: emptyResultItem() }
            val bands = payload.spinBands
                .map { band -> band.map { parseReward(it) ?: emptyResultItem() } }
            when {
                // 十连：每条奖品一条带，依次连滚（CSGO 式）
                bands.isNotEmpty() -> {
                    spinBands = bands
                    spinBandIndex = 0
                    spinStopIndex = payload.stopIndex.coerceIn(0, bands.first().size - 1)
                    spinStartAt = System.currentTimeMillis()
                    resetSpinTicks()
                    spinResult = rewards
                }
                // 单抽：一条带
                single.isNotEmpty() -> {
                    spinBands = listOf(single)
                    spinBandIndex = 0
                    spinStopIndex = payload.stopIndex.coerceIn(0, single.size - 1)
                    spinStartAt = System.currentTimeMillis()
                    resetSpinTicks()
                    spinResult = rewards
                }
                else -> resultItems = rewards
            }
        }
        // 失败消息已由服务端打进聊天 + 失败音，这里不重复
        applyRollButtonState()
    }

    /** 当前这条滚动带的条目（null = 没在播） */
    private fun currentSpinBand(): List<ResultItem>? = spinBands?.getOrNull(spinBandIndex)

    /**
     * 抽奖滚动缓动（**两段式时间分配**，2026-11-29 用户四轮要求后的最终结构）：
     *
     * - **快滚段**：[SPIN_FAST_MS] 固定 2.2 秒（**不随总时长变**），quad ease-out 滚掉
     *   [FAST_DISTANCE]≈85% 距离、末端几乎停住 —— 制造「假停」停顿感
     * - **慢速段**：吃掉剩余**全部**时长（[SPIN_MS]=10s ⇒ 约 7.8 秒），把最后约 6 格
     *   一格一格爬完（段内也是 ease-out：越后面越慢），最后屏息落定
     *
     * ⚠ **用户口径「增长的部分就是放缓的长度」**：以后要更缓只加 [SPIN_MS] ——
     *   快滚段时长是常量，增长的时间全额进慢速段。
     * ⚠ 调参史（都实测过，别走回头路）：
     *   - quartic + 3400ms：尾巴掉速太陡，最后大半秒完全静止 ⇒ 用户「感觉没变化」
     *   - quad + 5000ms：减速段仍太短（最后 2 秒就走完 ~3 格）⇒ 用户「还是很快就出结果」
     *   - cubic + 7000ms：单曲线拉长总时段，快滚段也被一起拉长 ⇒ 用户「再放长，长的要是放缓部分」
     *   核心认识：**减速段必须是独立可增长的时间预算**，不能靠拉长单一曲线。
     * ⚠ 画面位移（[drawSpinBand]）与滴答音（[updateSpinTicks]）**必须共用这一份** ——
     *   两处各写一遍的话，调完曲线音画必然不同步。
     */
    private fun spinEased(raw: Float): Float {
        // 速度曲线 = **两段 smoothstep 拼接**：
        //   - 快段 [0, FAST_SPLIT]：速度从 FAST_V0（起步飞快）平滑降到慢段初速
        //   - 慢段 [FAST_SPLIT, 1]：从慢段初速平滑降到 0（最后几格慢慢爬）
        // ⚠ 两段在交界处**速度与加速度都连续**（smoothstep 两端导数均为 0）——
        //   既不会有速度断崖（急刹），也不会有加速度突变（感知上的"刹"）。
        // 慢段初速由「总距离 = 1」解出：v1 = 2 − FAST_SPLIT·FAST_V0。
        // 位置 = 速度的积分：∫(1 − 3k² + 2k³)·dk = k − k³ + k⁴/2（k 为段内归一化时间）。
        //
        // ⚠ 2026-11-29 调参史（用户逐条实报，别走回头路）：
        //   - 单一高次 ease-out（quartic/cubic）：「尾巴完全静止」→ 没变化 / 很快出结果
        //   - 两段 ease-out 拼接：速度断崖 → 「猛踩刹车」
        //   - 两段速度连续拼接：加速度仍突变 → 仍「刹停感太重」
        //   - 单条 smoothstep：加速度平滑，但**峰值只有平均的 2 倍** → 「起步快速滚动没了、整体偏慢」
        //   - 现在：两段 smoothstep（起点速度快 2.25 倍 + 全程 C2 连续）
        val u = raw.coerceIn(0f, 1f)
        val split = FAST_SPLIT
        val v0 = FAST_V0
        val v1 = 2f - split * v0
        fun s(k: Float) = k - k * k * k + k * k * k * k / 2f
        return if (u <= split) {
            split * (v1 * (u / split) + (v0 - v1) * s(u / split))
        } else {
            val dFast = split * (v0 + v1) / 2f
            dFast + (1f - split) * v1 * s((u - split) / (1f - split))
        }
    }

    /** 十连连滚（多条带）—— 每条带的时长比单抽短，不然十连要等太久 */
    private fun isTenSpin(): Boolean = (spinBands?.size ?: 0) > 1

    /**
     * 抽奖滚动动画是否在播 —— **播完前禁止关闭 / 离开界面**（2026-11-30 用户拍板）：
     * E 键 / Esc / 返回 / 编辑奖池 / 查看记录全部拦在动画期间，否则界面提前关闭、
     * 客户端不发 `ConfirmGachaDeliveryPayload`，奖品会落进待领取。
     * 这样「待领取」只会发生在掉线 / 崩溃 / 直接退出游戏这类拦不住的异常场景。
     * ⚠ 不锁：等待回执（无动画，锁了网络卡时会卡死界面；奖品已在待领取里，关了也能手动领）/
     *   庆祝动画（停格那一刻已确认发放）。
     */
    fun isSpinActive(): Boolean = spinBands != null

    /** 覆盖所有 `close()` 路径的兜底（Esc 分支 / 外部调用）——见 [isSpinActive] */
    override fun close() {
        if (isSpinActive()) return
        super.close()
    }

    private fun spinDurationMs(): Long = if (isTenSpin()) SPIN_TEN_MS else SPIN_MS

    /** 当前这条带滚完：还有下一条就接着滚，最后一条滚完切结果窗 */
    private fun advanceSpin() {
        val bands = spinBands ?: return
        if (spinBandIndex < bands.size - 1) {
            spinBandIndex++
            spinStartAt = System.currentTimeMillis()
            resetSpinTicks()
        } else {
            finishSpin()
        }
    }

    /** 换一条带 / 开始滚动时清零滴答计数（进度与欠账都要从 0 重算） */
    private fun resetSpinTicks() {
        spinTickAccum = 0f
        spinTickCells = 0f
    }

    /**
     * 滚动带**滴答音**：格子从中央指针下划过时响一声 —— 频率跟着缓动速度走
     * （起步一格接一格很密，减速后自然拉稀，停格就停）。2026-11-29 用户要求（CSGO 开箱那种手感）。
     *
     * ⚠ 速度用**已划过的格数**（eased × 停格下标）算，与 [drawSpinBand] 的位移同一套缓动；
     *   自己再写一份进度必然和画面不同步。
     * ⚠ 累计满一格响一次后**清零而不是减一**：高速时一个 tick（50ms）能划过好几格，
     *   减一会欠账、减速后反而连响成一串（背景音轰炸）。
     */
    private fun updateSpinTicks() {
        if (spinBands == null) return
        val raw = ((System.currentTimeMillis() - spinStartAt).toFloat() / spinDurationMs()).coerceIn(0f, 1f)
        val eased = spinEased(raw)
        val cells = eased * spinStopIndex
        spinTickAccum += (cells - spinTickCells).coerceAtLeast(0f)
        spinTickCells = cells
        if (spinTickAccum >= 1f) {
            spinTickAccum = 0f
            playSpinTickSound()
        }
    }

    /**
     * 滚动动画结束（自然播完 / 被跳过）：
     * - **单抽**：不弹结果窗 —— 精灵走现成的庆祝动画（从滚动带中央放大、飞向屏幕中央），
     *   物品走物品庆祝动画；玩家个人开关关掉动画时退回结果窗
     * - **十连**：打开 5×2 结果窗（窗口打开期间奖池带图标全部隐藏，见 [drawIdleBand]）
     */
    private fun finishSpin() {
        val bands = spinBands ?: return
        // **结果揭晓这一刻**（自然播完 / 点击跳过）才通知服务端发全服闪光播报 ——
        // 结算时不发，否则聊天框会提前剧透滚动 / 庆祝动画的结果（2026-11-29 用户实报）。
        // 服务端只暂存了播报行（内容由服务端生成），这里只是触发时机、一次性消费
        sendToServer(AnnounceGachaShinyPayload())
        // 成功反馈音也在这里（服务端结算时不发，点击瞬间响会剧透「抽中了」）——
        // 与揭晓动画同帧起响（2026-11-29 用户要求）
        CobbleMarketClient.playResultSound(true)
        val results = spinResult
        val single = bands.size == 1
        spinBands = null
        spinBandIndex = 0
        spinResult = null
        val item = results?.takeIf { results.size == 1 }?.firstOrNull()
        if (single && item != null && playResultCelebration(item)) {
            // 庆祝动画从中央槽起飞：奖池带切成**冻结带**停在停格画面（结果精灵留在中央），
            // 动画播完在 tick 里解除、恢复空闲流动（2026-11-29 用户报「动画没播完网格就变了」）
            frozenBand = bands.first()
            frozenStop = spinStopIndex
            // **停格那一刻就发放**（2026-11-29 用户拍板：玩家已看到滚到哪个奖品，不必等庆祝动画）
            confirmDelivery()
            applyRollButtonState()
            return
        }
        resultItems = results
        // 结果窗打开 = 展示结束（十连按用户拍板的口径；单抽在动画关掉时同此）→ 发放奖品
        confirmDelivery()
        applyRollButtonState()
    }

    /**
     * 「展示结束 → 发放奖品」：发确认包让服务端把本次奖品从待领取取出。
     * 防重：`awaitingDelivery` 只置位一次、发完即清。
     */
    private fun confirmDelivery() {
        if (!awaitingDelivery) return
        awaitingDelivery = false
        sendToServer(ConfirmGachaDeliveryPayload())
    }

    /**
     * 单抽结果用**现成的庆祝动画**展示（2026-11-29 用户拍板：不要结果窗）：
     * 从滚动带停格的中央位置起飞，飞到屏幕中央播战吼 / 动作再淡出。
     * @return true = 已经交给动画播放（调用方**不要再开结果窗**）；false = 走不了动画，退回结果窗
     */
    private fun playResultCelebration(item: ResultItem): Boolean {
        // 个人开关关掉对应动画时退回结果窗 —— 免得玩家什么都看不到
        val enabled = if (item.kind == ShopEntry.KIND_POKEMON) {
            ClientConfig.celebrationOnMarketBuy
        } else {
            ClientConfig.celebrationItemOnMarketBuy
        }
        if (!enabled) return false
        val bg = bgRect()
        val cy = (dividerTopY(bg) + dividerBottomY(bg)) / 2
        // 起点 = **中央阶梯槽**（滚动带停格的位置），尺寸与槽位同源
        val slots = staircaseSlots(bg)
        val centerSlot = slots.getOrNull(slots.size / 2)
        val cellSize = centerSlot?.get(1) ?: 64
        val cellCenterX = centerSlot?.get(0) ?: (bg.x + bg.w / 2)
        val x = cellCenterX - cellSize / 2
        val y = cy - cellSize / 2
        if (item.kind == ShopEntry.KIND_POKEMON) {
            if (item.speciesId.isEmpty()) return false
            // 起点 = 网格里**实际画出来的**精灵矩形（同样按 [POKEMON_ICON_RATIO] 居中，见 [drawBand]）——
            // 用整格会在格子边缘起飞、和屏幕上的精灵错位
            val iconSize = (cellSize * POKEMON_ICON_RATIO).roundToInt()
            val ix = cellCenterX - iconSize / 2
            val iy = cy - iconSize / 2
            // ⚠ centerAnchorY 必须与奖池带里图标的渲染口径一致（[drawBand] 走默认锚点 y+1）——
            //   用 true（格子中线）会比网格里低半格，看起来"从偏下方播放"（2026-11-29 用户实测）
            PokemonCelebrationAnimation.setPendingOrigin(
                PokemonCelebrationAnimation.Origin.ofIcon(ix, iy, iconSize, centerAnchorY = false)
            )
            PokemonCelebrationAnimation.trigger(
                item.speciesId, item.aspects, item.shiny, CelebrationSource.GACHA.name
            )
            return true
        }
        val stack = item.stack ?: return false
        val rm = client?.world?.registryManager ?: return false
        val nbt = runCatching { stack.encode(rm) as? NbtCompound }.getOrNull() ?: return false
        ItemCelebrationAnimation.setPendingOrigin(
            ItemCelebrationAnimation.Origin.ofIcon(x, y, cellSize)
        )
        ItemCelebrationAnimation.trigger(nbt, stack.count, CelebrationSource.GACHA.name)
        return true
    }

    /**
     * 回执 SNBT → 结果窗条目（结构见 [GachaRollResultPayload] 注释）。
     *
     * ⚠ 解析失败的物品（含服务端的空占位 `"{}"`）**返回 null** —— 之前会保留成
     * 「stack 为空的物品条目」，空闲展示带把它当成正常内容循环显示，看起来就是某一格
     * 突然空了（2026-11-30 用户报「网格有一格突然消失」）。
     * 滚动带需要保持长度的场景用 [emptyResultItem] 兜底（见 [onRollResult]）。
     */
    private fun parseReward(raw: String): ResultItem? {
        val nbt = runCatching { StringNbtReader.parse(raw) }.getOrNull() ?: return null
        val kind = nbt.getString("kind")
        val tier = nbt.getString("tier")
        // 档位颜色（新键；缺键 = 0 = 用默认底色；只取低 24 位）
        val tierColor = if (nbt.contains("col")) nbt.getInt("col") and 0xFFFFFF else 0
        if (kind == ShopEntry.KIND_POKEMON) {
            val speciesId = nbt.getString("species")
            val aspects = nbt.getString("aspects").split(",").filter { it.isNotBlank() }
            val shiny = nbt.getBoolean("shiny")
            val species = Identifier.tryParse(speciesId)
                ?.let { com.cobblemon.mod.common.api.pokemon.PokemonSpecies.getByIdentifier(it) }
                ?: return null
            return ResultItem(
                kind = kind,
                tierName = tier,
                name = species.translatedName,
                shiny = shiny,
                speciesId = speciesId,
                aspects = aspects.filter { it != "shiny" },
                renderable = RenderablePokemon(species, aspects.toMutableSet(), ItemStack.EMPTY),
                state = FloatingState(),
                tierColor = tierColor
            )
        }
        val itemNbt = runCatching { StringNbtReader.parse(nbt.getString("item")) }.getOrNull()
            ?: return null
        val registry = client?.world?.registryManager ?: return null
        val stack = runCatching { ItemStack.fromNbtOrEmpty(registry, itemNbt) }.getOrNull()
            ?: return null
        return ResultItem(
            kind = kind, tierName = tier, name = stack.name, stack = stack, tierColor = tierColor
        )
    }

    /** 滚动带的**空占位格**：数据无效时保持带子长度（停格位置不错位），绘制时什么都不画 */
    private fun emptyResultItem(): ResultItem = ResultItem(
        kind = ShopEntry.KIND_ITEM, tierName = "", name = Text.empty()
    )

    /** 按钮置灰：在途 / 滚动中 / 庆祝动画中 / 结果窗开着 / 整店冷却中（每 tick 刷，任一结束自动恢复） */
    private fun applyRollButtonState() {
        val cooldown = CustomShopCooldownCache.shopRemainingOf(shopId) > 0
        // 瞬态（请求在途 / 动画 / 结果窗）：**吞点击**（避免重复抽 / 动画期间再发包）
        val busy = rollInFlight || spinBands != null || resultItems != null || celebrationBusy()
        // ⚠ 冷却中**不吞点击**：与购买店同一做法（按钮只 dimmed、保持 active）——
        //   点击要能走到 [startRoll] 的冷却分支，播**失败音 + 聊天提示**；
        //   之前 active=false 把点击吞掉，玩家点了毫无反应（2026-11-30 用户报）。
        drawOnceButton?.active = !busy
        drawTenButton?.active = !busy
        // ⚠ active=false 只把**文字**变灰（并吞点击），按钮贴图本身不动 ——
        //   整体置灰要靠 dimmed（贴图盖半透明黑遮罩，同购买店冷却按钮的做法，2026-11-29 用户报）
        drawOnceButton?.dimmed = busy || cooldown
        drawTenButton?.dimmed = busy || cooldown
        // **离开类按钮跟随抽奖按钮一起置灰**（2026-11-30 用户要求）：返回 / 编辑奖池 / 查看记录 ——
        // busy 期间 active=false（吞点击）+ dimmed（视觉变暗），否则界面提前关掉、客户端不发确认，
        // 奖品会落进待领取。只跟随 busy、**不跟随冷却**（冷却中照样能退出界面）。
        // busy 都有终点：回执 3 秒兜底 / 结果窗随时可关 / 动画与庆祝时长有限 ⇒ 不会锁死界面。
        listOfNotNull(backButton, editPoolButton, historyButton).forEach {
            it.active = !busy
            it.dimmed = busy
        }
    }

    /** 单抽的庆祝动画是否还在播（精灵 / 物品两个动画对象都可能承载上一抽的结果） */
    private fun celebrationBusy(): Boolean =
        PokemonCelebrationAnimation.isBusy() || ItemCelebrationAnimation.isBusy()

    private fun cooldownText(remainingMs: Long): Text = Text.translatable(
        "cobblemarket.points.store.err.on_cooldown",
        RemainingTime.text(
            System.currentTimeMillis() + remainingMs,
            // 抽奖专用「可抽奖」，别用购买店的「可购买」（2026-11-30 排查）
            "cobblemarket.gacha.cooldown_ready",
            localizedUnits = true
        )
    ).formatted(Formatting.RED)

    /**
     * 界面用的「冷却中：xx」（不设色）—— 照购买店「购买按钮左侧灰字」的模板
     * （词条 `buy_cooldown`，与 [cooldownText] 的聊天错误词条分开：一个中性展示、一个报错）
     */
    private fun cooldownLine(remainingMs: Long): Text = Text.translatable(
        "cobblemarket.points.store.buy_cooldown",
        RemainingTime.text(
            System.currentTimeMillis() + remainingMs,
            "cobblemarket.gacha.cooldown_ready",
            localizedUnits = true
        )
    )

    /**
     * 抽奖结果窗（十连）：5×2 网格。
     *
     * 格子**与奖池带同款底**（弹窗底图「杯子」+ 精灵格垫精灵球剪影）——
     * 不再用列表行的蓝色选中框，**不显示名字 / 档位 / 闪光★等任何文字**：
     * 模型本身就是内容（闪光形态直接看模型），窗口上只留底部「点击任意处关闭」提示
     * （2026-11-29 用户拍板）。
     */
    private fun drawResultDialog(context: DrawContext, delta: Float) {
        val items = resultItems ?: return
        val cols = 5
        val rows = ((items.size + cols - 1) / cols).coerceAtLeast(1)
        val cell = 64
        val gap = 10
        val pad = 16
        val bottomH = 22
        val w = minOf(pad * 2 + cols * cell + (cols - 1) * gap, width - 20)
        val h = pad * 2 + rows * cell + (rows - 1) * gap + bottomH
        val x = (width - w) / 2
        val y = (height - h) / 2
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, w, h, 0, DIALOG_BACKGROUND_TEX_H)
        items.forEachIndexed { i, item ->
            val gx = x + pad + (i % cols) * (cell + gap)
            val gy = y + pad + (i / cols) * (cell + gap)
            // 格子底：与奖池带同一个「杯子」
            drawNineSlice(
                context, DIALOG_BACKGROUND_TEXTURE, gx, gy, cell, cell,
                0, DIALOG_BACKGROUND_TEX_H
            )
            // 档位颜色（2026-11-30）：像素级遮罩染内部区 —— 与奖池带同一口径（见 drawBand 注释）
            drawDialogInnerTint(context, gx, gy, cell, cell, item.tierColor)
            // 精灵格垫精灵球剪影（与奖池带一致；物品格不垫）
            if (item.kind == ShopEntry.KIND_POKEMON) {
                val art = (cell * SLOT_ART_RATIO).roundToInt()
                drawPokemonSlot(context, gx + (cell - art) / 2, gy + (cell - art) / 2, art)
            }
            // 图标：精灵 3D（本窗口内一次性建好的 renderable）/ 物品放大
            drawRewardIcon(context, item, gx.toFloat(), gy.toFloat(), cell.toFloat(), delta)
        }
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.gacha.result_hint"),
            x + w / 2, y + h - 14, 0xAAAAAA
        )
    }

    override fun shouldPause() = false

    override fun tick() {
        super.tick()
        // 关闭动画播完：在这里切界面（render 里 setScreen 会搅乱光标锁定状态）
        if (closeAnimStarted && closeAnimRaw() >= 1f) finishCustomClose()
        // 回执丢失兜底（服务端节流 / 断线）：3 秒无回执复位，别把按钮永久锁死
        if (rollInFlight && System.currentTimeMillis() - rollSentAt > 3000) {
            rollInFlight = false
        }
        // 滚动带播完：十连就接着滚下一条，最后一条滚完 → 结果窗
        if (spinBands != null && System.currentTimeMillis() - spinStartAt >= spinDurationMs()) {
            advanceSpin()
        }
        // 滴答音：格子从指针下划过的节奏（速度越快越密、减速拉稀、停格即停）
        updateSpinTicks()
        // 单抽庆祝动画播完：解除停格，奖池带恢复空闲流动（动画期间中央槽保持抽中的结果）。
        // ⚠ 发放已在停格那一刻做掉（finishSpin），这里不再确认
        if (frozenBand != null && !celebrationBusy()) {
            frozenBand = null
        }
        applyRollButtonState()
    }

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        val bg = bgRect()
        drawBackgroundScaled(context, bg.x, bg.y, bg.w, bg.h)
        // 标题 / 分割线 / 奖池带画在**背景层**（super.render 会先跑这里、再画控件）——
        // ⚠ 必须在庆祝动画**之前**落屏：单抽的庆祝动画由 ScreenMixin 挂在 `super.render()` 尾部绘制，
        //   而原来 drawDecor 在 super.render **之后**才画 ⇒ 奖池带的底图/图标帧末绘制时把飞出来的
        //   物品图标整个盖住（2026-11-29 用户报「抽到物品没有动画」—— 动画其实在播，只是看不见）。
        drawDecor(context, delta)
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        // ⚠ 项目约定：必须在最开头（头部跟随 / 点击叫声的命中判定）
        IconRegistry.beginFrame(mouseX, mouseY)

        // 关闭动画：缩回打开时的鼠标点（≈右键的 NPC）
        if (closeAnimStarted) {
            captureOpenOrigin(mouseX, mouseY)
            renderCloseAnimation(context, delta)
            return
        }
        // 打开动画：首帧记下鼠标位置（= 玩家右键 NPC 的点击点）
        if (openAnimActive()) {
            captureOpenOrigin(mouseX, mouseY)
            renderOpenAnimation(context, delta)
            return
        }

        super.render(context, mouseX, mouseY, delta)
        // ⚠ drawDecor（标题/分割线/奖池带）已移到 renderBackground —— 见那里的注释
        // 结果弹窗最后画（盖在奖池带与按钮之上）
        drawResultDialog(context, delta)
    }

    private fun captureOpenOrigin(mouseX: Int, mouseY: Int) {
        if (openAnimOriginCaptured) return
        openAnimOriginX = mouseX.toFloat()
        openAnimOriginY = mouseY.toFloat()
        openAnimOriginCaptured = true
    }

    /**
     * 标题 + 上下分割线 + 奖池滚动带 —— 由 [renderBackground] 调用（背景层，先于控件与庆祝动画落屏）。
     * ⚠ 别再挪回 `render()` 的 super.render 之后：会盖住 ScreenMixin 在 super.render 尾部画的庆祝动画。
     */
    private fun drawDecor(context: DrawContext, delta: Float) {
        val bg = bgRect()
        // 标题：金色样式挂在 Text 上，行色仍是白（全模组统一写法）
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.literal(shopName.ifEmpty { shopId }).formatted(Formatting.GOLD),
            bg.x + bg.w / 2, bg.y + texPx(TITLE_TOP), 0xFFFFFF
        )
        // 两条红色分割线：与购买店同一套位置口径（上 = 记录行下、下 = 底栏上方），
        // 夹出中间的奖池滚动带区域
        val lineLeft = bg.x + texPx(POOL_EDGE) - DIVIDER_EXTEND
        val lineRight = bg.x + bg.w - texPx(POOL_EDGE) + DIVIDER_EXTEND
        val lineTop = dividerTopY(bg)
        val lineBottom = dividerBottomY(bg)
        context.fill(lineLeft, lineTop, lineRight, lineTop + 1, GuiColors.DIVIDER)
        context.fill(lineLeft, lineBottom, lineRight, lineBottom + 1, GuiColors.DIVIDER)
        // 档位概率一览行（2026-11-30）：按钮行与上分割线之间，各档空槽 + 概率、水平居中
        drawTierStatsRow(context, bg)
        // 滚动动画中画滚动带；单抽庆祝动画期间画**冻结带**（停格画面，结果精灵留在中央）；
        // 其余时候画**真实奖池的循环展示带**（没数据才退回占位空槽）
        when {
            spinBands != null -> drawSpinBand(context, delta)
            frozenBand != null -> drawFrozenBand(context, delta)
            else -> drawIdleBand(context, bg, delta)
        }
        // ⚠ 原来按钮上方有一行「抽一次 X · 十连 Y」价格 —— 2026-11-29 用户拍板去掉，
        //   价格与次数直接写进按钮文案（见 [drawButtonLabel]）。冷却倒计时在按钮行左侧（见下）
        // **卡片价格优惠**（2026-11-30，照购买确认窗的案例）：按钮上方一行「[卡图标] 价格优惠 N%」
        drawCardDiscountLine(context, bg)
        // 冷却中：倒计时画在「抽一次」按钮**左侧**（灰字，垂直居中于按钮行）——
        // 与购买店「购买按钮左侧的冷却中」同款模板；放不下就钳到内容区左缘
        val remaining = CustomShopCooldownCache.shopRemainingOf(shopId)
        if (remaining > 0) {
            // 冷却文本贴**按钮行实际左缘**（两键 / 单键居中两种布局）
            val btnLeft = if (allowTenPull) {
                bg.x + bg.w / 2 - (DRAW_BTN_W * 2 + DRAW_BTN_GAP) / 2
            } else {
                bg.x + bg.w / 2 - DRAW_BTN_W / 2
            }
            val btnRowW = if (allowTenPull) DRAW_BTN_W * 2 + DRAW_BTN_GAP else DRAW_BTN_W
            val btnTop = bg.y + bg.h - texPx(BACK_BOTTOM) - DRAW_BTN_H
            val line = cooldownLine(remaining)
            val lineW = textRenderer.getWidth(line)
            val textY = btnTop + (DRAW_BTN_H - 8) / 2
            val textX = (btnLeft - 8 - lineW)
                .coerceAtLeast(bg.x + texPx(POOL_EDGE))
            context.drawTextWithShadow(textRenderer, line, textX, textY, 0xAAAAAA)
            // 两键（抽一次 + 十连）共用一个冷却 ⇒ **右侧再对称画一条**（2026-11-30 用户要求）：
            // 左右各一条正好「夹住」两个按钮；单键时只左侧（与购买店单按钮的口径一致）
            if (allowTenPull) {
                val btnRight = btnLeft + btnRowW
                val rightX = (btnRight + 8)
                    .coerceAtMost(bg.x + bg.w - texPx(POOL_EDGE) - lineW)
                context.drawTextWithShadow(textRenderer, line, rightX, textY, 0xAAAAAA)
            }
        }
    }

    /**
     * 抽奖按钮文案：「金额 + 货币单位 ×次数」（2026-11-29 用户拍板 —— 价格与次数直接写在按钮上，
     * 不再单独画按钮上方的价格行；免费显示「免费 ×N」）。
     * [count] = 1 / 10，十连价格 = 单价 × 10（与 [GachaService] 的扣款口径一致）。
     */
    private fun drawButtonLabel(count: Int): Text {
        val price: Text = if (gachaPrice <= 0L) {
            Text.translatable("cobblemarket.gacha.free")
        } else {
            // 真实金额 → 金色 GOLD 0xFFAA00（金额着色铁律）；「×N」是陪衬文字不设色。
            // RP 图标自带白色样式（pointsIcon），不会被外层金色染掉。
            // ⚠ 卡片折扣**不在这里**：照购买确认窗的案例，优惠显示在按钮上方单独一行
            //   （[drawCardDiscountLine]），按钮本身只放原价（2026-11-30 用户纠正）。
            amountWithUnit(
                formatPriceLong(gachaPrice * count),
                shopCurrency == MarketCurrency.POINTS,
                BalanceCache.currencyName,
                inline = true
            ).formatted(Formatting.GOLD)
        }
        return Text.translatable("cobblemarket.gacha.btn_label", price, count)
    }

    /**
     * **卡片价格优惠**（2026-11-30）：**照搬 RP 商城购买确认窗的现成案例** ——
     * 抽奖按钮上方一行「[卡图标] 价格优惠 N%」（同图标、同词条、同橙色 0xFFCC33），
     * 居中于抽奖按钮（两键时居中于两键）。没折扣 / 还没收到包时不画。
     */
    private fun drawCardDiscountLine(context: DrawContext, bg: BgRect) {
        val rate = ShopCardDiscountCache.rateOf(shopId)
        if (rate <= 0.0) return
        val line = Text.translatable(
            "cobblemarket.points.store.card_discount",
            com.shusheng.cobblemarket.util.discountPercentTextWithSymbol(rate)
        )
        val iconSize = 16
        val gap = 3
        val totalW = iconSize + gap + textRenderer.getWidth(line)
        val btnLeft = if (allowTenPull) {
            bg.x + bg.w / 2 - (DRAW_BTN_W * 2 + DRAW_BTN_GAP) / 2
        } else {
            bg.x + bg.w / 2 - DRAW_BTN_W / 2
        }
        val btnRowW = if (allowTenPull) DRAW_BTN_W * 2 + DRAW_BTN_GAP else DRAW_BTN_W
        val left = btnLeft + (btnRowW - totalW) / 2
        val lineY = bg.y + bg.h - texPx(BACK_BOTTOM) - DRAW_BTN_H - 12
        drawShopCardIcon(context, ShopCardDiscountCache.cardOf(shopId), left, lineY - 5, iconSize)
        context.drawTextWithShadow(textRenderer, line, left + iconSize + gap, lineY, 0xFFCC33)
    }

    /**
     * 上分割线：记录行（[redeemRowY]）下方让出 [STATS_ROW_H]（给档位概率一览行，
     * 2026-11-30 —— 下移 20px；原来距按钮行只有 [DIVIDER_GAP]）
     */
    private fun dividerTopY(bg: BgRect): Int = bg.y + borderInset() + 16 + STATS_ROW_H

    /** 下分割线：底部按钮行上方 [STATS_ROW_H]（与上方对称上移 20px，两线向中间收） */
    private fun dividerBottomY(bg: BgRect): Int =
        bg.y + bg.h - texPx(BACK_BOTTOM) - BACK_H - STATS_ROW_H

    /**
     * **顶部档位概率一览行**（2026-11-30 用户要求）：每个档位一组「迷你空槽 + 概率」，
     * 按概率从大到小**从左往右**、整行**水平居中**（3 档 3 组居中、8 档 8 组居中）。
     *
     * - 空槽 = 与奖池带 / 结果窗同款「杯子」九宫格 + 内部渐变染色 ⇒ 看到的就是该档格子的最终样子
     * - 概率 = `%.1f%`，金色（与档位管理列表的概率列同色）
     * - 放不下时先压组间距（14 → 4），再缩格子（20 → 16）—— 8 档在 1x 小窗口也能放下
     * - 画在 [drawDecor]（renderBackground 背景层），滚动 / 庆祝动画期间常驻
     */
    private fun drawTierStatsRow(context: DrawContext, bg: BgRect) {
        if (tierStats.isEmpty()) return
        val availLeft = bg.x + texPx(POOL_EDGE)
        val availRight = bg.x + bg.w - texPx(POOL_EDGE)
        val avail = availRight - availLeft
        val labels = tierStats.map { "%.1f%%".format(it.second) }
        // 文字宽实测（默认字体非等宽，不能按字符数估）
        val textWs = labels.map { textRenderer.getWidth(it) }
        var cell = STATS_CELL
        var gap = 14
        fun totalW(c: Int, g: Int): Int =
            tierStats.indices.sumOf { c + STATS_TEXT_GAP + textWs[it] } + g * (tierStats.size - 1)
        while (totalW(cell, gap) > avail && gap > 4) gap--
        if (totalW(cell, gap) > avail && cell > 16) cell = 16
        // 行区域 = 按钮行（16 高）与上分割线之间；格子垂直居中
        val top = bg.y + borderInset() + 16
        val y = top + (STATS_ROW_H - cell) / 2
        var x = (availLeft + availRight - totalW(cell, gap)) / 2
        tierStats.forEachIndexed { i, (color, _) ->
            drawNineSlice(
                context, DIALOG_BACKGROUND_TEXTURE, x, y, cell, cell,
                0, DIALOG_BACKGROUND_TEX_H
            )
            drawDialogInnerTint(context, x, y, cell, cell, color)
            context.drawTextWithShadow(
                textRenderer, Text.literal(labels[i]),
                x + cell + STATS_TEXT_GAP, y + (cell - 8) / 2, 0xFFD700
            )
            x += cell + STATS_TEXT_GAP + textWs[i] + gap
        }
    }

    /**
     * 打开动画：面板从鼠标位置的一小块长到正常大小（ease-out），内容最后 20% 淡入。
     * 与购买店同一套参数与曲线。
     */
    private fun renderOpenAnimation(context: DrawContext, delta: Float) {
        val bg = bgRect()
        val t = openAnimRaw()
        val eased = 1f - (1f - t) * (1f - t)
        val scale = openAnimStartScale + (1f - openAnimStartScale) * eased
        val centerX = openAnimOriginX + (bg.x + bg.w / 2f - openAnimOriginX) * eased
        val centerY = openAnimOriginY + (bg.y + bg.h / 2f - openAnimOriginY) * eased
        val w = (bg.w * scale).roundToInt().coerceAtLeast(1)
        val h = (bg.h * scale).roundToInt().coerceAtLeast(1)
        drawBackgroundScaled(
            context,
            (centerX - w / 2f).roundToInt(),
            (centerY - h / 2f).roundToInt(),
            w, h
        )

        val alpha = ((t - 0.8f) / 0.2f).coerceIn(0f, 1f)
        if (alpha <= 0f) return
        context.setShaderColor(alpha, alpha, alpha, alpha)
        try {
            drawDecor(context, delta)
        } finally {
            context.setShaderColor(1f, 1f, 1f, 1f)
        }
    }

    /**
     * 关闭动画：打开动画的严格反向（时间反演）。面板整体在最后 40% 淡出，
     * 否则动画到点后要等下一次 tick 才切界面，会停在一个小面板上顿一下。
     */
    private fun renderCloseAnimation(context: DrawContext, delta: Float) {
        val bg = bgRect()
        val t = closeAnimRaw()
        val eased = t * t
        val scale = 1f + (openAnimStartScale - 1f) * eased
        val bgCx = bg.x + bg.w / 2f
        val bgCy = bg.y + bg.h / 2f
        val centerX = bgCx + (openAnimOriginX - bgCx) * eased
        val centerY = bgCy + (openAnimOriginY - bgCy) * eased
        val w = (bg.w * scale).roundToInt().coerceAtLeast(1)
        val h = (bg.h * scale).roundToInt().coerceAtLeast(1)
        val panelAlpha = ((1f - t) / 0.4f).coerceIn(0f, 1f)
        context.setShaderColor(panelAlpha, panelAlpha, panelAlpha, panelAlpha)
        try {
            drawBackgroundScaled(
                context,
                (centerX - w / 2f).roundToInt(),
                (centerY - h / 2f).roundToInt(),
                w, h
            )
        } finally {
            context.setShaderColor(1f, 1f, 1f, 1f)
        }

        val alpha = (1f - t / 0.2f).coerceIn(0f, 1f) * panelAlpha
        if (alpha <= 0f) return
        context.setShaderColor(alpha, alpha, alpha, alpha)
        try {
            drawDecor(context, delta)
        } finally {
            context.setShaderColor(1f, 1f, 1f, 1f)
        }
    }

    /** 奖池滚动带的**静态占位**（P3 换成真实奖池 + 滚动动画） */
    /**
     * **空闲奖池展示带**（2026-11-29）：把服务端采样的展示带**缓慢向左循环滚动**
     * （CSGO 箱子内容预览的感觉），让玩家一眼看出池子里能出什么。
     * ⚠ 数据是服务端按奖池真实权重 / 禁止名单采样的 —— 客户端自己不猜奖池内容。
     * ⚠ 3D 图标每帧带 `delta` 渲染，模型本身在动，不是静态贴图。
     */
    private fun drawIdleBand(context: DrawContext, bg: BgRect, delta: Float) {
        val items = idleBand
        if (items.isEmpty()) {
            drawPoolPlaceholder(context, bg)
            return
        }
        // 慢速循环：每 [IDLE_SLIDE_MS] 走一格；stream 按奖品数取模 ⇒ 循环处无缝
        val period = IDLE_SLIDE_MS
        val now = System.currentTimeMillis()
        val base = (now / period) % items.size
        val frac = ((now % period).toFloat() / period).coerceIn(0f, 1f)
        // ⚠ 十连结果窗打开期间**隐藏奖池带里的全部图标**（只留空槽）——
        //   3D 模型会写深度缓冲、2D 窗口盖不住它们（会「透窗」），这是 2026-11-29 用户拍板的处理方式。
        //   ⚠ 别再尝试用 flush + 清深度去盖：那个方案在这里不适用（模型与窗口同帧叠加渲染顺序不可控）。
        drawBand(
            context, bg, items, base.toFloat() + frac, delta,
            hideIcons = resultItems != null, highlightCenter = false
        )
    }

    /**
     * 单抽庆祝动画期间的**停格画面**：滚动带冻结在停格位置 —— 抽中的结果精灵留在中央槽、
     * 中央金色高亮保持（就是本次抽中的结果）；动画播完（[tick] 里检测 [celebrationBusy] 变 false）
     * 才解除、恢复 [drawIdleBand] 的空闲流动。
     */
    private fun drawFrozenBand(context: DrawContext, delta: Float) {
        val items = frozenBand ?: return
        // 结果那只（流下标 = frozenStop，位于中央槽）的图标**不画** —— 它正被庆祝动画放大接管，
        // 网格里只留空槽底图：看起来是「这只精灵从格子里出来了」，而不是同一只出现两份
        drawBand(
            context, bgRect(), items, frozenStop.toFloat(), delta,
            hideIcons = false, highlightCenter = true, hideIconIndex = frozenStop
        )
    }

    /**
     * 画一条**阶梯式**奖品带（空闲循环 / 抽奖滚动**共用这一套**，2026-11-29 用户点名）：
     * 槽位固定（[staircaseSlots]：中心最大、两侧 0.85 递减），奖品按 [stream]（已划过的格数）
     * 从右往左流过槽位 —— 空闲时慢速循环；抽奖时用缓动推进、停格时结果落在中央槽。
     * 槽位底图用**弹窗底图**（与占位空槽同一套「杯子」），不是列表行底图。
     *
     * @param hideIcons 只画空槽、不画图标（十连结果窗打开时用：3D 模型会透窗）
     * @param highlightCenter 高亮中央落点槽（滚动停格时描金边）
     * @param hideIconIndex **只隐藏这个流下标对应的图标**（底图照画）：单抽庆祝动画从中央槽起飞时，
     *   结果那只由动画接管、网格里不能再留一份 —— 否则同一只精灵双影，网格看起来像块模板
     *   （2026-11-29 用户要求「应该是这只精灵从网格里出来了」）
     */
    private fun drawBand(
        context: DrawContext, bg: BgRect, items: List<ResultItem>, stream: Float, delta: Float,
        hideIcons: Boolean, highlightCenter: Boolean,
        hideIconIndex: Int = -1,
    ) {
        val slots = staircaseSlots(bg)
        if (slots.size < 3 || items.isEmpty()) {
            drawPoolPlaceholder(context, bg)
            return
        }
        val n = slots.size
        val centerIdx = n / 2
        val clipLeft = bg.x + texPx(POOL_EDGE)
        val clipRight = bg.x + bg.w - texPx(POOL_EDGE)
        val top = dividerTopY(bg)
        val bottom = dividerBottomY(bg)
        val cy = (top + bottom) / 2
        // 第 i 个奖品位于连续槽位坐标 u = centerIdx + (i - stream)：stream 增大 ⇒ 向左流
        val base = kotlin.math.floor(stream).toInt()
        // 遍历范围按「可见槽位 u ∈ [-0.5, n-0.5]」反解：i = u - centerIdx + stream
        // ⇒ 起点 = base - centerIdx（再左留 1 格取整余量）。⚠ 曾写成 base - 2，左侧 centerIdx-2 格
        // 从未被遍历 ⇒ 最左几个槽位底图和图标都不画（2026-11-29 用户报「最左网格提前消失」）
        for (i in (base - centerIdx - 1)..(base - centerIdx + n + 1)) {
            val u = centerIdx + (i - stream)
            if (u < -0.5f || u > n - 0.5f) continue
            val a = kotlin.math.floor(u).toInt()
            val frac = u - a
            val ia = a.coerceIn(0, n - 1)
            val ib = (a + 1).coerceIn(0, n - 1)
            val cx = slots[ia][0] + (slots[ib][0] - slots[ia][0]) * frac
            val sizeF = slots[ia][1] + (slots[ib][1] - slots[ia][1]) * frac
            val leftF = cx - sizeF / 2f
            if (leftF + sizeF < clipLeft || leftF > clipRight) continue
            val topF = cy - sizeF / 2f
            // **每格单独裁剪**（2026-11-29 用户报「精灵图标上下左右都没做切割」+「物品图标
            // 滚到某个位置就消失、精灵也会」）：原来只在整条带上开一次 scissor（只挡内容区
            // 边界），格子本身不裁 ⇒ 3D 模型溢出到相邻格；按 i 从左到右的绘制顺序里，
            // 邻格（先画）的物品图标会被本格模型的**深度**剔除（物品是立即渲染、吃深度测试，
            // 底图是 2D 批次不吃 ⇒ 底图在、图标没），邻格的精灵也会被后画的大模型**颜色**盖掉。
            // 现在底图 / 剪影 / 图标全部裁在「格子矩形 ∩ 奖池可见区」内 —— 溢出被切平、
            // 邻格互不干扰。两端被切断的格子照旧只露交集部分。
            // ⚠ 每格结束前必须 context.draw()：批次提交时才应用当时的 scissor，
            //   不同格子的顶点不能混进同一批、否则会套着别人的裁剪框落屏。
            val scL = maxOf(clipLeft, kotlin.math.floor(leftF).toInt())
            val scR = minOf(clipRight, kotlin.math.ceil(leftF + sizeF).toInt())
            val scT = maxOf(top, kotlin.math.floor(topF).toInt())
            val scB = minOf(bottom, kotlin.math.ceil(topF + sizeF).toInt())
            if (scR <= scL || scB <= scT) continue
            context.enableScissor(scL, scT, scR, scB)
            try {
                // i 会随时间无限增长（空闲带一直在流）⇒ 用 floorMod 取正余数
                val item = items[Math.floorMod(i.toLong(), items.size.toLong()).toInt()]
                // 底图：九宫格只有整数 API ⇒ 画在「向上取整」的整数空间里，外层矩阵补亚像素缩放 + 平移。
                // ⚠ 直接取整再画会让慢速缩放 1px 一档地跳 —— 尺寸和位置都必须按浮点走
                //   （2026-11-29 用户报「网格和精灵同时缩小，一点一点的，卡卡的」）
                val sInt = kotlin.math.ceil(sizeF).toInt().coerceAtLeast(8)
                val k = sizeF / sInt
                context.matrices.push()
                context.matrices.translate(leftF.toDouble(), topF.toDouble(), 0.0)
                context.matrices.scale(k, k, 1f)
                drawNineSlice(
                    context, DIALOG_BACKGROUND_TEXTURE, 0, 0, sInt, sInt,
                    0, DIALOG_BACKGROUND_TEX_H
                )
                // **档位颜色**（2026-11-30）：按**像素级遮罩**染内部区 —— 原图内部填充色不是
                // 内缩 6px 的矩形（带圆角 / 顶部缺口，还延伸进被拉伸的边框带），矩形填色会漏染 /
                // 误染（用户用「擦掉边框」的图指出）。遮罩走与九宫格完全相同的切块拉伸，
                // 染出来的形状 = 原图内部像素渲染后的形状；边框 / 圆角 / 高光一个不碰。
                drawDialogInnerTint(context, 0, 0, sInt, sInt, item.tierColor)
                context.matrices.pop()
                // 精灵格垫**精灵槽位剪影**（pokemon_slot，2D 贴图不会透窗）：格子看起来是
                // 「精灵的座位」；中央槽的精灵被庆祝动画接管、图标隐藏后，留下的空位也有
                // 「空槽」的样子 —— 正是「这只精灵从槽里出来了」（2026-11-29 用户要求）
                if (item.kind == ShopEntry.KIND_POKEMON) {
                    // ⚠ 占位图只占格子中央一圈（别铺满 —— 用户 2026-11-29 报「怎么跟网格一样大」）；
                    //   位置 / 尺寸与底图同走**浮点亚像素**（整数会让它在缩放时 1px 一档地跳）
                    val artSizeF = sizeF * SLOT_ART_RATIO
                    val artLeftF = leftF + (sizeF - artSizeF) / 2f
                    val artTopF = topF + (sizeF - artSizeF) / 2f
                    val artInt = kotlin.math.ceil(artSizeF).toInt().coerceAtLeast(8)
                    val artK = artSizeF / artInt
                    context.matrices.push()
                    context.matrices.translate(artLeftF.toDouble(), artTopF.toDouble(), 0.0)
                    context.matrices.scale(artK, artK, 1f)
                    drawPokemonSlot(context, 0, 0, artInt)
                    context.matrices.pop()
                }
                if (!hideIcons && i != hideIconIndex) {
                    // 图标按**真实屏幕浮点坐标**画（不在上面那个底图矩阵里）：注册表 / 裁剪框 /
                    // 头部跟随都按屏幕坐标算。裁剪已由**本格 scissor** 完成 ⇒ 图标自身不用再开
                    // ⚠ 精灵**往里收一圈**（[POKEMON_ICON_RATIO] 居中，与物品 / 精灵球剪影同款）：
                    //   3D 模型按整格渲染时左右贴格子边、被裁剪切到主体（2026-11-29 用户报
                    //   「精灵在网格中左右分割，再往里一点」）。物品在 [drawRewardIcon] 内部已收过。
                    val iconSize = if (item.kind == ShopEntry.KIND_POKEMON) sizeF * POKEMON_ICON_RATIO else sizeF
                    val iconLeft = leftF + (sizeF - iconSize) / 2f
                    val iconTop = topF + (sizeF - iconSize) / 2f
                    drawRewardIcon(context, item, iconLeft, iconTop, iconSize, delta, useScissor = false)
                }
            } finally {
                // 先 flush（本格批次必须在本格 scissor 下提交）再关 scissor
                context.draw()
                context.disableScissor()
            }
        }
        if (highlightCenter) {
            val slot = slots[centerIdx]
            val s = slot[1]
            val left = slot[0] - s / 2
            val gold = 0xFFFFD700.toInt()
            context.fill(left, cy - s / 2, left + s, cy - s / 2 + 1, gold)
            context.fill(left, cy + s / 2 - 1, left + s, cy + s / 2, gold)
            context.fill(left, cy - s / 2, left + 1, cy + s / 2, gold)
            context.fill(left + s - 1, cy - s / 2, left + s, cy + s / 2, gold)
        }
    }

    /**
     * **阶梯式槽位**（原占位带那套，2026-11-29 用户点名保留）：中心最大、向两侧按 0.85 递减，
     * 一路铺到裁切边界之外（两端被切断、看不出尽头）。返回左→右的 `[中心 x, 尺寸]` 列表。
     */
    private fun staircaseSlots(bg: BgRect): List<IntArray> {
        val centerX = bg.x + bg.w / 2
        val k = (bg.w / 640f).coerceIn(0.6f, 1f)
        val ratio = 0.85f
        val gap = (7 * k).roundToInt()
        val centerSize = (128f * k).roundToInt()
        val clipLeft = bg.x + texPx(POOL_EDGE)
        val clipRight = bg.x + bg.w - texPx(POOL_EDGE)
        val halfWidth = (clipRight - clipLeft) / 2
        // 从中心向两侧铺满可见宽度再多铺一格
        val chain = ArrayList<Int>()
        var size = centerSize.toFloat()
        var covered = 0f
        while (covered < halfWidth + centerSize && chain.size < 40) {
            val s = size.roundToInt().coerceAtLeast(8)
            chain.add(s)
            covered += s + gap
            size *= ratio
        }
        // 最外 → 中心 → 最外
        val sizes = chain.asReversed().dropLast(1) + chain
        val out = ArrayList<IntArray>(sizes.size)
        var x = centerX - sizes.sumOf { it.toLong() }.toInt() / 2 -
            gap * (sizes.size - 1) / 2
        sizes.forEach { s ->
            out.add(intArrayOf(x + s / 2, s)) // 存**中心 x**，插值时按中心平移
            x += s + gap
        }
        return out
    }

    private fun drawPoolPlaceholder(context: DrawContext, bg: BgRect) {
        val centerX = bg.x + bg.w / 2
        // 在上下分割线之间垂直居中
        val cy = (dividerTopY(bg) + dividerBottomY(bg)) / 2
        // 滚动带：中间最大、向两侧按固定比例递减，**一路铺到裁切边界之外**
        // （像 CSGO 那样两端都被切断、看不出尽头）。相邻尺寸差要小（0.85），过渡才连续
        val k = (bg.w / 640f).coerceIn(0.6f, 1f)
        val ratio = 0.85f
        val gap = (7 * k).roundToInt()
        val centerSize = (128f * k).roundToInt()
        // 裁切边界 = **背景内容区起点**（原图 78px，像素采样值）：红条在 ~61 结束、
        // 62~77 是边框内阴影、内容区从 ~78 开始。90（通用内容边距）会停在内容区里露一段，
        // 56 会压进红条 —— 两个用户都报过
        val clipLeft = bg.x + texPx(POOL_EDGE)
        val clipRight = bg.x + bg.w - texPx(POOL_EDGE)
        val halfWidth = (clipRight - clipLeft) / 2
        // 从中心向两侧铺满可见宽度再多铺一格 —— 少铺一格两端就会留出空隙（用户报过）
        val chain = ArrayList<Int>()
        var size = centerSize.toFloat()
        var covered = 0f
        while (covered < halfWidth + centerSize && chain.size < 40) {
            val s = size.roundToInt().coerceAtLeast(8)
            chain.add(s)
            covered += s + gap
            size *= ratio
        }
        // 最外 → 中心 → 最外（中心只出现一次）
        val sizes = chain.asReversed().dropLast(1) + chain
        val totalW = sizes.sum() + gap * (sizes.size - 1)
        context.enableScissor(clipLeft, bg.y, clipRight, bg.y + bg.h)
        try {
            var x = centerX - totalW / 2
            sizes.forEach { s ->
                drawNineSlice(
                    context, DIALOG_BACKGROUND_TEXTURE,
                    x, cy - s / 2, s, s, 0, DIALOG_BACKGROUND_TEX_H
                )
                x += s + gap
            }
        } finally {
            context.disableScissor()
        }
        // P3：滚动带还是占位（真实奖池填充 + 滚动动画在 P4）；奖池是否配好由点按钮时的服务端回执告知，
        // 这里不写字，避免「杯子上画着饮料」
    }

    /**
     * 画一个奖品的图标（精灵 3D / 物品放大）—— 结果窗与滚动带共用。
     *
     * 坐标 / 尺寸走**浮点**：奖池带是连续移动 + 连续缩放的，整数尺寸会 1px 一档地跳
     * （2026-11-29 用户报「缩小一点一点」）。精灵走 `PokemonIconRenderer` 的浮点重载；
     * 物品的 `renderScaledGuiItemIcon` 本来就吃 Double。
     */
    private fun drawRewardIcon(
        context: DrawContext, item: ResultItem, x: Float, y: Float, size: Float, delta: Float,
        useScissor: Boolean = true
    ) {
        val renderable = item.renderable
        if (renderable != null) {
            val useFloat = com.shusheng.cobblemarket.client.ClientConfig.iconAnimMode ==
                com.shusheng.cobblemarket.client.IconAnimMode.FLOAT
            try {
                PokemonIconRenderer.draw(
                    context, renderable, item.state!!, x, y, size, delta, useFloat,
                    useScissor = useScissor
                )
            } catch (_: Exception) {
            }
        } else item.stack?.let { stack ->
            // ⚠ 用项目统一的 drawItemWithBar（= 原版 drawItem），**不要**用 Cobblemon 的
            //   `renderScaledGuiItemIcon`：后者在奖池带的绘制上下文里图标不显示
            //   （表现 = 物品格只剩杯子底图，2026-11-29 用户报「两者档有些网格是空的」）。
            //   drawItemWithBar 的坐标口径是图标左上角、会跟着外层缩放矩阵走（见其注释）。
            // ⚠ 图标缩到格子的 [ITEM_ICON_RATIO] 并居中：物品原图没有留白，铺满整格会压住
            //   九宫格边框（2026-11-29 用户报「和网格一样大、盖住边框」）
            val inner = size * ITEM_ICON_RATIO
            val ix = x + (size - inner) / 2f
            val iy = y + (size - inner) / 2f
            val s = inner / 16f
            // ⚠ 物品是**即时渲染**、格子底图走批次 —— 前后各 flush 一次（与精灵格
            //   PokemonIconRenderer 内部同款）：保证物品画在底图之上、且立即提交，
            //   别留到帧末与后续格子的批次混排（2026-11-29 用户报「滚动中偶尔物品图标消失」，
            //   批次顺序是这一类瞬态问题最常见的原因）
            context.draw()
            context.matrices.push()
            context.matrices.translate(ix.toDouble(), iy.toDouble(), 0.0)
            context.matrices.scale(s, s, 1f)
            com.shusheng.cobblemarket.client.drawItemWithBar(context, stack, 0, 0)
            context.matrices.pop()
            context.draw()
        }
    }

    /**
     * **滚动带**（P4，CSGO 式）：一条横向奖品流从右向左滚、减速停格，
     * 结果格停进中央金色指针之间。单抽时长 [SPIN_MS]、十连连滚每条 [SPIN_TEN_MS]，
     * 两段式缓动（见 [spinEased]：固定 2.2 秒快滚 + 其余时长慢爬，越后面越慢）；点击 / Esc / 空格可跳过（[finishSpin] 直接出结果）。
     */
    private fun drawSpinBand(context: DrawContext, delta: Float) {
        val items = currentSpinBand() ?: return
        val bg = bgRect()
        val clipLeft = bg.x + texPx(POOL_EDGE)
        val clipRight = bg.x + bg.w - texPx(POOL_EDGE)
        val top = dividerTopY(bg)
        val bottom = dividerBottomY(bg)
        val cy = (top + bottom) / 2
        val t = ((System.currentTimeMillis() - spinStartAt).toFloat() / spinDurationMs()).coerceIn(0f, 1f)
        val eased = spinEased(t)
        // 与空闲带**同一套阶梯槽位**：按缓动推进流位置，停格时结果（下标 = spinStopIndex）落在中央槽
        drawBand(
            context, bg, items, eased * spinStopIndex, delta,
            hideIcons = false, highlightCenter = t >= 1f
        )
        // 落点指针：中央槽**正上方**一个向下指的金色实心三角（老虎机指针）。
        // 原来是中央槽两侧各一根 2px 手画竖条 —— 用户 2026-11-29 说「看起来太随意」，
        // 换成居中的三角指针：位置固定在中央槽顶上方（不随滚动动，标出「结果落在这里」）
        val slots = staircaseSlots(bg)
        val centerX = (clipLeft + clipRight) / 2
        if (slots.isNotEmpty()) {
            val slot = slots[slots.size / 2]
            drawDropPointer(context, slot[0], cy - slot[1] / 2 - POINTER_GAP)
        }
        // 十连连滚：左上角显示进度（第几条 / 共几条）
        if (isTenSpin()) {
            context.drawTextWithShadow(
                textRenderer,
                Text.literal("${spinBandIndex + 1}/${spinBands?.size ?: 0}"),
                clipLeft + 4, top + 3, 0xAAAAAA
            )
        }
        // ⚠ **单抽不提供跳过**（用户 2026-11-29 明确两次：抽奖动画必须看完）。
        //   只有**十连**保留原设计的点击跳过，这里给十连画一行小字提示
        if (isTenSpin()) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.gacha.skip_hint"),
                centerX, bottom - 20, 0xAAAAAA
            )
        }
    }

    /**
     * 奖池带**落点指针**：向下指的实心金色三角（老虎机指针那种），像素对齐、逐行收窄。
     * 宽 = 2×[POINTER_H]、高 = [POINTER_H]，[tipY] 是三角最宽一行（顶部）的 y。
     *
     * ⚠ 别退回「等宽描边线」的写法：旧版两侧各一根 2px 手画竖条被用户嫌「随意」
     * （2026-11-29）。三角是抽奖机最典型的落点语言，逐行 fill 保证像素干净；
     * 项目里没有现成的指针贴图可用（`next` / `previous` 是翻页箭头，语义不符）。
     */
    private fun drawDropPointer(context: DrawContext, centerX: Int, tipY: Int) {
        val gold = 0xFFFFD700.toInt()
        for (row in 0 until POINTER_H) {
            val w = POINTER_H - row
            context.fill(centerX - w, tipY + row, centerX + w, tipY + row + 1, gold)
        }
    }

    /** 把背景贴图按**目标矩形**缩放绘制（采样区域与缩放必须分开，见购买店注释） */
    private fun drawBackgroundScaled(context: DrawContext, x: Int, y: Int, w: Int, h: Int) {
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        context.matrices.scale(w.toFloat() / TEX_W, h.toFloat() / TEX_H, 1f)
        context.drawTexture(BACKGROUND, 0, 0, 0f, 0f, TEX_W, TEX_H, TEX_W, TEX_H)
        context.matrices.pop()
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        // 滚动动画中：十连连滚可按键跳过（直接出全部结果）。
        // ⚠ **单抽不提供跳过**（用户 2026-11-29 明确）：按键一律吞掉、动画必须播完
        if (spinBands != null) {
            if (isTenSpin() && (
                    keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_ENTER ||
                        keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_SPACE
                    )
            ) {
                finishSpin()
            }
            return true
        }
        // 结果窗开着：Esc / Enter 先关窗（别直接退界面）
        if (resultItems != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_ENTER ||
                keyCode == GLFW.GLFW_KEY_KP_ENTER
            ) {
                closeResultDialog()
            }
            return true
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            val target: Screen? = if (returnToAdmin) CustomShopAdminScreen() else null
            CloseAnimation.start(target)
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        // 十连连滚：点任意处跳过（直接出全部结果）。
        // ⚠ **单抽不提供跳过**（用户 2026-11-29 明确）：动画必须播完 —— 点击一律吞掉、不跳过
        if (spinBands != null) {
            if (isTenSpin() && button == 0) finishSpin()
            return true
        }
        // 结果窗开着：点任意处关闭（结果只是展示，没有可点元素）
        if (resultItems != null) {
            if (button == 0) closeResultDialog()
            return true
        }
        return super.mouseClicked(mouseX, mouseY, button)
    }

    private fun closeResultDialog() {
        if (resultItems == null) return
        playButtonClickSound()
        resultItems = null
        // 保险：结果窗打开时已确认过（no-op）；万一之前某条路径漏了，这里补一发
        confirmDelivery()
        applyRollButtonState()
    }

    private companion object {
        val BACKGROUND: Identifier =
            Identifier.of("cobblemarket", "textures/gui/background/points_market_background.png")
        const val TEX_W = 1280
        const val TEX_H = 720
        const val MARGIN_RATIO = 0.04f
        const val TEX_BORDER = 90
        const val BACK_W = 50
        const val BACK_H = 16

        /** 标题距背景顶（原图口径，与购买店一致） */
        const val TITLE_TOP = 28

        /** 自定义商店的返回按钮行距背景顶（与购买店 redeemRowY 的偏移一致） */
        const val ROW_TOP_OFFSET = 3

        /** 底部按钮距背景底（原图口径，与购买店 backButtonY 的 BACK_BOTTOM 一致） */
        const val BACK_BOTTOM = 75

        /** 底部「抽一次 / 十连」按钮几何 —— [init] 建按钮与 [drawDecor] 冷却倒计时定位必须同源，别两处各写 */
        const val DRAW_BTN_W = 120
        const val DRAW_BTN_H = 20
        const val DRAW_BTN_GAP = 8

        /**
         * 滚动带左右的裁切边界距背景边缘（原图口径）。
         * ⚠ 像素采样过：红条 13~61、边框内阴影 62~77、内容区从 78 开始 —— 取 78 正好贴内容区边缘
         */
        const val POOL_EDGE = 78

        /** 上下分割线：左右两端在内容区边界上再外延 [DIVIDER_EXTEND]（与购买店同口径） */
        const val DIVIDER_EXTEND = 2
        const val DIVIDER_GAP = 6

        /**
         * 顶部**档位概率一览行**（2026-11-30）：上分割线距按钮行让出的高度
         * （= 空槽 20 + 上下留白 3+3），下分割线同量向中间收。
         */
        const val STATS_ROW_H = 26

        /** 一览行空槽尺寸（与档位管理列表行首预览同款 20，九宫格边框外还剩 8px 内部染区） */
        const val STATS_CELL = 20

        /** 一览行「空槽 → 概率」的间距 */
        const val STATS_TEXT_GAP = 4

        // ── 滚动动画（P4，CSGO 式）──
        /**
         * 单抽动画总时长（毫秒）：两段 smoothstep 减速曲线（见 [spinEased]）。
         * ⚠ 单抽**不提供跳过**（用户明确）⇒ 时长别拖太长；要更缓往大调、要更利落往小调
         */
        const val SPIN_MS = 7_000L

        /** 快段占的时间比例（前 30% 时间滚掉约 88% 距离）。⚠ 与 [FAST_V0] 要满足 split·v0 < 2 */
        const val FAST_SPLIT = 0.3f

        /** 快段起步速度（归一化 = 平均速度的倍数；×42 格 ÷ 7 秒 ≈ 33 格/秒） */
        const val FAST_V0 = 5.5f
        /** 十连连滚：每条带时长（10 条约 8s，任意时刻可跳过） */
        const val SPIN_TEN_MS = 800L

        /** 空闲奖池带：奖品在阶梯槽位之间滑动的周期（2.5 秒走一格，慢到能看清 3D 模型） */
        const val IDLE_SLIDE_MS = 2500L

        /**
         * 精灵格里的**槽位剪影占位图**相对格子边长的比例（别铺满整格，用户 2026-11-29 要求小一圈）。
         * 0.8 → 0.4（2026-11-30 用户要求「缩小二分之一看看效果」）。
         */
        const val SLOT_ART_RATIO = 0.4f

        /** 物品图标相对格子边长的比例（缩小居中，别压住九宫格边框 —— 2026-11-29 用户要求） */
        const val ITEM_ICON_RATIO = 0.8f

        /**
         * 精灵图标相对格子边长的比例（缩小居中）。
         * 3D 模型按整格渲染时左右会贴到格子的裁剪线、主体被切（2026-11-29 用户报
         * 「精灵在网格中左右分割，再往里一点」）⇒ 与物品 / 精灵球剪影同款 0.8 往内收一圈。
         */
        const val POKEMON_ICON_RATIO = 0.8f

        /** 落点指针（金色倒三角）：高 = 半宽（像素对齐），见 [drawDropPointer] */
        const val POINTER_H = 8
        /** 指针底部尖端距中央槽顶的间距 */
        const val POINTER_GAP = 16
    }
}
