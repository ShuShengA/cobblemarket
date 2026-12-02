package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.client.CustomShopAdminCache
import com.shusheng.cobblemarket.client.NpcAvatarRenderer
import com.shusheng.cobblemarket.client.TooltipPlacement
import com.shusheng.cobblemarket.client.icon.IconRegistry
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.currency.CustomShopMode
import com.shusheng.cobblemarket.currency.CustomShopState
import com.shusheng.cobblemarket.currency.CustomShopType
import com.shusheng.cobblemarket.currency.DEFAULT_CLAIM_HOURS
import com.shusheng.cobblemarket.currency.MAX_COOLDOWN_HOURS
import com.shusheng.cobblemarket.currency.MAX_GACHA_PRICE
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.currency.customShopCurrencyText
import com.shusheng.cobblemarket.currency.customShopTypeText
import com.shusheng.cobblemarket.network.BindCustomShopNpcPayload
import com.shusheng.cobblemarket.network.CreateCustomShopPayload
import com.shusheng.cobblemarket.network.CustomShopAdminInfo
import com.shusheng.cobblemarket.network.CustomShopNearbyInfo
import com.shusheng.cobblemarket.network.CustomShopNpcInfo
import com.shusheng.cobblemarket.network.DeleteCustomShopPayload
import com.shusheng.cobblemarket.network.MarketResultPayload
import com.shusheng.cobblemarket.network.RenameCustomShopPayload
import com.shusheng.cobblemarket.network.RequestCustomShopAdminPayload
import com.shusheng.cobblemarket.network.RequestOpenCustomShopPayload
import com.shusheng.cobblemarket.network.ResetCustomShopClaimPayload
import com.shusheng.cobblemarket.network.ResetCustomShopCooldownPayload
import com.shusheng.cobblemarket.network.SetCustomShopCooldownPayload
import com.shusheng.cobblemarket.network.SetCustomShopGachaPricePayload
import com.shusheng.cobblemarket.network.SetCustomShopTenPullPayload
import com.shusheng.cobblemarket.network.SetCustomShopDiscountPayload
import com.shusheng.cobblemarket.network.SetCustomShopEnabledPayload
import com.shusheng.cobblemarket.network.SetCustomShopTypePayload
import com.shusheng.cobblemarket.network.UnbindCustomShopNpcPayload
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.util.TextUtil
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.client.gui.tooltip.Tooltip
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.registry.Registries
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier

/**
 * **自定义（NPC）商店管理界面**（2026-10-21）。
 *
 * 版式照 `LoanHistoryScreen` 逐项抄：面板 296、行高 24、列表从 48、底部预留 48、
 * 滚动指示器在 `height - 49`、悬停窗走 `TooltipPlacement`。
 *
 * 两个模式：
 * - **商店列表**：一行一家店；NPC 3D 头像 + 店名 + NPC 名；行尾「管理」按钮
 * - **选择 NPC**：附近 16 格内的实体列表；点未绑定 = 绑定，点已绑本店 = 解绑
 *
 * 弹窗：创建 / 改名 / 删除确认 / 商店详情。管理界面的写操作全部在服务端判 `points.shop`，
 * 这里只负责发请求与展示；结果走 `MarketResultPayload`（成功绿、失败红，聊天栏 + 弹窗红字）。
 *
 * ⚠ 管理端**不要求距离**（除绑定 NPC 要 ≤16 格）；绑定/解绑、改名、类型、开关、删除都不动钱。
 * ⚠ 3D 头像见 [NpcAvatarRenderer]：按实体类型画默认模型，自定义皮肤本期不传；
 *   宝可梦另带物种 + aspects（否则所有宝可梦是同一个随机小模型、名字全叫「宝可梦」）。
 */
class CustomShopAdminScreen : Screen(Text.translatable("cobblemarket.shop_admin.title")) {

    private val panelWidth = 296
    private val rowHeight = 24
    private val startY = 48

    private enum class Mode { LIST, PICK }
    private enum class Dialog {
        NONE, CREATE, RENAME, DELETE, DETAIL, SET_COOLDOWN, SET_GACHA_PRICE,
        CONFIRM_RESET_COOLDOWN, CONFIRM_RESET_CLAIM
    }
    private enum class Pending {
        CREATE, RENAME, TYPE, ENABLE, DELETE, COOLDOWN, GACHA_PRICE, RESET_COOLDOWN, RESET_CLAIM
    }

    private var mode = Mode.LIST
    private var dialog = Dialog.NONE
    private var pending: Pending? = null
    private var scrollOffset = 0
    private var hoveredRow = -1
    private var requested = false

    /** 已发出列表请求、还在等回包 —— 用来做 500ms 重试（服务端列表请求有节流，首包可能被静默丢弃） */
    private var waitingForList = false
    private var lastListRequestAt = 0L

    /** 选择 NPC 模式的目标商店 */
    private var selectedShopId = ""

    /** 详情 / 删除弹窗的目标商店 */
    private var detailShopId = ""

    /** 创建成功后自动进入「选择 NPC」模式 */
    private var pendingCreateId = ""

    // ── 表单状态（resize / 弹窗重建靠它们恢复）──
    private var createId = ""
    private var createName = ""
    private var createType = CustomShopType.BOTH
    private var createCurrency = MarketCurrency.PRIMARY
    private var createMode = CustomShopMode.NORMAL
    private var createHoursText = DEFAULT_CLAIM_HOURS.toString()
    /** 建店时的整店购买冷却（小时）；留空 = 不开（普通购买店 / 抽奖店） */
    private var createCooldownText = ""
    /** 建店时的商品各自冷却（小时）；留空 = 不开（仅普通购买店；抽奖店的档位冷却已移除） */
    private var createItemCooldownText = ""
    /** 建店时的每次抽奖价格（0 = 免费；仅抽奖店） */
    private var createGachaPriceText = ""
    private var renameName = ""
    /** 详情页「设置冷却」的整店输入（小时；留空 = 0 = 不开） */
    private var cooldownText = ""
    /** 详情页「设置冷却」的商品各自输入（小时；留空 = 0 = 不开） */
    private var itemCooldownText = ""
    /** 详情页「抽奖价格」输入（0 / 留空 = 免费；仅抽奖店，2026-11-29） */
    private var gachaPriceText = ""
    private var dialogError: Text? = null

    private var createIdField: TextFieldWidget? = null
    private var createNameField: TextFieldWidget? = null
    private var createHoursField: TextFieldWidget? = null
    private var createCooldownField: TextFieldWidget? = null
    private var createItemCooldownField: TextFieldWidget? = null
    private var createGachaPriceField: TextFieldWidget? = null
    private var renameField: TextFieldWidget? = null
    private var cooldownField: TextFieldWidget? = null
    private var itemCooldownField: TextFieldWidget? = null
    private var gachaPriceField: TextFieldWidget? = null
    /** 详情弹窗的**状态类按钮**（文字随缓存变化；不重建弹窗时由 [onListData] 手动 setMessage 刷新） */
    private var detailTenPullButton: NineSliceButton? = null
    private var detailToggleButton: NineSliceButton? = null

    // ── 详情页「卡片购买折扣」两个内联输入框（2026-10-28，放在返回按钮左右两侧）──
    private var discountPurpleField: TextFieldWidget? = null
    private var discountBlackField: TextFieldWidget? = null
    /**
     * 上次提交 / 刚建控件时的输入框文本。
     *
     * ⚠ **不能靠"失焦时提交"**（第一版就是）：点「打开 ✓ 编辑」是直接切屏、点其它按钮是换弹窗，
     * 焦点事件不一定会先到 —— 用户 2026-10-28 实测「填了 5 / 10，服务端还是 -1」。
     * 现在改由 [syncDiscountFields] 每 tick 比对文本（输入停 300ms 自动提交），
     * 外加所有离开路径 [commitDiscountsNow] 强制兜底。
     */
    private var discountLastSubmitted: Pair<String, String> = "" to ""
    /** 文本变化后第一次看到的时刻（0 = 没有待提交的改动）；用于 300ms 防抖 */
    private var discountDirtyAt = 0L

    private val rowButtons = mutableListOf<NineSliceButton>()
    private val dialogButtons = mutableListOf<NineSliceButton>()
    private var createTypeButtons = mutableListOf<Pair<CustomShopType, NineSliceButton>>()
    private var detailTypeButtons = mutableListOf<Pair<CustomShopType, NineSliceButton>>()
    private var createCurrencyButtons = mutableListOf<Pair<MarketCurrency, NineSliceButton>>()
    private var createModeButtons = mutableListOf<Pair<CustomShopMode, NineSliceButton>>()

    /** 「管理」按钮宽度：按当前语言量出来（英文 Manage 比中文宽） */
    private var manageW = 44

    private fun leftX(): Int = width / 2 - panelWidth / 2

    private fun maxVisible(): Int = maxOf(3, (height - 48 - startY) / rowHeight)

    private fun currentCount(): Int =
        if (mode == Mode.LIST) CustomShopAdminCache.shops.size else CustomShopAdminCache.nearby.size

    private fun selectedShopName(): String =
        CustomShopAdminCache.shop(selectedShopId)?.name ?: selectedShopId

    // ── 初始化 / 控件 ──

    override fun init() {
        super.init()
        // resize 会重建输入框；旧的焦点引用必须清掉，否则键入会落到已移除的控件上
        focused = null
        rowButtons.clear()
        dialogButtons.clear()
        createTypeButtons = mutableListOf()
        detailTypeButtons = mutableListOf()
        createCurrencyButtons = mutableListOf()
        createModeButtons = mutableListOf()
        // 控件已随 clearChildren 移除，旧引用不能留（否则失焦判定会拿已移除的输入框）
        createIdField = null
        createNameField = null
        createHoursField = null
        createCooldownField = null
        createItemCooldownField = null
        createGachaPriceField = null
        renameField = null
        cooldownField = null
        itemCooldownField = null
        gachaPriceField = null
        discountPurpleField = null
        discountBlackField = null
        manageW = maxOf(44, textRenderer.getWidth(Text.translatable("cobblemarket.shop_admin.manage").string) + 12)

        if (!requested) {
            sendToServer(RequestCustomShopAdminPayload())
            requested = true
            waitingForList = true
            lastListRequestAt = System.currentTimeMillis()
        }

        if (dialog != Dialog.NONE) {
            buildDialog()
            return
        }

        val left = leftX()
        addDrawableChild(NineSliceButton(
            left + panelWidth - 50, 18, 50, 16,
            Text.literal(""),
            {
                if (mode == Mode.PICK) backToList()
                else client?.setScreen(AdminScreen())
            },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        ))

        if (mode == Mode.LIST) {
            val createLabel = Text.translatable("cobblemarket.shop_admin.create")
            addDrawableChild(NineSliceButton(
                left + 2, 18, maxOf(60, textRenderer.getWidth(createLabel.string) + 16), 16,
                createLabel,
                { openCreateDialog() }
            ))
        }
        rebuildRowButtons()
    }

