package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.client.ClientPermissionCache
import com.shusheng.cobblemarket.client.OVERVIEW_ICON_W
import com.shusheng.cobblemarket.client.PlayTimeText
import com.shusheng.cobblemarket.client.PlayerOverviewCache
import com.shusheng.cobblemarket.client.PointsStateCache
import com.shusheng.cobblemarket.client.TooltipPlacement
import com.shusheng.cobblemarket.client.currencyUnitWidth
import com.shusheng.cobblemarket.client.drawCurrencyUnit
import com.shusheng.cobblemarket.client.drawLineIcon
import com.shusheng.cobblemarket.client.drawMarkCountBadge
import com.shusheng.cobblemarket.client.formatPriceLong
import com.shusheng.cobblemarket.client.lineIconY
import com.shusheng.cobblemarket.client.lineTextY
import com.shusheng.cobblemarket.client.noneValue
import com.shusheng.cobblemarket.client.overviewLines
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.currency.CurrencyService
import com.shusheng.cobblemarket.network.StartPeekPayload
import com.shusheng.cobblemarket.overview.PlayerOverviewRow
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.util.TextUtil
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import net.minecraft.world.GameMode

/**
 * **全服玩家总览**（服主 / `overview` 节点持有者）。
 *
 * 版式照 `LoanHistoryScreen` 逐项抄：面板背景三张拼接、行高 24、底部预留 48、滚动指示器在
 * `height - 49`、悬停窗走 `TooltipPlacement`。
 *
 * 与参考屏的差别：
 * - 顶栏多了**搜索框 + 两个排序按钮**（一个选字段、一个切方向）——
 *   本界面没有别的可筛项，**有意不开筛选面板**（方案第三节）
 * - **搜索与排序全在本地做**（服务端一次全量下发，见方案第六节）⇒ 切排序 / 打字零延迟、不发请求
 * - 行 = 玩家名 + **当前排序字段的值**（能按利息排却不显示利息的话，排完还得挨个悬停才看得出谁高）
 *
 * ⚠ 界面不画精灵图标 ⇒ 按项目约定**不需要** `IconRegistry.beginFrame`。
 */
class PlayerOverviewScreen : Screen(Text.translatable("cobblemarket.overview.title")) {

    /**
     * **内容宽度 296** —— 照同类界面（黑名单 / 交易历史）的惯例。
     * ⚠ 面板**背景**仍是 `MarketPanelBackground.WIDTH`（320），比内容宽、居中留边，
     *   两者不是一回事（见 docs/gui_pitfalls.md 的「320 vs 300」那条）。
     */
    private val panelWidth = 296

    /** 排序字段（列表顺序 = 字段按钮的循环顺序） */
    private enum class SortField(val key: String) {
        NAME("name"),
        /** 筛选：只显示被打了「可疑标记」的玩家（2026-11-14） */
        MARKED("marked"),
        BALANCE("balance"),
        /** ⚠ RP 余额 —— 与主货币是**两套账本**；按钮文字用货币图标开头（界面里不出现「RP」字样） */
        POINTS("points"),
        CREDIT("credit"),
        DEBT("debt"),
        DEPOSIT("deposit"),
        INTEREST("interest"),
        LISTINGS("listings"),
        VOLUME("volume"),
        /** 本服累计在线时长（2026-11-26）—— 数值字段，默认降序 */
        PLAY_TIME("play_time"),
        /** ⚠ PCO 余额 —— **只有装了 Cobblemon Economy 才有这个概念**，没装的服不列这个选项 */
        PCO("pco"),
        DEX_SEEN("dex_seen"),
        DEX_CAUGHT("dex_caught"),
    }

    private var sortField = SortField.NAME

    /** 方向：默认按**名字升序**（方案第三节）；切到数值字段时自动改降序（谁多谁在前更实用） */
    private var descending = false

    /** 搜索框内容。⚠ 切排序会 `clearAndInit()` 重建控件，靠它把已敲的字恢复回去 */
    private var searchText = ""
    private var searchField: TextFieldWidget? = null
    private var hoveredRow = -1
    private var scrollOffset = 0

    /** 只向服务端要一次数据 —— `init()` 会被 resize / 切排序重建控件时反复调，别每次都发请求 */
    private var requested = false

    /**
     * 排序字段的**展开列表**是否打开。
     * ⚠ 2026-10-16 用户实测指出：别用最早那种「点一下循环切一个」—— 项目里其他界面
     *   （形态 / 属性 / 特性 / 性格的选项）都是**展开选中**、选中项靠 `selectedVisual` 高亮。
     */
    private var sortListOpen = false
    private val sortOptionButtons = mutableListOf<NineSliceButton>()
    private var sortFieldButton: NineSliceButton? = null
    /** 方向按钮：点击后要把 ↑/↓ 同步刷掉（文字不是每帧重画的） */
    private var sortDirButton: NineSliceButton? = null

