package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.client.ItemSearchIndex
import com.shusheng.cobblemarket.client.LoadState
import com.shusheng.cobblemarket.client.amountUnitWidth
import com.shusheng.cobblemarket.client.drawAmountWithUnit
import com.shusheng.cobblemarket.client.drawCurrencyUnit
import com.shusheng.cobblemarket.client.currencyUnitWidth
import com.shusheng.cobblemarket.client.clampTooltipRows
import com.shusheng.cobblemarket.currency.CurrencyService
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.network.HistoryDataPayload
import com.shusheng.cobblemarket.network.HistoryEntry
import com.shusheng.cobblemarket.network.RequestHistoryPayload
import com.shusheng.cobblemarket.network.RequestShopHistoryPayload
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.platform.configDir
import com.shusheng.cobblemarket.util.ItemNameText
import com.shusheng.cobblemarket.util.TextUtil
import com.shusheng.cobblemarket.util.TypeTextColors
import net.minecraft.client.gui.DrawContext
import net.minecraft.util.Util
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.widget.ButtonWidget
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import java.text.SimpleDateFormat
import java.util.Date

class HistoryScreen(
    private val showAll: Boolean = false,
    /** 商店记录模式：只查这家店（[claimOnly] 决定查出售还是领取）；null = 普通 / 全服历史 */
    private val shopId: String? = null,
    private val claimOnly: Boolean = false,
    /** 抽奖店的记录（2026-11-28）：与 [claimOnly] 互斥，都 false = 出售记录 */
    private val gachaOnly: Boolean = false,
    /** 商店记录模式的标题（商店名 / 主商城标题）；普通模式不传 */
    private val shopTitle: Text? = null,
    /** 从商店界面进来的：返回按钮回到那个界面，而不是管理面板 / 市场入口 */
    private val returnScreen: Screen? = null
) : Screen(
    shopTitle?.let {
        Text.translatable(
            when {
                gachaOnly -> "cobblemarket.shop_history.gacha_title"
                claimOnly -> "cobblemarket.shop_history.claim_title"
                else -> "cobblemarket.shop_history.sale_title"
            },
            it
        )
    } ?: Text.translatable(if (showAll) "cobblemarket.history.all_title" else "cobblemarket.history.title")
) {

    /**
     * 是否画买家段：全服历史画「卖家 → 买家」；商店记录（[shopId] != null）行内只画「→ 买家名」
     * （店名已在标题里，不重复；悬停窗仍画完整的「店名 → 买家名」）
     */
    private val drawBuyer: Boolean get() = showAll || shopId != null

    private val panelWidth = 296
    private var entries = listOf<HistoryEntry>()
    /** 首包状态：回来前显示「加载中…」，回来后才允许显示「暂无交易历史」 */
    private val loadState = LoadState()
    /** 只发一次请求（init 会被 resize 反复调） */
    private var requested = false
    private var scrollOffset = 0
    /** 鼠标当前悬停的行（-1 = 无）：行悬停态与悬停窗共用，每帧在 render 里重算 */
    private var hoveredRow = -1
    /** 搜索框（2026-12-25，纯客户端本地过滤、不发网络请求）：玩家名 / 物品名 / 精灵名 */
    private var searchField: TextFieldWidget? = null
    /** 过滤后的列表（搜索词变化 / 数据到达时重建，render 每帧只读） */
    private var filtered = listOf<HistoryEntry>()

    override fun init() {
        super.init()
        val leftX = width / 2 - panelWidth / 2

        // info 图标（左上角，仅全部交易历史）：模组多跑在服务器上，「打开文件夹」只会打开
        // 自己客户端的目录、没有实际意义（2026-09-13 用户拍板）—— 改成纯信息展示，
        // 悬停显示 CSV 账本在本机的存放路径，不再做点击动作
        if (showAll && shopId == null) {
            val infoBtn = NineSliceButton(
                leftX, 18, 16, 16,
                Text.literal(""),
                { },
                iconLeft = Identifier.of("cobblemarket", "textures/gui/icon/info.png"),
                iconTexW = 48, iconTexH = 48, iconScale = 0.25f
            )
            infoBtn.setTooltip(
                net.minecraft.client.gui.tooltip.Tooltip.of(
                    Text.translatable("cobblemarket.history.folder_path", historyFolderPath())
                )
            )
            addDrawableChild(infoBtn)
        }

        // Back button (top-right)
        addDrawableChild(NineSliceButton(
            leftX + panelWidth - 50, 13, 50, 16,
            Text.literal(""),
            { client?.setScreen(
                // 商店记录：回到打开它的商店界面；「全部交易历史」从管理面板进来、回上一级；
                // 「交易历史」（showAll=false）从市场入口那排按钮进、回入口
                returnScreen ?: if (showAll) AdminScreen() else MarketEntryScreen(skipDropAnim = true)
            ) },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        ))

        // 搜索框（2026-12-25）：纯客户端本地过滤 —— 打开界面时服务端已把全部记录（≤500 条）发下来了，
        // 打字不发任何网络请求。匹配口径同拍卖行：本地化显示名 / 原始 id / 玩家名 / 店名，大小写不敏感包含
        val savedSearch = searchField?.text ?: ""
        val field = TextFieldWidget(textRenderer, leftX + 2, SEARCH_Y, panelWidth - 4, 16, Text.literal(""))
        field.setMaxLength(48)
        field.setPlaceholder(TextUtil.fieldHint(field, "cobblemarket.history.search_hint", "cobblemarket.history.search_hint_short"))
        field.setChangedListener {
            scrollOffset = 0
            rebuildFiltered()
        }
        searchField = field
        addSelectableChild(field)
        addDrawableChild(field)
        field.text = savedSearch
        rebuildFiltered()

        if (!requested) {
            if (shopId != null) sendToServer(RequestShopHistoryPayload(shopId, claimOnly, gachaOnly))
            else sendToServer(RequestHistoryPayload(showAll))
            requested = true
        }
    }

    /**
     * CSV 账本的存放路径（仅用于 info 悬停提示，不做打开动作）。
     * 只给「从 config 开始」的相对路径 —— 绝对路径又长又带着用户目录，服主照着 config 目录找就行。
     */
    private fun historyFolderPath(): String = "config/cobblemarket/history"

    fun onHistoryData(payload: HistoryDataPayload) {
        entries = payload.entries
        loadState.markLoaded()
        rebuildFiltered()
    }

    /** 搜索词变化 / 数据到达时重建过滤缓存（render 每帧只读） */
    private fun rebuildFiltered() {
        val q = searchField?.text?.trim().orEmpty()
        filtered = if (q.isEmpty()) entries else entries.filter { entryMatchesQuery(it, q) }
    }

    /**
     * 一行是否命中搜索词：与拍卖行本地过滤同一口径（本地化显示名 + 原始 id + 玩家名，大小写不敏感的包含匹配）。
     * 显示名直接复用行内渲染的 [speciesNameText] —— 行里看到的名字一定搜得到。
     */
    private fun entryMatchesQuery(e: HistoryEntry, q: String): Boolean {
        if (speciesNameText(e).string.contains(q, ignoreCase = true)) return true
        if (e.species.contains(q, ignoreCase = true)) return true
        if (e.sellerName.contains(q, ignoreCase = true)) return true
        if (e.buyerName.contains(q, ignoreCase = true)) return true
        if (e.shopName.contains(q, ignoreCase = true)) return true
        // 物品条目走搜索索引（默认名 / id / tooltip 关键词 / custom_name，与拍卖行 / 物品市场同一入口）
        if (e.category == "ITEM" && ItemSearchIndex.entryMatches(e.species, e.displayNbt, q)) return true
        return false
    }

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        MarketPanelBackground.draw(context, width, height)
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        super.render(context, mouseX, mouseY, delta)
        context.drawCenteredTextWithShadow(textRenderer,
            title.copy().formatted(Formatting.GOLD),
            width / 2, 14, 0xFFFFFF)

        // 列表起始 y 走 LIST_START_Y（搜索框占了一行，比原 48 下移）：渲染与滚轮两处同源
        val startY = LIST_START_Y
        val rowHeight = 18
        val dateFormat = SimpleDateFormat("MM-dd HH:mm")
        val panelHalf = panelWidth / 2
        // 分割线在搜索框与列表之间（照精灵市场 / 物品市场：搜索框 y=44、分割线 64、列表 68）
        drawPanelDivider(context, width / 2, DIVIDER_Y)
        // Bottom border is 16px tall; content should end before height-48
        val maxVisible = maxOf(3, (height - 48 - startY) / rowHeight)

        val shown = filtered
        scrollOffset = scrollOffset.coerceIn(0, maxOf(0, shown.size - maxVisible))

        if (shown.isEmpty()) {
            // 本来有记录但搜不到 → 专门的「没有匹配的记录」；本来没记录才走各模式自己的空态
            // （商店记录模式用自己的空状态（2026-10-27）：出售记录不该说「暂无交易历史」）
            val emptyKey = if (entries.isNotEmpty()) "cobblemarket.history.search_empty" else when {
                shopId == null -> "cobblemarket.history.empty"
                claimOnly -> "cobblemarket.shop_history.claim_empty"
                gachaOnly -> "cobblemarket.shop_history.gacha_empty"
                else -> "cobblemarket.shop_history.sale_empty"
            }
            val textKey = if (entries.isNotEmpty()) emptyKey else loadState.emptyKey(emptyKey)
            context.drawCenteredTextWithShadow(textRenderer,
                Text.translatable(textKey).formatted(Formatting.GRAY),
                width / 2, startY + 20, 0xFFFFFF)
        }

        val visibleEntries = shown.drop(scrollOffset).take(maxVisible)

        // 悬停行：鼠标落在列表区域内才算（判据同权限管理界面：先框内、再除以行高）
        val listLeft = width / 2 - panelHalf
        hoveredRow = -1
        if (mouseX in listLeft..(listLeft + panelWidth) &&
            mouseY in startY until (startY + visibleEntries.size * rowHeight)) {
            val row = (mouseY - startY) / rowHeight
            if (row in visibleEntries.indices) hoveredRow = row
        }

        visibleEntries.forEachIndexed { i, e ->
            val y = startY + i * rowHeight
            drawNineSlice(context, ROW_BACKGROUND_TEXTURE, listLeft, y, panelWidth, rowHeight, if (i == hoveredRow) 1 else 0, ROW_BACKGROUND_TEX_H)
            val time = dateFormat.format(Date(e.timestamp))
            val typeLabel = "[${typeTextOf(e)}]"

            val x = listLeft + 5
            context.drawTextWithShadow(textRenderer, time, x, y + 4, 0x888888)
            var cx = x + textRenderer.getWidth(time) + 6
            context.drawTextWithShadow(textRenderer, typeLabel, cx, y + 4, typeColor(e.type))
            cx += textRenderer.getWidth(typeLabel) + 6

            // 行尾（价格 / 买家名）**从右缘反推定位**（照贷款历史界面的惯例）。
            // ⚠ 别写成「中间段之后再累加」—— 那样「价格 + 买家名」合计超宽时（长名字 + 大额），
            //   尾段会被一路推出面板右缘、中间段被挤成只剩一个「…」（2026-09-21 修）
            // ⚠ 金额与单位**拆开画**：物品本位货币时单位是物品图标、RP 时是字形图标，都拼不进字符串。
            //   「| 」前缀与金额各自定位，总宽走 amountUnitWidth —— 与下面的绘制同源，别自己写算式
            // ⚠ 币种按**这一笔自己的**（`e.currency`）来，不是全局主货币
            val priceIsPoints = MarketCurrency.fromStored(e.currency) == MarketCurrency.POINTS
            // 领取记录没有金额（免费）：不画「0」和货币单位，改画「免费/Free」。
            val isClaim = e.type == "CLAIM"
            val pricePrefix = if (isClaim) "" else "| "
            val priceAmount = if (isClaim) {
                Text.translatable("cobblemarket.history.claim_free").string
            } else {
                com.shusheng.cobblemarket.client.formatPrice(e.price)
            }
            val priceW = if (isClaim) textRenderer.getWidth(priceAmount)
            else textRenderer.getWidth(pricePrefix) + amountUnitWidth(textRenderer, priceAmount, priceIsPoints)
            // 个人界面右侧那一段（管理端不用它 —— 那里两个名字都写在中间段里）。
            // **箭头表示物品的去向、自己省略不写**（这页本来就是看自己的）：
            //   卖出 →「→ 买家名」（东西给了他）；买入 →「卖家名 →」（东西是他给我的）。
            // 原先买入也走「→ 自己」—— 在一页全是自己的记录里，这等于没信息（用户 2026-09-26 报）。
            // ⚠ 判据用 type == "BUY"：服务端只对**买家本人**发这个值，卖出发的是 PURCHASE（见 RequestHistoryPayload 处理）
            val tailPart: Text? = when {
                drawBuyer -> null
                // 买入 / 领取都是「东西从哪来」→ 画来源 + 箭头；领取者是玩家自己，不画「→ 自己」
                e.type == "BUY" || e.type == "CLAIM" ->
                    Text.literal("").append(sellerTextOf(e)).append(" →")
                // 打赏：被打赏者视角「打赏者 →」；打赏者视角「→ 被打赏者」（钱给了谁）
                e.type == "TIP" ->
                    if (e.buyerName.isNotEmpty()) Text.literal("").append(Text.literal(e.buyerName)).append(" →")
                    else null
                e.type == "TIP_SENT" -> Text.literal("").append("→ ").append(sellerTextOf(e))
                e.buyerName.isNotEmpty() -> Text.literal("→ ${e.buyerName}")
                else -> null
            }
            val right = width / 2 + panelHalf - 5
            val priceX = right - priceW
            // 这段夹在「中间段最小宽度」与价格之间，放不下就截断（完整内容见悬停窗）——
            // 不截的话，长名字 + 大额价格会把中间段挤成空、两段文字叠在一起。
            // ⚠ 必须用 truncateStyled：truncateText 会把 Text 压成一段、丢掉 RP 图标的字体样式（图标变方块）
            val tailShown = tailPart?.let {
                TextUtil.truncateStyled(it, (priceX - 6 - cx - MIDDLE_MIN_W - 6).coerceAtLeast(0))
            }
            val tailWidth = if (tailShown != null) textRenderer.getWidth(tailShown) else 0
            val tailX = priceX - (if (tailShown != null) tailWidth + 6 else 0)
            // 中间段：内容色（精灵名=属性色 / 物品名=稀有度色）**显式写在段自己身上**，陪衬的
            // 卖家→买家不设色、吃行色白 —— 各段平级 append，别让带色的段污染整行（颜色铁律）
            // 截断走 truncateStyled（保留分段样式），预算按像素算
            val middle = TextUtil.truncateStyled(
                Text.literal("").apply {
                    if (drawBuyer) {
                        if (e.type == "TIP" || e.type == "TIP_SENT") {
                            // 打赏流向与买卖相反：钱从打赏者（buyer）到被打赏者（seller）
                            append(Text.literal(e.buyerName))
                            append(" → ")
                            append(sellerTextOf(e))
                            append(" ")
                        } else if (shopId != null) {
                            // 商店记录界面（2026-12-25 用户拍板）：整页都是这一家店的记录（标题已带店名）
                            // ⇒ 行内不再重复店名，只画「→ 买家名」；悬停窗仍画完整「店名 → 买家名」
                            if (e.buyerName.isNotEmpty()) append(Text.literal("→ ${e.buyerName}"))
                            append(" ")
                        } else {
                            append(sellerTextOf(e))
                            append(buyerTextOf(e))
                            append(" ")
                        }
                    }
                    append(speciesNameText(e))
                },
                (if (tailShown != null) tailX else priceX) - 6 - cx
            )
            context.drawTextWithShadow(textRenderer, middle, cx, y + 4, 0xFFFFFF)
            if (isClaim) {
                context.drawTextWithShadow(textRenderer, priceAmount, priceX, y + 4, 0x55FF55)
            } else {
                context.drawTextWithShadow(textRenderer, pricePrefix, priceX, y + 4, 0xFFAA00)
                drawAmountWithUnit(
                    context, textRenderer, priceAmount, priceIsPoints,
                    priceX + textRenderer.getWidth(pricePrefix), y + 4, 0xFFAA00
                )
            }
            tailShown?.let { context.drawTextWithShadow(textRenderer, it, tailX, y + 4, 0xFFFFFF) }
        }

        // 悬停行完整信息：行内的时间/类型/名字/价格都可能被截断或压缩，这里给全的
        if (hoveredRow >= 0) {
            val e = visibleEntries[hoveredRow]
            val fullTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date(e.timestamp))
            renderTooltip(context, listOf(
                speciesNameText(e),                                                          // 属性色 / 稀有度色
                // ⚠ 类型**带颜色**、时间灰 —— 与行内是同一套配色（`LoanHistoryScreen` 也是这么写的）。
                //   原先是一句 `"[类型] 时间"`，两段都没设色 ⇒ 悬停窗整行白、跟行里对不上
                //（用户 2026-09-26 报：行里是彩色、悬浮窗是白色）。⚠ 两段平级 append，别让带色的当父节点
                Text.literal("")
                    .append(Text.literal("[${typeTextOf(e)}]").styled { it.withColor(typeColor(e.type)) })
                    .append(Text.literal(" $fullTime").styled { it.withColor(0x888888) }),
                if (e.type == "TIP" || e.type == "TIP_SENT") {
                    // 打赏的流向与买卖相反：打赏者 → 被打赏者（与行内同一方向）
                    Text.literal("").append(Text.literal(e.buyerName.ifEmpty { "?" }))
                        .append(" → ").append(sellerTextOf(e))
                } else {
                    Text.literal("").append(sellerTextOf(e)).append(buyerTextOf(e))
                },
                // ⚠ 价格行的货币单位**不拼进文本** —— 由 renderTooltip 补画在行尾
                //   （物品货币时是物品图标、RP 时是字形图标）；
                //   末尾那个空格留着，renderTooltip 按 `getWidth(本行)` 定位单位。
                //   领取记录免费 ⇒ 不画价格、也不画单位（unitLine = -1）
                if (e.type == "CLAIM") Text.translatable("cobblemarket.history.claim_free").formatted(Formatting.GREEN)
                else Text.literal("${com.shusheng.cobblemarket.client.formatPrice(e.price)} ")
                    .formatted(Formatting.GOLD)                                              // 金额金
            ), mouseX, mouseY, unitLine = if (e.type == "CLAIM") -1 else 3,
                // ⚠ 币种取**这一笔自己的**（`e.currency`），不是全局主货币
                isPoints = MarketCurrency.fromStored(e.currency) == MarketCurrency.POINTS)
        }

        // Scroll indicator
        if (shown.size > maxVisible) {
            context.drawCenteredTextWithShadow(textRenderer,
                "${scrollOffset + 1}-${minOf(scrollOffset + maxVisible, shown.size)} / ${shown.size}",
                width / 2, height - 49, 0x888888)
        }
    }

    /**
     * 卖家段：商店成交画**店名**（自定义 NPC 商店）或「▣ 商城」（主 RP 商城），其余画上架者名
     * （空名回落 `?`）。
     *
     * 商城购买与玩家间市场直购是同一个 `PURCHASE` 类型 ⇒ 只能靠记录里的 `fromShop` 区分；
     * `shopName` 非空 = 自定义商店（成交时快照的店名），空 = 主商城。
     * ⚠ 店名 /「商城」金色；前面的图标**不受影响** —— `pointsIcon()` 自带白色子样式，
     *   父级金色染不到它（颜色铁律：带色的别当父节点，这里靠子样式优先兜住）
     */
    private fun sellerTextOf(e: HistoryEntry): Text =
        if (e.fromShop) {
            if (e.shopName.isNotEmpty()) {
                Text.literal(e.shopName).formatted(Formatting.GOLD)
            } else {
                Text.translatable("cobblemarket.history.from_shop", CurrencyService.pointsIcon())
                    .formatted(Formatting.GOLD)
            }
        } else {
            Text.literal(if (e.sellerName.isNotEmpty()) e.sellerName else "?")
        }

    /** 买家段（只有「全部交易历史」画）：没有买家名就不画 */
    private fun buyerTextOf(e: HistoryEntry): Text =
        if (e.buyerName.isNotEmpty()) Text.literal(" → ${e.buyerName}") else Text.literal("")

    private fun typeColor(type: String): Int = when (type) {
        "ADD" -> 0x55FF55
        "PURCHASE" -> 0xFFAA00
        "BUY" -> 0xFFAA00
        "CANCEL" -> 0xAAAAAA
        "RETURN" -> 0x55AAFF
        // 领取是免费发放，走绿色（与「可领 N」同色系）
        "CLAIM" -> 0x55FF55
        // 打赏是钱款往来：与买卖同一档金色
        "TIP", "TIP_SENT" -> 0xFFAA00
        // 抽奖也是钱款往来：同金色
        "GACHA" -> 0xFFAA00
        else -> 0xFFFFFF
    }

    /** 类型标签文案（行内与悬停窗共用） */
    private fun typeTextOf(e: HistoryEntry): String =
        Text.translatable("cobblemarket.history.type.${e.type}").string

    /**
     * 精灵名带**主属性色** / 物品名带**稀有度色**（颜色铁律；行内与悬停窗共用同一个入口）。
     *
     * 精灵走 [TypeTextColors.speciesName]（与聊天播报同一个函数），物品走
     * [ItemNameText.rarityColoredNameById] —— 历史数据里只有物种/物品 id，正好是这两个入口要的。
     * 拿不到颜色时（老记录没有主属性列、物品 id 解析不出）退回无色，由调用方的行色兜底。
     */
    private fun speciesNameText(e: HistoryEntry): Text = when (e.category) {
        // 照片打赏：中间段就是照片名（没有属性 / 稀有度色可上，白色，吃行色）
        "PHOTO" -> if (e.species.isNotEmpty()) {
            Text.literal(e.species)
        } else {
            Text.translatable("cobblemarket.chat.photo_link")
        }
        "ITEM" -> {
            // ① 客户端视角物品优先（Polymer 伪装物品的真实 id 客户端不认识，按 id 查名字会显示成一串 id）
            // ② 稀有度用记录里存的那个（服务端产生记录时算好的，**含附魔提升那一档**）
            // ③ 旧记录两者都没有 ⇒ 退回按 itemId 取默认栈的稀有度（改动前的老行为）
            val rm = net.minecraft.client.MinecraftClient.getInstance().world?.registryManager
            val name = e.displayNbt?.let { nbt -> rm?.let { ItemNameText.rarityColoredNameOfNbt(it, nbt) } }
                ?: ItemNameText.rarityColoredNameById(e.species, e.itemRarity)
                ?: Text.literal(e.species)
            // **数量**：以前物品行只显示物品名，卖出去几个看不出来（2026-10-12 用户报）。
            // ⚠ 加在本入口上 ⇒ **行内与悬停窗一处改、两处都有**（悬停窗 = 行的完整版）。
            // ⚠ **必须平级 append** —— 直接 `name.append(" ×N")` 会让 ×N 继承物品的稀有度色（颜色铁律：
            //   带色的文字绝不能当父节点）；这里 ×N 不设色，吃行色。
            // ⚠ `itemCount <= 0` 一律不显示：旧记录没记这个字段是 -1，**显示 `×0` 会变成"卖了 0 个"**。
            // ⚠ **不可堆叠的不显示**（2026-10-12 用户指出「钻石镐属于不可堆叠，肯定没有 ×N」）：
            //   挂单数量不可能超过 `maxCount`，而不可堆叠物品的输入栈恒为 1 ⇒ 它的 `count` 恒为 1，
            //   显示 `×1` 是纯噪音。⚠ **可堆叠物品的 `×1` 是真信息**（"只挂了 1 个" vs "挂了 64 个"），照显。
            val stackable = net.minecraft.util.Identifier.tryParse(e.species)
                ?.let { net.minecraft.registry.Registries.ITEM.get(it).maxCount > 1 } ?: false
            if (e.itemCount > 0 && stackable) Text.literal("").append(name).append(" ×${e.itemCount}") else name
        }
        else -> {
            val name = TypeTextColors.speciesName(Text.translatable(e.species), e.primaryType.ifEmpty { null }, false)
            // 领取的精灵可能一次领到多只：与物品的 ×N 同一写法（平级 append，别让 ×N 继承属性色）
            if (e.type == "CLAIM" && e.itemCount > 1) Text.literal("").append(name).append(" ×${e.itemCount}")
            else name
        }
    }

    /**
     * 悬停窗（照权限管理界面那套）：位置自动躲开屏幕边缘。
     *
     * ⚠ 行色固定白 —— 具体颜色一律由各行的 [Text] 自带（金额金、精灵名属性色…），
     * 别在这里按行号上色（那会把自带颜色的段也染掉）。
     */
    private fun renderTooltip(
        context: DrawContext,
        lines0: List<Text>,
        mouseX: Int,
        mouseY: Int,
        /** 哪一行的末尾要补货币单位（物品货币时画那件物品的图标）；-1 = 没有 */
        unitLine: Int = -1,
        /** 这一笔的币种（RP 的单位是字形图标）—— ⚠ **必传**，不给默认值：漏传会把 RP 的钱标成主货币 */
        isPoints: Boolean,
    ) {
        // 行数按屏幕高钳制（内容比屏幕高时末行换成「…（还有 N 行）」）—— 见 [clampTooltipRows]
        val lines = clampTooltipRows(lines0, height) { n -> Text.translatable("cobblemarket.gui.tooltip_more", n) }
        // ⚠ unitLine 那行的货币单位**画在行尾、不在文本里** ⇒ 测量要把它补上，否则提示框算窄
        val unitW = if (unitLine >= 0) currencyUnitWidth(textRenderer, isPoints) else 0
        var maxWidth = 0
        lines.forEachIndexed { i, line ->
            maxWidth = maxOf(maxWidth, textRenderer.getWidth(line) + if (i == unitLine) unitW else 0)
        }

        val padding = 4
        val tx = minOf(mouseX + 12, width - maxWidth - 12).coerceAtLeast(4)
        val tooltipHeight = lines.size * 10 + padding
        val tyAbove = mouseY - tooltipHeight - 4
        val ty = if (tyAbove <= 0) minOf(mouseY + 12, height - tooltipHeight) else tyAbove

        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, tx - padding, ty - padding, maxWidth + 2 * padding, lines.size * 10 + 2 * padding, 1, ROW_BACKGROUND_TEX_H)
        lines.forEachIndexed { i, line ->
            val w = context.drawTextWithShadow(textRenderer, line, tx, ty + i * 10, 0xFFFFFF)
            // 金额行：货币单位补在行尾（物品货币时是那件物品的图标）。
            // ⚠ 行数被 clampTooltipRows 截过时**不要把单位挪到最后一行**补 —— 金额行被截掉了就不补
            if (i == unitLine) {
                // ⚠ 币种取**这一笔自己的**（由调用点按 `e.currency` 传进来）—— 标错单位就是误导
                drawCurrencyUnit(context, textRenderer, isPoints, w, ty + i * 10, 0xFFAA00)
            }
        }
        context.matrices.pop()
    }

    private companion object {
        /** 中间段至少保留的像素宽（约 4 个汉字）：不够时优先截行尾的买家名，保精灵名 */
        const val MIDDLE_MIN_W = 40
        /** 搜索框 y（照精灵市场 / 物品市场：表头行下方 44、高 16） */
        const val SEARCH_Y = 44
        /** 分割线 y：在搜索框（底 60）与列表（68）之间，照精灵市场 */
        const val DIVIDER_Y = 64
        /** 列表起始 y（原 48，搜索框占一行后 68）：渲染与滚轮两处同源，改它要一起看 */
        const val LIST_START_Y = 68
    }

    /**
     * 点击空白失焦（含 TextFieldWidget 的新界面必做）：不做的话点空白退不出输入状态，E 键会被输入框吃掉。
     * 先记「点之前焦点在不在输入框」再交给 super —— 让点击先落到控件上（点输入框内部不能误清）。
     */
    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        val wasInInput = focused != null && focused === searchField
        val result = super.mouseClicked(mouseX, mouseY, button)
        if (wasInInput && searchField?.isMouseOver(mouseX, mouseY) != true) {
            focused = null
        }
        return result
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        val rowHeight = 18
        // ⚠ 第一个参数 = **列表起始 y**（与渲染处 `val startY = LIST_START_Y` 同源），第二个 48 = 底部预留。
        //    2026-09-22 排查"滚动后最后一行看不见"时确认：这里与渲染处算式必须是同一个 startY。
        //    （SellSelectScreen 就是在同款坑上栽的：滚轮写死 96、渲染用 startY=100，差 4px 就少一行）
        val maxVisible = maxOf(3, (height - 48 - LIST_START_Y) / rowHeight)
        scrollOffset = (scrollOffset - verticalAmount.toInt()).coerceIn(0, maxOf(0, filtered.size - maxVisible))
        return true
    }

    override fun shouldPause() = false
}