    private fun rebuildRowButtons() {
        rowButtons.forEach(::remove)
        rowButtons.clear()
        if (dialog != Dialog.NONE || mode != Mode.LIST) return
        val left = leftX()
        val shown = minOf(maxVisible(), maxOf(0, CustomShopAdminCache.shops.size - scrollOffset))
        CustomShopAdminCache.shops.drop(scrollOffset).take(shown).forEachIndexed { i, shop ->
            val y = startY + i * rowHeight
            val btn = NineSliceButton(
                left + panelWidth - 5 - manageW, y + 4, manageW, 16,
                Text.translatable("cobblemarket.shop_admin.manage"),
                { openDetail(shop.id) }
            )
            rowButtons.add(btn)
            addDrawableChild(btn)
        }
    }

    // ── 模式 / 弹窗切换 ──

    private fun backToList() {
        mode = Mode.LIST
        scrollOffset = 0
        hoveredRow = -1
        focused = null
        clearChildren()
        init()
    }

    private fun openDetail(shopId: String) {
        detailShopId = shopId
        openDialog(Dialog.DETAIL)
    }

    private fun openCreateDialog() {
        createId = ""
        createName = ""
        createType = CustomShopType.BOTH
        createCurrency = MarketCurrency.PRIMARY
        createMode = CustomShopMode.NORMAL
        createHoursText = DEFAULT_CLAIM_HOURS.toString()
        createCooldownText = ""
        createItemCooldownText = ""
        openDialog(Dialog.CREATE)
    }

    private fun openRenameDialog() {
        renameName = CustomShopAdminCache.shop(detailShopId)?.name.orEmpty()
        openDialog(Dialog.RENAME)
    }

    /** 详情页「设置冷却」：预填当前值（0 显示为空 = 不开） */
    private fun openCooldownDialog() {
        val shop = CustomShopAdminCache.shop(detailShopId) ?: return
        cooldownText = shop.cooldownHours.takeIf { it > 0 }?.toString().orEmpty()
        itemCooldownText = shop.itemCooldownHours.takeIf { it > 0 }?.toString().orEmpty()
        openDialog(Dialog.SET_COOLDOWN)
    }

    /** 详情页「抽奖价格」：打开一个输入窗（只有抽奖店有这个入口；2026-11-29） */
    private fun openGachaPriceDialog() {
        val shop = CustomShopAdminCache.shop(detailShopId) ?: return
        gachaPriceText = shop.gachaPrice.takeIf { it > 0L }?.toString().orEmpty()
        openDialog(Dialog.SET_GACHA_PRICE)
    }

    private fun sendGachaPrice() {
        val raw = gachaPriceText.trim()
        val price = if (raw.isEmpty()) 0L else raw.toLongOrNull()
        if (price == null || price !in 0L..MAX_GACHA_PRICE) {
            dialogError = Text.translatable("cobblemarket.shop.err.invalid_price")
            playFailSound()
            return
        }
        dialogError = null
        pending = Pending.GACHA_PRICE
        sendToServer(SetCustomShopGachaPricePayload(detailShopId, price))
    }

    private fun sendCooldown() {
        val raw = cooldownText.trim()
        val hours = if (raw.isEmpty()) 0 else raw.toIntOrNull()
        if (hours == null || hours !in 0..MAX_COOLDOWN_HOURS) {
            dialogError = Text.translatable("cobblemarket.shop.err.invalid_cooldown", raw)
            playFailSound()
            return
        }
        // 抽奖店只有整店冷却（档位冷却已移除，2026-11-29）：第二项不发
        val gacha = CustomShopMode.fromId(CustomShopAdminCache.shop(detailShopId)?.mode) == CustomShopMode.GACHA
        val itemHours = if (gacha) {
            0
        } else {
            val rawItem = itemCooldownText.trim()
            val parsed = if (rawItem.isEmpty()) 0 else rawItem.toIntOrNull()
            if (parsed == null || parsed !in 0..MAX_COOLDOWN_HOURS) {
                dialogError = Text.translatable("cobblemarket.shop.err.invalid_cooldown", rawItem)
                playFailSound()
                return
            }
            parsed
        }
        dialogError = null
        pending = Pending.COOLDOWN
        sendToServer(SetCustomShopCooldownPayload(detailShopId, hours, itemHours))
    }

    /** 重置确认：清空这家店所有玩家的冷却记录（设置值不动） */
    private fun openResetCooldownConfirm() {
        dialogError = null
        pending = null
        openDialog(Dialog.CONFIRM_RESET_COOLDOWN)
    }

    private fun sendResetCooldown() {
        pending = Pending.RESET_COOLDOWN
        sendToServer(ResetCustomShopCooldownPayload(detailShopId))
    }

    /** 重置领取确认：清空这家领取店所有玩家的领取周期（设置值不动） */
    private fun openResetClaimConfirm() {
        dialogError = null
        pending = null
        openDialog(Dialog.CONFIRM_RESET_CLAIM)
    }

    private fun sendResetClaim() {
        pending = Pending.RESET_CLAIM
        sendToServer(ResetCustomShopClaimPayload(detailShopId))
    }

    private fun openDeleteDialog() {
        openDialog(Dialog.DELETE)
    }

    private fun openDialog(target: Dialog) {
        // 换弹窗（改名 / 删除 / 设置冷却 / 建店）前先把详情页的折扣输入提交掉 —— 控件会被重建
        commitDiscountsNow()
        dialog = target
        dialogError = null
        pending = null
        hoveredRow = -1
        focused = null
        clearChildren()
        init()
    }

    private fun closeDialog() {
        // 关详情前先提交没来得及失焦的折扣输入（2026-10-28；其它弹窗直接跳过）
        commitDiscountsNow()
        dialog = Dialog.NONE
        dialogError = null
        pending = null
        focused = null
        clearChildren()
        init()
    }

    private fun openPicker(shopId: String) {
        // 从详情切到「选择 NPC」也要先提交折扣输入（同 closeDialog）
        commitDiscountsNow()
        selectedShopId = shopId
        mode = Mode.PICK
        scrollOffset = 0
        dialog = Dialog.NONE
        dialogError = null
        pending = null
        focused = null
        clearChildren()
        init()
    }

    // ── 弹窗控件 ──