    // ── 顶栏几何（搜索框与按钮**同一行**、y = 58、左右各留 2px）──
    // 字段按钮只显示字段名本身（英文最长 "Remaining credit" ≈ 96px），不带宽的「排序：」前缀
    private val searchW = 114
    private val fieldBtnW = 100
    private val dirBtnW = 72

    /** 顶栏 y；顶栏底 74 → 分割线 80 → 列表首行 86（上下各 6px） */
    private val topRowY = 58

    // ── 行尾「监视 / Spectate」按钮（2026-11-09；2026-11-10 文字改图标）──
    // 图标按钮：24×16（九宫格按钮 6px 边框 + 中间 12px 图标）。
    // ⚠ 源图 48×48 ⇒ 12px 是**整数 4:1 缩放**，像素图不会糊；换图时按这个比例挑成品尺寸。
    private val peekButtonW = 24
    private val peekButtonH = 16
    private val peekIcon = Identifier.of("cobblemarket", "textures/gui/icon/spectate_icon.png")
    private val peekMarkIcon = Identifier.of("cobblemarket", "textures/gui/icon/peek_mark.png")
    private val peekIconTexSize = 48
    private val peekIconDrawSize = 12

    /** 名字缓存缺失时服务端回退的是 uuid.toString() —— 列表里别把整串 UUID 直接铺出来 */
    private val uuidName = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    override fun init() {
        super.init()
        val leftX = width / 2 - panelWidth / 2
        val topY = topRowY

        // 返回按钮（右上，照参考屏：y = 13）
        addDrawableChild(NineSliceButton(
            leftX + panelWidth - 50, 13, 50, 16,
            Text.literal(""),
            { client?.setScreen(AdminScreen()) },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        ))

        // 搜索框（靠左，左右各留 2px —— 照 BlacklistScreen）
        val field = TextFieldWidget(textRenderer, leftX + 2, topY, searchW, 16, Text.literal(""))
        field.setPlaceholder(Text.translatable("cobblemarket.overview.search"))
        field.text = searchText
        field.setChangedListener { searchText = it; scrollOffset = 0 }
        searchField = addDrawableChild(field)

        // 排序：字段按钮 + 方向按钮（与搜索框**同一行**，靠右并排、间距 4、右缘留 2px）
        val dirX = leftX + panelWidth - 2 - dirBtnW
        val fieldX = dirX - 4 - fieldBtnW
        sortFieldButton = addDrawableChild(NineSliceButton(
            fieldX, topY, fieldBtnW, 16,
            sortFieldText(sortField),
            { toggleSortList() },
            tooltip = Text.translatable("cobblemarket.overview.sort_by_hint")
        ))
        // 方向按钮：**只显示上下箭头**（状态由符号本身表达，符合「切换类按钮」的口径）
        // ⚠ 点击必须 setMessage 刷新箭头：按钮文字只在 init 时生成一次，原回调只翻 `descending`
        //   不更新文字 ⇒ 永远停在 ↑（2026-11-02 用户报「一直显示上箭头」，功能本身是好的）
        sortDirButton = addDrawableChild(NineSliceButton(
            dirX, topY, dirBtnW, 16,
            sortDirText(),
            {
                descending = !descending
                sortDirButton?.setMessage(sortDirText())
            },
            tooltip = Text.translatable("cobblemarket.overview.sort_dir_hint")
        ))

        // 展开列表的底板（先 add ⇒ 画在选项按钮**下面**；不铺底板的话会压着列表行看不清）
        addDrawable(object : net.minecraft.client.gui.Drawable {
            override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
                if (!sortListOpen) return
                val lx = width / 2 - panelWidth / 2
                // ⚠ 用**纯色不透明底**，别套九宫格：九宫格自带边框，会和选项按钮自己的边框
                //   叠成"多了一圈"的双层边（2026-10-16 用户实测报）
                // ⚠ 底板要**与选项按钮完全重合**：之前四周各多留 2~4px，露出来的就是一圈明显的
                //   黑框（2026-10-16 用户实测报「底部有这么明显的黑色框」）。
                //   按钮之间没有间隙，铺满就被盖住、只剩边角不露白
                context.fill(
                    lx + 120, topY + 18,
                    lx + 240, topY + 18 + availableFields().size * 14,
                    0xF0101010.toInt()
                )
            }
        })
        // resize / rebuild 后把展开的选项按钮补回来（状态保留在 sortListOpen）
        rebuildSortList()