    private fun dialogRect(kind: Dialog): IntArray {
        val w = when (kind) {
            Dialog.CREATE -> minOf(360, width - 40).coerceAtLeast(260)
            Dialog.RENAME -> minOf(320, width - 40).coerceAtLeast(240)
            Dialog.SET_COOLDOWN -> minOf(300, width - 40).coerceAtLeast(230)
            Dialog.SET_GACHA_PRICE -> minOf(300, width - 40).coerceAtLeast(230)
            Dialog.CONFIRM_RESET_COOLDOWN, Dialog.CONFIRM_RESET_CLAIM ->
                minOf(340, width - 40).coerceAtLeast(260)
            Dialog.DELETE -> minOf(340, width - 40).coerceAtLeast(260)
            Dialog.DETAIL -> minOf(400, width - 40).coerceAtLeast(280)
            Dialog.NONE -> 0
        }
        val h = when (kind) {
            // ID / 名字 / 模式 / 出售类型 / 货币或领取周期 / 抽奖价格（仅抽奖）/
            // 整店冷却 + 商品各自（档位）冷却 各一行 —— 统一按最高的一档放，
            // ⚠ 不能超过 360（1080p / S3 档的逻辑高度，项目底线 640×360）
            Dialog.CREATE -> 360
            Dialog.RENAME -> 120
            // 两行输入（整店 / 商品各自）+ 错误行 + 按钮行；抽奖店只剩整店一行 ⇒ 矮一档
            Dialog.SET_COOLDOWN -> {
                val gacha = CustomShopMode.fromId(CustomShopAdminCache.shop(detailShopId)?.mode) == CustomShopMode.GACHA
                if (gacha) 130 else 170
            }
            // 单行输入 + 标题 / 提示 / 错误行 + 按钮行
            Dialog.SET_GACHA_PRICE -> 130
            Dialog.DELETE -> 130
            Dialog.CONFIRM_RESET_COOLDOWN -> 130
            Dialog.CONFIRM_RESET_CLAIM -> 130
            // 信息行变多（领取店多一行周期）时弹窗跟着长高，底部按钮才不会压到类型行；
            // 详情页底部：动作按钮排 + 居中的返回按钮 1 排 —— 普通 / 领取店 2 排动作 ⇒ 留 100；
            // 抽奖店多一枚「抽奖价格」⇒ 3 排动作，多留 20（2026-11-29）
            Dialog.DETAIL -> {
                val gacha = CustomShopMode.fromId(CustomShopAdminCache.shop(detailShopId)?.mode) == CustomShopMode.GACHA
                maxOf(200, detailTypeRowY(0) + if (gacha) 120 else 100)
            }
            Dialog.NONE -> 0
        }
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    /**
     * 详情弹窗「类型」区的位置。
     *
     * 信息区行数不固定（领取店多一行周期；NPC 名单永远有一行）——
     * 写死 `dy + 106` 会让名单行压到按钮上（2026-10-23 用户截图报）。
     * 行高 11、文字高 8：最后一行底 = `30 + (lines-1)*11 + 8`，标签放在它下面 4px、按钮再下 12px。
     */
    private fun detailTypeLabelLocalY(): Int {
        // ID / 状态 / 货币 / 模式 / [领取周期] 或 [整店冷却 + 商品各自（档位）冷却] / 商品 / NPC / 名单
        // 领取店 8 行；普通店与抽奖店都多一行冷却 = 9 行
        val normalShop = CustomShopAdminCache.shop(detailShopId)?.mode != CustomShopMode.CLAIM.id
        val lines = if (normalShop) 9 else 8
        val infoBottom = 30 + (lines - 1) * 11 + 8
        return maxOf(94, infoBottom + 4)
    }

    /** 类型按钮那一行的 y（= 标签 y + 12） */
    private fun detailTypeRowY(dy: Int): Int = dy + detailTypeLabelLocalY() + 12

    private fun buildDialog() {
        val rect = dialogRect(dialog)
        val dx = rect[0]
        val dy = rect[1]
        val dw = rect[2]
        val dh = rect[3]
        val buttonY = dy + dh - 10 - 16

        when (dialog) {
            Dialog.CREATE -> {
                val fieldW = dw - 32
                createIdField = TextFieldWidget(textRenderer, dx + 16, dy + 46, fieldW, 16, Text.literal("")).apply {
                    setMaxLength(CustomShopState.MAX_NAME_LENGTH)
                    text = createId
                    setChangedListener { createId = it }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.id_hint"))
                    addSelectableChild(this); addDrawableChild(this)
                }
                createNameField = TextFieldWidget(textRenderer, dx + 16, dy + 82, fieldW, 16, Text.literal("")).apply {
                    setMaxLength(CustomShopState.MAX_NAME_LENGTH)
                    text = createName
                    setChangedListener { createName = it }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.name_hint"))
                    addSelectableChild(this); addDrawableChild(this)
                }
                // 模式（普通购买 / 定期领取）：**建店后不可改**
                buildModeButtons(dx + 16, dy + 118, dw - 32, 16, createMode) {
                    createMode = it
                    createModeButtons.forEach { (m, b) -> b.selectedVisual = m == it }
                    // 普通店要选货币、领取店要填周期 —— 两套控件常驻，只切可见性
                    updateCreateRowVisibility()
                }
                buildTypeButtons(dx + 16, dy + 154, dw - 32, 16, createType) {
                    createType = it
                    createTypeButtons.forEach { (t, b) -> b.selectedVisual = t == it }
                }
                buildCurrencyButtons(dx + 16, dy + 190, dw - 32, 16, createCurrency) {
                    createCurrency = it
                    createCurrencyButtons.forEach { (c, b) -> b.selectedVisual = c == it }
                }
                createHoursField = TextFieldWidget(textRenderer, dx + 16, dy + 190, dw - 32, 16, Text.literal("")).apply {
                    setMaxLength(5)
                    text = createHoursText
                    setChangedListener {
                        createHoursText = it.filter(Char::isDigit)
                        if (it != createHoursText) text = createHoursText
                    }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.claim_hours_hint"))
                    addSelectableChild(this); addDrawableChild(this)
                }
                // 抽奖店：每次抽奖价格（0 / 留空 = 免费）
                createGachaPriceField = TextFieldWidget(textRenderer, dx + 16, dy + 226, dw - 32, 16, Text.literal("")).apply {
                    setMaxLength(10)
                    text = createGachaPriceText
                    setChangedListener {
                        createGachaPriceText = it.filter(Char::isDigit)
                        if (it != createGachaPriceText) text = createGachaPriceText
                    }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.gacha_price_hint"))
                    addSelectableChild(this); addDrawableChild(this)
                }
                // 普通购买店 / 抽奖店的整店冷却与商品各自（档位）冷却（领取店不显示：它有自己的领取周期）
                createCooldownField = TextFieldWidget(textRenderer, dx + 16, dy + 262, dw - 32, 16, Text.literal("")).apply {
                    setMaxLength(5)
                    text = createCooldownText
                    setChangedListener {
                        createCooldownText = it.filter(Char::isDigit)
                        if (it != createCooldownText) text = createCooldownText
                    }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.cooldown_hint"))
                    setTooltip(Tooltip.of(Text.translatable("cobblemarket.shop_admin.cooldown.shop_tip")))
                    addSelectableChild(this); addDrawableChild(this)
                }
                createItemCooldownField = TextFieldWidget(textRenderer, dx + 16, dy + 298, dw - 32, 16, Text.literal("")).apply {
                    setMaxLength(5)
                    text = createItemCooldownText
                    setChangedListener {
                        createItemCooldownText = it.filter(Char::isDigit)
                        if (it != createItemCooldownText) text = createItemCooldownText
                    }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.item_cooldown_hint"))
                    setTooltip(Tooltip.of(Text.translatable("cobblemarket.shop_admin.cooldown.item_tip")))
                    addSelectableChild(this); addDrawableChild(this)
                }
                updateCreateRowVisibility()
                addDialogPairButtons(
                    dx, buttonY, dw,
                    Text.translatable("cobblemarket.shop_admin.create.confirm"), { sendCreate() },
                    Text.translatable("cobblemarket.shop_admin.cancel"), { closeDialog() }
                )
            }

            Dialog.RENAME -> {
                renameField = TextFieldWidget(textRenderer, dx + 16, dy + 46, dw - 32, 16, Text.literal("")).apply {
                    setMaxLength(CustomShopState.MAX_NAME_LENGTH)
                    text = renameName
                    setChangedListener { renameName = it }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.create.name_hint"))
                    addSelectableChild(this); addDrawableChild(this)
                }
                addDialogPairButtons(
                    dx, buttonY, dw,
                    Text.translatable("cobblemarket.shop_admin.rename.confirm"), { sendRename() },
                    Text.translatable("cobblemarket.shop_admin.cancel"), { closeDialog() }
                )
            }

            Dialog.SET_GACHA_PRICE -> {
                gachaPriceField = TextFieldWidget(textRenderer, dx + 16, dy + 46, dw - 32, 16, Text.literal("")).apply {
                    setTextPredicate { s -> s.length <= 10 && s.all { it.isDigit() } }
                    text = gachaPriceText
                    setChangedListener { gachaPriceText = it }
                    // ⚠ 不设占位符：窗口上方已有一行「留空 = 免费」的字段说明，
                    //   占位符用同一词条会重复显示成两个「留空 = 免费」（2026-11-29 用户报）
                    addSelectableChild(this); addDrawableChild(this)
                }
                addDialogPairButtons(
                    dx, buttonY, dw,
                    Text.translatable("cobblemarket.shop_admin.rename.confirm"), { sendGachaPrice() },
                    Text.translatable("cobblemarket.shop_admin.cancel"), { closeDialog() }
                )
            }

            Dialog.SET_COOLDOWN -> {
                // 整店冷却的措辞按模式选（抽奖店不是"购买"）；抽奖店没有第二项（档位冷却已移除）
                val gachaCooldown =
                    CustomShopMode.fromId(CustomShopAdminCache.shop(detailShopId)?.mode) == CustomShopMode.GACHA
                cooldownField = TextFieldWidget(textRenderer, dx + 16, dy + 42, dw - 32, 16, Text.literal("")).apply {
                    setTextPredicate { s -> s.length <= 5 && s.all { it.isDigit() } }
                    text = cooldownText
                    setChangedListener { cooldownText = it }
                    setPlaceholder(Text.translatable("cobblemarket.shop_admin.cooldown.shop_hint"))
                    setTooltip(
                        Tooltip.of(
                            Text.translatable(
                                if (gachaCooldown) "cobblemarket.shop_admin.cooldown.gacha_shop_tip"
                                else "cobblemarket.shop_admin.cooldown.shop_tip"
                            )
                        )
                    )
                    addSelectableChild(this); addDrawableChild(this)
                }
                // 商品各自冷却只有普通购买店有 —— 抽奖店只剩整店冷却（档位冷却已移除，2026-11-29）
                if (!gachaCooldown) {
                    itemCooldownField = TextFieldWidget(textRenderer, dx + 16, dy + 78, dw - 32, 16, Text.literal("")).apply {
                        setTextPredicate { s -> s.length <= 5 && s.all { it.isDigit() } }
                        text = itemCooldownText
                        setChangedListener { itemCooldownText = it }
                        setPlaceholder(Text.translatable("cobblemarket.shop_admin.cooldown.item_hint"))
                        setTooltip(Tooltip.of(Text.translatable("cobblemarket.shop_admin.cooldown.item_tip")))
                        addSelectableChild(this); addDrawableChild(this)
                    }
                }
                // 三枚按钮：保存 / 重置冷却（清玩家记录，需二次确认）/ 取消
                val cooldownGap = 4
                val cooldownBtnW = (dw - 32 - cooldownGap * 2) / 3
                listOf(
                    Text.translatable("cobblemarket.shop_admin.cooldown.confirm") to { sendCooldown() },
                    Text.translatable("cobblemarket.shop_admin.cooldown.reset") to { openResetCooldownConfirm() },
                    Text.translatable("cobblemarket.shop_admin.cancel") to { closeDialog() }
                ).forEachIndexed { i, (label, action) ->
                    val b = NineSliceButton(
                        dx + 16 + i * (cooldownBtnW + cooldownGap), buttonY, cooldownBtnW, 16,
                        label, onPress = { action() }
                    )
                    dialogButtons.add(b)
                    addDrawableChild(b)
                }
            }

            Dialog.CONFIRM_RESET_COOLDOWN -> {
                addDialogPairButtons(
                    dx, buttonY, dw,
                    Text.translatable("cobblemarket.shop_admin.cooldown.reset_confirm"),
                    { sendResetCooldown() },
                    Text.translatable("cobblemarket.shop_admin.cancel"), { closeDialog() }
                )
            }

            Dialog.CONFIRM_RESET_CLAIM -> {
                addDialogPairButtons(
                    dx, buttonY, dw,
                    Text.translatable("cobblemarket.shop_admin.claim.reset_confirm"),
                    { sendResetClaim() },
                    Text.translatable("cobblemarket.shop_admin.cancel"), { closeDialog() }
                )
            }

            Dialog.DELETE -> {
                addDialogPairButtons(
                    dx, buttonY, dw,
                    Text.translatable("cobblemarket.shop_admin.delete.confirm"), { sendDelete() },
                    Text.translatable("cobblemarket.shop_admin.cancel"), { closeDialog() }
                )
            }

            Dialog.DETAIL -> {
                val shop = CustomShopAdminCache.shop(detailShopId) ?: run { closeDialog(); return }
                val gap = 4
                val btnW = (dw - 32 - gap * 2) / 3
                // 类型三选一（放在信息区下方；信息行数会随「领取店 / 周期」变多，位置按行数让）。
                // 抽奖店**没有商店级类型**（由各档位单独决定）⇒ 不建按钮，render 里画一行说明
                if (CustomShopMode.fromId(shop.mode) != CustomShopMode.GACHA) {
                    buildTypeButtons(dx + 16, detailTypeRowY(dy), dw - 32, 14, CustomShopType.fromId(shop.type)) { sendType(it) }
                }
                // ⚠ 状态类按钮（开/关店、十连开关）的文字随缓存变化 —— 记下它们在 actions 里的下标，
                //   建好后存引用，[onListData] 收到新快照时手动 setMessage（2026-11-29 用户报
                //   「十连开关点完永远显示开」：按钮是构建时定死的 Text，不重建弹窗就不会变）
                detailTenPullButton = null
                detailToggleButton = null
                var toggleIdx = -1
                var tenPullIdx = -1
                val actions = mutableListOf<Pair<Text, () -> Unit>>(
                    Text.translatable("cobblemarket.shop_admin.detail.open") to { sendOpen() },
                    Text.translatable("cobblemarket.shop_admin.detail.bind") to { openPicker(detailShopId) },
                    Text.translatable("cobblemarket.shop_admin.detail.rename") to { openRenameDialog() }
                )
                toggleIdx = actions.size
                actions.add(
                    Text.translatable(
                        if (shop.enabled) "cobblemarket.shop_admin.detail.disable"
                        else "cobblemarket.shop_admin.detail.enable"
                    ) to { sendEnabled(!shop.enabled) }
                )
                actions.add(Text.translatable("cobblemarket.shop_admin.detail.delete") to { openDeleteDialog() })
                // 按店类型给对应的「立即重置」入口：普通店 / 抽奖店清冷却、领取店清领取周期
                // （领取店以前没有任何重置入口，只能删店重建）
                when (CustomShopMode.fromId(shop.mode)) {
                    CustomShopMode.NORMAL, CustomShopMode.GACHA -> actions.add(
                        Text.translatable("cobblemarket.shop_admin.detail.cooldown") to { openCooldownDialog() }
                    )
                    CustomShopMode.CLAIM -> actions.add(
                        Text.translatable("cobblemarket.shop_admin.detail.claim_reset") to { openResetClaimConfirm() }
                    )
                }
                // 抽奖店：多一枚「抽奖价格」（建店后再改单价的唯一入口，2026-11-29）；
                // 以及「十连抽」开关（有些服务器不想提供十连 —— 2026-11-29 用户要求）
                if (CustomShopMode.fromId(shop.mode) == CustomShopMode.GACHA) {
                    actions.add(Text.translatable("cobblemarket.shop_admin.detail.gacha_price") to { openGachaPriceDialog() })
                    tenPullIdx = actions.size
                    actions.add(
                        Text.translatable(
                            if (shop.allowTenPull) "cobblemarket.shop_admin.detail.ten_pull_on"
                            else "cobblemarket.shop_admin.detail.ten_pull_off"
                        ) to {
                            // 点击即切换（按钮文字随新快照刷新；服务端 roll 是最终判据）
                            sendToServer(SetCustomShopTenPullPayload(detailShopId, !shop.allowTenPull))
                        }
                    )
                }
                // 「关闭」**不进网格**（2026-10-27 用户报：它只是关弹窗、跟「关店」只差一个字，
                // 摆在左下角和关店挨着容易被当成关店）⇒ 单独一行居中、换成返回图标（纯图标 + tooltip）。
                val actionRows = (actions.size + 2) / 3
                val closeY = dy + dh - 10 - 16
                val row1 = closeY - gap - 16 - (actionRows - 1) * (16 + gap)
                actions.forEachIndexed { i, (label, action) ->
                    val col = i % 3
                    val row = i / 3
                    val x = dx + 16 + col * (btnW + gap)
                    val y = row1 + row * (16 + gap)
                    val b = NineSliceButton(x, y, btnW, 16, label, onPress = { action() })
                    if (i == toggleIdx) detailToggleButton = b
                    if (i == tenPullIdx) detailTenPullButton = b
                    dialogButtons.add(b)
                    addDrawableChild(b)
                }
                val closeBtn = NineSliceButton(
                    dx + (dw - btnW) / 2, closeY, btnW, 16,
                    Text.literal(""),
                    { closeDialog() },
                    iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
                    iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
                    tooltip = Text.translatable("cobblemarket.gui.back")
                )
                dialogButtons.add(closeBtn)
                addDrawableChild(closeBtn)

                // 卡片购买折扣（2026-10-28）：**返回按钮左右各一组**「卡图标 + 优惠： + 输入框」，
                // 不新增行（用户要求）。留空 = 跟随卡配置、填 0 = 本店不优惠、1~100 = 百分比。
                // 输入停 300ms 自动提交 + 回车 / 关闭 / 切屏时强制提交，
                // 见 [syncDiscountFields] / [commitDiscountsNow]。
                val purpleField = buildDiscountField(dx, dw, closeY, index = 0, value = shop.purpleCardShopDiscount)
                discountPurpleField = purpleField
                addSelectableChild(purpleField); addDrawableChild(purpleField)
                val blackField = buildDiscountField(dx, dw, closeY, index = 1, value = shop.blackCardShopDiscount)
                discountBlackField = blackField
                addSelectableChild(blackField); addDrawableChild(blackField)
                // 刚建好的文本就是"已提交"状态：避免 tick 一上来就把初始值当成改动再发一遍
                discountLastSubmitted = discountTexts()
                discountDirtyAt = 0L
            }

            Dialog.NONE -> Unit
        }
    }

    // ── 详情页卡片购买折扣（2026-10-28）──

    /** 折扣组（图标 + 标签 + 输入框）的宽度：占返回按钮两侧各一半、扣掉内边距与间隔 */
    private fun discountGroupW(dw: Int): Int {
        val btnW = (dw - 32 - 4 * 2) / 3
        return ((dw - btnW) / 2 - 16 - 4).coerceAtLeast(10)
    }

    /** 折扣组的左缘：index 0 = 返回按钮左侧、1 = 右侧 */
    private fun discountGroupX(dx: Int, dw: Int, index: Int): Int =
        if (index == 0) dx + 16 else dx + dw - 16 - discountGroupW(dw)

    /** 「优惠：」标签的宽度（中英不同，按当前语言量） */
    private fun discountLabelW(): Int =
        textRenderer.getWidth(Text.translatable("cobblemarket.shop_admin.detail.discount_label"))

    /** 输入框在组内的左缘：图标 12 + 间隙 3 + 标签 + 间隙 3 */
    private fun discountFieldX(dx: Int, dw: Int, index: Int): Int =
        discountGroupX(dx, dw, index) + 12 + 3 + discountLabelW() + 3

    private fun discountFieldW(dw: Int): Int =
        (discountGroupW(dw) - 12 - 3 - discountLabelW() - 3).coerceAtLeast(28)

    /**
     * 建一个折扣输入框。`value` 是存档值（-1 = 跟随 ⇒ 显示空）。
     * 输入框里是**百分比**（5 = 5%），提交时 ÷100（见 [commitDiscountsNow]）。
     */
    private fun buildDiscountField(dx: Int, dw: Int, y: Int, index: Int, value: Double): TextFieldWidget =
        TextFieldWidget(
            textRenderer, discountFieldX(dx, dw, index), y,
            discountFieldW(dw), 16, Text.literal("")
        ).apply {
            setTextPredicate { s -> s.length <= 4 && s.all { it.isDigit() || it == '.' } }
            text = if (value < 0.0) "" else discountPercentTextOf(value)
            setPlaceholder(Text.translatable("cobblemarket.shop_admin.detail.discount_follow"))
            setTooltip(Tooltip.of(Text.translatable("cobblemarket.shop_admin.detail.discount_tip")))
        }

    /** 存档值（0~1）→ 输入框文本（百分比；四舍五入去浮点尾巴，见 `discountPercentText`） */
    private fun discountPercentTextOf(rate: Double): String =
        com.shusheng.cobblemarket.util.discountPercentText(rate)

    /** 输入框文本 → 存档值：空 = -1（跟随）、数字 = ÷100 后夹到 0~1 */
    private fun parseDiscountField(field: TextFieldWidget?): Double {
        val raw = field?.text?.trim().orEmpty()
        if (raw.isEmpty()) return -1.0
        val v = raw.toDoubleOrNull() ?: return -1.0
        return (v / 100.0).coerceIn(0.0, 1.0)
    }

    /** 输入框当前文本（控件不在 = 空串） */
    private fun discountTexts(): Pair<String, String> =
        (discountPurpleField?.text.orEmpty() to discountBlackField?.text.orEmpty())

    /**
     * **立即提交**（各离开路径调用）：两个框任意一个与存档不同就发一次
     * —— payload 是两个一起的，另一个框当前值也一并带上。
     */
    private fun commitDiscountsNow() {
        if (dialog != Dialog.DETAIL) return
        val shop = CustomShopAdminCache.shop(detailShopId) ?: return
        val current = discountTexts()
        discountLastSubmitted = current
        discountDirtyAt = 0L
        val purple = parseDiscountField(discountPurpleField)
        val black = parseDiscountField(discountBlackField)
        if (purple == shop.purpleCardShopDiscount && black == shop.blackCardShopDiscount) return
        // 诊断（2026-10-28 实测提交链路）：确认客户端真的发了、发的是什么
        com.shusheng.cobblemarket.CobbleMarket.LOGGER.info(
            "[ShopDiscount] commit shop={} purple={} black={} text={}",
            detailShopId, purple, black, current
        )
        sendToServer(SetCustomShopDiscountPayload(detailShopId, purple, black))
    }

    /**
     * tick 里比对输入框文本：**内容一变就提交**（输入停 300ms 后，避开服务端写节流）。
     *
     * ⚠ 为什么不监听焦点：见 [discountLastSubmitted] 的注释 —— 实测焦点事件不一定会到。
     * 这样即使用户填完直接点「打开」切屏 / 按 E 关界面，只要 tick 跑过一帧就能存上；
     * 剩余极小窗口由 [commitDiscountsNow] 的兜底覆盖。
     */
    private fun syncDiscountFields() {
        if (dialog != Dialog.DETAIL) {
            discountDirtyAt = 0L
            return
        }
        val current = discountTexts()
        if (current == discountLastSubmitted) {
            discountDirtyAt = 0L
            return
        }
        val now = System.currentTimeMillis()
        if (discountDirtyAt == 0L) {
            discountDirtyAt = now
            return
        }
        if (now - discountDirtyAt < 300L) return
        commitDiscountsNow()
    }

    /** 三选一类型按钮（创建 / 详情共用） */
    private fun buildTypeButtons(
        x: Int, y: Int, totalW: Int, h: Int, selected: CustomShopType,
        onPick: (CustomShopType) -> Unit
    ) {
        val gap = 4
        val btnW = (totalW - gap * 2) / 3
        val types = listOf(CustomShopType.POKEMON, CustomShopType.ITEM, CustomShopType.BOTH)
        val list = if (dialog == Dialog.CREATE) createTypeButtons else detailTypeButtons
        types.forEachIndexed { i, type ->
            val b = NineSliceButton(
                x + i * (btnW + gap), y, btnW, h,
                // ⚠ 按钮用短标签：英文 "Pokémon and items" 在 280 宽弹窗里放不下
                Text.translatable(
                    when (type) {
                        CustomShopType.POKEMON -> "cobblemarket.shop_admin.type.pokemon"
                        CustomShopType.ITEM -> "cobblemarket.shop_admin.type.item"
                        CustomShopType.BOTH -> "cobblemarket.shop_admin.type.both"
                    }
                ),
                { onPick(type) }
            )
            b.selectedVisual = type == selected
            list.add(type to b)
            dialogButtons.add(b)
            addDrawableChild(b)
        }
    }

    /** 创建弹窗的**商店模式**一行：普通购买 / 定期领取 / 抽奖（建店后不可改） */
    private fun buildModeButtons(
        x: Int, y: Int, totalW: Int, h: Int, selected: CustomShopMode,
        onPick: (CustomShopMode) -> Unit
    ) {
        val gap = 4
        val btnW = (totalW - gap * 2) / 3
        listOf(CustomShopMode.NORMAL, CustomShopMode.CLAIM, CustomShopMode.GACHA).forEachIndexed { i, mode ->
            val b = NineSliceButton(
                x + i * (btnW + gap), y, btnW, h,
                Text.translatable(
                    when (mode) {
                        CustomShopMode.NORMAL -> "cobblemarket.shop_admin.mode.normal"
                        CustomShopMode.CLAIM -> "cobblemarket.shop_admin.mode.claim"
                        CustomShopMode.GACHA -> "cobblemarket.shop_admin.mode.gacha"
                    }
                ),
                { onPick(mode) }
            )
            b.selectedVisual = mode == selected
            createModeButtons.add(mode to b)
            dialogButtons.add(b)
            addDrawableChild(b)
        }
    }

    /** 创建窗按模式只切控件可见性，不重建界面（三种模式共用同一套字段槽位） */
    private fun updateCreateRowVisibility() {
        val claim = createMode == CustomShopMode.CLAIM
        val gacha = createMode == CustomShopMode.GACHA
        createCurrencyButtons.forEach { (_, b) -> b.visible = !claim }
        createHoursField?.visible = claim
        createGachaPriceField?.visible = gacha
        // 抽奖店的**商店级类型没有意义**（精灵/物品/两者由**各档位**单独决定，2026-11-29 用户报
        // 「建店选了类型、档位里又有一次、还互不影响」）⇒ 隐藏三按钮，标签行改成说明文案
        createTypeButtons.forEach { (_, b) -> b.visible = !gacha }
        // 整店冷却：普通购买店与抽奖店都有；商品各自冷却只有普通购买店有
        // （抽奖店的「档位冷却」已移除，2026-11-29）
        createCooldownField?.visible = !claim
        createItemCooldownField?.visible = createMode == CustomShopMode.NORMAL
        // 悬停提示跟着模式换措辞 —— 抽奖店不是"购买"，是"抽奖 / 抽中档位"
        createCooldownField?.setTooltip(
            Tooltip.of(
                Text.translatable(
                    if (gacha) "cobblemarket.shop_admin.cooldown.gacha_shop_tip"
                    else "cobblemarket.shop_admin.cooldown.shop_tip"
                )
            )
        )
        // 商品各自冷却只有普通购买店有（抽奖店的档位冷却已移除，2026-11-29）
        createItemCooldownField?.setTooltip(
            Tooltip.of(Text.translatable("cobblemarket.shop_admin.cooldown.item_tip"))
        )
    }

    /**
     * 创建弹窗的**货币类型**一行：两个按钮（主货币 / RP 图标）。
     *
     * ⚠ RP 按项目口径用**图标字形**，界面里不出现「RP」字样。
     * ⚠ 建店后只有空店能改币种（服务端 `/market shop currency`），创建这一步是主要入口。
     */
    private fun buildCurrencyButtons(
        x: Int, y: Int, totalW: Int, h: Int, selected: MarketCurrency,
        onPick: (MarketCurrency) -> Unit
    ) {
        val gap = 4
        val btnW = (totalW - gap) / 2
        listOf(MarketCurrency.PRIMARY, MarketCurrency.POINTS).forEachIndexed { i, currency ->
            val b = NineSliceButton(
                x + i * (btnW + gap), y, btnW, h,
                customShopCurrencyText(currency),
                { onPick(currency) }
            )
            b.selectedVisual = currency == selected
            createCurrencyButtons.add(currency to b)
            dialogButtons.add(b)
            addDrawableChild(b)
        }
    }

    private fun addDialogPairButtons(
        dx: Int, y: Int, dw: Int,
        confirm: Text, onConfirm: () -> Unit,
        cancel: Text, onCancel: () -> Unit
    ) {
        val w = 90
        val gap = 4
        val start = dx + (dw - w * 2 - gap) / 2
        val ok = NineSliceButton(start, y, w, 16, confirm, onPress = { onConfirm() })
        val no = NineSliceButton(start + w + gap, y, w, 16, cancel, onPress = { onCancel() })
        dialogButtons.add(ok); dialogButtons.add(no)
        addDrawableChild(ok); addDrawableChild(no)
    }

    // ── 发送操作 ──

    private fun sendCreate() {
        val id = createId.trim().lowercase()
        if (!CustomShopState.SHOP_ID_PATTERN.matches(id) || id == "main") {
            dialogError = Text.translatable("cobblemarket.shop.err.invalid_id")
            playFailSound()
            return
        }
        // 领取周期：空白 / 非法 → 24；0 = 仅能领取一次（新手礼包，2026-11-29 用户拍板）；
        // 超出范围直接在客户端拦一下（服务端还会再判）
        // ⚠ 普通店用不到周期字段 —— 一律发默认值，免得切回普通模式时带着刚才输的极端值
        val hours = if (createMode == CustomShopMode.CLAIM) {
            val typed = createHoursText.toIntOrNull() ?: DEFAULT_CLAIM_HOURS
            if (typed !in 0..com.shusheng.cobblemarket.currency.MAX_CLAIM_HOURS) {
                dialogError = Text.translatable("cobblemarket.shop.err.invalid_period", typed)
                playFailSound()
                return
            }
            typed
        } else DEFAULT_CLAIM_HOURS
        // 普通购买店 / 抽奖店的整店冷却：留空 = 不开（0）；超出范围在客户端先拦（服务端还会再判）
        val cooldown = if (createMode != CustomShopMode.CLAIM) {
            val typed = createCooldownText.trim().toIntOrNull() ?: 0
            if (typed !in 0..MAX_COOLDOWN_HOURS) {
                dialogError = Text.translatable("cobblemarket.shop.err.invalid_cooldown", typed)
                playFailSound()
                return
            }
            typed
        } else 0
        // 普通购买店 / 抽奖店的商品各自（档位）冷却：同上，留空 = 不开
        // 商品各自冷却只有普通购买店有（抽奖店的档位冷却已移除，2026-11-29）
        val itemCooldown = if (createMode == CustomShopMode.NORMAL) {
            val typed = createItemCooldownText.trim().toIntOrNull() ?: 0
            if (typed !in 0..MAX_COOLDOWN_HOURS) {
                dialogError = Text.translatable("cobblemarket.shop.err.invalid_cooldown", typed)
                playFailSound()
                return
            }
            typed
        } else 0
        // 抽奖店：每次抽奖价格（0 / 留空 = 免费；上限与服务端一致）
        val gachaPrice = if (createMode == CustomShopMode.GACHA) {
            val typed = createGachaPriceText.trim().toLongOrNull() ?: 0L
            if (typed !in 0L..MAX_GACHA_PRICE) {
                dialogError = Text.translatable("cobblemarket.shop.err.invalid_price")
                playFailSound()
                return
            }
            typed
        } else 0L
        dialogError = null
        pending = Pending.CREATE
        pendingCreateId = id
        sendToServer(
            CreateCustomShopPayload(
                id, createName.trim(), createType.id, createCurrency.name, createMode.id, hours, cooldown,
                itemCooldown, gachaPrice
            )
        )
    }

    private fun sendRename() {
        val name = renameName.trim()
        if (name.length > CustomShopState.MAX_NAME_LENGTH || name.contains('§')) {
            dialogError = Text.translatable("cobblemarket.shop.err.invalid_name")
            playFailSound()
            return
        }
        dialogError = null
        pending = Pending.RENAME
        sendToServer(RenameCustomShopPayload(detailShopId, name))
    }

    private fun sendType(type: CustomShopType) {
        dialogError = null
        pending = Pending.TYPE
        sendToServer(SetCustomShopTypePayload(detailShopId, type.id))
        detailTypeButtons.forEach { (t, b) -> b.selectedVisual = t == type }
    }

    private fun sendEnabled(enabled: Boolean) {
        dialogError = null
        pending = Pending.ENABLE
        sendToServer(SetCustomShopEnabledPayload(detailShopId, enabled))
    }

    private fun sendDelete() {
        dialogError = null
        pending = Pending.DELETE
        sendToServer(DeleteCustomShopPayload(detailShopId))
    }

    private fun sendOpen() {
        // 点「打开 ✓ 编辑」会直接切到商城界面 —— 先把折扣输入提交掉
        commitDiscountsNow()
        sendToServer(RequestOpenCustomShopPayload(detailShopId))
    }

    private fun bindNpc(shopId: String, npc: CustomShopNearbyInfo) {
        if (npc.boundShopId.isNotEmpty() && npc.boundShopId != shopId) {
            playFailSound()
            client?.player?.sendMessage(
                Text.translatable("cobblemarket.shop_admin.picker.already_bound", npc.boundShopName)
                    .formatted(Formatting.RED),
                false
            )
            return
        }
        if (npc.boundShopId == shopId) {
            playButtonClickSound()
            sendToServer(UnbindCustomShopNpcPayload(npc.uuid))
        } else {
            playButtonClickSound()
            sendToServer(BindCustomShopNpcPayload(shopId, npc.uuid))
        }
    }

    // ── 服务端回执 ──

    /**
     * 管理操作结果（`MarketResultPayload`；成功/失败都已在客户端统一播音效与聊天）。
     * 这里负责：成功时推进界面状态（创建完 → 选 NPC；其余 → 回列表），失败时把原因放进弹窗。
     */
    fun onResult(payload: MarketResultPayload) {
        val success = payload.success
        client?.player?.sendMessage(
            payload.message.copy().formatted(if (success) Formatting.GREEN else Formatting.RED),
            false
        )
        val action = pending
        pending = null
        if (!success) {
            // 创建 / 改名 / 删除 / 详情弹窗都留着，让服主改完重试；原因同时进了聊天栏
            when (dialog) {
                Dialog.CREATE, Dialog.RENAME, Dialog.DELETE, Dialog.DETAIL, Dialog.SET_COOLDOWN,
                Dialog.SET_GACHA_PRICE -> dialogError = payload.message
                else -> Unit
            }
            return
        }
        // 成功操作后服务端会紧跟一份新列表；万一丢了，tick 里的 500ms 重试能补上
        waitingForList = true
        lastListRequestAt = System.currentTimeMillis()
        when (action) {
            Pending.CREATE -> {
                val newId = pendingCreateId
                pendingCreateId = ""
                // 建完直接进「选 NPC」：创建 → 绑 NPC → 返回列表，是完整流程
                openPicker(newId)
            }
            Pending.RENAME, Pending.TYPE, Pending.ENABLE, Pending.DELETE, Pending.COOLDOWN,
            Pending.GACHA_PRICE, Pending.RESET_COOLDOWN, Pending.RESET_CLAIM -> closeDialog()
            null -> Unit
        }
    }

    /** 列表数据到达：重建行按钮；正在看的目标被删了就收掉弹窗 / 回列表 */
    fun onListData() {
        waitingForList = false
        if (dialog == Dialog.DETAIL) {
            val shop = CustomShopAdminCache.shop(detailShopId)
            if (shop == null) {
                closeDialog()
                return
            }
            // 状态类按钮的文字随新快照刷新（按钮文本是构建时定死的 —— 不重建弹窗就得手动更新，
            // 2026-11-29 用户报「十连开关点完永远显示开」）
            detailTenPullButton?.setMessage(
                Text.translatable(
                    if (shop.allowTenPull) "cobblemarket.shop_admin.detail.ten_pull_on"
                    else "cobblemarket.shop_admin.detail.ten_pull_off"
                )
            )
            detailToggleButton?.setMessage(
                Text.translatable(
                    if (shop.enabled) "cobblemarket.shop_admin.detail.disable"
                    else "cobblemarket.shop_admin.detail.enable"
                )
            )
        }
        if (dialog == Dialog.DELETE && CustomShopAdminCache.shop(detailShopId) == null) {
            closeDialog()
            return
        }
        if (mode == Mode.PICK && CustomShopAdminCache.shop(selectedShopId) == null) {
            backToList()
            return
        }
        if (dialog == Dialog.NONE) rebuildRowButtons()
    }

    override fun tick() {
        super.tick()
        // 列表请求被服务端节流静默丢弃时，别让界面永远停在「加载中」——每 500ms 重发一次
        if (waitingForList && System.currentTimeMillis() - lastListRequestAt >= 500L) {
            sendToServer(RequestCustomShopAdminPayload())
            lastListRequestAt = System.currentTimeMillis()
        }
        // 折扣输入框：内容一变就（防抖）提交（2026-10-28）
        syncDiscountFields()
    }

    // ── 渲染 ──

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        MarketPanelBackground.draw(context, width, height)

        if (dialog != Dialog.NONE) {
            drawScreenDimMask(context, width, height)
            val rect = dialogRect(dialog)
            drawNineSlice(
                context, DIALOG_BACKGROUND_TEXTURE,
                rect[0], rect[1], rect[2], rect[3], 0, DIALOG_BACKGROUND_TEX_H
            )
            return
        }

        // 行背景（照 LoanHistoryScreen）
        val left = leftX()
        val count = currentCount()
        val shown = minOf(maxVisible(), maxOf(0, count - scrollOffset))
        // 弹窗打开时冻结行悬停（用户 2026-10-27 报同类问题）
        hoveredRow = -1
        if (dialog == Dialog.NONE &&
            mouseX in left..(left + panelWidth) && mouseY in startY until (startY + shown * rowHeight)
        ) {
            val row = (mouseY - startY) / rowHeight
            if (row in 0 until shown) hoveredRow = row
        }
        repeat(shown) { i ->
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE, left, startY + i * rowHeight, panelWidth, rowHeight,
                if (i == hoveredRow) 1 else 0, ROW_BACKGROUND_TEX_H
            )
        }
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        // ⚠ 必须在最开头：宝可梦头像走 PokemonIconRenderer（头部跟随 / 点击叫声靠本帧的登记表）
        IconRegistry.beginFrame(mouseX, mouseY)
        super.render(context, mouseX, mouseY, delta)

        if (dialog != Dialog.NONE) {
            renderDialog(context, mouseX, mouseY, delta)
            return
        }

        val left = leftX()
        val title = if (mode == Mode.LIST) {
            Text.translatable("cobblemarket.shop_admin.title")
        } else {
            // 选择模式标题带店名（最长 32 字符）：截到不压右上角返回按钮
            TextUtil.truncateStyled(
                Text.translatable("cobblemarket.shop_admin.picker_title", selectedShopName()),
                panelWidth - 120
            )
        }
        context.drawCenteredTextWithShadow(
            textRenderer, title.copy().formatted(Formatting.GOLD), width / 2, 14, 0xFFFFFF
        )
        drawPanelDivider(context, width / 2, 41)

        if (!CustomShopAdminCache.loaded) {
            context.drawCenteredTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.gui.loading"),
                width / 2, startY + 20, 0xAAAAAA
            )
            return
        }

        val count = currentCount()
        val maxVisible = maxVisible()
        scrollOffset = scrollOffset.coerceIn(0, maxOf(0, count - maxVisible))

        if (count == 0) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable(
                    if (mode == Mode.LIST) "cobblemarket.shop_admin.empty"
                    else "cobblemarket.shop_admin.picker.empty"
                ).formatted(Formatting.GRAY),
                width / 2, startY + 20, 0xFFFFFF
            )
            return
        }

        if (mode == Mode.LIST) {
            val visible = CustomShopAdminCache.shops.drop(scrollOffset).take(maxVisible)
            visible.forEachIndexed { i, shop -> renderShopRow(context, shop, left, startY + i * rowHeight) }
            visible.forEachIndexed { i, shop ->
                val npc = displayNpc(shop)
                NpcAvatarRenderer.draw(
                    context, left + 4, startY + i * rowHeight + 2, 20,
                    npc?.typeId.orEmpty(), npc?.species.orEmpty(), npc?.aspects.orEmpty(), delta
                )
            }
            if (hoveredRow in visible.indices) {
                val shop = visible[hoveredRow]
                val btnX = left + panelWidth - 5 - manageW
                val avoid = TooltipPlacement.Rect(btnX, startY + hoveredRow * rowHeight + 4, manageW, 16)
                renderTooltip(context, shopTooltip(shop), mouseX, mouseY, avoid)
            }
        } else {
            val visible = CustomShopAdminCache.nearby.drop(scrollOffset).take(maxVisible)
            visible.forEachIndexed { i, npc -> renderNearbyRow(context, npc, left, startY + i * rowHeight) }
            visible.forEachIndexed { i, npc ->
                NpcAvatarRenderer.draw(
                    context, left + 4, startY + i * rowHeight + 2, 20,
                    npc.typeId, npc.species, npc.aspects, delta
                )
            }
            if (hoveredRow in visible.indices) {
                renderTooltip(context, nearbyTooltip(visible[hoveredRow]), mouseX, mouseY)
            }
        }

        if (count > maxVisible) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                "${scrollOffset + 1}-${minOf(scrollOffset + maxVisible, count)} / $count",
                width / 2, height - 49, 0x888888
            )
        }
    }

    /**
     * 行里用来显示头像/名字的 NPC：**优先选能解析出类型或名字的那个**。
     *
     * 旧绑定（加 `npcMeta` 之前绑的）可能是失效 UUID，排在 `npcUuids` 最前面；
     * 直接取 `first` 会让整行变成「未知实体」，即使后面还有能认出来的 NPC。
     */
    private fun displayNpc(shop: CustomShopAdminInfo): CustomShopNpcInfo? =
        shop.npcs.firstOrNull { it.typeId.isNotBlank() || it.customName.isNotBlank() }
            ?: shop.npcs.firstOrNull()

    /** 商店行：**一行**「店名 · NPC 名/类型 · +N · 状态」；右侧留给「管理」按钮 */
    private fun renderShopRow(context: DrawContext, shop: CustomShopAdminInfo, left: Int, y: Int) {
        val textX = left + 28
        val maxW = (left + panelWidth - 5 - manageW - 6 - textX).coerceAtLeast(10)
        val line = Text.literal("")
        line.append(Text.literal(shop.name).formatted(if (shop.enabled) Formatting.WHITE else Formatting.GRAY))
        line.append(Text.literal("  ·  ").formatted(Formatting.DARK_GRAY))

        val npc = displayNpc(shop)
        if (npc == null) {
            line.append(Text.translatable("cobblemarket.shop_admin.row.unbound").formatted(Formatting.GRAY))
        } else {
            if (npc.customName.isNotBlank()) {
                line.append(Text.literal(npc.customName).formatted(Formatting.GRAY))
                line.append(Text.literal(" · ").formatted(Formatting.DARK_GRAY))
                line.append(NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects).copy().formatted(Formatting.DARK_GRAY))
            } else {
                line.append(NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects).copy().formatted(Formatting.GRAY))
            }
            if (shop.npcCount > 1) {
                line.append(Text.literal(" +${shop.npcCount - 1}").formatted(Formatting.DARK_GRAY))
            }
        }
        if (!shop.enabled) {
            line.append(Text.literal(" · ").formatted(Formatting.DARK_GRAY))
            line.append(Text.translatable("cobblemarket.shop.state.closed").formatted(Formatting.RED))
        }
        context.drawTextWithShadow(
            textRenderer, TextUtil.truncateStyled(line, maxW), textX, y + 8, 0xFFFFFF
        )
    }

    /** 附近实体行：**一行**「名字 · 类型 · 距离 · 绑定状态」 */
    private fun renderNearbyRow(context: DrawContext, npc: CustomShopNearbyInfo, left: Int, y: Int) {
        val textX = left + 28
        val maxW = (left + panelWidth - 5 - textX).coerceAtLeast(10)
        val line = Text.literal("")
        if (npc.customName.isNotBlank()) {
            line.append(Text.literal(npc.customName).formatted(Formatting.WHITE))
            line.append(Text.literal(" · ").formatted(Formatting.DARK_GRAY))
            line.append(NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects).copy().formatted(Formatting.GRAY))
        } else {
            // 没有自定义名时类型名就是名字，别重复显示两遍（宝可梦的物种名自带属性色，别再覆盖）
            line.append(NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects))
        }
        line.append(Text.literal(" · ").formatted(Formatting.DARK_GRAY))
        line.append(Text.translatable("cobblemarket.shop_admin.picker.distance", npc.distance).formatted(Formatting.GRAY))
        when {
            npc.boundShopId == selectedShopId -> {
                line.append(Text.literal(" · ").formatted(Formatting.DARK_GRAY))
                line.append(Text.translatable("cobblemarket.shop_admin.picker.bound_this").formatted(Formatting.GREEN))
            }
            npc.boundShopId.isNotEmpty() -> {
                line.append(Text.literal(" · ").formatted(Formatting.DARK_GRAY))
                line.append(
                    Text.translatable("cobblemarket.shop_admin.picker.bound_other", npc.boundShopName)
                        .formatted(Formatting.GOLD)
                )
            }
        }
        context.drawTextWithShadow(
            textRenderer, TextUtil.truncateStyled(line, maxW), textX, y + 8, 0xFFFFFF
        )
    }

    // ── 悬停窗 ──

    private fun shopTooltip(shop: CustomShopAdminInfo): List<Text> {
        val status = Text.translatable(
            if (shop.enabled) "cobblemarket.shop.state.open" else "cobblemarket.shop.state.closed"
        ).formatted(if (shop.enabled) Formatting.GREEN else Formatting.RED)
        val lines = mutableListOf(
            Text.literal("").append(Text.literal(shop.name).formatted(Formatting.GOLD))
                .append(Text.literal("  ")).append(status),
            Text.translatable("cobblemarket.shop_admin.hover.id", shop.id).formatted(Formatting.GRAY),
            Text.translatable("cobblemarket.shop_admin.hover.type", customShopTypeText(CustomShopType.fromId(shop.type)))
                .formatted(Formatting.GRAY),
            Text.translatable(
                "cobblemarket.shop_admin.hover.currency",
                customShopCurrencyText(MarketCurrency.fromRequest(shop.currency) ?: MarketCurrency.PRIMARY)
            ).formatted(Formatting.GRAY),
            Text.translatable(
                "cobblemarket.shop_admin.hover.mode",
                Text.translatable(
                    when (CustomShopMode.fromId(shop.mode)) {
                        CustomShopMode.NORMAL -> "cobblemarket.shop_admin.mode.normal"
                        CustomShopMode.CLAIM -> "cobblemarket.shop_admin.mode.claim"
                        CustomShopMode.GACHA -> "cobblemarket.shop_admin.mode.gacha"
                    }
                )
            ).formatted(Formatting.GRAY),
            Text.translatable("cobblemarket.shop_admin.hover.offers", shop.pokemonCount, shop.itemCount)
                .formatted(Formatting.GRAY),
            Text.translatable("cobblemarket.shop_admin.hover.npcs", shop.npcCount).formatted(Formatting.GRAY)
        )
        // 领取店补一行周期；普通店补一行整店冷却（0 = 不开，也明确写出来，免得服主以为没这项）
        if (CustomShopMode.fromId(shop.mode) == CustomShopMode.CLAIM) {
            // 0 = 一次性店（新手礼包）：显示「仅可领取一次」，别写成「领取周期：0 小时」
            lines += Text.translatable(
                if (shop.claimHours <= 0) "cobblemarket.shop_admin.hover.period_once"
                else "cobblemarket.shop_admin.hover.period",
                shop.claimHours
            ).formatted(Formatting.GRAY)
        } else {
            // 抽奖店不是"购买"：整店冷却换抽奖措辞（档位冷却已移除，2026-11-29）
            val gachaShop = CustomShopMode.fromId(shop.mode) == CustomShopMode.GACHA
            lines += (
                when {
                    gachaShop && shop.cooldownHours > 0 ->
                        Text.translatable("cobblemarket.shop_admin.hover.draw_cooldown", shop.cooldownHours)
                    gachaShop -> Text.translatable("cobblemarket.shop_admin.hover.draw_cooldown_off")
                    shop.cooldownHours > 0 ->
                        Text.translatable("cobblemarket.shop_admin.hover.cooldown", shop.cooldownHours)
                    else -> Text.translatable("cobblemarket.shop_admin.hover.cooldown_off")
                }
                ).formatted(Formatting.GRAY)
            // 商品各自冷却只有普通购买店有
            if (!gachaShop) {
                lines += (
                    if (shop.itemCooldownHours > 0)
                        Text.translatable("cobblemarket.shop_admin.hover.item_cooldown", shop.itemCooldownHours)
                    else Text.translatable("cobblemarket.shop_admin.hover.item_cooldown_off")
                    ).formatted(Formatting.GRAY)
            }
        }
        if (shop.npcs.isEmpty()) {
            lines += Text.translatable("cobblemarket.shop_admin.row.unbound").formatted(Formatting.DARK_GRAY)
        } else {
            shop.npcs.take(6).forEach { npc ->
                val line = Text.literal("")
                if (npc.customName.isNotBlank()) {
                    line.append(Text.literal(npc.customName).formatted(Formatting.WHITE))
                    line.append(Text.literal(" (").formatted(Formatting.DARK_GRAY))
                    line.append(NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects).copy().formatted(Formatting.GRAY))
                    line.append(Text.literal(")").formatted(Formatting.DARK_GRAY))
                } else {
                    // 没有自定义名时类型名就是名字，别写成「类型 (类型)」（宝可梦的物种名自带属性色）
                    line.append(NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects))
                }
                lines += line
            }
            if (shop.npcCount > 6) {
                lines += Text.literal("+${shop.npcCount - 6}").formatted(Formatting.DARK_GRAY)
            }
        }
        return lines
    }

    private fun nearbyTooltip(npc: CustomShopNearbyInfo): List<Text> {
        val lines = mutableListOf<Text>()
        if (npc.customName.isNotBlank()) {
            lines += Text.literal(npc.customName).formatted(Formatting.WHITE)
            lines += Text.translatable(
                "cobblemarket.shop_admin.hover.npc_type",
                NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects)
            ).formatted(Formatting.GRAY)
        } else {
            // 没有自定义名时类型名就是名字，不再重复一行「类型」（宝可梦的物种名自带属性色）
            lines += NpcAvatarRenderer.typeName(npc.typeId, npc.species, npc.aspects)
        }
        lines += Text.translatable("cobblemarket.shop_admin.picker.distance", npc.distance)
            .formatted(Formatting.GRAY)
        if (npc.boundShopId.isNotEmpty()) {
            lines += Text.translatable("cobblemarket.shop_admin.picker.bound_other", npc.boundShopName)
                .formatted(Formatting.GOLD)
        }
        return lines
    }

    /** 悬停窗（位置走 TooltipPlacement；骨架照 LoanHistoryScreen） */
    private fun renderTooltip(
        context: DrawContext, lines: List<Text>, mouseX: Int, mouseY: Int,
        avoid: TooltipPlacement.Rect? = null
    ) {
        // 小分辨率下长店名 / 长 NPC 名不能把悬停窗撑出屏幕（撑出去 TooltipPlacement 会直接不画）
        val maxLineWidth = (width - 20).coerceAtLeast(60)
        var maxWidth = 0
        lines.forEach { maxWidth = maxOf(maxWidth, minOf(textRenderer.getWidth(it), maxLineWidth)) }
        val padding = 4
        val tooltipHeight = lines.size * 10 + padding
        val (tx, ty) = TooltipPlacement.place(
            mouseX = mouseX, mouseY = mouseY,
            textW = maxWidth, textH = tooltipHeight, pad = padding,
            screenW = width, screenH = height, avoid = avoid
        ) ?: return
        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(
            context, ROW_BACKGROUND_TEXTURE,
            tx - padding, ty - padding, maxWidth + 2 * padding, lines.size * 10 + 2 * padding,
            1, ROW_BACKGROUND_TEX_H
        )
        lines.forEachIndexed { i, line ->
            context.drawTextWithShadow(
                textRenderer, TextUtil.truncateStyled(line, maxLineWidth), tx, ty + i * 10, 0xFFFFFF
            )
        }
        context.matrices.pop()
    }

    // ── 弹窗渲染 ──

    private fun renderDialog(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        val rect = dialogRect(dialog)
        val dx = rect[0]
        val dy = rect[1]
        val dw = rect[2]
        val dh = rect[3]
        val centerX = dx + dw / 2

        when (dialog) {
            Dialog.CREATE -> {
                context.drawCenteredTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.create.title").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                context.drawTextWithShadow(textRenderer, Text.translatable("cobblemarket.shop_admin.create.id"), dx + 16, dy + 34, 0xFFFFFF)
                context.drawTextWithShadow(textRenderer, Text.translatable("cobblemarket.shop_admin.create.name"), dx + 16, dy + 70, 0xFFFFFF)
                context.drawTextWithShadow(textRenderer, Text.translatable("cobblemarket.shop_admin.create.mode"), dx + 16, dy + 106, 0xFFFFFF)
                // 第 3 行：普通店 = 出售类型、领取店 = 领取类型；
                // 抽奖店**没有商店级类型**（由各档位单独决定）⇒ 画一行灰字说明，按钮已隐藏
                if (createMode == CustomShopMode.GACHA) {
                    context.drawTextWithShadow(
                        textRenderer,
                        Text.translatable("cobblemarket.shop_admin.create.gacha_type_hint"),
                        dx + 16, dy + 142, 0xAAAAAA
                    )
                } else {
                    context.drawTextWithShadow(
                        textRenderer,
                        Text.translatable(
                            if (createMode == CustomShopMode.NORMAL) "cobblemarket.shop_admin.create.type"
                            else "cobblemarket.shop_admin.create.claim_type"
                        ),
                        dx + 16, dy + 142, 0xFFFFFF
                    )
                }
                // 第 4 行：普通店 = 货币类型；领取店 = 领取周期（小时）
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable(
                        if (createMode == CustomShopMode.CLAIM) "cobblemarket.shop_admin.create.claim_hours"
                        else "cobblemarket.shop_admin.create.currency"
                    ),
                    dx + 16, dy + 178, 0xFFFFFF
                )
                // 第 5 行：抽奖店的「每次抽奖价格」（普通店 / 领取店没有）
                if (createMode == CustomShopMode.GACHA) {
                    context.drawTextWithShadow(
                        textRenderer, Text.translatable("cobblemarket.shop_admin.create.gacha_price"),
                        dx + 16, dy + 214, 0xFFFFFF
                    )
                }
                // 第 6/7 行：整店冷却（普通店 / 抽奖店都有）+ 商品各自冷却（仅普通购买店；
                // 抽奖店的档位冷却已移除 —— 2026-11-29；领取店两项都没有）
                if (createMode != CustomShopMode.CLAIM) {
                    context.drawTextWithShadow(
                        textRenderer, Text.translatable("cobblemarket.shop_admin.create.cooldown"),
                        dx + 16, dy + 250, 0xFFFFFF
                    )
                    if (createMode != CustomShopMode.GACHA) {
                        context.drawTextWithShadow(
                            textRenderer,
                            Text.translatable("cobblemarket.shop_admin.create.item_cooldown"),
                            dx + 16, dy + 286, 0xFFFFFF
                        )
                    }
                }
                // 错误提示放在最后一行下面（底部按钮 dy + 360 - 26）
                drawDialogError(context, dx, dy + 318, dw)
            }
            Dialog.RENAME -> {
                context.drawCenteredTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.rename.title").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                context.drawTextWithShadow(textRenderer, Text.translatable("cobblemarket.shop_admin.create.name"), dx + 16, dy + 34, 0xFFFFFF)
                drawDialogError(context, dx, dy + 70, dw)
            }
            Dialog.SET_GACHA_PRICE -> {
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.create.gacha_price").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                // 提示行兼作字段说明（「留空 = 免费」）
                context.drawTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.create.gacha_price_hint"),
                    dx + 16, dy + 34, 0xFFFFFF
                )
                drawDialogError(context, dx, dy + 70, dw)
            }
            Dialog.SET_COOLDOWN -> {
                val gachaCooldown =
                    CustomShopMode.fromId(CustomShopAdminCache.shop(detailShopId)?.mode) == CustomShopMode.GACHA
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.cooldown.title").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                context.drawTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.cooldown.shop_label"),
                    dx + 16, dy + 30, 0xFFFFFF
                )
                // 商品各自冷却只有普通购买店有（抽奖店的档位冷却已移除，2026-11-29）
                if (!gachaCooldown) {
                    context.drawTextWithShadow(
                        textRenderer,
                        Text.translatable("cobblemarket.shop_admin.cooldown.item_label"),
                        dx + 16, dy + 66, 0xFFFFFF
                    )
                }
                drawDialogError(context, dx, dy + 102, dw)
            }
            Dialog.CONFIRM_RESET_COOLDOWN -> {
                val shop = CustomShopAdminCache.shop(detailShopId)
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.cooldown.reset_title").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    TextUtil.truncateStyled(
                        Text.translatable(
                            "cobblemarket.shop_admin.cooldown.reset_line", shop?.name ?: detailShopId
                        ).formatted(Formatting.WHITE),
                        dw - 24
                    ),
                    centerX, dy + 44, 0xFFFFFF
                )
                drawDialogError(context, dx, dy + 70, dw)
            }
            Dialog.CONFIRM_RESET_CLAIM -> {
                val shop = CustomShopAdminCache.shop(detailShopId)
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.claim.reset_title").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    TextUtil.truncateStyled(
                        Text.translatable(
                            "cobblemarket.shop_admin.claim.reset_line", shop?.name ?: detailShopId
                        ).formatted(Formatting.WHITE),
                        dw - 24
                    ),
                    centerX, dy + 44, 0xFFFFFF
                )
                drawDialogError(context, dx, dy + 70, dw)
            }
            Dialog.DELETE -> {
                val shop = CustomShopAdminCache.shop(detailShopId)
                context.drawCenteredTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.delete.title").formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                val name = shop?.name ?: detailShopId
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    TextUtil.truncateStyled(
                        Text.translatable("cobblemarket.shop_admin.delete.line1", name).formatted(Formatting.WHITE),
                        dw - 24
                    ),
                    centerX, dy + 36, 0xFFFFFF
                )
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    TextUtil.truncateStyled(
                        Text.translatable(
                            "cobblemarket.shop_admin.delete.line2",
                            (shop?.pokemonCount ?: 0) + (shop?.itemCount ?: 0),
                            shop?.npcCount ?: 0
                        ).formatted(Formatting.GRAY),
                        dw - 24
                    ),
                    centerX, dy + 50, 0xFFFFFF
                )
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.delete.warn").formatted(Formatting.RED),
                    centerX, dy + 66, 0xFFFFFF
                )
                drawDialogError(context, dx, dy + 82, dw)
            }
            Dialog.DETAIL -> {
                val shop = CustomShopAdminCache.shop(detailShopId) ?: return
                context.drawCenteredTextWithShadow(
                    textRenderer, Text.literal(shop.name).formatted(Formatting.GOLD),
                    centerX, dy + 12, 0xFFFFFF
                )
                // 抽奖店：类型行位置画说明（商店级类型没有意义 —— 内容类型由各档位决定）
                if (CustomShopMode.fromId(shop.mode) == CustomShopMode.GACHA) {
                    context.drawTextWithShadow(
                        textRenderer,
                        Text.translatable("cobblemarket.shop_admin.create.gacha_type_hint"),
                        dx + 16, dy + detailTypeLabelLocalY(), 0xAAAAAA
                    )
                }
                // 大号头像
                val npc = displayNpc(shop)
                NpcAvatarRenderer.draw(
                    context, dx + 16, dy + 28, 44,
                    npc?.typeId.orEmpty(), npc?.species.orEmpty(), npc?.aspects.orEmpty(), delta
                )
                val infoX = dx + 70
                var ty = dy + 30
                context.drawTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.hover.id", shop.id),
                    infoX, ty, 0xAAAAAA
                ); ty += 11
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable(
                        "cobblemarket.shop_admin.detail.status",
                        Text.translatable(
                            if (shop.enabled) "cobblemarket.shop.state.open" else "cobblemarket.shop.state.closed"
                        ).formatted(if (shop.enabled) Formatting.GREEN else Formatting.RED)
                    ),
                    infoX, ty, 0xFFFFFF
                ); ty += 11
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable(
                        "cobblemarket.shop_admin.hover.currency",
                        customShopCurrencyText(MarketCurrency.fromRequest(shop.currency) ?: MarketCurrency.PRIMARY)
                    ),
                    infoX, ty, 0xFFFFFF
                ); ty += 11
                val claimMode = CustomShopMode.fromId(shop.mode) == CustomShopMode.CLAIM
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable(
                        "cobblemarket.shop_admin.hover.mode",
                        Text.translatable(
                            when (CustomShopMode.fromId(shop.mode)) {
                                CustomShopMode.NORMAL -> "cobblemarket.shop_admin.mode.normal"
                                CustomShopMode.CLAIM -> "cobblemarket.shop_admin.mode.claim"
                                CustomShopMode.GACHA -> "cobblemarket.shop_admin.mode.gacha"
                            }
                        )
                    ),
                    infoX, ty, 0xFFFFFF
                ); ty += 11
                if (claimMode) {
                    context.drawTextWithShadow(
                        textRenderer,
                        Text.translatable("cobblemarket.shop_admin.hover.period", shop.claimHours),
                        infoX, ty, 0xFFFFFF
                    ); ty += 11
                } else {
                    val gachaShop = CustomShopMode.fromId(shop.mode) == CustomShopMode.GACHA
                    context.drawTextWithShadow(
                        textRenderer,
                        when {
                            gachaShop && shop.cooldownHours > 0 ->
                                Text.translatable("cobblemarket.shop_admin.hover.draw_cooldown", shop.cooldownHours)
                            gachaShop -> Text.translatable("cobblemarket.shop_admin.hover.draw_cooldown_off")
                            shop.cooldownHours > 0 ->
                                Text.translatable("cobblemarket.shop_admin.hover.cooldown", shop.cooldownHours)
                            else -> Text.translatable("cobblemarket.shop_admin.hover.cooldown_off")
                        },
                        infoX, ty, 0xFFFFFF
                    ); ty += 11
                    // 商品各自冷却只有普通购买店有（抽奖店的档位冷却已移除，2026-11-29）
                    if (!gachaShop) {
                        context.drawTextWithShadow(
                            textRenderer,
                            if (shop.itemCooldownHours > 0)
                                Text.translatable("cobblemarket.shop_admin.hover.item_cooldown", shop.itemCooldownHours)
                            else Text.translatable("cobblemarket.shop_admin.hover.item_cooldown_off"),
                            infoX, ty, 0xFFFFFF
                        ); ty += 11
                    }
                }
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.hover.offers", shop.pokemonCount, shop.itemCount),
                    infoX, ty, 0xFFFFFF
                ); ty += 11
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.shop_admin.hover.npcs", shop.npcCount),
                    infoX, ty, 0xFFFFFF
                ); ty += 11
                if (shop.npcs.isNotEmpty()) {
                    val names = Text.literal("")
                    shop.npcs.take(3).forEach { npc ->
                        if (names.string.isNotEmpty()) names.append(Text.literal(", ").formatted(Formatting.DARK_GRAY))
                        names.append(
                            NpcAvatarRenderer.displayName(npc.customName, npc.typeId, npc.species, npc.aspects)
                                .copy().formatted(Formatting.GRAY)
                        )
                    }
                    if (shop.npcCount > 3) names.append(Text.literal(" +${shop.npcCount - 3}").formatted(Formatting.DARK_GRAY))
                    context.drawTextWithShadow(
                        textRenderer,
                        TextUtil.truncateStyled(names, dw - 70 - 16),
                        infoX, ty, 0xFFFFFF
                    )
                } else {
                    context.drawTextWithShadow(
                        textRenderer, Text.translatable("cobblemarket.shop_admin.row.unbound").formatted(Formatting.GRAY),
                        infoX, ty, 0xFFFFFF
                    )
                }
                val typeRowY = detailTypeRowY(dy)
                context.drawTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.shop_admin.detail.type"),
                    dx + 16, typeRowY - 12, 0xFFFFFF
                )
                drawDialogError(context, dx, typeRowY + 22, dw)
                // 卡片购买折扣：返回按钮左右各一组（图标 +「优惠：」标签；输入框是控件）
                val discountRowY = dy + dh - 10 - 16
                drawDiscountGroupLabel(context, dx, dw, discountRowY, 0)
                drawDiscountGroupLabel(context, dx, dw, discountRowY, 1)
            }
            Dialog.NONE -> Unit
        }
    }

    /** 折扣组：卡图标（12×12）+「优惠：」标签；输入框由 [buildDiscountField] 摆放 */
    private fun drawDiscountGroupLabel(context: DrawContext, dx: Int, dw: Int, y: Int, index: Int) {
        val gx = discountGroupX(dx, dw, index)
        val cardId = if (index == 0) "meowth_purple_card" else "meowth_black_card"
        val item = Registries.ITEM.get(Identifier.of("cobblemarket", cardId))
        if (item != Items.AIR) {
            com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                itemStack = ItemStack(item),
                x = gx.toDouble(),
                y = (y + 2).toDouble(),
                scale = 12 / 16.0,
                matrixStack = context.matrices
            )
        }
        context.drawTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.shop_admin.detail.discount_label"),
            gx + 12 + 3, y + 4, 0xFFFFFF
        )
    }

    private fun drawDialogError(context: DrawContext, x: Int, y: Int, dw: Int) {
        dialogError?.let {
            context.drawTextWithShadow(
                textRenderer, TextUtil.truncateStyled(it, dw - 32), x + 16, y, 0xFF6666
            )
        }
    }

    // ── 输入 ──

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (dialog != Dialog.NONE) {
            val overField = dialogTextFields().any { it.isMouseOver(mouseX, mouseY) }
            super.mouseClicked(mouseX, mouseY, button)
            // 点输入框之外手动失焦（项目通用要求：否则 E 键被输入框吃掉、Esc 关不掉）
            if (focused != null && !overField) focused = null
            return true
        }

        val result = super.mouseClicked(mouseX, mouseY, button)
        if (!result && button == 0) {
            val row = rowAt(mouseX, mouseY)
            if (row >= 0) {
                if (mode == Mode.LIST) {
                    CustomShopAdminCache.shops.getOrNull(scrollOffset + row)?.let {
                        playButtonClickSound()
                        openDetail(it.id)
                    }
                } else {
                    CustomShopAdminCache.nearby.getOrNull(scrollOffset + row)?.let {
                        bindNpc(selectedShopId, it)
                    }
                }
                return true
            }
        }
        return result
    }

    private fun rowAt(mouseX: Double, mouseY: Double): Int {
        val left = leftX()
        if (mouseX < left || mouseX >= left + panelWidth) return -1
        if (mouseY < startY) return -1
        val row = ((mouseY - startY) / rowHeight).toInt()
        val shown = minOf(maxVisible(), maxOf(0, currentCount() - scrollOffset))
        return if (row in 0 until shown) row else -1
    }

    /**
     * 弹窗里**全部**输入框 —— 失焦判定（[mouseClicked]）唯一依据，别各列一份。
     *
     * ⚠ **新增弹窗输入框必须加进这里**：漏了的话，点它时 `super` 先把焦点给它、
     *   紧接着这段逻辑因为"点的不是输入框"又把焦点清掉 ⇒ **点了无法编辑**。
     *   2026-10-24 用户报的「创建商店的领取周期框点不了」就是漏了 [createHoursField]。
     */
    private fun dialogTextFields(): List<TextFieldWidget> =
        listOfNotNull(
            createIdField, createNameField, createHoursField, createCooldownField, createItemCooldownField,
            createGachaPriceField,
            renameField, cooldownField, itemCooldownField, gachaPriceField,
            discountPurpleField, discountBlackField
        )

    override fun mouseScrolled(
        mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double
    ): Boolean {
        if (dialog != Dialog.NONE) return true
        val max = maxOf(0, currentCount() - maxVisible())
        scrollOffset = (scrollOffset - verticalAmount.toInt()).coerceIn(0, max)
        rebuildRowButtons()
        return true
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        // 折扣输入框里回车 = 立即提交并失焦（失焦本身也会提交，这里只是快一步）
        if (dialog == Dialog.DETAIL &&
            (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER || keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER) &&
            (focused === discountPurpleField || focused === discountBlackField)
        ) {
            commitDiscountsNow()
            focused = null
            return true
        }
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            when {
                dialog != Dialog.NONE -> closeDialog()
                mode == Mode.PICK -> backToList()
                else -> return super.keyPressed(keyCode, scanCode, modifiers)
            }
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    /**
     * 界面被替换（点「打开」切商城 / 按 E 关界面 / Esc 回上级）时兜底提交折扣输入 ——
     * 这时 [tick] 可能还没跑到防抖的 300ms，不提交就丢了（2026-10-28 用户实测踩到）。
     */
    override fun removed() {
        commitDiscountsNow()
        super.removed()
    }

    override fun shouldPause(): Boolean = false
}