        if (!requested) {
            PlayerOverviewCache.request()
            requested = true
        }
    }

    /** 排序方向按钮的文字：只用 ↑ / ↓ 表达状态 */
    private fun sortDirText(): Text =
        Text.translatable(
            if (descending) "cobblemarket.overview.sort_desc" else "cobblemarket.overview.sort_asc"
        )

    /**
     * 当前**可用**的排序字段。
     * ⚠ PCO 只在装了 Cobblemon Economy 时才有 —— 判据走**数据**（有没有谁的 PCO 余额读得到），
     *   不去查模组：专用服务器上客户端不一定装了 CE，查了也不准。
     */
    private fun availableFields(): List<SortField> =
        SortField.entries.filter {
            when (it) {
                SortField.PCO -> PlayerOverviewCache.rows.any { r -> r.pcoBalance != null }
                // RP 总开关关着时不列（全员都是 0，排了也没意义）—— 与入口界面那行 RP 的显隐同源
                SortField.POINTS -> PointsStateCache.enabled
                else -> true
            }
        }

    /**
     * 排序字段的显示文字。
     * ⚠ RP 那一档**用货币图标开头**（项目规矩：界面里不出现「RP」文字）——
     *   与主货币的「余额」同字，靠图标区分是两套账本。
     */
    private fun sortFieldText(f: SortField): Text =
        if (f == SortField.POINTS)
            Text.empty()
                .append(CurrencyService.pointsIcon())
                .append(" ")
                .append(Text.translatable("cobblemarket.overview.sort.points"))
        else Text.translatable("cobblemarket.overview.sort.${f.key}")

    private fun toggleSortList() {
        sortListOpen = !sortListOpen
        rebuildSortList()
    }

    /** 选中一个排序字段：收起列表、按钮文字跟着换；从名字切到数值字段时自动改降序（反之回升序） */
    private fun selectSortField(f: SortField) {
        sortField = f
        // 名字和「标记」筛选按名字升序更自然；数值字段默认降序
        descending = f != SortField.NAME && f != SortField.MARKED
        sortListOpen = false
        hoveredRow = -1
        scrollOffset = 0
        rebuildSortList()
        sortFieldButton?.setMessage(sortFieldText(f))
        // 「标记」项在按钮文字前带警示图标（与 RP 余额用货币图标的写法一致）
        sortFieldButton?.iconLeft = if (f == SortField.MARKED) peekMarkIcon else null
        sortFieldButton?.iconTexW = 48
        sortFieldButton?.iconTexH = 48
        sortFieldButton?.iconScale = 8f / 48f
    }

    /** 重建展开的字段列表（照 BlacklistScreen.rebuildFormList：每次全清全建） */
    private fun rebuildSortList() {
        sortOptionButtons.forEach { remove(it) }
        sortOptionButtons.clear()
        if (!sortListOpen) return
        val fields = availableFields()
        // 当前选的字段要是不再可用（比如从装了 CE 的服换到没装的）⇒ 回退到按名字
        if (sortField !in fields) sortField = SortField.NAME
        val leftX = width / 2 - panelWidth / 2
        fields.forEachIndexed { i, f ->
            val btn = NineSliceButton(
                leftX + 120, topRowY + 18 + i * 14, 120, 14,
                sortFieldText(f),
                { selectSortField(f) },
                iconLeft = if (f == SortField.MARKED) peekMarkIcon else null,
                iconTexW = 48,
                iconTexH = 48,
                // 下拉项高 14、文字 8px ⇒ 图标 8px（与 RP 字形图标大小相当）
                iconScale = 8f / 48f
            )
            // 选中项靠按钮自己的选中态（背景第三段），不在文字前加 ●
            btn.selectedVisual = f == sortField
            sortOptionButtons.add(btn)
            addDrawableChild(btn)
        }
    }

    // ── 数据：本地搜索 + 本地排序 ──

    private fun displayRows(): List<PlayerOverviewRow> {
        val q = searchText.trim().lowercase()
        val filtered = if (q.isEmpty()) PlayerOverviewCache.rows
        else PlayerOverviewCache.rows.filter { it.name.lowercase().contains(q) }
        // 名字 / 「标记」（标记 = 先筛后按名字排）共用一套（2026-11-20 用户拍板）：
        // **在线优先** —— 在线组在前、离线组在后，组内再按名字字母序。
        // ⚠ 在线/离线分组**不随方向按钮翻转** —— 否则一点降序离线又跑到最前面，
        //   与下面「null 恒排最后、不随方向翻转」同一条思路。
        if (sortField == SortField.NAME || sortField == SortField.MARKED) {
            val base = if (sortField == SortField.MARKED) filtered.filter { it.marks.isNotEmpty() } else filtered
            val (online, offline) = base.partition { it.online }
            return sortGroupByName(online) + sortGroupByName(offline)
        }
        // ⚠ 拿不到的（null = 离线且还没记过快照）**恒排最后**、不随方向翻转 ——
        //   用 `sortedWith(nullsLast{})` 再整体 `reversed()` 会把它们**翻到最前面**
        val (has, missing) = filtered.partition { sortNumeric(it) != null }
        val sorted = if (descending) has.sortedByDescending { sortNumeric(it) } else has.sortedBy { sortNumeric(it) }
        return sorted + missing
    }

    /**
     * 一组（在线组 / 离线组）内按名字排，升降由方向按钮控制。
     *
     * ⚠ **未知名（服务端兜底给的 UUID，界面显示「未知玩家」）恒沉底、不随方向翻转**：
     *   UUID 以 0-9 开头，直接按字母排会全挤到最前面（2026-11-20 用户报
     *   「未知玩家总排在前面」）。这些全是离线老玩家，沉到组末不挡视线。
     */
    private fun sortGroupByName(rows: List<PlayerOverviewRow>): List<PlayerOverviewRow> {
        val (named, unknown) = rows.partition { !uuidName.matches(it.name) }
        val sorted = named.sortedBy { it.name.lowercase() }
        return (if (descending) sorted.reversed() else sorted) + unknown
    }

    /** 当前排序字段的数值（名字字段不走这里） */
    private fun sortNumeric(r: PlayerOverviewRow): Long? = when (sortField) {
        SortField.NAME, SortField.MARKED -> null
        SortField.BALANCE -> r.balance
        SortField.POINTS -> r.pointsBalance
        SortField.CREDIT -> r.creditLimit
        SortField.DEBT -> r.debt + r.debtInterest
        SortField.DEPOSIT -> r.depositPrincipal
        SortField.INTEREST -> r.depositInterest
        SortField.LISTINGS -> (r.pokemonListings + r.itemListings + r.activeAuctions + r.openBuyOrders).toLong()
        SortField.VOLUME -> r.totalVolume
        SortField.PLAY_TIME -> r.playTimeTicks?.toLong()
        SortField.PCO -> r.pcoBalance
        SortField.DEX_SEEN -> r.dexSeen?.toLong()
        SortField.DEX_CAUGHT -> r.dexCaught?.toLong()
    }

    /** 行右侧显示的值；null = 不显示（排序字段是名字时，右边那格留空不画） */
    private fun rowValueText(r: PlayerOverviewRow): Text? = when (sortField) {
        SortField.NAME, SortField.MARKED -> null
        SortField.BALANCE -> Text.literal(r.balance?.let { formatPriceLong(it) } ?: noneValue())
        SortField.POINTS -> Text.literal(formatPriceLong(r.pointsBalance))
        SortField.CREDIT -> Text.literal(formatPriceLong(r.creditLimit))
        SortField.DEBT -> Text.literal(formatPriceLong(r.debt + r.debtInterest))
        SortField.DEPOSIT -> Text.literal(formatPriceLong(r.depositPrincipal))
        SortField.INTEREST -> Text.literal(formatPriceLong(r.depositInterest))
        SortField.LISTINGS ->
            Text.literal(((r.pokemonListings + r.itemListings + r.activeAuctions + r.openBuyOrders)).toString())
        SortField.VOLUME -> Text.literal(formatPriceLong(r.totalVolume))
        SortField.PLAY_TIME -> r.playTimeTicks?.let { PlayTimeText.compact(it) } ?: Text.literal(noneValue())
        SortField.PCO -> Text.literal(r.pcoBalance?.let { formatPriceLong(it) } ?: noneValue())
        SortField.DEX_SEEN -> Text.literal(r.dexSeen?.toString() ?: noneValue())
        SortField.DEX_CAUGHT -> Text.literal(r.dexCaught?.toString() ?: noneValue())
    }

    /** 行值那一列是不是金额（要在行尾补货币单位：物品货币时是那件物品的图标） */
    private fun rowValueIsMoney(): Boolean = when (sortField) {
        SortField.BALANCE, SortField.POINTS, SortField.CREDIT, SortField.DEBT, SortField.DEPOSIT,
        SortField.INTEREST, SortField.VOLUME, SortField.PCO -> true
        else -> false
    }

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        MarketPanelBackground.draw(context, width, height)

        val leftX = width / 2 - panelWidth / 2
        val startY = 86
        val rowHeight = 24
        val rows = displayRows()
        val maxVisible = maxOf(3, (height - 48 - startY) / rowHeight)
        val shownCount = minOf(maxVisible, maxOf(0, rows.size - scrollOffset))

        // 悬停行：鼠标落在列表区域内才算（先框内、再除以行高 —— 照参考屏）。
        // ⚠ 排序字段展开列表打开时冻结（2026-10-29 用户报：展开时下层行仍被高亮/弹悬停窗）——
        //   行底板在这一层画，`render` 里的判断拦不到它
        hoveredRow = -1
        if (!sortListOpen &&
            mouseX in leftX..(leftX + panelWidth) && mouseY in startY until (startY + shownCount * rowHeight)
        ) {
            val row = (mouseY - startY) / rowHeight
            if (row in 0 until shownCount) hoveredRow = row
        }
        repeat(shownCount) { i ->
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE, leftX, startY + i * rowHeight, panelWidth, rowHeight,
                if (i == hoveredRow) 1 else 0, ROW_BACKGROUND_TEX_H
            )
        }
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        super.render(context, mouseX, mouseY, delta)

        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.overview.title").formatted(Formatting.GOLD),
            width / 2, 20, 0xFFFFFF
        )

        val leftX = width / 2 - panelWidth / 2
        val startY = 86
        val rowHeight = 24
        val maxVisible = maxOf(3, (height - 48 - startY) / rowHeight)
        val rows = displayRows()

        // 顶栏与列表之间的分割线：顶栏底 74 → 线 80 → 首行 86（上下各 6px）
        // ⚠ 展开排序列表时**不画** —— 选项按钮是**控件**（在 super.render 里画），而这行分割线
        //   画在控件之后 ⇒ 会横穿列表第一项（2026-10-16 用户实测报「分割线透上来」）
        if (!sortListOpen) drawPanelDivider(context, width / 2, startY - 6)

        scrollOffset = scrollOffset.coerceIn(0, maxOf(0, rows.size - maxVisible))

        // ⚠ 展开排序下拉时**不画空态文字**：下拉选项是控件（`super.render` 先画），
        //   而这行文字在之后自绘 —— 会从选项按钮之间透出来（2026-11-14 用户截图报）。
        if (!sortListOpen && rows.isEmpty()) {
            val key = if (PlayerOverviewCache.rows.isEmpty()) "cobblemarket.overview.loading" else "cobblemarket.overview.empty"
            context.drawCenteredTextWithShadow(
                textRenderer, Text.translatable(key).formatted(Formatting.GRAY),
                width / 2, startY + 20, 0xFFFFFF
            )
        }

        val visible = rows.drop(scrollOffset).take(maxVisible)
        val isMoney = rowValueIsMoney()
        // ⚠ 单位按**这一列自己的币种**：RP 列补 RP 图标，其余补主货币单位（两者绝不能混）
        val isPoints = sortField == SortField.POINTS
        val canPeek = canShowPeekButtons()
        // ⚠ 排序字段下拉展开时**不画行内自绘内容**：下拉选项是控件（`super.render` 先画），
        //   而行文字/数值在 `render` 里后画 —— 会盖在下拉按钮上面（2026-11-12 用户实测）。
        var peekHovered = false
        if (!sortListOpen) {
            visible.forEachIndexed { i, r ->
                val y = startY + i * rowHeight

                // 名字：在线白、离线灰（一眼看出这行是不是实时数据）；
                // 服务端解析不出名字时给的是 UUID → 列表里显示「未知玩家」，完整 UUID 仍在悬停窗
                val nameText = if (uuidName.matches(r.name)) {
                    Text.translatable("cobblemarket.overview.unknown_player")
                } else {
                    Text.literal(r.name)
                }
                val name = TextUtil.truncateText(nameText, panelWidth / 2 - 10)
                context.drawTextWithShadow(textRenderer, name, leftX + 5, y + 8, if (r.online) 0xFFFFFF else 0xAAAAAA)

                // 右侧：当前排序字段的值（右对齐行尾；排序字段是名字时这一格不画）
                val value = rowValueText(r)
                if (value == null) {
                    // 按名字排序：行尾那一格空出来，给「监视」按钮（仅在线、且非旁观模式的行）
                    if (canPeek && canPeekRow(r)) drawPeekButton(context, i, mouseX, mouseY)
                    // 可疑标记：画在「监视」按钮左侧（无按钮的行也画在同一列）；
                    // ≥2 人标记时图标右上角带数量角标
                    if (r.marks.isNotEmpty()) {
                        val btn = peekButtonRect(i)
                        val markX = btn.x - 18
                        drawMarkIcon(context, markX, y + 4, 16)
                        drawMarkCountBadge(context, textRenderer, r.marks.size, markX, y + 4, 16)
                    }
                    return@forEachIndexed
                }
                val unitW = if (isMoney) currencyUnitWidth(textRenderer, isPoints) else 0
                val valueX = leftX + panelWidth - 5 - textRenderer.getWidth(value) - unitW
                val drawn = context.drawTextWithShadow(textRenderer, value, valueX, y + 8, 0x55FFFF)
                if (isMoney) drawCurrencyUnit(context, textRenderer, isPoints, drawn, y + 8, 0x55FFFF)
            }

            // 鼠标停在行尾「监视」按钮上时：**不画整行悬停窗**（玩家正要点击），改画按钮自己的提示。
            // 与项目里行内按钮的统一口径一致（见 TooltipPlacement 顶部说明）。
            peekHovered = canPeek && hoveredRow in visible.indices &&
                canPeekRow(visible[hoveredRow]) && peekButtonRect(hoveredRow).contains(mouseX, mouseY)

            // 悬停窗 = 行的完整版（方案第二节那一整张表）
            if (!peekHovered && hoveredRow in visible.indices) {
                // ⚠ 翻转判定必须用**行中心**（不是鼠标 y）：TooltipPlacement 默认按 24px 屏幕格吸附，
                //   而本列表行从 86 开始、与屏幕格**不对齐** ⇒ 鼠标在同一行内上下移动也会跨格、
                //   判定在「上方 / 下方」之间翻转，悬停窗上下跳（2026-11-27 用户实测：
                //   被打了两个标记的玩家悬停窗更高、两侧只放得下一侧时才明显；没有标记的窗口矮，
                //   两侧都放得下所以看不出来）。行中心 = startY + 行下标 × 行高 + 行高 / 2。
                renderOverviewTooltip(
                    context, visible[hoveredRow], mouseX, mouseY,
                    anchorY = startY + hoveredRow * rowHeight + rowHeight / 2
                )
            }
        }

        if (rows.size > maxVisible) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                "${scrollOffset + 1}-${minOf(scrollOffset + maxVisible, rows.size)} / ${rows.size}",
                width / 2, height - 49, 0x888888
            )
        }

        // 按钮提示画在最后（悬停窗与滚动指示器之上）
        if (peekHovered) {
            context.drawTooltip(
                textRenderer,
                Text.translatable("cobblemarket.overview.peek.tooltip"),
                mouseX, mouseY
            )
        }
    }

    // ── 行尾「监视」按钮（自绘 + mouseClicked 命中；滚动时不用维护一堆控件）──

    /**
     * 是否显示监视按钮：**只在按玩家名排序时**（方案要求），且自己有 overview 权限。
     *
     * ⚠ **排序字段下拉展开时不画**：下拉选项是控件（在 `super.render` 里画），而监视按钮是
     *   自绘的（在 `render` 里、控件之后画）—— 会盖在下拉选项上（2026-11-10 用户实测）。
     *   展开期间行内操作整体隐藏，和「展开时冻结行悬停」是同一套口径。
     *
     * ⚠ 按钮显隐只是入口，**不是鉴权** —— 服务端在 `PeekService.start` 里会再判一次。
     *   客户端读 `ClientPermissionCache`（别调服务端才有意义的 `MarketPermissions.has`）。
     */
    private fun canShowPeekButtons(): Boolean =
        !sortListOpen && sortField == SortField.NAME &&
            (ClientPermissionCache.isServerOwner() || ClientPermissionCache.has(MarketPermissions.OVERVIEW))

    /**
     * 这一行是否显示「监视」按钮：在线、并且**不是旁观模式**。
     *
     * ⚠ 旁观者不能当监视目标 —— 包括**正在监视别人的 staff**（他们也是旁观者）。否则两条会话会
     *   互相牵引：A 监视 B、B 又监视 A 时，B 飞远 >64 格会同时触发两条软牵引，谁后执行谁生效
     *   （2026-11-10 用户实测「B 远离却把 A 拉过来」）。
     * ⚠ 按钮显隐只是入口，**不是鉴权** —— 服务端 `PeekService.start` 有同一判据（还会回红字）。
     * ⚠ 游戏模式读客户端 tab 列表：服务端切旁观时会发 `UPDATE_GAME_MODE`，能实时跟上。
     */
    private fun canPeekRow(row: PlayerOverviewRow): Boolean =
        row.online &&
            MinecraftClient.getInstance().networkHandler
                ?.getPlayerListEntry(row.uuid)?.gameMode != GameMode.SPECTATOR

    /** 第 [rowIndex] 行（visible 下标）的按钮矩形；几何与行渲染同源（startY 86 / 行高 24） */
    private fun peekButtonRect(rowIndex: Int): TooltipPlacement.Rect {
        val leftX = width / 2 - panelWidth / 2
        return TooltipPlacement.Rect(
            leftX + panelWidth - 5 - peekButtonW,
            86 + rowIndex * 24 + 4,
            peekButtonW,
            peekButtonH,
        )
    }

    /** 可疑标记图标（48×48 源图，按 [size] 绘制） */
    private fun drawMarkIcon(context: DrawContext, x: Int, y: Int, size: Int) {
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        context.matrices.scale(size / 48f, size / 48f, 1f)
        context.drawTexture(peekMarkIcon, 0, 0, 0f, 0f, 48, 48, 48, 48)
        context.matrices.pop()
    }

    private fun drawPeekButton(context: DrawContext, rowIndex: Int, mouseX: Int, mouseY: Int) {
        val rect = peekButtonRect(rowIndex)
        val hovered = rect.contains(mouseX, mouseY)
        drawNineSlice(context, BUTTON_TEXTURE, rect.x, rect.y, rect.w, rect.h, if (hovered) 1 else 0, BUTTON_TEX_H)
        // 眼睛图标：48×48 源图 → 12×12（整数 4:1），在按钮内居中。
        // ⚠ 走 matrices 缩放 —— drawTexture 的 width/height 是**采样区**，不是目标尺寸
        context.matrices.push()
        try {
            context.matrices.translate(
                (rect.x + (rect.w - peekIconDrawSize) / 2).toDouble(),
                (rect.y + (rect.h - peekIconDrawSize) / 2).toDouble(),
                0.0
            )
            val scale = peekIconDrawSize / peekIconTexSize.toFloat()
            context.matrices.scale(scale, scale, 1f)
            context.drawTexture(
                peekIcon, 0, 0, 0f, 0f,
                peekIconTexSize, peekIconTexSize, peekIconTexSize, peekIconTexSize
            )
        } finally {
            context.matrices.pop()
        }
    }

    /** 当前可见行里被点中的监视按钮对应的行；null = 没点到 */
    private fun peekRowAt(mouseX: Double, mouseY: Double): PlayerOverviewRow? {
        if (sortListOpen || !canShowPeekButtons()) return null
        val mx = mouseX.toInt()
        val my = mouseY.toInt()
        // maxVisible 与渲染处同源（86 = 列表起点、48 = 底部预留）
        val maxVisible = maxOf(3, (height - 48 - 86) / 24)
        return displayRows().drop(scrollOffset).take(maxVisible)
            .withIndex()
            .firstOrNull { (i, row) -> canPeekRow(row) && peekButtonRect(i).contains(mx, my) }
            ?.value
    }

    // ── 悬停窗：行文本走 `overviewLines`（与市场 ID 卡**共用同一份**，见 client/OverviewText.kt）──

    private fun renderOverviewTooltip(
        context: DrawContext,
        r: PlayerOverviewRow,
        mouseX: Int,
        mouseY: Int,
        anchorY: Int,
    ) {
        val lines = overviewLines(r)
        // ⚠ 金额行行尾还要补货币单位 ⇒ 宽度得把它算进去，否则单位会顶出面板右缘
        //   （2026-10-16 用户实测报「货币符号超出右侧边框」）
        var maxWidth = 0
        // 面板总高 = 各行高度**之和**（带图标的那两行比普通行高，见 OVERVIEW_ICON_ROW_HEIGHT）
        var contentH = 0
        lines.forEach {
            // 图标行还要把行首那块图标算进去（图鉴那两行）
            val iconW = it.icon?.let { icon -> icon.size + com.shusheng.cobblemarket.client.OVERVIEW_ICON_GAP } ?: 0
            // ⚠ 单位宽度**按行算**：RP 行补的是 RP 图标、主货币行补 ₽ / 物品图标，两者宽度不同 ——
            //   共用一个宽度会把 RP 行的单位算错、顶出面板右缘
            val unitW = if (it.money) currencyUnitWidth(textRenderer, it.isPoints) else 0
            maxWidth = maxOf(maxWidth, textRenderer.getWidth(it.text) + iconW + unitW)
            contentH += it.height
        }

        val padding = 4
        val (tx, ty) = TooltipPlacement.place(
            mouseX = mouseX, mouseY = mouseY,
            textW = maxWidth, textH = contentH + padding, pad = padding,
            screenW = width, screenH = height,
            // 翻转判定锚定到**这一行的中心** —— 鼠标在行内上下移动不会跨格翻转（见调用点说明）
            anchorY = anchorY,
        ) ?: return

        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        // ⚠ 九宫格贴图是**半透明**的，直接铺会透出下面的分割线 / 行边框 ⇒ 先垫一层不透明底
        //   （2026-10-16 用户实测报「分割线透过悬停窗」）
        context.fill(
            tx - padding, ty - padding,
            tx + maxWidth + padding, ty + contentH + padding,
            0xF0101010.toInt()
        )
        drawNineSlice(
            context, ROW_BACKGROUND_TEXTURE, tx - padding, ty - padding,
            maxWidth + 2 * padding, contentH + 2 * padding, 1, ROW_BACKGROUND_TEX_H
        )
        // ⚠ 行 y 同样**逐行累加**（不是 `下标 × 10`）—— 带图标的那两行更高
        var rowY = ty
        lines.forEach { line ->
            // ⚠ 行内位置**只用这两个算式**（与 ID 卡共用同一份，别在这里另算一遍）
            val textY = lineTextY(rowY, line)
            val iconY = lineIconY(rowY, line) + line.iconDy
            // 行首图标（图鉴那两行）—— 文字要**右移**，别压在图标上
            val iconW = line.icon?.let { icon -> icon.size + com.shusheng.cobblemarket.client.OVERVIEW_ICON_GAP } ?: 0
            line.icon?.let { drawLineIcon(context, it, tx, iconY) }
            val drawn = context.drawTextWithShadow(textRenderer, line.text, tx + iconW, textY, 0xFFFFFF)
            // 金额行：数字的颜色已由词条参数自带（金 = 能花的钱 / 蓝 = 额度、待还），这里只补行尾的单位
            if (line.money) drawCurrencyUnit(context, textRenderer, line.isPoints, drawn, textY, line.color)
            rowY += line.height
        }
        context.matrices.pop()
    }

    private fun isInputFieldFocused() = searchField?.isFocused == true

    private fun isMouseOverAnyInput(mouseX: Double, mouseY: Double) =
        searchField?.isMouseOver(mouseX, mouseY) == true

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        // 行尾「监视」按钮：先于控件命中（它是自绘的，没有 widget 帮忙判）。
        // 点击 ⇒ 播按钮音效 → 发 C2S → 关界面（成功/失败都走聊天反馈，界面不等着回包）
        if (button == 0) {
            val peekRow = peekRowAt(mouseX, mouseY)
            if (peekRow != null) {
                playButtonClickSound()
                sendToServer(StartPeekPayload(peekRow.uuid))
                close()
                return true
            }
        }
        val wasInInput = isInputFieldFocused()
        val result = super.mouseClicked(mouseX, mouseY, button)
        // 排序字段展开列表打开时，点列表外 ⇒ 收起（与其它界面的联想列表同一口径）
        if (sortListOpen && !isMouseOverSortArea(mouseX, mouseY)) {
            sortListOpen = false
            rebuildSortList()
        }
        // 点空白处让搜索框失焦 —— 否则 E 键会被输入框吃掉、整个界面关不掉
        // （老坑，见 memory 的「新建界面必查清单」第一条）
        if (wasInInput && !isMouseOverAnyInput(mouseX, mouseY)) {
            focused = null
        }
        return result
    }

    /** 鼠标是否在排序列表区域内（字段按钮本身 + 展开的选项按钮） */
    private fun isMouseOverSortArea(mouseX: Double, mouseY: Double): Boolean =
        sortFieldButton?.isMouseOver(mouseX, mouseY) == true ||
            sortOptionButtons.any { it.visible && it.isMouseOver(mouseX, mouseY) }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        val rowHeight = 24
        // ⚠ 两个 48 与渲染处同源（列表起始 + 底部预留）—— 参考屏特意注明过：改一处必须两处一起改
        // ⚠ 86 = 列表起点（与渲染处同源）、48 = 底部预留 —— 参考屏特意注明过：改一处必须两处一起改
        val maxVisible = maxOf(3, (height - 86 - 48) / rowHeight)
        scrollOffset = (scrollOffset - verticalAmount.toInt()).coerceIn(0, maxOf(0, displayRows().size - maxVisible))
        return true
    }

    override fun resize(client: MinecraftClient, width: Int, height: Int) {
        super.resize(client, width, height)
        hoveredRow = -1
    }

    override fun shouldPause() = false
}
