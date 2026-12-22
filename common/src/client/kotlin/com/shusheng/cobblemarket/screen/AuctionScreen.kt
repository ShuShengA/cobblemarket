package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.util.ItemNameText
import com.shusheng.cobblemarket.util.MoveText
import com.shusheng.cobblemarket.util.StatNames
import com.shusheng.cobblemarket.util.TypeFilter
import com.shusheng.cobblemarket.client.LoadState
import com.shusheng.cobblemarket.client.PlayerSkinCache
import com.shusheng.cobblemarket.client.clampTooltipRows
import com.shusheng.cobblemarket.client.currencyUnitWidth
import com.shusheng.cobblemarket.client.drawCurrencyUnit
import com.shusheng.cobblemarket.client.FilterPanelAnimation
import com.shusheng.cobblemarket.client.heldIconStack
import com.shusheng.cobblemarket.client.heldIconStackForModel
import com.shusheng.cobblemarket.client.iconStackOf
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.client.PokemonCelebrationAnimation
import com.shusheng.cobblemarket.client.TooltipPlacement
import com.shusheng.cobblemarket.client.ItemCelebrationAnimation
import com.shusheng.cobblemarket.client.PointsStateCache
import com.shusheng.cobblemarket.client.POINTS_SYMBOL_SRC
import com.shusheng.cobblemarket.client.CURRENCY_BUTTON_ICON_SIZE
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.currency.CurrencyService

import com.cobblemon.mod.common.api.pokemon.PokemonSpecies
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState
import com.shusheng.cobblemarket.client.icon.PreviewStateHolder
import com.shusheng.cobblemarket.client.icon.IconCryClick
import com.shusheng.cobblemarket.client.icon.IconRegistry
import com.shusheng.cobblemarket.client.icon.ItemHoverPreview
import com.shusheng.cobblemarket.client.icon.PokemonHoverPreview
import com.shusheng.cobblemarket.client.icon.PokemonIconData
import com.shusheng.cobblemarket.client.icon.PokemonIconRenderer
import com.cobblemon.mod.common.pokemon.RenderablePokemon
import com.shusheng.cobblemarket.network.AuctionEntry
import com.shusheng.cobblemarket.network.AuctionEventPayload
import com.shusheng.cobblemarket.network.AuctionListDataPayload
import com.shusheng.cobblemarket.network.MarketResultPayload
import com.shusheng.cobblemarket.network.PlaceBidPayload
import com.shusheng.cobblemarket.network.RequestAuctionListPayload
import com.shusheng.cobblemarket.network.RequestBalancePayload
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.util.TextUtil
import net.minecraft.client.MinecraftClient
import net.minecraft.client.sound.PositionedSoundInstance
import net.minecraft.sound.SoundEvent
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.Drawable
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.tooltip.Tooltip
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.item.Item
import net.minecraft.item.ItemStack
import net.minecraft.item.tooltip.TooltipType
import net.minecraft.registry.Registries
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import com.mojang.authlib.GameProfile
import java.util.UUID
import com.shusheng.cobblemarket.client.drawItemWithBar

/**
 * 拍卖大厅：精灵 / 物品 / 我的 三个 tab。
 * 数据：全量 ACTIVE 快照 + 服务端增量事件（NEW/BID/SETTLED）合并刷新，倒计时每帧实时计算。
 */
class AuctionScreen(
    private val initialTab: Int = 0,
    /** 聊天播报点击直达：打开界面后列表到达时自动弹出该拍品的出价弹窗（找不到则静默等待下次刷新） */
    private val initialBidAuctionId: java.util.UUID? = null,
    /**
     * 聊天播报里**顺带带来的币种**（服务端写入命令第三段）。
     *
     * 界面一次只看一种货币：没有它时 RP 拍卖的播报**永远弹不出出价弹窗**（列表里根本没有那一条），
     * 这也是实测反馈「点聊天框出价没反应」的原因；有了它一次请求命中，与主货币一样快。
     */
    private val initialCurrency: MarketCurrency? = null
) : Screen(Text.translatable("cobblemarket.auction.title")) {

    private val panelWidth = 296
    private val rowHeight = 24

    /** 筛选按钮「未选中」的文字色：灰色 = 该项不过滤（区别于选中后的属性色 / 金色，一眼分得清） */
    /**
     * 筛选按钮「未选中」的文字色：**白色**。
     * ⚠ 一度用过 0xAAAAAA（灰色，想表达"不过滤"），用户看了不认可；2026-09-23 三个界面一起改回白色。
     *   与选中态的区分靠**前景色本身**：选中 = 属性色 / 金色。
     */
    private val UNSET_FILTER_COLOR = 0xFFFFFF

    /**
     * 右侧筛选面板的**内容高度** —— 由内容定，不跟随主面板铺到屏幕底边（照精灵市场）。
     *
     * 布局：闪光+性别 一行 → 属性 / 太晶 / 特性 / 性格 各一行 → 特训+超极巨化 一行 → 重置 ↺ 一行
     *      → IV 六行（每行 22）。
     * 最后一行 `Spd` 输入框在 y=290、高 16（底 306），加 12 底部余量 ⇒ 318。
     * ⚠ 面板里再加一行时记得同步改这里。
     */
    private val FILTER_PANEL_HEIGHT = 318

    /**
     * **物品 tab** 筛选面板的内容高度：两行 —— 排序 y=20 高 20 → 分类 y=44 高 20、底 64
     * ⇒ 内容 62 + 底部留白 10 = 72（口径同物品市场）。
     * ⚠ 往里加控件要同步改；⚠ 展开分类网格时面板还要往下长 —— 高度一律走 [filterPanelHeight]。
     */
    private val ITEM_FILTER_PANEL_HEIGHT = 72

    /** 「分类」按钮所在行的 y（物品 tab 面板第二行）；分类网格就挂在它下方 */
    private val CATEGORY_BTN_Y = 44

    /** 分类网格：4 列、格间距 2px（格子边长按面板内容宽反算，窄屏自动变小） */
    private val GRID_COLS = 4
    private val GRID_GAP = 2

    /** 面板内滚动偏移（内容比面板高时才有用，见 [filterPanelHeight]） */
    private var filterPanelScroll = 0

    /**
     * 面板内控件的「基准 y」（= 未滚动时的位置）。滚动要改控件的 `y`，还得能还原 ——
     * 创建时统一登记一次，滚动只做 `base - scroll`（照精灵市场）。
     */
    private val filterPanelControls =
        mutableListOf<Pair<net.minecraft.client.gui.widget.ClickableWidget, Int>>()

    /** IV 精确值（-1 = 不限）与比较方式（0 = 等于，1 = 大于等于，2 = 小于等于） */
    private val ivExact = IntArray(6) { -1 }
    private val ivOps = IntArray(6)
    private val ivOpButtons = mutableMapOf<Int, NineSliceButton>()
    /** 每个 IV 输入框右侧的单框重置 ↺（只清这一项，不必去点整体重置把六项全清掉） */
    private val ivResetButtons = mutableListOf<NineSliceButton>()
    private var hpF: TextFieldWidget? = null; private var atkF: TextFieldWidget? = null; private var defF: TextFieldWidget? = null
    private var spaF: TextFieldWidget? = null; private var spdF: TextFieldWidget? = null; private var speF: TextFieldWidget? = null

    /**
     * 面板的**实际高度** = 内容高度与屏幕可用高度的较小值。
     *
     * ⚠ GUI 缩放设「自动」时逻辑屏高会变小（1080p + 缩放 4 只有 270），写死 318 会让面板戳出屏幕、
     *   底部的 IV 输入框看不见 —— 超出部分靠**面板内滚动**看（照精灵市场）。
     */
    private fun filterPanelHeight() = minOf(
        when {
            // 物品 tab 展开分类网格：面板往下长，长到把网格包住（网格自身限高 + 整行滚动）
            currentTab == 1 && categoryGridOpen -> gridBottomY() - 2 + 10
            // 物品 tab：排序 + 分类两行、定高 72（**没有面板内滚动**）；精灵 tab 是 318 + 面板内滚动
            currentTab == 1 -> ITEM_FILTER_PANEL_HEIGHT
            else -> FILTER_PANEL_HEIGHT
        },
        height - 34,
    )

    // ── 分类网格的几何（全部按当前窗口现算，resize 后自动跟）──
    //    口径与物品市场那份一致（不抽共用件：两边的面板宽、行数、可见性归属都不同，硬抽反而绕）

    /** 格子边长（4 列铺满内容宽；窄屏自动变小，兜底 16） */
    private fun gridCell() = ((filterPanelBtnW() - (GRID_COLS - 1) * GRID_GAP) / GRID_COLS).coerceAtLeast(16)

    /** 网格首行的 y：分类按钮下方 4px */
    private fun gridTopY() = CATEGORY_BTN_Y + 24

    private fun gridRows() = (categoryButtons.size + GRID_COLS - 1) / GRID_COLS

    /** 一屏最多铺几行 —— 往下不越过屏幕底部留白（32，与主面板同一口径） */
    private fun gridMaxRows(): Int {
        val avail = (height - 32) - gridTopY() - 10
        return maxOf(1, avail / (gridCell() + GRID_GAP))
    }

    private fun gridVisibleRows() = minOf(gridRows(), gridMaxRows())
    private fun gridMaxScrollRow() = maxOf(0, gridRows() - gridVisibleRows())
    private fun gridBottomY() = gridTopY() + gridVisibleRows() * (gridCell() + GRID_GAP)

    /** 第 i 格（0 = 不限）的 x —— 与滚动无关 */
    private fun gridCellX(i: Int): Int {
        val cell = gridCell()
        val gridW = GRID_COLS * cell + (GRID_COLS - 1) * GRID_GAP
        return MarketPanelBackground.filterLeft(width) + 4 +
            (filterPanelBtnW() - gridW) / 2 + (i % GRID_COLS) * (cell + GRID_GAP)
    }

    /**
     * 分类网格此刻**该不该显示**：**物品 tab** + 面板展开 + 网格展开 + 没弹窗 + 开关动画播完。
     * ⚠ **单一判据** —— 格子的可见性、深色底、滚轮都读它，别各写一份（分散判定必漏）
     */
    private fun gridShown() = currentTab == 1 && filterExpanded && categoryGridOpen &&
        bidEntry == null && !filterAnim.isActive()

    private fun isOverGrid(mx: Double, my: Double): Boolean {
        val fl = MarketPanelBackground.filterLeft(width)
        return mx >= fl && mx < fl + MarketPanelBackground.filterWidth(width) &&
            my >= gridTopY() && my < gridBottomY()
    }

    /** 当前分类的**完整**显示名（不限 = 「不限」）；按钮文字与悬停提示都取它 */
    private fun categoryFullText(): Text {
        val name = categoryFilter?.let { id ->
            com.shusheng.cobblemarket.client.ItemCategories.all().firstOrNull { it.id == id }?.name
        } ?: Text.translatable("cobblemarket.gui.filter_any")
        return Text.translatable("cobblemarket.item.category", name)
    }

    /** 按钮文字：按按钮宽**截断**（分类名是模组起的、长度不可控；完整名走悬停提示） */
    private fun categoryButtonText(): Text =
        com.shusheng.cobblemarket.util.TextUtil.truncateStyled(categoryFullText(), filterPanelBtnW() - 8)

    /** 当前选中分类在网格里的下标（第 0 格是「不限」）；没选中 / 那个分类不在了 ⇒ 落回 0 */
    private fun selectedCategoryIndex(): Int {
        val id = categoryFilter ?: return 0
        val idx = com.shusheng.cobblemarket.client.ItemCategories.all().indexOfFirst { it.id == id }
        return if (idx < 0) 0 else idx + 1
    }

    /** 展开 / 收起分类网格 */
    private fun toggleCategoryGrid() {
        categoryGridOpen = !categoryGridOpen
        if (!categoryGridOpen) categoryScrollRow = 0
        applyFilterVisibility()
    }

    /**
     * 选中一个分类（null = 不限）：**客户端本地重筛**（拍卖列表不走网络包）。
     * ⚠ 网格**保持展开**、滚动位置不动（用户 2026-10-03 要求：选完就收没法连着换几个看）。
     */
    private fun selectCategory(id: Identifier?) {
        categoryFilter = id
        categoryButton?.message = categoryButtonText()
        categoryButton?.setTooltip(Tooltip.of(categoryFullText()))
        rebuildFiltered()
        scrollOffset = 0
        rebuildBidButtons()
        applyFilterVisibility()
    }

    /**
     * 物品 tab 面板第一行那枚 ↺：**只重置物品侧的筛选项** —— 排序回「最新」、分类回「不限」（网格收起）。
     *
     * ⚠⭐ **绝不碰精灵那几项**（闪光 / 性别 / 属性 / 太晶 / 特性 / 性格 / 特训 / IV）——
     *   用户 2026-10-03 明确：「只重置当前物品的，别给精灵的也重置了」。
     * ⚠ 排序是**三个 tab 通用**的状态（用户早先拍板），所以重置它也会让精灵 / 我的 tab 回到「最新」——
     *   那是**同一个状态**，不是"顺带把精灵的筛选重置了"。
     * ⚠ 拍卖列表是客户端本地筛的 ⇒ 这里不比请求，直接重建（照 [selectCategory]）。
     * ⚠ **分类网格保持展开、滚动位置也不动**（用户 2026-10-03 要求：别"主动"把展开的收起来 ——
     *   与"选中一格也不收"同一条口径）。
     */
    private fun resetItemFilters() {
        sortMode = "NEWEST"
        categoryFilter = null
        val label = Text.translatable("cobblemarket.gui.sort", Text.translatable(sortDisplay()))
        sortButton?.message = label
        itemSortButton?.message = label
        categoryButton?.message = categoryButtonText()
        categoryButton?.setTooltip(Tooltip.of(categoryFullText()))
        rebuildFiltered()
        scrollOffset = 0
        rebuildBidButtons()
        applyFilterVisibility()
    }

    /** 当前分类的物品 ID 集合（客户端本地算 + 缓存，与物品市场服务端**同一份实现**）；没选分类 ⇒ null */
    private fun categoryItemIds(): Set<String>? {
        val id = categoryFilter ?: return null
        val world = client?.world ?: return null
        return com.shusheng.cobblemarket.util.ItemCategoryIndex.itemIds(world, id)
    }

    /** 分类网格的滚动条（**不可拖**，照 ServerConfigScreen 同款）：只在格子铺不下时才画 */
    private fun renderGridScrollbar(context: DrawContext) {
        val maxScroll = gridMaxScrollRow()
        if (maxScroll <= 0) return
        val x = MarketPanelBackground.filterLeft(width) + MarketPanelBackground.filterWidth(width) - 4
        val top = gridTopY()
        val trackH = gridVisibleRows() * (gridCell() + GRID_GAP)
        val thumbH = maxOf(12, trackH * gridVisibleRows() / gridRows())
        val thumbY = top + (trackH - thumbH) * categoryScrollRow / maxScroll
        context.fill(x, top, x + 2, top + trackH, 0x40FFFFFF)
        context.fill(x, thumbY, x + 2, thumbY + thumbH, 0xC0FFFFFF.toInt())
    }

    private var currentTab = initialTab.coerceIn(0, 2) // 0 = 精灵, 1 = 物品, 2 = 我的

    /** 列表在查哪个币种（货币切换按钮控制）—— **只决定查什么**：显示单位一律读条目自己的 [AuctionEntry.isPoints]。
     *  聊天播报带来的币种优先（一次命中），否则主货币 */
    private var currency = initialCurrency ?: com.shusheng.cobblemarket.client.MarketStateCache.marketCurrency

    /** 货币切换按钮（RP 总开关关着时为 null = 压根没建） */
    private var currencyButton: NineSliceButton? = null

    /** 最近一次列表请求的发送时刻；补发节奏对齐服务端节流窗口并留 100ms 余量 */
    private var lastListRequestAt = 0L

    /**
     * 有列表请求在排队（本轮节流窗口内被推迟）。
     *
     * ⚠ 服务端对 `auction_list` 有 500ms 节流，**超频的请求是静默丢弃的**（不回错误）。
     * 币种切换是「本地先按新币种过滤（旧行立刻消失）+ 再向服务端要新币种的全量列表」，
     * 一旦请求被丢弃，本地过滤留下的就是**空列表**（飞快连点两次货币按钮就中招）。
     * 所以窗口内的请求必须排队、由 [tick] 补发（照 MarketScreen 的成熟做法）。
     */
    private var pendingListRequest = false
    // 特训筛选三态：0 = 不限，1 = 仅含训练，2 = 仅不含训练（仅精灵 tab）
    private var htFilter = 0
    private var htButton: NineSliceButton? = null

    /**
     * 排序（2026-10-03）：拍卖场原先三个 tab 一律按「最新」排、没有排序开关。
     * 现在**两边的筛选面板里各有一枚**：精灵 tab 第一行性别右边那格（照精灵市场）、
     * 物品 tab 的面板里占整行，两枚是**同一个状态**（点哪枚都一起变）。
     * ⚠ **排序对三个 tab 通用**（用户 2026-10-03 拍板）：它是界面级状态，切 tab 不会跳回「最新」。
     */
    private var sortMode = "NEWEST"
    /** 精灵 tab 那枚（第一行、性别右边） */
    private var sortButton: NineSliceButton? = null
    /** 物品 tab 那枚（整行） */
    private var itemSortButton: NineSliceButton? = null
    /** 物品 tab 面板第一行右侧那枚 ↺：**只重置物品侧**（排序 / 分类），不碰精灵的筛选 */
    private var itemResetButton: NineSliceButton? = null

    // ── 「分类」筛选（创造模式物品分类，2026-10-03 二期）────────────────────────────
    /**
     * 物品 tab 面板里的「分类」按钮 + 点开的分类网格 —— 与物品市场同一套（同 4 列格、同样的限高滚动）。
     *
     * ⚠ **与物品市场不同：这边不走网络包** —— 拍卖列表是**服务端回全量、客户端本地筛**的
     *   （见 [rebuildFiltered]），所以分类集合在**客户端**算（复用 `util/ItemCategoryIndex`，带缓存）。
     * ⚠ 只筛**物品**条目（`type == ITEM`）：精灵的 `species` 是翻译 key，不是物品 ID。
     */
    private var categoryFilter: Identifier? = null
    private var categoryGridOpen = false
    private var categoryScrollRow = 0
    private var categoryButton: NineSliceButton? = null
    /** 格子：第 0 个是「不限」，其后与 `ItemCategories.all()` 一一对应 */
    private val categoryButtons = mutableListOf<NineSliceButton>()
    private var entries = listOf<AuctionEntry>()
    /** 首包状态：回来前显示「加载中…」，回来后才允许显示「暂无拍卖」 */
    private val loadState = LoadState()
    // 过滤结果缓存：数据/搜索/筛选变化时重建，render 每帧只读（避免每帧全量 filter+sort）
    private var filteredCache = listOf<AuctionEntry>()
    // 带索引列表缓存（IndexedValue.index = entries 中的原始索引）：render 行循环每帧 entries.indexOf 是扫描热点，重建过滤缓存时同步构建
    private var indexedFiltered = listOf<IndexedValue<AuctionEntry>>()
    private var searchField: TextFieldWidget? = null
    // 筛选（仅精灵 tab；拍卖列表全量下发，客户端过滤）：性别/属性/太晶/特性/性格
    private var genderFilter = ""
    private var typeFilter = ""
    // 太晶属性筛选（属性 key，如 `cobblemon.type.fire`；与「属性」共用同一套候选列表；空 = 不限）
    private var teraFilter = ""
    // 超极巨化三态：0 = 不限，1 = 仅超极巨，2 = 仅非超极巨（照闪光/特训那种循环按钮）
    private var gmaxFilter = 0
    private var abilityFilter = ""
    private var natureFilter = ""
    /** 闪光筛选（照精灵市场那一枚）：筛选行最右的 ★/☆ */
    private var shinyOnly = false
    private var filterListOpen = "" // ""/type/ability/nature；互斥展开
    /**
     * 右侧筛选面板是否展开（y=50 行右端那枚「筛选」按钮开关，**默认收起**，照精灵市场）。
     * ⚠ 开关**只切可见性、不重建界面**：重建会清空 [iconData] 里精灵图标的跨帧动画状态 ——
     *   表现就是「点一下筛选，正在睡觉的精灵突然站起来一下再睡回去」（精灵市场踩过的坑）。
     */
    private var filterExpanded = false
    /** 面板开关动画（展开时从「筛选」按钮放大长出来、收起缩回）。⚠ 必须与 [filterExpanded] 成对用 */
    private val filterAnim = FilterPanelAnimation()
    private var filterToggleButton: NineSliceButton? = null
    /** 面板内展开列表的顶边（垫不透明底、以及隐藏被它盖住的面板按钮，都读这两个值） */
    private var filterListTopY = 0
    /** 面板内展开列表的底边（每行 14，从被点按钮下方起）。面板里被它盖住的按钮要 visible=false */
    private var filterListBottomY = 0
    private var filterListScroll = 0
    private val filterOptionButtons = mutableListOf<NineSliceButton>()
    private var abilityOptions = listOf<Pair<String, String>>()
    private var genderButton: NineSliceButton? = null
    private var typeButton: NineSliceButton? = null
    private var teraButton: NineSliceButton? = null
    private var gmaxButton: NineSliceButton? = null
    private var abilityButton: NineSliceButton? = null
    private var natureButton: NineSliceButton? = null
    private var shinyButton: NineSliceButton? = null
    private var resetButton: NineSliceButton? = null
    private var hoveredRow = -1
    private var scrollOffset = 0
    private var backButton: NineSliceButton? = null
    private var createButton: NineSliceButton? = null
    private var rulesButton: NineSliceButton? = null
    private val tabButtons = mutableListOf<NineSliceButton>()
    private val bidButtons = mutableListOf<NineSliceButton>()

    /**
     * 显示行号 → 该行出价按钮矩形（悬停窗避让用）。
     * ⚠ **不能用 `bidButtons` 的下标**：构建时会跳过自己的拍卖与结算中的条目，
     * 下标与显示行号会脱节（踩过的坑）。这里按行号记，天然对齐。
     */
    private val bidButtonRects = mutableMapOf<Int, TooltipPlacement.Rect>()

    // 操作结果提示（服务端 MarketResult 到达后短暂显示）
    private var resultMsg: String? = null
    private var resultUntil = 0L

    // 到期结算轮询：存在到期未结算条目时周期重拉，触发服务端结算
    private var lastSettlePoll = 0L


    // ── 出价弹窗 ──
    private var bidEntry: AuctionEntry? = null
    /** 待定位的拍品（聊天点击直达）：列表数据每次更新后尝试打开出价弹窗，成功即清除 */
    private var pendingBidLocate: java.util.UUID? = initialBidAuctionId

    /** 直达定位是否已经试过「换到另一种币种再找」——防止找不到时来回切币种 */
    private var bidLocateSwitched = false
    /** 出价弹窗物品词条行（附魔/名称等，弹窗打开时从 itemNbt 重建一次；去首行物品名——弹窗已显示） */
    private var bidItemTooltipLines: List<Text> = emptyList()
    /** Shift 展开的高级词条（弹窗打开时双份构建，渲染按 Shift 状态切换，照背包悬停） */
    private var bidItemAdvancedLines: List<Text> = emptyList()
    /** 出价弹窗高度扩展行数（物品词条超基线行数时弹窗加高 + 按钮下移，防 ADVANCED 展开溢出） */
    private var bidDialogExtraRows = 0
    /** 出价弹窗宽度（按词条最大行宽自适应，防 ADVANCED 横排行超框；精灵类型恒 280） */
    private var bidDialogW = 280
    /** 高级词条是否在 Shift 按住状态下构建（Fabric tooltip 的信息块只在构建时 Shift 按住才生成，松开后重建） */
    private var bidAdvancedBuiltWithShift = false
    private var bidAdvancedType: TooltipType? = null
    private var bidField: TextFieldWidget? = null
    /** 玩家是否手动编辑过出价输入：BID 广播只在未编辑时更新预填，不覆盖玩家输入 */
    private var bidEdited = false
    private var bidConfirmButton: NineSliceButton? = null
    // 出价校验失败提示（按钮下方红字，2 秒后消失；重新输入时清除）
    private var bidErrorText: net.minecraft.text.Text? = null
    private var bidErrorUntil = 0L
    private var bidCancelButton: NineSliceButton? = null
    private var bidRenderable: RenderablePokemon? = null
    private val bidPreviewState = PreviewStateHolder()

    /**
     * 出价弹窗里那个精灵图标的屏幕位置，**渲染时记录**。
     *
     * 拍卖是**异步结算**的：玩家出价时还不知道会不会赢，所以这个坐标没法像购买那样提前登记，
     * 只能在结算包到达的那一刻交给庆祝动画 —— 玩家那时没开着出价弹窗就拿不到，走原本的掉落弹跳。
     */
    private var bidDialogIconOrigin: PokemonCelebrationAnimation.Origin? = null

    /** 出价弹窗里那个**物品**图标的屏幕位置（物品拍卖时才非 null）——物品庆祝动画的起飞起点，理由同上 */
    private var bidDialogItemIconOrigin: ItemCelebrationAnimation.Origin? = null

    /**
     * 出价弹窗自动叫一声的**待播时刻**（0 = 无；替玩家点一下弹窗里的精灵图标）。
     *
     * **不能在 [openBidDialog] 里直接播**：一是 `addFirstAnimation` 依赖 `state.currentModel`，
     * 它要等 `drawProfilePokemon` 跑过才有值；二是弹窗刚弹出就响，玩家还在"看这是啥"，
     * 反应不过来声音从哪来。所以打开时只记「now + [IconCryClick.AUTO_CRY_DELAY_MS]」，渲染处到点才播。
     */
    private var bidCryAt = 0L

    // 精灵图标缓存
    private val iconData = mutableMapOf<Int, PokemonIconData>()
    private val iconSize = 20

    // 行内物品栈缓存（球种/持有物/物品拍卖图标）：render 每帧 new ItemStack 是分配热点，数据到达时构建一次。
    // 与 iconData 分离：球种/持有物渲染不依赖物种解析成功，独立缓存保持与原逐帧解析完全一致的行为
    private data class RowStacks(val ballStack: ItemStack?, val heldStack: ItemStack?, val itemStack: ItemStack?)
    private val rowStacks = mutableMapOf<Int, RowStacks>()

    // 精灵悬停静态行缓存：内容只取决于条目（精灵信息不随出价变化），悬停同一行时每帧重建全部文本行是悬停掉帧主因；
    // 倒计时/当前价/领先者等动态行每帧单独构建（BID 事件替换条目对象后仍取最新值）
    private var tooltipCacheKey: UUID? = null
    private var tooltipCacheStaticLines: List<Pair<Text?, Int>> = emptyList()
    private var tooltipCacheHeldLine = -1
    private var tooltipCacheMaxWidth = 0
    /** 证章图标行在静态行列表中的索引（-1 = 无证章） */
    private var tooltipCacheMovesLine = -1
    private var tooltipCacheMarksLine = -1

    // 物品悬停缓存（同 tooltipCacheKey 模式；行类型无 null 分割线，单独一组字段）
    private var itemTooltipCacheKey: UUID? = null
    private var itemTooltipCacheLines: List<Pair<Text, Int>> = emptyList()
    private var itemTooltipCacheMaxWidth = 0
    /** Shift 展开的高级词条缓存（按住 Shift 才按需构建；null = 未构建） */
    private var itemTooltipAdvancedLines: List<Pair<Text, Int>>? = null
    private var itemTooltipAdvancedType: TooltipType? = null
    private var itemTooltipAdvancedMaxWidth = 0

    // 精灵 tab 的筛选控件也搬进右侧面板后（2026-09-24），**三个 tab 的列表起点统一 70** ——
    // 精灵 tab 原先 92（搜索框下面还压着一整行筛选按钮），搬走后每页多显示一行
    private fun getListStartY() = 70
    private fun getMaxVisibleRows() = maxOf(0, (height - getListStartY() - 48) / rowHeight)

    // ── 文本工具 ──

    private fun displayName(entry: AuctionEntry): String {
        if (entry.type == "ITEM") {
            val id = Identifier.tryParse(entry.species) ?: return entry.species
            val item = Registries.ITEM.get(id)
            val name = item.name.string
            return if (name == item.translationKey) id.path else name
        }
        val t = Text.translatable(entry.species).string
        return if (t == entry.species) (entry.extraData["speciesName"] ?: entry.species) else t
    }

    /** 价格文本：金额+单位金色；无出价时「起拍」前缀白色（2026-08-24 拍板：文字默认色）。
     *  单位按**这场拍卖自己的币种**（主货币 ₽ / RP 图标），走统一入口 `amountWithUnit` */
    private fun displayPriceText(entry: AuctionEntry): Text {
        val price = if (entry.currentPrice > 0) entry.currentPrice else entry.startingPrice
        // ⚠ **不含货币单位** —— 单位由调用方补画在行尾（物品货币时是那件物品的图标、RP 时是字形图标）。
        //   末尾那个空格留在文本里，调用方按 `getWidth(本文本)` 就能定位单位
        val priceT = Text.literal(com.shusheng.cobblemarket.client.formatPrice(price) + " ").formatted(Formatting.GOLD)
        return if (entry.currentPrice > 0) priceT
        else Text.translatable("cobblemarket.auction.from").append(priceT)
    }

    /** 行内价格（缩写、无「起拍」前缀，与物品市场/求购单行内一致）：悬停与出价弹窗仍走 [displayPriceText] 千分位。
     *  ⚠ **不含货币单位**（2026-09-29）—— 物品本位货币时单位是**物品图标**、拼不进 Text，由调用方补画；
     *    末尾那个空格留在文本里，调用方按 `getWidth(本文本)` 就能定位单位 */
    private fun displayPriceCompactText(entry: AuctionEntry): Text {
        val price = if (entry.currentPrice > 0) entry.currentPrice else entry.startingPrice
        return Text.literal(com.shusheng.cobblemarket.client.formatPriceShort(price) + " ").formatted(Formatting.GOLD)
    }

    private fun typeColor(tk: String) = when (tk.substringAfterLast(".").lowercase()) {
        "normal" -> 0xAAAA99; "fire" -> 0xFF4422; "water" -> 0x3399FF
        "electric" -> 0xFFCC33; "grass" -> 0x77CC55; "ice" -> 0x66CCFF
        "fighting" -> 0xBB5544; "poison" -> 0xAA5599; "ground" -> 0xDDBB55
        "flying" -> 0x8899FF; "psychic" -> 0xFF5599; "bug" -> 0xAABB22
        "rock" -> 0xBBAA66; "ghost" -> 0x6666BB; "dragon" -> 0x7766EE
        "dark" -> 0x775544; "steel" -> 0xAAAABB; "fairy" -> 0xFFAAFF
        else -> 0xFFFFFF
    }

    // 卖家头像（照搬精灵市场）
    /** 卖家头像纹理（共用 [PlayerSkinCache]：离线玩家会异步拉取正版皮肤，不再锁死默认头像） */
    private fun getSellerSkin(uuid: UUID, name: String): Identifier = PlayerSkinCache.skinFor(uuid, name)

    private fun drawSellerAvatar(context: DrawContext, uuid: UUID, name: String, x: Int, y: Int, size: Int) {
        val texture = getSellerSkin(uuid, name)
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        context.matrices.scale(size / 8f, size / 8f, 1f)
        context.drawTexture(texture, 0, 0, 8f, 8f, 8, 8, 64, 64)
        context.matrices.pop()
    }

    /** 列表请求统一入口：窗口允许立即发，否则排队等 tick 补发 */
    private fun requestAuctionList() {
        if (System.currentTimeMillis() - lastListRequestAt >= LIST_REQUEST_INTERVAL_MS) {
            lastListRequestAt = System.currentTimeMillis()
            pendingListRequest = false
            sendToServer(RequestAuctionListPayload(currency.name))
        } else {
            pendingListRequest = true
        }
    }

    override fun tick() {
        super.tick()
        // 补发排队中的列表请求：发的是**当时的** currency，连点会自动合并到最终选择的那一种
        if (pendingListRequest && System.currentTimeMillis() - lastListRequestAt >= LIST_REQUEST_INTERVAL_MS) {
            lastListRequestAt = System.currentTimeMillis()
            pendingListRequest = false
            sendToServer(RequestAuctionListPayload(currency.name))
        }
    }

    /** 点货币按钮：「玩家间 RP 交易」没开就只给反馈、不切（置灰态按钮同样走这里） */
    /**
     * 设置当前币种 —— **唯一入口**：改字段、刷按钮外观、写共享缓存，三件事一起做。
     *
     * ⚠⚠ **别直接写 `currency = ...`**：那样容易只改字段、忘了刷外观 ——
     *   于是玩家**看到的**是主货币、**提交的**却是 RP（或反过来）。
     *   ⚠ RP 的来路由服主决定（**可能是真钱充值来的**，也可能只是任务 / 活动奖励），
     *   一旦不一致，轻则玩家卖亏、重则直接是经济损失（用户 2026-09-28 拍板必须堵死）。
     *   自查：全类 `grep "currency = "` 应**只剩本函数里那一处**。
     */
    private fun setCurrency(value: MarketCurrency) {
        currency = value
        currencyButton?.let { updateCurrencyButton(it) }
        com.shusheng.cobblemarket.client.MarketStateCache.marketCurrency = value
    }

    private fun onCurrencyClick() {
        // ⚠ 不拦开关：卖家要能切过去下架自己的存量 RP 挂单
        setCurrency(if (currency == MarketCurrency.POINTS) MarketCurrency.PRIMARY else MarketCurrency.POINTS)
        // 新币种是**另一份列表**：在新回包前重新显示「加载中…」，别拿旧的已加载状态说「暂无拍卖」
        loadState.reset()
        // 本地先按新币种过一遍（旧币种条目立刻消失），再向服务端要新币种的全量列表。
        // ⚠ 连点两次时第二次必然落在上一次的节流窗口内（500ms），必须走排队入口
        rebuildFiltered()
        rebuildBidButtons()
        requestAuctionList()
    }

    /** 刷新货币按钮外观（三态：RP 图标 / 物品图标 / ₽ —— 见 [updateCurrencyButtonIcon]） */
    private fun updateCurrencyButton(btn: NineSliceButton) =
        updateCurrencyButtonIcon(btn, currency == MarketCurrency.POINTS)

    override fun init() {
        super.init()
        // 类型子开关（2026-10-25）：相应 tab 直接隐藏；当前 tab 若已不可用，回落到可用的列表 tab
        val tabs = availableTabs()
        if (tabs.none { it.first == currentTab }) {
            currentTab = tabs.firstOrNull { it.first == 0 || it.first == 1 }?.first ?: 2
        }
        sendToServer(RequestBalancePayload())
        val centerX = width / 2
        val leftX = centerX - panelWidth / 2

        val backBtn = NineSliceButton(
            leftX + panelWidth - 50, 13, 50, 16,
            Text.literal(""),
            { client?.setScreen(MarketEntryScreen(skipDropAnim = true)) },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        )
        backButton = backBtn
        addDrawableChild(backBtn)

        // 货币切换按钮（返回按钮左侧 4px）：看哪个币种的拍卖（与市场/上架界面同一个按钮、同一套三段拦截）。
        // 服务端列表按币种过滤，切币种要重发请求；另外增量事件是**全币种广播**的，
        // 所以本地过滤（rebuildFiltered）里还要再按币种筛一道，否则别的币种的拍卖会飘进来
        // ⚠ 玩家端**也不受开关约束**：卖家要能看到并下架自己的存量 RP 挂单。
        //   买 / 出价仍由服务端拦（pointsGateBlocked）—— 真正的权限在付款那一步，不在能不能看
        currencyButton = NineSliceButton(
                leftX + panelWidth - 74, 13, 20, 16, Text.literal(""), { onCurrencyClick() },
                iconTexW = POINTS_SYMBOL_SRC, iconTexH = POINTS_SYMBOL_SRC,
                iconScale = CURRENCY_BUTTON_ICON_SIZE / POINTS_SYMBOL_SRC.toFloat(),
                tooltip = Text.translatable("cobblemarket.gui.currency_switch", com.shusheng.cobblemarket.client.activeCurrencyUnit(), CurrencyService.pointsIcon())
        ).also {
            updateCurrencyButton(it)
            addDrawableChild(it)
        }

        // tab 按钮 + 规则按钮：显示顺序 我的 | 精灵 | 物品 | 规则，整体水平居中
        // 类型子开关关闭时**不建对应 tab**（直接隐藏，2026-10-25），宽度随之收窄
        val tabW = 62
        val rulesW = 50
        val totalW = tabW * tabs.size + rulesW + 2 * tabs.size
        val tabStart = centerX - totalW / 2
        tabButtons.clear()
        tabs.forEachIndexed { i, (tabIndex, _) ->
            val btn = NineSliceButton(
                tabStart + i * (tabW + 2), 32, tabW, 14,
                Text.literal(""), { switchTab(tabIndex) }
            )
            tabButtons.add(btn)
            addDrawableChild(btn)
        }
        updateTabButtons()

        // 规则按钮：tab 组最后一位（悬停显示自绘规则面板，标题金/正文白/重点红/项间分割线）
        val rulesBtn = NineSliceButton(
            tabStart + tabs.size * (tabW + 2), 32, rulesW, 14,
            Text.translatable("cobblemarket.auction.rules"),
            { }
        )
        rulesButton = rulesBtn
        addDrawableChild(rulesBtn)

        val savedSearch = searchField?.text ?: ""
        // ⚠ 宽度**三个 tab 统一**（2026-09-29 用户拍板，推翻 2026-09-21 那套）：原先精灵 tab 短 32px
        //   （给「筛选」开关腾位）、物品 / 我的 tab 铺满 ⇒ 切 tab 时搜索框和按钮**位置会跳**。
        //   现在一律「右手边留 108px」，与**精灵市场**同一口径；物品 / 我的 tab 右边会空一点，
        //   换来的是三个 tab 的按钮位置完全一致
        searchField = TextFieldWidget(textRenderer, leftX + 2, 50,
            panelWidth - 108, 16, Text.translatable("cobblemarket.gui.search"))
        updateSearchPlaceholder()
        searchField?.setChangedListener { updateAbilityOptions(it); rebuildFiltered(); rebuildBidButtons() }
        addSelectableChild(searchField)
        addDrawableChild(searchField)
        searchField?.text = savedSearch

        // 宽 50；位置**三个 tab 统一**（距面板右缘 104，见上面搜索框的说明）——
        // 其余 tab 右手边没有按钮，只往右加宽、搜索框保持原宽
        val createBtn = NineSliceButton(
            leftX + panelWidth - 104, 50, 50, 16,
            Text.literal(""), { client?.setScreen(AuctionCreateScreen(currentTab)) },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/choose.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            // 纯图标按钮一律给悬停提示（同排搜索框右侧，没提示玩家不知道小手是干什么的）
            tooltip = Text.translatable("cobblemarket.gui.create_auction")
        )
        createButton = createBtn
        // 「我的」tab 是自己的挂单列表，没有上架入口
        createBtn.visible = currentTab != 2
        addDrawableChild(createBtn)

        // 「筛选」开关（y=50 行右端）：开关右边那块面板。精灵 / 物品两个 tab 都显示
        // （**内容不同**：精灵 tab 是闪光~IV 那一整组，物品 tab 只有一枚排序），
        // 「我的」tab 没有筛选 —— 面板连同这枚开关一起藏（里面判 currentTab）
        val filterToggle = NineSliceButton(
            leftX + panelWidth - 52, 50, 50, 16,
            Text.literal(""),
            { toggleFilters() },
            iconLeft = Identifier.of("cobblemarket",
                if (filterExpanded) "textures/gui/button/filter.png" else "textures/gui/button/filter_close.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f
        )
        filterToggle.setTooltip(Tooltip.of(Text.translatable(
            if (filterExpanded) "cobblemarket.gui.filter_collapse" else "cobblemarket.gui.filter_expand")))
        // 面板展开期间按钮保持**选中态**（按钮背景第三态）：一眼看出面板开着还是关着
        filterToggle.selectedVisual = filterExpanded
        filterToggleButton = filterToggle
        addDrawableChild(filterToggle)

        // ── 右侧筛选面板内的控件：**常驻创建**，开关只切可见性（别用 `if (filterExpanded)` 包起来
        //    —— 那会让开关走"重建界面"的老路，而重建会清空精灵图标的跨帧动画状态）──
        // 搬过来的理由与精灵市场完全一样：原先它们在主面板 y=68，属性/特性/性格点开是**浮层**，
        // 会盖住下面的列表行 ⇒ 要维护四类补丁（被盖住的行不画 / 不算悬停 / 隐藏下层控件 / 点击排除）。
        // 现在浮层只盖同一块面板里的几个按钮，那四类补丁整个删掉；
        // 精灵 tab 的列表起点也从 92 回到 70（与另外两个 tab 统一，每页多显示一行）。
        val fx = MarketPanelBackground.filterLeft(width) + 4
        val fw = MarketPanelBackground.filterWidth(width) - 8
        // 「特训 + 超极巨化」那一行对半分（4px 间距）：中文「超极巨化：是」54px / 英文 "Gmax: Yes" 54px，
        // 半宽（最窄一档 72px）放得下
        val half = (fw - 4) / 2

        // 第一行：★闪光(30) + ♂性别(24) —— 尺寸与顺序照精灵市场
        shinyButton = NineSliceButton(
            fx, 20, 30, 20,
            Text.literal(if (shinyOnly) "★" else "☆"),
            { toggleShiny() },
            if (shinyOnly) GOLD_COLOR else UNSET_FILTER_COLOR
        )
        addDrawableChild(shinyButton)
        genderButton = NineSliceButton(
            fx + 34, 20, 24, 20,
            Text.literal(""),
            { cycleGender() },
            iconTexW = 6, iconTexH = 8, iconScale = 1.5f
        )
        updateGenderButton()
        addDrawableChild(genderButton)
        // 排序：紧跟在性别右边、占满第一行剩下的宽（照精灵市场那一格）——
        // 2026-10-03 用户指出这格一直空着。⚠ 宽度 = fw - 62（★ 30 + 4 + ♂ 24 + 4 已占 62），
        // 与精灵市场同一算式：最窄档（1080p + 缩放 3，逻辑屏 640）算出来 86px，
        // 英文最长的 "Sort: Ends soon" ≈ 80px，放得下
        sortButton = NineSliceButton(
            fx + 62, 20, fw - 62, 20,
            Text.translatable("cobblemarket.gui.sort", Text.translatable(sortDisplay())),
            { cycleSort() }
        )
        addDrawableChild(sortButton)
        // 其余各占**整行**：搬进面板后不再受"几枚并排挤在一行"的限制，
        // 长英文名（`Neutralizing Gas` 96px）也放得下
        typeButton = NineSliceButton(
            fx, 42, fw, 20,
            typeButtonText(),
            { toggleFilterList("type") },
            UNSET_FILTER_COLOR   // 颜色由「值」自己带（见 filterButtonText），这里必须留白
        )
        addDrawableChild(typeButton)
        // 太晶属性：与「属性」共用同一套候选列表（18 属性）+「不限」
        // ⚠ 与属性各占**一整行**：英文带前缀最长 "Tera: Electric" = 84px，半宽（最窄 72px）塞不下
        teraButton = NineSliceButton(
            fx, 64, fw, 20,
            teraButtonText(),
            { toggleFilterList("tera") },
            UNSET_FILTER_COLOR   // 同属性按钮：颜色由「值」自己带
        )
        addDrawableChild(teraButton)
        abilityButton = NineSliceButton(
            fx, 86, fw, 20,
            abilityButtonText(),
            { toggleFilterList("ability") },
            UNSET_FILTER_COLOR   // 颜色由「值」自己带
        )
        addDrawableChild(abilityButton)
        natureButton = NineSliceButton(
            fx, 108, fw, 20,
            natureButtonText(),
            { toggleFilterList("nature") },
            UNSET_FILTER_COLOR   // 颜色由「值」自己带
        )
        addDrawableChild(natureButton)
        // 特训筛选（三态循环）：从搜索框那一行搬进来（搬走后搜索框不必再为它缩窄）。
        // ⚠ 文案是**一整个词条**（「特训：不限」/「仅特训」/「不含特训」），没有"前缀 + 值"可拆 ⇒ 整段金色
        htButton = NineSliceButton(
            fx, 130, half, 20,
            htButtonText(),
            { toggleHtFilter() },
            if (htFilter != 0) GOLD_COLOR else UNSET_FILTER_COLOR
        )
        addDrawableChild(htButton)
        // 超极巨化：三态循环（不限 → 仅超极巨 → 仅非超极巨），与特训同排各占一半
        gmaxButton = NineSliceButton(
            fx + half + 4, 130, half, 20,
            gmaxButtonText(),
            { toggleGmax() },
            UNSET_FILTER_COLOR   // 颜色由「值」自己带
        )
        addDrawableChild(gmaxButton)
        // 重置：整行（精灵市场那一行的左半是「我的」，拍卖场有「我的」tab、这一行空出来）
        resetButton = NineSliceButton(
            fx, 152, fw, 20,
            Text.literal("↺"),
            { resetFilters() },
            tooltip = Text.translatable("cobblemarket.gui.reset")
        )
        addDrawableChild(resetButton)

        // IV 六项：面板内**竖排**，每行 = [输入框 84] [三态 40] [单框重置 ↺ 20]，
        // 行距 22 —— 与精灵市场同数值、同顺序（84 + 4 + 40 + 4 + 20 = 152 正好占满面板内容宽）
        fun mkIv(x: Int, y: Int, ph: String): TextFieldWidget {
            val f = TextFieldWidget(textRenderer, x, y, 84, 16, Text.literal(""))
            f.setPlaceholder(Text.literal(ph))
            f.setTextPredicate { it.length <= 2 && it.all { c -> c.isDigit() } }
            addSelectableChild(f); addDrawableChild(f)
            return f
        }
        ivOpButtons.clear()
        ivResetButtons.clear()
        hpF  = mkIv(fx, 180, "HP");  addIvOpButton(fx + 88, 180, 0); addIvResetButton(fx + 132, 180, 0)
        atkF = mkIv(fx, 202, "ATK"); addIvOpButton(fx + 88, 202, 1); addIvResetButton(fx + 132, 202, 1)
        defF = mkIv(fx, 224, "DEF"); addIvOpButton(fx + 88, 224, 2); addIvResetButton(fx + 132, 224, 2)
        spaF = mkIv(fx, 246, "SpA"); addIvOpButton(fx + 88, 246, 3); addIvResetButton(fx + 132, 246, 3)
        spdF = mkIv(fx, 268, "SpD"); addIvOpButton(fx + 88, 268, 4); addIvResetButton(fx + 132, 268, 4)
        speF = mkIv(fx, 290, "Spd"); addIvOpButton(fx + 88, 290, 5); addIvResetButton(fx + 132, 290, 5)

        // ── 物品 tab 的面板：只有一枚「排序」（2026-10-03）────────────────────────────
        // 拍卖场原先三个 tab 一律按「最新」排、没有排序开关；物品 tab 顶栏右端本来就空着一个
        // 筛选按钮的位置（上架小手右边那 50px），补上后与物品市场同构。
        // ⚠ 与上面那组**共用同一块面板背景**，按 tab 二选一显示（见 applyFilterVisibility）
        itemSortButton = NineSliceButton(
            fx, 20, fw - 24, 20,
            Text.translatable("cobblemarket.gui.sort", Text.translatable(sortDisplay())),
            { cycleSort() }
        )
        addDrawableChild(itemSortButton)

        // 重置 ↺（第一行右侧，照精灵市场的排法）：**只重置物品侧的筛选项**（排序 / 分类），
        // ⚠ **绝不碰精灵那几项**（用户 2026-10-03 明确：「只重置当前物品的，别给精灵的也重置了」）
        itemResetButton = NineSliceButton(
            fx + fw - 20, 20, 20, 20,
            Text.literal("↺"),
            { resetItemFilters() },
            tooltip = Text.translatable("cobblemarket.gui.reset")
        )
        addDrawableChild(itemResetButton)

        // 分类（物品 tab 第二行）：显示当前分类名，点一下在下方展开**分类网格**（创造模式物品分类）
        categoryButton = NineSliceButton(
            fx, CATEGORY_BTN_Y, fw, 20,
            categoryButtonText(),
            { toggleCategoryGrid() }
        )
        // 按钮文字会截断 ⇒ 悬停提示给**完整**分类名（分类名是模组起的，长度不可控）
        categoryButton?.setTooltip(Tooltip.of(categoryFullText()))
        addDrawableChild(categoryButton)

        // 分类网格的格子：第 0 格「不限」，其后每格一个创造分类（图标 = 该分类的代表物品）
        // ⚠ 常驻创建，开关 / 滚动只改位置与可见性（见 applyFilterVisibility）；
        //   ⚠ **不登记进 filterPanelControls**：它们每帧自己定位，且物品 tab 的面板不滚动
        val cell = gridCell()
        val gridW = GRID_COLS * cell + (GRID_COLS - 1) * GRID_GAP
        val cellX0 = fx + (fw - gridW) / 2
        val cellIcon = (cell - 14).coerceIn(16, 22)
        categoryButtons.clear()
        val anyCell = NineSliceButton(
            cellX0, gridTopY(), cell, cell,
            Text.translatable("cobblemarket.gui.filter_any"),
            { selectCategory(null) },
            tooltip = Text.translatable("cobblemarket.gui.filter_any")
        )
        addDrawableChild(anyCell)
        categoryButtons += anyCell
        com.shusheng.cobblemarket.client.ItemCategories.all().forEach { cat ->
            val btn = NineSliceButton(
                cellX0, gridTopY(), cell, cell,
                Text.literal(""),          // 纯图标格：名字走悬停提示
                { selectCategory(cat.id) },
                tooltip = cat.name
            )
            btn.iconStack = cat.icon
            btn.iconStackSize = cellIcon
            addDrawableChild(btn)
            categoryButtons += btn
        }

        // 登记面板内控件：记下基准 y，滚动时按它重定位（见 filterPanelControls 的说明）
        filterPanelControls.clear()
        listOfNotNull(
            shinyButton, genderButton, typeButton, teraButton, abilityButton, natureButton,
            htButton, gmaxButton, resetButton, hpF, atkF, defF, spaF, spdF, speF, sortButton,
            // 物品 tab 那两枚也登记：那块面板**不滚动**，靠 switchTab 把 filterPanelScroll 清零
            // 来保证精灵 tab 的滚动偏移不会顶掉它们（不然切过去会被顶到面板外藏起来）
            // ⚠ 网格**格子**不登记 —— 它们每帧自己定位（见 applyFilterVisibility）
            itemSortButton, itemResetButton, categoryButton
        ).forEach { filterPanelControls += it to it.y }
        ivOpButtons.values.forEach { filterPanelControls += it to it.y }
        ivResetButtons.forEach { filterPanelControls += it to it.y }
        applyFilterVisibility()

        // 不重置 scrollOffset：出价弹窗关闭/resize 重建时保留浏览位置（switchTab 才显式归零）
        requestAuctionList()
        rebuildFiltered()
    }

    // ── 筛选（仅精灵 tab；筛选控件都在**右侧独立面板**里，照精灵市场） ──

    /**
     * 面板内控件的可见性：**面板开着**（且是精灵 tab、没有出价弹窗）才显示。
     *
     * ⚠ 被展开列表盖住的按钮必须 `visible = false`，**不能只靠"垫一块不透明底"**：
     *   原版 `ClickableWidget` 只要 `visible` 就照常响应点击 / 悬停 / 弹自己的 tooltip
     *   （`active = false` 拦不住），浮层下面的按钮会连点带悬停一起生效
     *   （精灵市场 2026-09-23 实测：文字从半透明浮层里透上来、还能点）。
     *   判据一律**读控件自己的 `y`**，不维护第二份坐标表。
     */
    private fun applyFilterVisibility() {
        // ⚠ 动画进行中整块藏起来：面板里的按钮 / 输入框是 MC 控件，塞不进矩阵、不会跟着缩放
        //   —— 不藏的话会看到"面板在缩小、里面的控件纹丝不动"（照精灵市场）
        val animHidden = filterAnim.isActive()
        val panelOn = currentTab == 0 && filterExpanded && bidEntry == null && !animHidden
        val covered = filterListOpen.isNotEmpty() && filterListBottomY > filterListTopY
        /** 某个 `y` 是否落在展开浮层的覆盖范围内（读控件自己的 y，不维护第二份坐标表） */
        fun coveredAt(y: Int?) = covered && y != null && y >= filterListTopY && y < filterListBottomY
        fun show(w: NineSliceButton?) {
            if (w == null) return
            w.visible = panelOn && !coveredAt(w.y)
        }
        show(shinyButton)
        show(genderButton)
        show(typeButton)
        show(teraButton)
        show(gmaxButton)
        show(abilityButton)
        show(natureButton)
        show(htButton)
        show(resetButton)
        show(sortButton)
        // 物品 tab 的面板：排序 + 分类（与上面那组互斥：同一块面板按 tab 二选一）
        val itemPanelOn = currentTab == 1 && filterExpanded && bidEntry == null && !animHidden
        itemSortButton?.visible = itemPanelOn
        itemResetButton?.visible = itemPanelOn
        categoryButton?.visible = itemPanelOn
        // 分类网格的格子：只在网格展开时显示，且**只显示落在可视行里**的那几行（滚出去的、没点开的一律藏）。
        // ⚠ 每帧重定位 —— 窗口尺寸、面板展开状态变了都靠它兜住
        val gridOn = gridShown()
        val selIdx = selectedCategoryIndex()
        categoryButtons.forEachIndexed { i, btn ->
            val row = i / GRID_COLS - categoryScrollRow
            btn.visible = gridOn && row in 0 until gridVisibleRows()
            btn.selectedVisual = i == selIdx
            if (btn.visible) {
                btn.x = gridCellX(i)
                btn.y = gridTopY() + row * (gridCell() + GRID_GAP)
            }
        }
        // ⚠ 展开列表的**浮层按钮**是一组动态创建的控件，不在上面那份点名名单里 —— 单独按面板状态藏。
        //   正常路径下 rebuildFilterList 会把它们 remove 掉，但弹窗（出价等）这类路径不重建列表，这里兜住
        filterOptionButtons.forEach { it.visible = panelOn }
        listOf(hpF, atkF, defF, spaF, spdF, speF).forEachIndexed { i, f ->
            val vis = panelOn && !coveredAt(ivOpButtons[i]?.y)
            f?.visible = vis
            ivOpButtons[i]?.visible = vis
            ivResetButtons.getOrNull(i)?.visible = vis
        }
        // 开关本身只跟 tab 与弹窗走（面板收着的时候它还得在，用来把面板打开）。
        // ⚠ 精灵 / 物品两个 tab 都有面板（内容不同），只有「我的」tab 没有筛选
        filterToggleButton?.visible = currentTab != 2 && bidEntry == null
        // 面板内滚动：按登记的基准 y 重定位，滚出面板范围的控件藏起来（滚轮改了 filterPanelScroll
        // 之后调本函数重排）。⚠ 放在最后 —— 它会覆盖上面 show() 设的 visible
        val panelTop = 4
        val panelBottom = 2 + filterPanelHeight()
        filterPanelControls.forEach { (w, baseY) ->
            w.y = baseY - filterPanelScroll
            if (w.y < panelTop || w.y + w.height > panelBottom) w.visible = false
        }
    }

    /** IV 三态比较按钮（= / ≥ / ≤ 循环；非默认金色高亮），照精灵市场 */
    private fun addIvOpButton(x: Int, y: Int, index: Int) {
        val btn = NineSliceButton(
            x, y, 40, 16,
            Text.literal(ivOpSymbol(ivOps[index])),
            {
                ivOps[index] = (ivOps[index] + 1) % 3
                syncIvOpButtons()
                rebuildFiltered()
                scrollOffset = 0
            },
            textColor = if (ivOps[index] != 0) GOLD_COLOR else 0xFFFFFF
        )
        ivOpButtons[index] = btn
        addDrawableChild(btn)
    }

    private fun ivOpSymbol(op: Int) = if (op == 1) "≥" else if (op == 2) "≤" else "="

    private fun syncIvOpButtons() {
        ivOpButtons.forEach { (i, btn) ->
            btn.message = Text.literal(ivOpSymbol(ivOps[i]))
            btn.textColor = if (ivOps[i] != 0) GOLD_COLOR else 0xFFFFFF
        }
    }

    /** IV 单框重置 ↺：只清这一项的输入框与值（不必去点整体重置把六项全清掉），照精灵市场 */
    private fun addIvResetButton(x: Int, y: Int, index: Int) {
        val btn = NineSliceButton(
            x, y, 20, 16,
            Text.literal("↺"),
            {
                ivExact[index] = -1
                ivOps[index] = 0
                listOf(hpF, atkF, defF, spaF, spdF, speF)[index]?.text = ""
                syncIvOpButtons()
                rebuildFiltered()
                scrollOffset = 0
            },
            tooltip = Text.translatable("cobblemarket.gui.reset")
        )
        ivResetButtons += btn
        addDrawableChild(btn)
    }

    /** IV 输入框 → [ivExact] 同步；返回是否有变化（变化时调用方重建过滤缓存） */
    private fun syncIvFields(): Boolean {
        val fields = arrayOf(hpF, atkF, defF, spaF, spdF, speF)
        var changed = false
        for (i in 0..5) {
            val raw = fields[i]?.text ?: ""
            val digits = raw.filter { it.isDigit() }.take(2)
            val iv = if (digits.isEmpty()) -1 else digits.toIntOrNull()?.coerceIn(0, 31) ?: -1
            if (digits != raw) fields[i]?.text = if (iv <= 0) "" else iv.toString()
            if (ivExact[i] != iv) changed = true
            ivExact[i] = iv
        }
        return changed
    }

    /**
     * IV 匹配（本地过滤版）：0 = 等于，1 = 大于等于，2 = 小于等于。
     * ⚠ 按**有效值**匹配：特训项用特训值、未特训用真实值（原生 31 与训练 31 搜 31 都命中），同精灵市场。
     */
    private fun ivMatchEntry(d: Map<String, String>, statKey: String, htKey: String, op: Int, want: Int): Boolean {
        if (want < 0) return true
        val real = d[statKey]?.toIntOrNull() ?: 0
        val ht = d[htKey]?.toIntOrNull() ?: -1
        val eff = if (ht >= 0) ht else real
        return when (op) {
            1 -> eff >= want
            2 -> eff <= want
            else -> eff == want
        }
    }

    /** 「筛选」开关：**只切面板可见性，不重建界面**（重建会清空精灵图标的跨帧动画状态） */
    private fun toggleFilters() {
        filterExpanded = !filterExpanded
        filterAnim.start(filterExpanded)
        if (!filterExpanded) {
            // 收起时顺手把展开列表收掉：浮层按钮会被重建/隐藏弄成"状态与控件不一致"
            filterListOpen = ""
            filterListScroll = 0
        }
        updateFilterToggleVisual()
        rebuildFilterList()
        applyFilterVisibility()
    }

    /** 开关按钮的外观（图标 / 选中态 / 悬停提示）随 [filterExpanded] 更新 —— 不重建就得手动更一次 */
    private fun updateFilterToggleVisual() {
        val b = filterToggleButton ?: return
        b.iconLeft = Identifier.of("cobblemarket",
            if (filterExpanded) "textures/gui/button/filter.png" else "textures/gui/button/filter_close.png")
        b.selectedVisual = filterExpanded
        b.setTooltip(Tooltip.of(Text.translatable(
            if (filterExpanded) "cobblemarket.gui.filter_collapse" else "cobblemarket.gui.filter_expand")))
    }

    private fun updateGenderButton() {
        val g = genderButton ?: return
        g.iconLeft = if (genderFilter == "FEMALE") GENDER_ICON_FEMALE else GENDER_ICON_MALE
        g.iconLeft2 = if (genderFilter.isEmpty()) GENDER_ICON_FEMALE else null
    }

    private fun cycleGender() {
        genderFilter = when (genderFilter) {
            "" -> "MALE"
            "MALE" -> "FEMALE"
            else -> ""
        }
        updateGenderButton()
        rebuildFiltered()
        scrollOffset = 0
        hoveredRow = -1
        rebuildBidButtons()
    }

    private fun toggleShiny() {
        shinyOnly = !shinyOnly
        shinyButton?.setMessage(Text.literal(if (shinyOnly) "★" else "☆"))
        shinyButton?.textColor = if (shinyOnly) GOLD_COLOR else 0xFFFFFF
        rebuildFiltered()
        scrollOffset = 0
        hoveredRow = -1
        rebuildBidButtons()
    }

    /**
     * 重置全部筛选（筛选行右端的 ↺ 按钮）。
     *
     * ⚠ 走**整界面重建**而不是逐个 `setMessage` / `textColor`：八个筛选控件（公母 / 属性 / 太晶 /
     *   特性 / 性格 / 超极巨化 / 闪光 / 特训）的文字、颜色、图标状态各不相同，逐个还原太容易漏；重建一次全都回初始态
     *   （与创建拍卖界面的 [AuctionCreateScreen.resetFilters] 同一做法）。
     * ⚠ 不清搜索框：重置的是**筛选条件**，搜索词是玩家自己敲的、保留更符合预期。
     */
    private fun resetFilters() {
        shinyOnly = false
        genderFilter = ""
        typeFilter = ""
        teraFilter = ""
        gmaxFilter = 0
        abilityFilter = ""
        natureFilter = ""
        htFilter = 0
        // 排序也算「筛选态」的一部分（照精灵市场 resetFilters）——
        // 下面 clearChildren + init 会带着新状态重建两枚排序按钮，文案自动回到「最新」
        // ⚠ 排序照旧清（它是**三 tab 通用**的同一个状态，且本面板自己就有一枚排序按钮 ⇒ 算"自己面板里的项"）
        sortMode = "NEWEST"
        // ⚠ **不清「分类」**：那是**物品 tab 面板**里的筛选，本面板（精灵）没有这个控件 ——
        //   跨 tab 替另一个面板重置，正是用户 2026-10-03 那条规矩的反面
        //   （「物品 tab 的重置只重置物品的、别动精灵的」⇒ 对称地，精灵的重置也别动物品的）。
        //   物品侧要清，去物品 tab 点它自己那枚 ↺
        filterListOpen = ""
        filterListScroll = 0
        filterListTopY = 0
        filterListBottomY = 0
        filterPanelScroll = 0
        // IV 六项（输入框由下面的重建清空）
        ivExact.fill(-1)
        for (i in 0..5) ivOps[i] = 0
        scrollOffset = 0
        hoveredRow = -1
        clearChildren()
        init()
    }

    /** 面板内按钮的内容宽（面板宽减两侧各 4）—— 与 init 里的 `fw` 同源，别各写一份 */
    private fun filterPanelBtnW() = MarketPanelBackground.filterWidth(width) - 8

    /**
     * 属性按钮文字 =「属性：」+ 各属性名 —— **每段属性名自己带属性色**：「属性：」前缀与 `+`
     * 都是陪衬文字不设色（CLAUDE.md：带色的文字不能当父节点）。最多 2 个，顺序 = 玩家点击顺序。
     *
     * ⚠ 这里**不走 [filterButtonText]**：那个函数按 `value.string` 截断，会把分段样式整段丢掉。
     *   宽度也不必截断 —— 英文最坏 `Type: Fighting+Electric` = 138px，最窄一档按钮内容宽 140px。
     */
    private fun typeButtonText(): Text {
        val picked = TypeFilter.keys(typeFilter)
        val out = Text.translatable("cobblemarket.gui.type")
        if (picked.isEmpty()) return out.append(Text.translatable("cobblemarket.gui.filter_any"))
        picked.forEachIndexed { i, k ->
            if (i > 0) out.append(Text.literal("+"))
            out.append(Text.translatable("cobblemon.type.$k")
                .setStyle(net.minecraft.text.Style.EMPTY.withColor(typeColor(k))))
        }
        return out
    }

    /**
     * 太晶属性：与「属性」同一套候选列表（18 属性 + 不限），颜色同样按属性上色。
     * ⚠ [teraFilter] 存的是**完整词条 key**（`cobblemon.type.fire`），不是属性筛选那种裸 key ——
     *   比对的那一侧 `d["teraType"]` 是 `PokemonTera.resolve` / 上架快照给的完整 key，用裸 key 会恒不匹配。
     */
    private fun teraButtonText(): Text {
        val any = teraFilter.isEmpty()
        val label = if (any) Text.translatable("cobblemarket.gui.filter_any")
            else Text.translatable(teraFilter)
        return filterButtonText("cobblemarket.gui.tera", label, if (any) null else typeColor(teraFilter))
    }

    /** 超极巨化：0 = 不限（只显示标签）、1 = 仅超极巨、2 = 仅非超极巨 */
    private fun gmaxButtonText(): Text {
        val label = when (gmaxFilter) {
            1 -> Text.translatable("cobblemarket.gui.filter_yes")
            2 -> Text.translatable("cobblemarket.gui.filter_no")
            else -> Text.translatable("cobblemarket.gui.filter_any")
        }
        return filterButtonText("cobblemarket.gui.gmax", label, if (gmaxFilter == 0) null else GOLD_COLOR)
    }

    private fun toggleGmax() {
        gmaxFilter = (gmaxFilter + 1) % 3
        gmaxButton?.setMessage(gmaxButtonText())
        gmaxButton?.textColor = UNSET_FILTER_COLOR   // 颜色由「值」自己带
        rebuildFiltered()
        scrollOffset = 0
        hoveredRow = -1
        rebuildBidButtons()
    }

    private fun abilityButtonText(): Text {
        val any = abilityFilter.isEmpty()
        val label = if (any) Text.translatable("cobblemarket.gui.filter_any")
            else Text.translatable(abilityFilter)
        return filterButtonText("cobblemarket.buy_order.ability_label", label, if (any) null else GOLD_COLOR)
    }

    private fun natureButtonText(): Text {
        val any = natureFilter.isEmpty()
        val label = if (any) Text.translatable("cobblemarket.gui.filter_any")
            else Text.translatable(natureFilter)
        return filterButtonText("cobblemarket.buy_order.nature_label", label, if (any) null else GOLD_COLOR)
    }

    /**
     * 筛选按钮文字 =「标签 + 值」（「特性：静电」/「特性：任意」）—— **与精灵市场同一口径**。
     *
     * ⚠ 一度为了把三枚按钮塞进主面板同一行、去掉了前缀（未选中只显示「特性」）；
     *   搬进右侧面板后按钮各占整行、宽度不再紧张 ⇒ 前缀回来（2026-09-23 用户定：
     *   三个界面的筛选按钮必须是同一种观感）。
     * ⚠ 值超宽时按按钮宽截断（两侧各留 4px）。**不需要悬停提示**：展开列表里的选项是整行宽，
     *   玩家展开时就能看到完整名字、选之前已经知道是什么。
     *
     * ⚠ **颜色只上在「值」上，前缀是陪衬文字不设色**（用户 2026-09-28 实测报的：原来整段染成属性色，
     *   连「属性：」这几个字都跟着变色）。走的是 CLAUDE.md 那条规矩：带色的文字不能当父节点 ——
     *   前缀（无色）当父、把颜色设在**值**自己的样式上，前缀就吃按钮的默认白字。
     *   ⚠ 同时按钮的 `textColor` 必须留**白色**：那是"整段默认色"，设成属性色会把前缀又染一遍。
     */
    private fun filterButtonText(labelKey: String, value: Text, valueColor: Int? = null): Text {
        val prefix = Text.translatable(labelKey)
        val shown = Text.literal(
            TextUtil.truncateString(value.string, filterPanelBtnW() - 8 - textRenderer.getWidth(prefix)))
        val valueText = if (valueColor != null)
            shown.setStyle(net.minecraft.text.Style.EMPTY.withColor(valueColor))
        else shown
        return prefix.append(valueText)
    }

    private val typeOptions = listOf("normal","fire","water","electric","grass","ice","fighting","poison","ground","flying",
        "psychic","bug","rock","ghost","dragon","dark","steel","fairy")

    private val natureOptions: List<Pair<String, String>> by lazy {
        com.cobblemon.mod.common.api.pokemon.Natures.all().map { n ->
            val key = "cobblemon.nature.${n.name.path}"
            val t = Text.translatable(key).string
            key to (if (t == key) n.displayName else t)
        }
    }

    private fun toggleFilterList(kind: String) {
        filterListOpen = if (filterListOpen == kind) "" else kind
        filterListScroll = 0
        rebuildFilterList()
    }

    private fun rebuildFilterList() {
        filterOptionButtons.forEach { remove(it) }
        filterOptionButtons.clear()
        if (filterListOpen.isEmpty()) {
            // 收起：浮层范围归零，被盖住的按钮立刻回来
            filterListTopY = 0
            filterListBottomY = 0
            applyFilterVisibility()
            return
        }
        val options: List<Pair<String, String>> = when (filterListOpen) {
            "type" -> listOf("" to "") + typeOptions.map { it to "cobblemon.type.$it" }
            // 太晶与属性共用同一份候选（18 属性 + 不限）；
            // ⚠ 太晶这份的 key 是**完整词条 key**（比对那一侧就是完整 key），属性那份是裸 key
            "tera" -> listOf("" to "") + typeOptions.map { "cobblemon.type.$it" to "cobblemon.type.$it" }
            "ability" -> listOf("" to "") + abilityOptions
            "nature" -> listOf("" to "") + natureOptions
            else -> emptyList()
        }
        // 浮层画在**被点按钮的正下方**（会盖住它下面那几个按钮，收起就回来）——
        // 右侧面板里只有筛选控件、没有列表行，所以"盖住几个按钮"远比原来"盖住列表行"可接受
        // （原来那套「被盖住的行不渲染 / 不算悬停 / 隐藏下层控件 / 点击排除」的补丁因此整个删掉）。
        // ⚠ 读控件自己的 `y`，不再维护第二份坐标表 —— 三处坐标各写一遍正是"展开列表飘位置"的来源
        // ⚠ 别写显式类型 `NineSliceButton?`：那样 `?: return` 之后 Kotlin 不把它当非空（声明类型仍是可空），
        //   `sourceBtn.y` 会报 "Only safe calls are allowed"（精灵市场同一处踩过）
        val sourceBtn = when (filterListOpen) {
            "type" -> typeButton
            "tera" -> teraButton
            "ability" -> abilityButton
            "nature" -> natureButton
            else -> null
        } ?: return
        val fx = MarketPanelBackground.filterLeft(width) + 4
        val fw = MarketPanelBackground.filterWidth(width) - 8
        val listTop = sourceBtn.y + 22
        // 面板底边往下就没地方了，自动限制行数（小屏 / GUI 缩放自动档）
        val maxRows = minOf(MAX_FILTER_LIST_ROWS, maxOf(1, (height - 32 - listTop) / 14))
        filterListTopY = listTop
        filterListBottomY = listTop + minOf(options.size - filterListScroll, maxRows) * 14
        options.drop(filterListScroll).take(maxRows).forEachIndexed { i, (key, label) ->
            val display = if (key.isEmpty()) Text.translatable("cobblemarket.gui.filter_any").string
                else Text.translatable(label).string.let { t -> if (t == label) label else t }
            val btn = NineSliceButton(
                fx, listTop + i * 14, fw, 14,
                Text.literal(TextUtil.truncateString(display, 260)),
                { selectFilterOption(filterListOpen, key) },
                // 属性 / 太晶选项文字用对应属性色（两份列表共用同一套候选）。
                // ⚠ 两种 key 形式都喂给 typeColor：属性是裸 key、太晶是完整词条 key，
                //   它内部走 `substringAfterLast(".")`，两种都能取到属性名
                if ((filterListOpen == "type" || filterListOpen == "tera") && key.isNotEmpty())
                    typeColor(key) else 0xFFFFFF
            )
            // 选中项靠**按钮自己的选中态**（背景第三段）表达，不再在文字前加 `● `
            // （用户 2026-09-28：按钮已经有选中态了，再用圆圈是同一件事的两套表达）
            btn.selectedVisual = isFilterSelected(filterListOpen, key)
            filterOptionButtons.add(btn)
            addDrawableChild(btn)
        }
        // 浮层铺好后，被它盖住的面板按钮藏起来（读各自的 y，见 applyFilterVisibility）
        applyFilterVisibility()
    }

    private fun isFilterSelected(kind: String, key: String): Boolean = when (kind) {
        // ⚠ 属性是**多选**（最多 2 个）⇒ 选中态要问"在不在已选集合里"，不是 `==`
        "type" -> key.isNotEmpty() && key in TypeFilter.keys(typeFilter)
        "tera" -> key.isNotEmpty() && key == teraFilter
        "ability" -> key.isNotEmpty() && key == abilityFilter
        "nature" -> key.isNotEmpty() && key == natureFilter
        else -> false
    }

    private fun selectFilterOption(kind: String, key: String) {
        when (kind) {
            "type" -> {
                // 多选切换：已选 → 取消；未选 → 加上；**已满 2 个再点第 3 个 → 失败音、不改状态**
                val picked = TypeFilter.toggle(TypeFilter.keys(typeFilter), key)
                if (picked == null) playFailSound() else typeFilter = TypeFilter.join(picked)
                typeButton?.setMessage(typeButtonText())
                typeButton?.textColor = UNSET_FILTER_COLOR   // 颜色由「值」自己带
            }
            "tera" -> {
                teraFilter = key
                teraButton?.setMessage(teraButtonText())
                teraButton?.textColor = UNSET_FILTER_COLOR   // 颜色由「值」自己带
            }
            "ability" -> {
                abilityFilter = key
                abilityButton?.setMessage(abilityButtonText())
                abilityButton?.textColor = UNSET_FILTER_COLOR   // 颜色由「值」自己带
            }
            "nature" -> {
                natureFilter = key
                natureButton?.setMessage(natureButtonText())
                natureButton?.textColor = UNSET_FILTER_COLOR   // 颜色由「值」自己带
            }
        }
        // ⚠ **属性是多选**（最多 2 个）⇒ 选中 / 取消都**不关浮层**（选完第一个窗就没了的话没法接着选第二个）。
        //   收起仍靠再点一下「属性」按钮（[toggleFilterList]）。`rebuildFilterList()` 照调：刷新选中态高亮
        if (kind != "type") filterListOpen = ""
        rebuildFilterList()
        rebuildFiltered()
        scrollOffset = 0
        hoveredRow = -1
        rebuildBidButtons()
    }

    /** 搜索框物种解析 → 特性筛选选项；物种变化时重置失效选择 */
    private fun updateAbilityOptions(text: String) {
        val trimmed = text.trim()
        val species = if (trimmed.isEmpty()) null else {
            if (trimmed.contains(":")) {
                Identifier.tryParse(trimmed)?.let { PokemonSpecies.getByIdentifier(it) }
            } else {
                val byName = try { PokemonSpecies.getByName(trimmed) } catch (_: Exception) { null }
                // 精确优先：中文名互为子串时别让「鬼斯」被「鬼斯通」截胡（见 SpeciesText）
                byName ?: com.shusheng.cobblemarket.util.SpeciesText.candidatesByNameOrId(trimmed).firstOrNull()
            }
        }
        abilityOptions = species?.abilities?.map { pa ->
            val key = "cobblemon.ability.${pa.template.name}"
            val t = Text.translatable(key).string
            key to (if (t == key) pa.template.displayName else t)
        } ?: emptyList()
        if (abilityFilter.isNotEmpty() && abilityOptions.none { it.first == abilityFilter }) {
            abilityFilter = ""
            abilityButton?.setMessage(abilityButtonText())
            abilityButton?.textColor = 0xFFFFFF
        }
    }

    /** 当前可用的 tab（真实索引, 词条）：我的始终在；精灵 / 物品按分项开关显示或隐藏 */
    private fun availableTabs(): List<Pair<Int, String>> = buildList {
        add(2 to "cobblemarket.auction.tab_mine")
        if (com.shusheng.cobblemarket.client.MarketStateCache.auctionPokemonEnabled) {
            add(0 to "cobblemarket.auction.tab_pokemon")
        }
        if (com.shusheng.cobblemarket.client.MarketStateCache.auctionItemEnabled) {
            add(1 to "cobblemarket.auction.tab_item")
        }
    }

    private fun updateTabButtons() {
        // 与 init 共用 [availableTabs]：显示顺序 我的 | 精灵 | 物品（被关闭的类型不出现）
        val tabs = availableTabs()
        tabButtons.forEachIndexed { i, btn ->
            val (tabIndex, key) = tabs.getOrNull(i) ?: return@forEachIndexed
            btn.setMessage(Text.literal(Text.translatable(key).string))
            // 选中的 tab 靠**按钮自己的选中态**（背景第三段）表达，不再在文字前加 `● `
            btn.selectedVisual = currentTab == tabIndex
        }
    }

    private fun switchTab(tab: Int) {
        currentTab = tab
        searchField?.text = ""
        updateSearchPlaceholder()
        scrollOffset = 0
        hoveredRow = -1
        filterListOpen = ""
        rebuildFilterList()
        // 面板内滚动偏移**跨 tab 无意义**（物品 tab 的面板根本不滚动）——
        // 不清零的话，切到物品 tab 时那枚排序按钮会被精灵 tab 残留的偏移顶出面板、连带藏起来。
        // 与上面 `scrollOffset = 0`（主列表滚动也归零）同一口径
        filterPanelScroll = 0
        updateTabButtons()
        // 「我的」tab 没有上架入口
        createButton?.visible = currentTab != 2
        // 搜索框与小手的位置**不再随 tab 变**（2026-09-29 用户拍板，推翻 2026-09-21 那套）：
        // 三个 tab 一律「右手边留 108px」、小手距面板右缘 104 —— 这样切 tab 时按钮不会左右跳。
        // 幂等重设一次：init 按当时的屏幕尺寸算过，resize 后重跑 init 会重建，这里兜个底
        searchField?.setWidth(panelWidth - 108)
        createButton?.setX(width / 2 - panelWidth / 2 + panelWidth - 104)
        // 筛选面板与「筛选」开关：精灵 / 物品两个 tab 都有（内容不同），「我的」tab 没有（里面判 currentTab）
        applyFilterVisibility()
        rebuildFiltered()
        rebuildBidButtons()
    }

    // 搜索框占位符随 tab 切换：精灵 = 宝可梦名称...，物品 = 搜索物品，我的（精灵+物品混合）= 通用提示
    // 抽成函数是因为 init() 也要调：resize 与「进创建界面再返回」都会重跑 init，写死会退回精灵提示
    private fun updateSearchPlaceholder() {
        searchField?.setPlaceholder(Text.translatable(
            when (currentTab) {
                0 -> "cobblemarket.gui.search_placeholder"
                1 -> "cobblemarket.item.search"
                else -> "cobblemarket.auction.search_any"
            }
        ).formatted(Formatting.GRAY))
    }

    private fun htButtonText(): Text = Text.translatable(when (htFilter) {
        0 -> "cobblemarket.gui.filter_ht_any"
        1 -> "cobblemarket.gui.filter_ht_on"
        else -> "cobblemarket.gui.filter_ht_off"
    })

    private fun toggleHtFilter() {
        // 循环顺序：不限(0) → 不含特训(2) → 仅特训(1) → 不限
        htFilter = when (htFilter) {
            0 -> 2
            2 -> 1
            else -> 0
        }
        htButton?.setMessage(htButtonText())
        // 筛选生效 = 金色，不限 = 白色（与闪光按钮一致）
        htButton?.textColor = if (htFilter != 0) GOLD_COLOR else 0xFFFFFF
        rebuildFiltered()
        scrollOffset = 0
        hoveredRow = -1
        rebuildBidButtons()
    }

    // ── 数据接收 ──

    fun onAuctionList(payload: AuctionListDataPayload) {
        // 结算中的条目保留到动画结束（服务端全量已不含它们），其余以服务端为准
        val settling = entries.filter { it.id in settlingUntil }
        entries = payload.entries + settling.filter { s -> payload.entries.none { it.id == s.id } }
        loadState.markLoaded()
        rebuildFiltered()
        cacheIcons()
        scrollOffset = scrollOffset.coerceIn(0, maxOf(0, displayCount() - getMaxVisibleRows()))
        rebuildBidButtons()
        tryLocateInitialBid(allowSwitch = true)
    }

    /**
     * 聊天点击直达：列表数据就绪后定位拍品并弹其出价弹窗；
     * 自己发布的拍品不弹（与界面内行为一致：卖家行不生成出价按钮）。
     *
     * [allowSwitch] 只在**服务端全量列表**到达时为 true：通知里带了币种（正常情况）一次就命中；
     * 万一没带或对不上，就换另一种币种再找一次，仍然没有才放弃 —— 否则 RP 拍卖点了毫无反应。
     * 增量事件不能触发切换与放弃（等待另一种币种列表的途中飘进来一条事件就会把定位搅黄）。
     */
    private fun tryLocateInitialBid(allowSwitch: Boolean = false) {
        val id = pendingBidLocate ?: return
        entries.find { it.id == id }?.let { e ->
            pendingBidLocate = null
            // ⚠ **先切到这个拍品所属的页签**：物品拍品却停在精灵页，玩家会以为点错了
            //   （2026-09-29 用户从聊天点自己的大师球拍卖报出）。⚠ 自己挂的拍品**不弹窗**
            //   （与界面内行为一致），那时页签就是唯一的落地反馈 —— 更不能漏。
            //   ⚠ 用 `!= "POKEMON"` 而不是 `== "ITEM"`：非精灵即物品，将来扩类型也不至于落空
            val tab = if (e.type == "POKEMON") 0 else 1
            if (currentTab != tab) switchTab(tab)
            if (!isMine(e)) openBidDialog(e)
            return
        }
        if (!allowSwitch) return
        // 播报带了币种（正常情况）→ 服务端权威值，不再换着找：找不到就是这场拍卖已经结束了
        if (initialCurrency != null) {
            pendingBidLocate = null
            return
        }
        if (!bidLocateSwitched) {
            bidLocateSwitched = true
            onCurrencyClick()
        } else {
            pendingBidLocate = null
        }
    }

    fun onAuctionEvent(payload: AuctionEventPayload) {
        when (payload.event) {
            "NEW" -> payload.entry?.let { e ->
                // 最新的在最上面（与服务端列表倒序一致）
                if (entries.none { it.id == e.id }) entries = listOf(e) + entries
            }
            "BID" -> payload.entry?.let { e ->
                entries = entries.map { if (it.id == e.id) e else it }
                // 出价弹窗同步最新数据（他人出价后弹窗内价格/预填不过期）；
                // 玩家已开始输入时不再覆盖（bidEdited 由 changedListener 置位），保护输入内容
                if (bidEntry?.id == e.id) {
                    bidEntry = e
                    if (!bidEdited) {
                        val minValid = if (e.currentPrice > 0)
                            (e.currentPrice.toLong() + e.minIncrement).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        else e.startingPrice
                        bidField?.text = minValid.toString()
                    }
                }
            }
            "SETTLED" -> payload.entry?.let { e ->
                // 延迟移除：保留 1.5 秒显示「结算中」+ 落槌动画，期间出价按钮不生成
                settlingUntil[e.id] = System.currentTimeMillis() + 1500
                // 拍卖已结束，出价弹窗正开着这一条就主动关掉 —— 否则玩家会一直停在一条
                // 已结算的拍卖上（列表 1.5 秒后就把条目移走了，弹窗却没人关）。
                // ⚠ **必须先登记起点再关**：中标的话庆祝包稍后才到，那时弹窗早没了、
                //   bidDialogIconOrigin() 返回 null，动画会平白退化成「从屏幕上方掉落」。
                //   登记走的是全局 pendingOrigin（带 3 秒过期），没中标也不会留脏值。
                //   （物品拍卖不必管这条：那种弹窗的 bidDialogIconOrigin 恒为 null —— 它只在精灵分支里赋值，
                //     所以这个 ?.let 直接空过，不会留下「物品图标位置」的脏起点）
                if (bidEntry?.id == e.id) {
                    // 精灵 / 物品各登记各的 —— 只有对应类型那个字段才有值（另一边恒为 null）。
                    // 精灵这条走 getter：它内部按 bidRenderable 兜底（物品拍卖时恒返回 null），
                    // 免得用到上一只精灵遗留的旧坐标。
                    bidDialogIconOrigin()?.let(PokemonCelebrationAnimation::setPendingOrigin)
                    bidDialogItemIconOrigin?.let(ItemCelebrationAnimation::setPendingOrigin)
                    closeBidDialog()
                }
            }
            "CANCELLED" -> payload.entry?.let { e ->
                // 强制下架：立即从列表移除（不播落槌动画），settlingUntil 清理防残留
                entries = entries.filterNot { it.id == e.id }
                settlingUntil.remove(e.id)
                // 同理：拍品都被下架了，开着的出价弹窗一并关掉
                if (bidEntry?.id == e.id) closeBidDialog()
            }
        }
        rebuildFiltered()
        cacheIcons()
        scrollOffset = scrollOffset.coerceIn(0, maxOf(0, displayCount() - getMaxVisibleRows()))
        rebuildBidButtons()
        tryLocateInitialBid()
    }

    /** 出价弹窗是否打开（供全局音效判断：出价成功不播 result_success，避免与金币声叠音） */
    fun isBidDialogOpen(): Boolean = bidEntry != null

    // 锤子图标敲击动画：拍卖 id → 敲击状态结束时间戳（警告声/落槌到达时设置，行渲染读取）
    private val hammerHitUntil = mutableMapOf<java.util.UUID, Long>()

    /** 警告声到达：对应拍卖行的锤子图标切换敲击状态约 0.3 秒 */
    fun onWarnSound(auctionId: java.util.UUID, knock: Int) {
        hammerHitUntil[auctionId] = System.currentTimeMillis() + 300
    }

    /** 落槌到达：对应拍卖行的锤子图标敲击一下（结算中条目延迟移除期间可见） */
    fun onSettleSound(auctionId: java.util.UUID) {
        hammerHitUntil[auctionId] = System.currentTimeMillis() + 300
    }

    // 结算中条目：SETTLED 事件后保留 1.5 秒（显示「结算中」+ 落槌动画），过期后移除
    private val settlingUntil = mutableMapOf<java.util.UUID, Long>()

    fun onMarketResult(payload: MarketResultPayload) {
        if (payload.success) {
            // 出价成功：**不关弹窗** —— 竞拍是连续动作，多人互相加价时每次关窗太反直觉。
            // 弹窗里的当前价/出价次数/领先者/倒计时都是每帧从 bidEntry 读的，
            // 而 "BID" 广播事件会把 bidEntry 换成最新条目，所以留着就会实时刷新。
            // 只把 bidEdited 放掉：否则输入框停在刚提交的旧金额上，再点一次必然报错；
            // 放掉后 BID 事件会预填下一档最小加价（玩家手动改过时那套保护仍在，只是这次算「已成交」）
            if (bidEntry != null) bidEdited = false
            // 结果同步发聊天框（与上架界面一致）
            client?.player?.sendMessage(payload.message.copy().formatted(Formatting.GREEN), false)
        } else {
            client?.player?.sendMessage(payload.message.copy().formatted(Formatting.RED), false)
            // 拍卖已结算（条目从列表消失）时自动关闭出价弹窗，避免停在已不存在的拍卖上
            if (bidEntry?.id?.let { id -> entries.none { it.id == id } } == true) {
                closeBidDialog()
            }
        }
        resultMsg = payload.message.string
        resultUntil = System.currentTimeMillis() + 3000
    }

    // ── 过滤 ──

    private fun myUuid() = client?.player?.uuid

    private fun filtered(): List<AuctionEntry> = filteredCache

    /** 排序按钮的文案（两枚共用；`cobblemarket.gui.sort` = 「排序： %s」/ "Sort: %s"） */
    private fun sortDisplay(): String = when (sortMode) {
        "PRICE_ASC" -> "cobblemarket.sort.price_asc"
        "PRICE_DESC" -> "cobblemarket.sort.price_desc"
        "ENDING_SOON" -> "cobblemarket.sort.ending_soon"
        else -> "cobblemarket.sort.newest"
    }

    /**
     * 排序循环：最新 → 价格 ↑ → 价格 ↓ → 即将结束 → 最新。
     *
     * ⚠ 两枚按钮（精灵 tab 第一行那枚 + 物品 tab 面板那枚）是**同一个状态**，要一起更新文案；
     * ⚠ 改排序 = 列表顺序变了 ⇒ 与其余筛选路径一样把 `scrollOffset` 归零并重建出价按钮
     *   （行号 → 条目 的映射跟着变，不重建会点错行）。
     */
    private fun cycleSort() {
        sortMode = when (sortMode) {
            "NEWEST" -> "PRICE_ASC"
            "PRICE_ASC" -> "PRICE_DESC"
            "PRICE_DESC" -> "ENDING_SOON"
            else -> "NEWEST"
        }
        val label = Text.translatable("cobblemarket.gui.sort", Text.translatable(sortDisplay()))
        sortButton?.message = label
        itemSortButton?.message = label
        rebuildFiltered()
        scrollOffset = 0
        rebuildBidButtons()
    }

    /**
     * 排序用的**显示价**：有人出价就是当前价、没人出价就是起拍价 ——
     * 与行内 / 悬停窗的显示口径**完全一致**（那两处也是这个式子），
     * 免得出现「界面上显示 500 却排在 100 后面」。
     */
    private fun effectivePrice(e: AuctionEntry): Int =
        if (e.currentPrice > 0) e.currentPrice else e.startingPrice

    /** 数据/搜索/筛选任一变化时重建过滤缓存（排序只在这里做一次，render 每帧只读） */
    private fun rebuildFiltered() {
        val query = searchField?.text?.trim()?.takeIf { it.isNotEmpty() }
        // 「分类」筛的物品集合：**每次重建只查一次**（ItemCategoryIndex 自带缓存；别在下面的
        // 过滤 lambda 里逐条目调 —— 那会每条目都走一遍缓存查找 + client.world 取值）
        // ⚠ 返回 null（没选分类 / 分类未知）⇒ 不筛；返回**空集**（该分类构建失败）⇒ 筛不出东西，
        //   与物品市场服务端同一口径（那边也是空集进缓存）
        val categoryIds = categoryItemIds()
        filteredCache = entries.filter { entry ->
            // 币种先行：服务端列表已按币种过滤，但**增量事件（NEW/BID/SETTLED）是全币种广播**的，
            // 不在这里再筛一道，别的币种的拍卖就会飘进当前列表
            if (entry.isPoints != (currency == MarketCurrency.POINTS)) return@filter false
            val inTab = when (currentTab) {
                0 -> entry.type == "POKEMON"
                1 -> entry.type == "ITEM"
                else -> {
                    val me = myUuid()
                    entry.sellerUuid == me || entry.currentBidderUuid == me
                }
            }
            if (!inTab) return@filter false
            // 「分类」筛选（创造模式物品分类，2026-10-03 二期）：**只筛物品条目**
            //（精灵的 `species` 是翻译 key，不是物品 ID）。⚠ 拍卖列表是**客户端本地筛**的
            // ⇒ 集合在客户端算（复用物品市场的 `ItemCategoryIndex`，带缓存）；取不到就按"不限"
            if (categoryIds != null && entry.type == "ITEM" && entry.species !in categoryIds) return@filter false
            // 特训筛选三态：六项特训值（-1 = 未特训）任一 >= 0 即有特训
            if (htFilter != 0 && entry.type == "POKEMON") {
                val d = entry.extraData
                val hasHt = (d["htHp"]?.toIntOrNull() ?: -1) >= 0 || (d["htAtk"]?.toIntOrNull() ?: -1) >= 0 ||
                    (d["htDef"]?.toIntOrNull() ?: -1) >= 0 || (d["htSpAtk"]?.toIntOrNull() ?: -1) >= 0 ||
                    (d["htSpDef"]?.toIntOrNull() ?: -1) >= 0 || (d["htSpd"]?.toIntOrNull() ?: -1) >= 0
                if (htFilter == 1 && !hasHt) return@filter false
                if (htFilter == 2 && hasHt) return@filter false
            }
            // IV 六项：按**有效值**匹配（特训项用特训值、未特训用真实值），与精灵市场同一口径
            if (entry.type == "POKEMON") {
                val d = entry.extraData
                if (!ivMatchEntry(d, "ivsHp", "htHp", ivOps[0], ivExact[0])) return@filter false
                if (!ivMatchEntry(d, "ivsAtk", "htAtk", ivOps[1], ivExact[1])) return@filter false
                if (!ivMatchEntry(d, "ivsDef", "htDef", ivOps[2], ivExact[2])) return@filter false
                if (!ivMatchEntry(d, "ivsSpAtk", "htSpAtk", ivOps[3], ivExact[3])) return@filter false
                if (!ivMatchEntry(d, "ivsSpDef", "htSpDef", ivOps[4], ivExact[4])) return@filter false
                if (!ivMatchEntry(d, "ivsSpd", "htSpd", ivOps[5], ivExact[5])) return@filter false
            }
            // 筛选（仅精灵 tab 生效）：闪光/性别/属性/太晶/超极巨化/特性/性格（生效性格，不分薄荷）
            if (entry.type == "POKEMON") {
                val d = entry.extraData
                if (shinyOnly && !entry.shiny) return@filter false
                if (genderFilter.isNotEmpty() && d["gender"] != genderFilter) return@filter false
                // 属性：可选 1 个或 2 个（`fire` / `fire|ghost`）——
                // 1 个 = 主属性或副属性命中；2 个 = 主副**集合精确相等**（见 TypeFilter）
                if (typeFilter.isNotEmpty() &&
                    !TypeFilter.matches(d["primaryType"] ?: "", d["secondaryType"] ?: "", typeFilter)) {
                    return@filter false
                }
                // 太晶属性：**精确匹配**（口径与精灵市场一致）。⚠ 拍卖的 extraData 一定有这个键 ——
                //   新拍卖写上架快照，老拍卖由 auctionToEntry 从精灵 NBT 现读（见 PokemonTera.resolve）
                if (teraFilter.isNotEmpty() && d["teraType"]?.equals(teraFilter, ignoreCase = true) != true) {
                    return@filter false
                }
                // 超极巨化：1 = 仅超极巨，2 = 仅非超极巨；缺键一律按"非超极巨"（与市场同一口径）
                if (gmaxFilter != 0) {
                    val gmax = d["gmaxFactor"]?.toBooleanStrictOrNull() ?: false
                    if (gmaxFilter == 1 && !gmax) return@filter false
                    if (gmaxFilter == 2 && gmax) return@filter false
                }
                if (abilityFilter.isNotEmpty() && d["ability"] != abilityFilter) return@filter false
                if (natureFilter.isNotEmpty() && d["nature"] != natureFilter) return@filter false
            }
            query == null || displayName(entry).contains(query, ignoreCase = true) ||
                entry.species.contains(query, ignoreCase = true) || entry.sellerName.contains(query, ignoreCase = true) ||
                // 物品条目走搜索索引（名称/tooltip/TM 招式精确匹配，见 ItemSearchIndex）
                (entry.type == "ITEM" && com.shusheng.cobblemarket.client.ItemSearchIndex.entryMatches(entry.species, entry.renderNbt(), query))
        }
        // 排序（2026-10-03 起可切换，**三个 tab 通用**）：默认「最新」= 原先唯一的行为，逐字节不变
        filteredCache = when (sortMode) {
            // 价格：按**界面上显示的那个价**排（见 [effectivePrice]，与行内 / 悬停窗同源）
            "PRICE_ASC" -> filteredCache.sortedBy { effectivePrice(it) }
            "PRICE_DESC" -> filteredCache.sortedByDescending { effectivePrice(it) }
            // 即将结束：离结束时间最近的排最前
            "ENDING_SOON" -> filteredCache.sortedBy { it.endsAt }
            else -> filteredCache.sortedByDescending { it.createdAt }
        }
        indexedFiltered = filteredCache.map { IndexedValue(entries.indexOf(it), it) }
    }

    private fun displayCount() = filtered().size

    private fun isMine(entry: AuctionEntry): Boolean = entry.sellerUuid == myUuid()

    // ── 图标缓存 ──

    private fun cacheIcons() {
        // ⚠ 按**拍卖 id** 复用已有的动画状态（照精灵市场 `MarketScreen.cacheIcons`）：
        //   `FloatingState` 里存着动画进度与头部跟随的跨帧平滑值，整体丢掉重建会让图标从头播一遍。
        //   ⚠ 拍卖场的「筛选 ↺ 重置」走的是 `clearChildren() + init()` **整界面重建**，重建后重新拉
        //   列表 → 又进这里 —— 不按 id 复用就是「点一次重置、整列表动画重来一遍」
        //   （2026-09-25 用户报；精灵市场早已修好，这里是漏网之鱼）
        val oldStates = iconData.values.mapNotNull { d -> d.listingId?.let { it to d.state } }.toMap()
        iconData.clear()
        rowStacks.clear()
        entries.forEachIndexed { index, entry ->
            if (entry.type != "POKEMON") {
                rowStacks[index] = RowStacks(
                    ballStack = null,
                    heldStack = null,
                    itemStack = iconStackOf(entry.species, entry.renderNbt())
                )
                return@forEachIndexed
            }
            // 携带物同时喂给模型（Cobblemon 会渲染在手上/嘴上）与行内小图标
            val held = heldIconStack(entry.extraData)
            rowStacks[index] = RowStacks(
                ballStack = entry.extraData["ballItem"]?.let { Identifier.tryParse(it)?.let { id -> ItemStack(Registries.ITEM.get(id)) } },
                heldStack = held,
                itemStack = null
            )
            val id = Identifier.tryParse(entry.extraData["speciesId"] ?: "") ?: return@forEachIndexed
            val species = PokemonSpecies.getByIdentifier(id) ?: return@forEachIndexed
            val aspects = (entry.extraData["aspects"] ?: "").split(",").filter { it.isNotEmpty() }.toMutableSet()
            if (entry.shiny && "shiny" !in aspects) aspects.add("shiny")
            iconData[index] = PokemonIconData(
                displayName(entry),
                RenderablePokemon(species, aspects, heldIconStackForModel(entry.extraData)),
                // 同一场拍卖（id 相同）沿用旧的动画状态，只有新出现的拍卖才起一份新的
                oldStates[entry.id] ?: FloatingState(),
                listingId = entry.id
            )
        }
    }

    /** 携带物栈（空气视为无）；缓存供行渲染每帧复用（照精灵市场） */
    private fun renderPokemonIcon(
        context: DrawContext, index: Int, x: Int, y: Int, size: Int, delta: Float = 0f,
        /** 本行是否被悬停（跟左侧大图一起走 walk）。**必须由调用方按行索引算**：
         *  早先用 `IconRegistry.isMouseInRow` 只看纵向，鼠标跑到面板外侧、只要 y 平齐也会触发动画（2026-09-15） */
        preview: Boolean = false
    ) {
        val data = iconData[index] ?: return
        // 动态模式：drawProfilePokemon 内部自会推进 FloatingState（与队伍界面同款），这里只控制是否传 delta；静态保持 0
        val useFloat = com.shusheng.cobblemarket.client.ClientConfig.iconAnimMode ==
            com.shusheng.cobblemarket.client.IconAnimMode.FLOAT
        try {
            PokemonIconRenderer.draw(
                context = context,
                renderable = data.renderable,
                state = data.state,
                x = x, y = y, size = size,
                delta = delta,
                animate = useFloat,
                preview = preview
            )
        } catch (_: Exception) {
        }
        // 图鉴状态角标（**左上角**，与小锁同位置 / 同尺寸）：已捕捉 / 已遇见，没遇到过不画。
        // 判据按**物种**取客户端图鉴的最高等级（任意形态捕捉过 = 已捕捉）—— 纯客户端数据、无网络包。
        // ⚠ 与右上角「非法」印章各占一角，互不遮挡；锁只出现在「选精灵去卖」那两屏，不会同时出现。
        EntryBadgeRenderer.drawPokedexBadge(
            context,
            CobblemonClient.clientPokedexData.getKnowledgeForSpecies(data.renderable.species.resourceIdentifier),
            x, y, size
        )

        // 「非法」角标：图标**右上角**那枚印章（与小锁镜像对称，见 [EntryBadgeRenderer.drawIllegalBadge]）。
        // ⚠ 下标口径与 [cacheIcons] 一致（那边按 `entries` 的下标建表、调用方传 `origIndex`）
        if (entries.getOrNull(index)?.illegal == true) {
            EntryBadgeRenderer.drawIllegalBadge(context, x, y, size)
        }
        // altfusion 融合证章角标（**右下角**）：拍卖的证章在 extraData["marks"]（逗号分隔）
        if (entries.getOrNull(index)?.let {
                EntryBadgeRenderer.hasAltFusionMarkRaw(it.extraData["marks"].orEmpty())
            } == true
        ) {
            EntryBadgeRenderer.drawAltFusionBadge(context, x, y, size)
        }
        // Fusionmon 融合徽章：左下角（与其它角标各占一角，不重叠）
        if (entries.getOrNull(index)?.let {
                EntryBadgeRenderer.isFusionmonRaw(it.extraData["aspects"])
            } == true
        ) {
            EntryBadgeRenderer.drawFusionmonBadge(context, x, y, size)
        }
    }

    // ── 行按钮 ──

    private fun rebuildBidButtons() {
        bidButtons.forEach { remove(it) }
        bidButtons.clear()
        bidButtonRects.clear()
        // 出价弹窗打开时行按钮保持隐藏：事件触发的重建会把新按钮追加到 children 末尾，
        // 浮在遮罩之上刺穿（筛选浮层已搬进右侧面板、盖不到行按钮了，2026-09-24）
        if (bidEntry != null) return
        val leftX = width / 2 - panelWidth / 2
        val startY = getListStartY()
        filtered().drop(scrollOffset).take(getMaxVisibleRows()).forEachIndexed { i, entry ->
            val y = startY + i * rowHeight
            if (isMine(entry)) return@forEachIndexed
            // 结算中的条目不生成出价按钮（拍卖已结束，延迟移除期间仅展示落槌动画）
            if (entry.id in settlingUntil) return@forEachIndexed
            val btn = NineSliceButton(
                leftX + panelWidth - 50, y + 4, 44, 16,
                Text.translatable("cobblemarket.auction.bid"),
                { openBidDialog(entry) }
            )
            btn.visible = bidEntry == null
            bidButtons.add(btn)
            bidButtonRects[i] = TooltipPlacement.Rect(btn.x, btn.y, btn.width, btn.height)
            addDrawableChild(btn)
        }
    }

    // ── 出价弹窗（照搬确认弹窗模式） ──

    private fun openBidDialog(entry: AuctionEntry) {
        bidEntry = entry
        bidRenderable = null
        // 两个起点都清掉：弹窗可能在精灵拍品 / 物品拍品之间来回换，留着另一边会登记出错误起点
        bidDialogIconOrigin = null
        bidDialogItemIconOrigin = null
        // 弹窗打开时自动叫一声（渲染后延迟再播，理由见 bidCryAt）
        bidCryAt = System.currentTimeMillis() + IconCryClick.AUTO_CRY_DELAY_MS
        searchField?.visible = false
        backButton?.visible = false
        createButton?.visible = false
        // ⚠ 货币按钮也在这份名单里：弹窗打开时下层控件必须全部不可交互，
        //   漏一个就会「弹窗盖着、下面的按钮还能点」（用户实测报过）
        currencyButton?.visible = false
        tabButtons.forEach { it.visible = false }
        rulesButton?.visible = false
        filterListOpen = ""
        // 收起浮层；面板里那批筛选控件与「筛选」开关由 applyFilterVisibility 按 bidEntry 一并藏掉
        rebuildFilterList()
        bidButtons.forEach { it.visible = false }
        val centerX = width / 2

        // 精灵预览
        if (entry.type == "POKEMON") {
            // 左列信息区实际高度折算成 10px 行，弹窗同步变高：起始 +56，12 基础行
            // （名字/类型/性格/特性/IV 标签/6×IV/亲密度）+ 球种/携带物行 + 证章区块。
            // 基线 190 只够 12 行，超出部分向上取整成整行（含底部 10px 余量）。
            // 加新信息行（如技能）时只改这里的 12。
            val marks = entry.extraData["marks"].orEmpty().split(",").filter { it.isNotEmpty() }
            val moves = entry.extraData["moves"].orEmpty()
            // 「有才显示」的行数走**共用入口**（别在这自己加，加行时漏改的就是它）
            val infoRows = 12 + EntryBadgeRenderer.optionalRowCount(entry.extraData, entry.extraData["heldItemId"].orEmpty())
            val leftH = 56 + infoRows * 10 +
                EntryBadgeRenderer.movesBlockHeight(moves) +
                // 证章一行几个跟随可用宽（见 marksPerRow）—— 保守传最小宽 ⇒ 高度宁多不少
                EntryBadgeRenderer.marksBlockHeight(marks, moves, 124)
            bidDialogExtraRows = ((leftH + 10 - 190 + 9) / 10).coerceAtLeast(0)
            bidDialogW = 280
            val id = Identifier.tryParse(entry.extraData["speciesId"] ?: "")
            val species = id?.let { PokemonSpecies.getByIdentifier(it) }
            if (species != null) {
                val aspects = (entry.extraData["aspects"] ?: "").split(",").filter { it.isNotEmpty() }.toMutableSet()
                if (entry.shiny && "shiny" !in aspects) aspects.add("shiny")
                bidRenderable = RenderablePokemon(species, aspects, heldIconStackForModel(entry.extraData))
            }
        } else {
            // 物品词条行（附魔等）：打开时构建 BASIC + ADVANCED 双份（供布局估算；ADVANCED 此刻无 Shift，
            // Fabric tooltip 的信息块不会生成——渲染时按住 Shift 会重建，见 renderBidDialogBackground）
            bidItemTooltipLines = buildBidItemLines(entry, TooltipType.BASIC)
            bidItemAdvancedLines = buildBidItemLines(entry, TooltipType.ADVANCED)
            bidAdvancedBuiltWithShift = false
            // 弹窗高度随词条行数扩展（按两份最大行数预留，Shift 展开不溢出；上限 9 行防超高）
            // 基线 7 行：词条区底收在确认按钮上方，横排宽行的末尾不压按钮
            bidDialogExtraRows = (minOf(maxOf(bidItemTooltipLines.size, bidItemAdvancedLines.size), 20) - 7)
                .coerceIn(0, 9)
            // 宽度初始只按 BASIC 行宽（未按 Shift 的初始状态不撑宽；渲染帧按当前 Shift 状态动态覆盖）
            var maxLineW = 0
            bidItemTooltipLines.forEach { maxLineW = maxOf(maxLineW, textRenderer.getWidth(it)) }
            bidDialogW = (maxOf(320, maxLineW + 170)).coerceAtMost(width - 20)
        }
        val dialogY = height / 2 - (190 + bidDialogExtraRows * 10) / 2

        addDrawable(object : Drawable {
            override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
                renderBidDialogBackground(context, delta)
            }
        })

        // 出价输入（预填最低有效出价；Long 计算防 Int 溢出 wrap 成负数）
        val minValid = if (entry.currentPrice > 0)
            (entry.currentPrice.toLong() + entry.minIncrement).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        else entry.startingPrice
        bidField = TextFieldWidget(textRenderer, centerX + 10, dialogY + 106 + bidDialogExtraRows * 10, 120, 16, Text.literal(""))
        bidField?.setPlaceholder(Text.translatable("cobblemarket.auction.bid_placeholder").formatted(Formatting.GRAY))
        bidField?.setTextPredicate { it.length <= 9 && it.all { c -> c.isDigit() } }
        bidField?.text = minValid.toString()
        // 打开弹窗时重置「玩家已编辑」标志：之后 BID 广播只更新未动过的预填，不覆盖玩家输入
        bidEdited = false
        // 重新输入时清除校验失败提示
        bidField?.setChangedListener { bidEdited = true; bidErrorText = null }
        addDrawableChild(bidField)

        // 音效由 confirmBid 按校验结果播放（失败 fail.ogg / 成功 auction_bid 金币音效）
        bidConfirmButton = NineSliceButton(
            centerX - 10, dialogY + 132 + bidDialogExtraRows * 10, 70, 20,
            Text.translatable("cobblemarket.auction.confirm_bid"),
            { confirmBid() },
            clickSound = null
        )
        addDrawableChild(bidConfirmButton)
        bidCancelButton = NineSliceButton(
            centerX + 64, dialogY + 132 + bidDialogExtraRows * 10, 70, 20,
            Text.translatable("cobblemarket.buy_confirm.cancel"),
            { closeBidDialog() }
        )
        addDrawableChild(bidCancelButton)
    }

    /**
     * 出价弹窗**右列前四行**（卖家 / 当前价 / 起拍价 / 最低加价）—— **量宽度与渲染共用这一份**。
     *
     * ⚠ **别再两边各拼各的**：这里原先是测量侧把「词条.string」和半角冒号手工拼起来、渲染侧走
     *   `词条.append(值)`，而词条本身就带「：」⇒ **同一个冒号写了两遍**、量出来的宽度偏大 3~12px
     *   （弹窗白宽一截，玩家零感知所以一直没暴露）。更要命的是**不同源**：哪天只改一侧，
     *   宽度立刻算错 —— 2026-09-21「精灵名一长就压到右列拍卖信息上」就是这一类。
     *
     * ⚠ 价格三行的标签默认色、**金额段金色**（2026-08-24 拍板）；金色写在 Text 自己的样式上，
     *   **不影响宽度测量**（色不带宽度）。
     */
    private fun auctionRightColumnLines(entry: AuctionEntry): List<Text> = listOf(
        Text.translatable("cobblemarket.auction.seller").append(entry.sellerName),
        Text.translatable("cobblemarket.auction.current_price").append(displayPriceText(entry)),
        // ⚠ 后三行的货币单位**不拼进文本** —— 由 `auctionLine` 补画在行尾（物品货币时是物品图标、
        //   RP 时是字形图标）；末尾那个空格留着，`auctionLine` 按 `getWidth(本行)` 定位单位
        Text.translatable("cobblemarket.auction.starting_price_label").append(
            Text.literal("${com.shusheng.cobblemarket.client.formatPrice(entry.startingPrice)} ").formatted(Formatting.GOLD)),
        Text.translatable("cobblemarket.auction.min_increment_label").append(
            Text.literal("${com.shusheng.cobblemarket.client.formatPrice(entry.minIncrement)} ").formatted(Formatting.GOLD))
    )

    /**
     * 右列**后三行**（结束时间 / 出价次数 / 领先者）—— 与 [auctionRightColumnLines] 一起构成完整右列。
     *
     * ⚠ 两组都必须参与**宽度测量**：原先只量了前四行，「结束时间 / 出价次数 / 领先者」是渲染时才拼的
     * ⇒ 玩家名一长「领先者」就顶出弹窗右边框（2026-10-29 用户报）。测量与渲染**共用这一份**。
     */
    private fun auctionRightColumnTailLines(entry: AuctionEntry): List<Text> {
        val lines = mutableListOf<Text>()
        lines.add(
            Text.translatable("cobblemarket.auction.ends").append(
                com.shusheng.cobblemarket.util.RemainingTime.text(entry.endsAt, "cobblemarket.auction.ending")
            )
        )
        lines.add(Text.translatable("cobblemarket.auction.bids_count").append("${entry.bidCount}"))
        // 领先者为空 = 还没人出价，这一行不画、也不参与宽度
        if (entry.currentBidderName.isNotEmpty()) {
            lines.add(Text.translatable("cobblemarket.auction.leader").append(entry.currentBidderName))
        }
        return lines
    }

    private fun renderBidDialogBackground(context: DrawContext, delta: Float) {
        val entry = bidEntry ?: return
        val centerX = width / 2
        // ── 物品词条选择（先于布局）：按住 Shift/Ctrl 时按需构建（Fabric tooltip 的信息块
        // 如 TM 招式详情只在构建时刻按键按住时生成；类型变化重建）
        var itemLines: List<Text>? = null
        if (entry.type != "POKEMON") {
            itemLines = if (com.shusheng.cobblemarket.client.ItemComponentsDisplay.hoverExpanded()) {
                val type = com.shusheng.cobblemarket.client.ItemComponentsDisplay.tooltipTypeForHover()
                if (!bidAdvancedBuiltWithShift || bidAdvancedType != type) {
                    bidItemAdvancedLines = buildBidItemLines(entry, type)
                    bidAdvancedBuiltWithShift = true
                    bidAdvancedType = type
                }
                bidItemAdvancedLines
            } else {
                bidAdvancedBuiltWithShift = false
                bidAdvancedType = null
                bidItemTooltipLines
            }
        }
        // 布局随当前词条行数/宽度动态伸缩（Shift 展开信息块不溢出），按钮位置每帧同步；
        // 基线 7 行：词条区底收在确认按钮上方（56 + 7*10 ≈ 按钮顶），横排宽行末尾不压按钮
        val lineCount = itemLines?.size ?: 0
        // 精灵模式用 init 按证章区块算好的行数余量；物品模式按当前词条行数每帧算
        val extra = if (entry.type == "POKEMON") bidDialogExtraRows else (minOf(lineCount, 20) - 7).coerceIn(0, 9)
        val dialogH = 190 + extra * 10
        var maxLineW = 0
        itemLines?.forEach { maxLineW = maxOf(maxLineW, textRenderer.getWidth(it)) }
        // 精灵：左列信息随名字长度变化（名字 + Lv/公母/体型后缀 ≈60），按实测算宽。
        // 2026-09-21 用户报：精灵名一长就压到右列拍卖信息上
        // ⚠ 2026-10-29：右列要量**全部 7 行**（前四行 + 结束时间 / 出价次数 / 领先者）——
        //   原先只量前四行，玩家名一长「领先者」就顶出右边框；物品分支也改成同一套（原先右列起点写死 -140）
        val rightLines = auctionRightColumnLines(entry) + auctionRightColumnTailLines(entry)
        val rightUnitW = currencyUnitWidth(textRenderer, entry.isPoints)
        // ⚠ 货币单位**画在行尾**、不拼进文本（见 auctionLine 的 unitColor）⇒ 带金额的三行
        //   实际宽 = 文本宽 + 单位宽；首行「卖家」与尾部三行都没有单位
        val rightW = rightLines.mapIndexed { i, t ->
            textRenderer.getWidth(t) + if (i in 1..3) rightUnitW else 0
        }.max()
        val dialogW = if (entry.type == "POKEMON") {
            val nameW = textRenderer.getWidth(displayName(entry)) + 60
            // 左列(nameW) + 右列(rightW + 30：右边距 10、与左列间隙 20)
            maxOf(320, nameW + rightW + 30)
        } else {
            // 物品：左列词条（maxLineW）+ 右列竞拍信息（rightW），两列都实测
            maxOf(320, maxLineW + rightW + 40)
        }.coerceAtMost(width - 20)
        val dialogX = centerX - dialogW / 2
        val dialogY = height / 2 - dialogH / 2
        bidField?.y = dialogY + 106 + extra * 10
        bidConfirmButton?.y = dialogY + 132 + extra * 10
        bidCancelButton?.y = dialogY + 132 + extra * 10
        // x 相对弹窗右缘锚定：输入框与按钮**分别**锚定（按钮两个各 70 宽、间距 4px，改动按钮宽时这里要一起改）
        bidField?.x = dialogX + dialogW - 130
        val btnX = dialogX + dialogW - 150   // 取消按钮右缘距弹窗边框留 6px
        bidConfirmButton?.x = btnX
        bidCancelButton?.x = btnX + 74

        drawScreenDimMask(context, width, height)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, dialogX, dialogY, dialogW, dialogH, 0, DIALOG_BACKGROUND_TEX_H)
        context.drawCenteredTextWithShadow(textRenderer,
            Text.translatable("cobblemarket.auction.bid_title").formatted(Formatting.GOLD),
            centerX, dialogY + 14, 0xFFFFFF)

        // ── 左列：预览槽（精灵 3D / 物品图标） ──
        val slotSize = 28
        val slotX = dialogX + 10
        val slotY = dialogY + 20
        if (entry.type == "POKEMON") {
            context.matrices.push()
            context.matrices.translate(slotX.toDouble(), slotY.toDouble(), 0.0)
            context.matrices.scale(slotSize / 66f, slotSize / 66f, 1f)
            context.drawTexture(POKEMON_SLOT_TEXTURE, 0, 0, 0f, 0f, 66, 66, 66, 66)
            context.matrices.pop()
            // 记下这个图标的位置（赢下拍卖时庆祝动画要从这里起飞）。渲染时记录 = 永远和实际画出来的一致；
            // 拿不到 renderable 时置空，免得沿用上一只的旧坐标
            bidDialogIconOrigin = if (bidRenderable == null) null
            else PokemonCelebrationAnimation.Origin.ofIcon(
                x = slotX, y = slotY, size = slotSize, centerAnchorY = false
            )
            // 精灵拍卖时物品起点一并置空，免得沿用上一件物品的旧坐标（对称处理）
            bidDialogItemIconOrigin = null
            bidRenderable?.let { rp ->
                // 动态模式：drawProfilePokemon 内部自会推进 FloatingState（与队伍界面同款），这里只控制是否传 delta；静态保持 0
                val useFloat = com.shusheng.cobblemarket.client.ClientConfig.iconAnimMode ==
                    com.shusheng.cobblemarket.client.IconAnimMode.FLOAT
                try {
                    PokemonIconRenderer.draw(
                        context = context,
                        renderable = rp,
                        state = bidPreviewState.stateFor(rp),
                        x = slotX, y = slotY, size = slotSize,
                        delta = delta,
                        animate = useFloat
                    )
                    // 打开出价弹窗时自动叫一声（替玩家点一下这个图标）：**必须在渲染之后** ——
                    // addFirstAnimation 依赖 currentModel，那是 drawProfilePokemon 里才建好的；
                    // 再叠一层 AUTO_CRY_DELAY_MS 延迟，等弹窗稳定显示、玩家看清了再叫
                    if (bidCryAt != 0L && System.currentTimeMillis() >= bidCryAt) {
                        bidCryAt = 0L
                        IconCryClick.play(bidPreviewState.stateFor(rp), rp)
                    }
                } catch (_: Exception) {
                }
            }
            // 图鉴状态角标（**左上角**，与小锁同位置 / 同尺寸）：已捕捉 / 已遇见，没遇到过不画。
            // ⚠ 只在**精灵拍卖**这一支（物品拍卖没有"这个物种"的概念）；取物种走 extraData 的 speciesId
            Identifier.tryParse(entry.extraData["speciesId"] ?: "")?.let { speciesId ->
                EntryBadgeRenderer.drawPokedexBadge(
                    context,
                    CobblemonClient.clientPokedexData.getKnowledgeForSpecies(speciesId),
                    slotX, slotY, slotSize
                )
            }

            // 「非法」角标：贴图标**右上角**（见 [EntryBadgeRenderer.drawIllegalBadge]）。
            // ⚠ 只在**精灵拍卖**这一支（物品拍卖画的是物品图标，没有"这只精灵"的概念）
            if (entry.illegal) {
                EntryBadgeRenderer.drawIllegalBadge(context, slotX, slotY, slotSize)
            }
            // altfusion 融合证章角标（**右下角**）
            if (EntryBadgeRenderer.hasAltFusionMarkRaw(entry.extraData["marks"].orEmpty())) {
                EntryBadgeRenderer.drawAltFusionBadge(context, slotX, slotY, slotSize)
            }
            // Fusionmon 融合徽章：左下角（与其它角标各占一角，不重叠）
            if (EntryBadgeRenderer.isFusionmonRaw(entry.extraData["aspects"])) {
                EntryBadgeRenderer.drawFusionmonBadge(context, slotX, slotY, slotSize)
            }
        } else {
            // 物品拍卖：走完整 NBT 重建，附魔光效与自定义名称才显示得出来
            val itemStack = iconStackOf(entry.species, entry.renderNbt())
            if (itemStack != null && !itemStack.isEmpty) {
                drawItemWithBar(context, itemStack, slotX + 6, slotY + 6)
                // 记下这个图标的位置（物品庆祝动画要从这里起飞）；物品图标基准 16×16
                bidDialogItemIconOrigin = ItemCelebrationAnimation.Origin.ofIcon(
                    x = slotX + 6, y = slotY + 6, size = 16
                )
            } else {
                // 拿不到就置空，免得沿用上一件的旧坐标（与精灵那边同一处理）
                bidDialogItemIconOrigin = null
            }
        }

        // ── 左列：精灵/物品完整信息 ──
        val infoX = dialogX + 10
        var iy = dialogY + 56
        fun infoLine(text: String, color: Int = 0xFFFFFF) {
            context.drawTextWithShadow(textRenderer, text, infoX, iy, color)
            iy += 10
        }
        // Text 版（EV 红字等富文本行用；color = IV 行基础色，Text 内 formatted 段颜色覆盖 EV 段）
        fun infoLineText(text: net.minecraft.text.Text, color: Int = 0xFFFFFF) {
            context.drawTextWithShadow(textRenderer, text, infoX, iy, color)
            iy += 10
        }
        if (entry.type == "POKEMON") {
            val extra = entry.extraData
            val primaryType = extra["primaryType"] ?: ""
            // 名字★Lv 行走全项目统一入口（与别处一致：★ 前导一个空格、Lv 前导两个空格，都带阴影）——
            // 原来这里是手写的三段（名字 / ★ / Lv 各画一次），间距与别处对不上
            val nameLine = EntryBadgeRenderer.nameWithLevelLine(
                EntryBadgeRenderer.withFusionMarker(
                    EntryBadgeRenderer.nameWithShinyStar(displayName(entry), entry.shiny),
                    EntryBadgeRenderer.isFusionmonRaw(entry.extraData["aspects"])
                ),
                // primaryType 为空时原代码退到普通系色，走统一入口要把这个 fallback 显式带上
                // （`typeColor("")` 会落 else → 纯白，颜色就变了）
                if (primaryType.isNotEmpty()) primaryType else "cobblemon.type.normal",
                entry.level
            )
            context.drawTextWithShadow(textRenderer, nameLine, infoX, iy, 0xFFFFFF)
            // 后面的公母 / 体型图标接在**画出来的**名字行宽度之后（原来是三段各自累加）
            var cx = infoX + textRenderer.getWidth(nameLine)
            val gender = extra["gender"]
            var genderW = 0
            if (gender == "MALE" || gender == "FEMALE") {
                val gi = if (gender == "MALE") GENDER_ICON_MALE else GENDER_ICON_FEMALE
                com.cobblemon.mod.common.api.gui.blitk(
                    matrixStack = context.matrices, texture = gi,
                    x = cx + EntryBadgeRenderer.NAME_TAIL_GAP, y = iy, width = 6, height = 8
                )
                genderW = EntryBadgeRenderer.NAME_TAIL_GAP + 6
            }
            // 体型徽章（紧跟公母图标，留 3px 空隙）
            val sizeBadge = extra["size"].orEmpty()
            if (sizeBadge.isNotEmpty()) {
                EntryBadgeRenderer.drawSizeBadgeIcon(
                    context, sizeBadge,
                    cx + genderW + if (genderW > 0) 3 else EntryBadgeRenderer.NAME_TAIL_GAP, iy
                )
            }
            iy += 10
            // 昵称行：**名字下面一行**、有才画（用户 2026-10-06 定）——
            // ⚠ 这里逐行 `iy` 增量自画（不走 drawInfoLines），弹窗高度公式那边也加了同一判断，两处成对
            EntryBadgeRenderer.nicknameLine(extra["nickname"])?.let { infoLineText(it) }
            val secondaryType = extra["secondaryType"] ?: ""
            val typeText = (if (primaryType.isNotEmpty()) Text.translatable(primaryType).string else "-") +
                if (secondaryType.isNotEmpty()) " + ${Text.translatable(secondaryType).string}" else ""
            // 属性行（**含太晶**）：共用同一个组装入口
            infoLineText(com.shusheng.cobblemarket.util.TypeTextColors.typeLineWithTera(
                primaryType, secondaryType, extra["teraType"].orEmpty()))
            // 极巨行：属性行下面、有才显示（与市场侧走同一个组装入口；没有则整行不占位）
            com.shusheng.cobblemarket.util.PokemonExtraLines.dynamax(
                extra["gmaxFactor"] == "true", extra["dmaxLevel"]?.toIntOrNull() ?: 0
            )?.let { infoLineText(it) }
            // 性格（薄荷约定：原生斜体+括号生效）
            context.drawTextWithShadow(textRenderer,
                Text.literal(Text.translatable("cobblemarket.gui.tooltip_nature").string)
                    .append(EntryBadgeRenderer.natureText(extra["natureBase"] ?: "", extra["nature"] ?: "")),
                infoX, iy, 0xFFFFFF)
            iy += 10
            infoLine("${Text.translatable("cobblemarket.gui.tooltip_ability").string}${Text.translatable(extra["ability"] ?: "").string}")
            // 球种（特性行下，与其他界面顺序统一；自定义球玩家需要文字说明——行内小图标认不出）
            extra["ball"]?.takeIf { it.isNotEmpty() }?.let {
                // 球名带稀有度色（与物品栏一致），走 Text 版而不是 String 拼
                infoLineText(ItemNameText.ballLine(it, extra["ballItem"].orEmpty()))
            }
            val heldItemId = extra["heldItemId"].orEmpty()
            val hasHeldItem = heldItemId.isNotEmpty() &&
                Identifier.tryParse(heldItemId)?.let { Registries.ITEM.get(it) != Registries.ITEM.get(Identifier.of("minecraft", "air")) } == true
            if (hasHeldItem) {
                // 携带物行：标签（白色，与其他行一致）+ 右侧物品图标
                val heldLabel = Text.translatable("cobblemarket.gui.tooltip_held").string
                val heldY = iy
                infoLine(heldLabel)
                val heldIconX = infoX + textRenderer.getWidth(heldLabel) + 2
                heldIconStack(heldItemId, extra["heldItemNbt"])?.let { heldStack ->
                    com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                        itemStack = heldStack,
                        x = heldIconX.toDouble(),
                        y = heldY + 0.0,
                        scale = 0.6,
                        matrixStack = context.matrices
                    )
                }
                // 玩家把携带物设成「隐藏」时注明一句（模型上不显示它，而信息行照常列出）—— 用户 2026-09-26
                if (extra["heldItemVisible"] == "false") {
                    context.drawTextWithShadow(
                        textRenderer, Text.translatable("cobblemarket.gui.held_hidden"), heldIconX + 12, heldY, 0xAAAAAA
                    )
                }
            }
            val hp = StatNames.HP
            val atk = StatNames.ATK
            val def = StatNames.DEF
            val spa = StatNames.SP_ATK
            val spd = StatNames.SP_DEF
            val spe = StatNames.SPEED
            infoLine(Text.translatable("cobblemarket.gui.tooltip_ivs").string)
            infoLineText(Text.literal("  $hp: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsHp"]?.toIntOrNull() ?: 0, htExtra(extra, "htHp"))}").append(Text.literal("  EV: ${extra["evsHp"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)), 0x66FF66); infoLineText(Text.literal("  $atk: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsAtk"]?.toIntOrNull() ?: 0, htExtra(extra, "htAtk"))}").append(Text.literal("  EV: ${extra["evsAtk"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)), 0xFF6666)
            infoLineText(Text.literal("  $def: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsDef"]?.toIntOrNull() ?: 0, htExtra(extra, "htDef"))}").append(Text.literal("  EV: ${extra["evsDef"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)), 0xFFCC66); infoLineText(Text.literal("  $spa: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsSpAtk"]?.toIntOrNull() ?: 0, htExtra(extra, "htSpAtk"))}").append(Text.literal("  EV: ${extra["evsSpAtk"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)), 0x6699FF)
            infoLineText(Text.literal("  $spd: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsSpDef"]?.toIntOrNull() ?: 0, htExtra(extra, "htSpDef"))}").append(Text.literal("  EV: ${extra["evsSpDef"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)), 0x66FF99); infoLineText(Text.literal("  $spe: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsSpd"]?.toIntOrNull() ?: 0, htExtra(extra, "htSpd"))}").append(Text.literal("  EV: ${extra["evsSpd"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)), 0xFF99FF); infoLineText(Text.translatable("cobblemarket.gui.friendship", extra["friendship"]?.toIntOrNull() ?: 0), 0xFF99CC)
            // 初始训练家行：亲密度下面（与市场侧同位置；没有则整行不占位）
            com.shusheng.cobblemarket.util.PokemonExtraLines.originalTrainer(extra["ot"].orEmpty())
                ?.let { infoLineText(it) }
            // 技能块（**总是画** —— Cobblemon 里不存在没技能的精灵）：分割线 + 两行技能 + 分割线
            val movesRaw = extra["moves"].orEmpty()
            // ⚠ 固定：左列宽度**不随弹窗加宽**（加宽的部分给右列）——
            // 写成 dialogW − 156 的话，技能块和上下两条分割线会跟着弹窗一起变长
            val rowW = 124
            if (MoveText.hasAny(movesRaw)) {
                iy += EntryBadgeRenderer.drawMovesBlockLeft(context, movesRaw, infoX, rowW, iy)
            }
            // 证章区块：技能块下方，图标行 + 下分割线（每行几个看分割线有多长，照悬停 tooltip）
            // 没有技能块（旧数据）时自己补回上分割线
            val marks = extra["marks"].orEmpty().split(",").filter { it.isNotEmpty() }
            if (marks.isNotEmpty()) {
                if (!MoveText.hasAny(movesRaw)) {
                    context.fill(infoX, iy + 4, infoX + rowW, iy + 5, 0xFF888888.toInt())
                    iy += 10
                }
                // ⚠ `centered = true`：证章图标要在**内容宽里居中**（分割线只有 124，图标不一定占满，
                //   左对齐会显偏左）。2026-09-29 用户报「出价界面的证章在分割线内不居中，其他几个界面都是居中的」
                iy += EntryBadgeRenderer.drawMarksRow(
                    context, marks, infoX, iy, rowW, centered = true,
                    // 弹窗：鼠标能自由移动 ⇒ 停在证章行上时补一个全部证章的二级窗。
                    // ⚠ 这个函数拿不到 render 的鼠标参数 ⇒ 用界面在 render 开头登记的当前帧坐标
                    mouseX = com.shusheng.cobblemarket.client.icon.IconRegistry.mouseX,
                    mouseY = com.shusheng.cobblemarket.client.icon.IconRegistry.mouseY
                )
                EntryBadgeRenderer.drawMarksMoreTooltip(context)
                context.fill(infoX, iy + 4, infoX + rowW, iy + 5, 0xFF888888.toInt())
                iy += 10
            }
        } else {
            // 物品名走**稀有度色** —— `displayName()` 返回 String，直接画必然白字（2026-09-26 用户报）
            infoLineText(EntryBadgeRenderer.auctionNameText(entry))
            infoLine("×${entry.count}")
            // 物品词条（附魔/名称等，原版 tooltip 去首行物品名；列表已在函数头按 Shift 状态选好）
            itemLines?.forEach { infoLineText(it, 0xFFFFFF) }
        }

        // ── 右列：竞拍信息 ──
        // ⚠ 两种拍品都**右对齐**到实测右列宽（原先物品分支写死 -140，长名字必溢出）
        val auctionX = dialogX + dialogW - rightW - 20
        var ay = dialogY + 28
        // ⚠ 货币单位**不拼进文本**，而是画完本行后补在行尾（物品货币时就是那件物品的图标）：
        //   由 `unitColor` 非空开启，颜色照同一行里金额那一段（金额金色 ⇒ 单位也金色）
        // ⚠ 弹窗自己的货币图标不受门禁管（同 EntryBadgeRenderer.drawInfoLines 的说明）：
        //   遮罩是这个界面自己画的，不关掉的话弹窗里的单位会被自己的遮罩挡住
        com.shusheng.cobblemarket.client.suppressCurrencyIcons = false
        fun auctionLine(text: Text, color: Int = 0xFFFFFF, unitColor: Int? = null) {
            // 兜底截断：窗口窄到弹窗被 `width - 20` 钳制时，超长玩家名仍会顶出右边框
            // （正常情况下动态宽度已经够，这一步只在极窄屏生效）
            val maxW = (dialogX + dialogW - 10 - auctionX).coerceAtLeast(20)
            val w = context.drawTextWithShadow(
                textRenderer,
                com.shusheng.cobblemarket.util.TextUtil.truncateStyled(text, maxW),
                auctionX, ay, color
            )
            if (unitColor != null) drawCurrencyUnit(context, textRenderer, entry.isPoints, w, ay, unitColor)
            ay += 10
        }
        // 卖家 / 当前价 / 起拍价 / 最低加价：**与上面量宽度用的是同一份 Text**（同源）
        // ⚠ 后三行带金额 ⇒ 货币单位由 auctionLine 补画在行尾（物品货币时是物品图标、RP 时是字形图标），
        //   颜色跟金额一起走金色；首行「卖家」没有单位，传 null
        auctionRightColumnLines(entry).forEachIndexed { i, line ->
            auctionLine(line, unitColor = if (i == 0) null else 0xFFAA00)
        }
        // 尾部三行**与宽度测量同源**（[auctionRightColumnTailLines]）：结束时间 / 出价次数 / 领先者
        val tailLines = auctionRightColumnTailLines(entry)
        auctionLine(tailLines[0], 0xAAAAAA)
        auctionLine(tailLines[1], 0xAAAAAA)
        if (tailLines.size > 2) auctionLine(tailLines[2], 0xFFDD66)

        // 出价校验失败提示（两个按钮下方居中，2 秒后消失；重新输入时清除）。
        // x 取「确认出价 / 取消」按钮组的中心而非弹窗中心：精灵模式左列证章图标行横向可到弹窗中线附近，
        // 居中于弹窗会压在证章行上；y 跟随弹窗变高偏移（同输入框/按钮），否则会飘到输入框上
        if (bidErrorText != null && System.currentTimeMillis() < bidErrorUntil) {
            val errorX = if (entry.type == "POKEMON") dialogX + dialogW - 78 else dialogX + dialogW - 71
            context.drawCenteredTextWithShadow(textRenderer, bidErrorText, errorX, dialogY + 158 + extra * 10, 0xFFFFFF)
        }
    }

    private fun confirmBid() {
        val entry = bidEntry ?: return
        val amount = bidField?.text?.toIntOrNull() ?: run {
            playFailSound()
            return
        }
        val invalid = amount < entry.startingPrice || amount <= entry.currentPrice ||
            (entry.currentPrice > 0 && amount - entry.currentPrice < entry.minIncrement)
        if (invalid) {
            // 无效出价：红字提示 2 秒 + fail 音效（原先是静默返回，玩家无感知）
            bidErrorText = Text.translatable("cobblemarket.auction.bid_too_low").formatted(Formatting.RED)
            bidErrorUntil = System.currentTimeMillis() + 2000
            MinecraftClient.getInstance().soundManager.play(
                PositionedSoundInstance.master(
                    SoundEvent.of(Identifier.of("cobblemarket", "fail")),
                    1.0f,
                    0.5f // 音量（两参重载固定 0.25 太轻，档位同 playResultSound）
                )
            )
            return
        }
        // 余额预判：不足时只给 fail 反馈，不播金币声也不发请求（金币声会让玩家误以为出价成功；
        // 服务端扣款仍会二次校验，此处仅避免误报音效）。自己连续加价只扣差价，与服务端扣款口径一致。
        val deduct = if (entry.currentBidderUuid == myUuid() && entry.currentPrice > 0) amount - entry.currentPrice else amount
        if (com.shusheng.cobblemarket.client.BalanceCache.balanceRaw < deduct) {
            bidErrorText = Text.translatable("cobblemarket.auction.not_enough").formatted(Formatting.RED)
            bidErrorUntil = System.currentTimeMillis() + 2000
            playFailSound()
            return
        }
        // 有效出价：金币音效（照原按钮 clickSound）
        MinecraftClient.getInstance().soundManager.play(
            PositionedSoundInstance.master(
                SoundEvent.of(Identifier.of("cobblemarket", "auction_bid")),
                1.0f,
                0.5f // 音量（两参重载固定 0.25 太轻，同 playResultSound）
            )
        )
        sendToServer(PlaceBidPayload(entry.id, amount))
    }

    private fun closeBidDialog() {
        bidEntry = null
        bidField = null
        bidConfirmButton = null
        bidCancelButton = null
        bidRenderable = null
        bidDialogIconOrigin = null
        bidDialogItemIconOrigin = null
        clearChildren()
        init()
    }

    /**
     * 出价弹窗里那个精灵图标的屏幕位置，供庆祝动画当起飞起点。
     *
     * 弹窗没开（或这是物品拍卖）时返回 null —— 调用方据此走原本的掉落弹跳。
     * 由 [com.shusheng.cobblemarket.client.CobbleMarketClient] 在**收到庆祝包的那一刻**调用：
     * 拍卖异步结算，只有这样才知道玩家当时在不在看。
     */
    fun bidDialogIconOrigin(): PokemonCelebrationAnimation.Origin? =
        if (bidRenderable == null) null else bidDialogIconOrigin

    // ── 渲染 ──

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        IconRegistry.beginFrame(mouseX, mouseY)
        // 顶部身份位放拍卖锤图标（复用界面内已有的 48x48 图标，见 MarketPanelBackground）
        MarketPanelBackground.draw(context, width, height, HAMMER_TEX_LEFT)

        // IV 输入变化时重建过滤缓存（照精灵市场：renderBackground 每帧先于 render 运行，
        // 检测一次即可覆盖本帧全部读缓存点）
        if (syncIvFields()) rebuildFiltered()

        // 右侧筛选面板（精灵 / 物品两个 tab、且面板展开、无弹窗时）：**主面板保持居中不动**，
        // 筛选面板占用它右侧本来就空着的区域 —— 这样主面板里所有控件坐标一个都不动。
        // 高度由内容定（精灵 tab 318：最后一行的 Spd 输入框 + 12 余量；物品 tab 48：只有一枚排序），
        // 不跟主面板铺到屏幕底边。「我的」tab 没有筛选、不画
        // ⚠ 展开中、**或收起动画还没播完**都要画（后者要从目标位置缩回按钮），照精灵市场。
        //   别写回 `if (filterExpanded)`：那样收起动画根本没机会播（条件当帧就不成立）
        if (currentTab != 2 && bidEntry == null && (filterExpanded || filterAnim.isActive())) {
            val fl = MarketPanelBackground.filterLeft(width)
            val fw = MarketPanelBackground.filterWidth(width)
            val ph = filterPanelHeight()
            val panelCx = fl + fw / 2f
            val panelCy = 2f + ph / 2f
            // 动画锚点 = 「筛选」按钮中心；按钮还没建时退化成"原地不动"（照精灵市场）
            val btnCx = filterToggleButton?.let { it.x + it.width / 2f } ?: panelCx
            val btnCy = filterToggleButton?.let { it.y + it.height / 2f } ?: panelCy
            val animating = filterAnim.applyTransform(context, btnCx, btnCy, panelCx, panelCy)
            // ⚠ 收起动画的**最后一帧**（applyTransform 返回 false）不能画 —— 画了就是"全尺寸面板闪一下"；
            //   展开状态（filterExpanded）则必须照画，否则动画播完后主面板再也不画
            if (filterExpanded || animating) {
                MarketPanelBackground.draw(
                    context, width, height,
                    panelWidth = fw,
                    leftOverride = fl,
                    heightOverride = ph,
                )
                if (animating) filterAnim.restore(context)
            }
        }
        // 展开列表的**不透明底块**：列表行的按钮背景中间是半透明的，不垫底的话它下面那几个
        // 筛选按钮会透上来（照精灵市场；面板里靠"藏被盖住的按钮 + 垫底"两件事一起解决）
        if (filterListOpen.isNotEmpty() && filterListBottomY > filterListTopY) {
            val fl = MarketPanelBackground.filterLeft(width)
            context.fill(
                fl + 2, filterListTopY - 1,
                fl + MarketPanelBackground.filterWidth(width) - 2, filterListBottomY,
                0xF0101010.toInt()
            )
        }
        // 分类网格的深色垫底（物品 tab）：格子按钮的背景是半透明的，不垫底面板底纹会透上来。
        // ⚠ 判据与格子可见性**同源**（gridShown）
        if (gridShown()) {
            val fl = MarketPanelBackground.filterLeft(width)
            context.fill(
                fl + 2, gridTopY() - 2,
                fl + MarketPanelBackground.filterWidth(width) - 2, gridBottomY(),
                0xF0101010.toInt()
            )
            renderGridScrollbar(context)
        }

        val leftX = width / 2 - panelWidth / 2
        val startY = getListStartY()
        val visibleRows = getMaxVisibleRows()
        val listAreaBottom = startY + visibleRows * rowHeight
        val count = displayCount()

        // 弹窗打开时冻结行悬停（用户 2026-10-27 报同类问题）
        hoveredRow = -1
        if (bidEntry == null &&
            mouseX in leftX..(leftX + panelWidth) && mouseY in startY..listAreaBottom
        ) {
            val row = (mouseY - startY) / rowHeight
            val shownCount = minOf(visibleRows, count - scrollOffset)
            if (row in 0 until shownCount) hoveredRow = row
        }

        repeat(minOf(visibleRows, maxOf(0, count - scrollOffset))) { di ->
            val rowY = startY + di * rowHeight
            val rowState = if (di == hoveredRow) 1 else 0
            drawNineSlice(context, ROW_BACKGROUND_TEXTURE, leftX, rowY, panelWidth, rowHeight, rowState, ROW_BACKGROUND_TEX_H)
        }
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        // ⚠ 余额包是**异步**到的（进服首帧缓存可能还空着）⇒ 每帧刷一次按钮外观，包一到就换成物品图标
        currencyButton?.let { updateCurrencyButton(it) }
        // ⚠ **每帧**重算面板控件的显隐（照精灵市场与 `AdminPokemonScreen`）：面板开合走的是**动画**，
        //   而动画播完那一刻**没有任何事件回调** —— 只在 toggle / 滚轮 / 弹窗开关里算的话，
        //   展开动画结束后控件会永远停在「动画期间藏起来」的状态（用户 2026-09-25 报：展开后界面是空的）。
        //   必须放在 super.render 之前：下面有 `bidEntry != null` 的提前 return，放后面会漏
        applyFilterVisibility()
        super.render(context, mouseX, mouseY, delta)

        if (bidEntry != null) {
            return
        }

        val centerX = width / 2
        val leftX = centerX - panelWidth / 2

        val titleText = Text.translatable("cobblemarket.auction.title").formatted(Formatting.GOLD)
        context.drawCenteredTextWithShadow(textRenderer, titleText, centerX, 20, 0xFFFFFF)

        // 余额（左上角，与标题同一行）—— 标题居中在 y=20、tab 在 y=32、搜索框在 y=50，中间塞不下第三行，
        // 所以这一行是唯一位置；余额一长就压上去，降级规则见 drawHeaderBalance
        drawHeaderBalance(context, textRenderer, centerX, leftX + 4, textRenderer.getWidth(titleText), currency)

        // 操作结果提示
        if (resultMsg != null) {
            if (System.currentTimeMillis() > resultUntil) {
                resultMsg = null
            } else {
                // 截断到屏幕内：这条是**单行居中、不换行**画的，长消息（黑名单 / 限价带上了
                // 命中的规则条件，见 RuleReasonText）会直接飘出屏幕两侧。全文仍在聊天栏里
                context.drawCenteredTextWithShadow(
                    textRenderer, TextUtil.truncateString(resultMsg!!, width - 8), centerX, height - 40, 0x55FF55
                )
            }
        }

        val startY = getListStartY()

        // 底部计数画在屏幕底部（height-49），在展开列表下方，照常显示
        if (displayCount() > getMaxVisibleRows()) {
            context.drawCenteredTextWithShadow(textRenderer,
                "${scrollOffset + 1}-${minOf(scrollOffset + getMaxVisibleRows(), displayCount())} / ${displayCount()}",
                centerX, height - 49, 0x888888)
        }

        // ── 状态更新与轮询：跟筛选列表展不展开无关，必须放在 early return 之前 ──
        // 结算中的条目过期（1.5 秒）后从列表移除
        val pollNow = System.currentTimeMillis()
        val settledExpired = settlingUntil.filterValues { it <= pollNow }.keys
        if (settledExpired.isNotEmpty()) {
            entries = entries.filterNot { it.id in settledExpired }
            settledExpired.forEach { settlingUntil.remove(it) }
            rebuildFiltered()
            // entries 变化后索引移动：行缓存（3D 图标/物品栈）按索引建，必须同步重建
            cacheIcons()
            rebuildBidButtons()
        }

        // 有到期未结算的拍卖时，每秒重拉一次列表触发服务端结算（停在拍卖场也能自动结算）；
        // 结算中的条目排除（已结算完毕，重拉会全量替换、截断落槌动画）
        if (entries.any { it.endsAt <= pollNow && it.id !in settlingUntil } && pollNow - lastSettlePoll > 1000) {
            lastSettlePoll = pollNow
            // 走统一入口：万一撞上玩家的币种切换窗口，这次请求排队等 tick 补发，不会被静默丢弃
            requestAuctionList()
        }

        // 筛选浮层已搬进右侧面板、盖不到主面板 ⇒ 上分隔线、空列表提示、逐行渲染的遮挡判断全部取消
        // （原先为它们维护的四类补丁：不画分隔线 / 不画空提示 / 被盖住的行不画 / 悬停与滚轮让位）
        drawPanelDivider(context, leftX + panelWidth / 2, startY - 2)

        val displayList = filtered()

        if (displayList.isEmpty()) {
            context.drawCenteredTextWithShadow(textRenderer,
                Text.translatable(loadState.emptyKey("cobblemarket.auction.empty")).formatted(Formatting.GRAY),
                centerX, startY + 50, 0xFFFFFF)
        }

        indexedFiltered.drop(scrollOffset).take(getMaxVisibleRows()).forEachIndexed { i, (origIndex, entry) ->
            val y = startY + i * rowHeight

            val slotX = leftX + 2
            val slotY = y + 2
            if (entry.type == "POKEMON") {
                context.matrices.push()
                context.matrices.translate(slotX.toDouble(), slotY.toDouble(), 0.0)
                context.matrices.scale(iconSize / 66f, iconSize / 66f, 1f)
                context.drawTexture(POKEMON_SLOT_TEXTURE, 0, 0, 0f, 0f, 66, 66, 66, 66)
                context.matrices.pop()
                if (iconData.containsKey(origIndex)) {
                    renderPokemonIcon(context, origIndex, slotX, slotY, iconSize, delta = delta, preview = i == hoveredRow)
                }
                // 图标链 + 属性色名称 + 金色闪光星标（照搬 SellSelectScreen 风格，右侧让位价格/倒计时）
                var sx = leftX + 26
                val ballItem = entry.extraData["ballItem"]
                if (!ballItem.isNullOrEmpty()) {
                    rowStacks[origIndex]?.ballStack?.let { ballStack ->
                        com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                            itemStack = ballStack, x = sx.toDouble(), y = y + 6.0, scale = 0.6, matrixStack = context.matrices)
                    }
                    sx += 14
                }
                val primaryType = entry.extraData["primaryType"] ?: ""
                val tc = typeColor(if (primaryType.isNotEmpty()) primaryType else "cobblemon.type.normal")
                // 名字截断 46px ≈ 5 个汉字（中文 9px/字）：4 字 36px、5 字 45px 都完整显示，6 字起带「…」
                val name = com.shusheng.cobblemarket.util.TextUtil.truncateString(displayName(entry), 46)
                context.drawTextWithShadow(textRenderer, name, sx, y + 7, tc)
                sx += textRenderer.getWidth(name)
                if (entry.shiny) {
                    context.drawText(textRenderer, "★", sx + 2, y + 7, GOLD_COLOR, false)
                    sx += 2 + textRenderer.getWidth("★")
                }
                sx += EntryBadgeRenderer.NAME_TAIL_GAP
                val gender = entry.extraData["gender"]
                if (gender == "MALE" || gender == "FEMALE") {
                    val gi = if (gender == "MALE") GENDER_ICON_MALE else GENDER_ICON_FEMALE
                    com.cobblemon.mod.common.api.gui.blitk(matrixStack = context.matrices, texture = gi, x = sx, y = y + 7, width = 6, height = 8)
                    sx += 8
                }
                // 持有物图标（紧跟性别；空气/解析失败 = null 不渲染，与原逐帧解析行为一致）
                rowStacks[origIndex]?.heldStack?.let { heldStack ->
                    com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                        itemStack = heldStack, x = sx.toDouble(), y = y + 6.0, scale = 0.6, matrixStack = context.matrices)
                    sx += 12
                }
                // 体型徽章（排在携带物图标之后，留 3px 空隙）
                val sizeBadge = entry.extraData["size"].orEmpty()
                if (sizeBadge.isNotEmpty()) {
                    sx += 3
                    sx += EntryBadgeRenderer.drawSizeBadgeIcon(context, sizeBadge, sx, y + 7)
                }
            } else {
                rowStacks[origIndex]?.itemStack?.let {
                    // ⚠ 物品图标 16 高、精灵槽 20 高，别共用 slotY（行顶 +2）——
                    //   物品图标按行高自己居中，否则上留 2 下留 6 看着偏上（2026-09-20 用户实测）
                    drawItemWithBar(context, it, slotX + 2, y + (rowHeight - 16) / 2)
                }
                // 数量宽度先扣出来再截断名字：整串一起截断会先吃掉「×N」，模组长名物品看不到卖多少个
                val countSuffix = " ×${entry.count}"
                // ⚠ 名字走**稀有度色**、` ×N` 保持白 —— 两段分别画。
                //   别再把名字转成 String（那正是它一直是白字的原因），截断走 truncateStyled 保留分段样式
                val name = com.shusheng.cobblemarket.util.TextUtil.truncateStyled(
                    EntryBadgeRenderer.auctionNameText(entry), 100 - textRenderer.getWidth(countSuffix))
                context.drawTextWithShadow(textRenderer, name, leftX + 28, y + 7, 0xFFFFFF)
                context.drawTextWithShadow(
                    textRenderer, countSuffix, leftX + 28 + textRenderer.getWidth(name), y + 7, 0xFFFFFF)
            }

            // 当前价（行内缩写）+ 货币单位 + 出价次数（灰，拆段）：单位夹在价格与次数之间，
            // 三者都是独立画的（物品货币时单位是图标，进不了字符串）
            val priceStr = displayPriceCompactText(entry)
            val bidPart = if (entry.bidCount > 0) "×${entry.bidCount}" else ""
            val priceUnitW = currencyUnitWidth(textRenderer, entry.isPoints)
            // 价格区右端与出价按钮（左缘 leftX+panelWidth-50）留 4px
            val priceX = leftX + panelWidth - 54 - textRenderer.getWidth(priceStr) - priceUnitW - textRenderer.getWidth(bidPart)

            // 价格左侧锤子图标：默认静止，警告声到达时切换敲击状态约 0.3 秒（视觉联动）
            val hammerTex = if ((hammerHitUntil[entry.id] ?: 0L) > System.currentTimeMillis())
                HAMMER_TEX_LEFT
            else
                HAMMER_TEX_LEFT_NO
            context.matrices.push()
            context.matrices.translate((priceX - 16).toDouble(), (y + 6).toDouble(), 0.0)
            // 48×48 贴图按 0.25 缩到 12×12 显示（原 24 贴图 0.5 缩放的视觉尺寸不变，清晰度翻倍）
            context.matrices.scale(0.25f, 0.25f, 1f)
            context.drawTexture(hammerTex, 0, 0, 0f, 0f, 48, 48, 48, 48)
            context.matrices.pop()

            context.drawTextWithShadow(textRenderer, priceStr, priceX, y + 7, 0xFFFFFF)
            val unitX = priceX + textRenderer.getWidth(priceStr)
            drawCurrencyUnit(context, textRenderer, entry.isPoints, unitX, y + 7, 0xFFAA00)
            if (bidPart.isNotEmpty()) {
                context.drawTextWithShadow(textRenderer, bidPart,
                    unitX + priceUnitW, y + 7, 0xAAAAAA)
            }

            // 结束倒计时 + 卖家头像：头像位置与精灵市场对齐（leftX+149，各行对齐）；
            // 名字区最坏到 141px（名字截断 46px + 星 + 性别 + 携带物 + 体型徽章，起点 leftX+40），
            // 149 再留 8px 余量。倒计时紧跟其右，价格区异常宽时整块左移兜底
            val remaining = com.shusheng.cobblemarket.util.RemainingTime.text(entry.endsAt, "cobblemarket.auction.ending")
            val remainingColor = com.shusheng.cobblemarket.util.RemainingTime.color(entry.endsAt)
            val remW = textRenderer.getWidth(remaining)
            val avatarX = leftX + 149
            val shift = maxOf(0, avatarX + 20 + remW - (priceX - 16 - 6))
            context.drawTextWithShadow(textRenderer, remaining,
                avatarX + 20 - shift, y + 7, remainingColor)
            drawSellerAvatar(context, entry.sellerUuid, entry.sellerName, avatarX - shift, y + 4, 16)

            // 我的 tab 标记（价格右侧；价格区右端已推到 leftX+242，标记对齐出价按钮左缘避免贴死）
            if (currentTab == 2 && isMine(entry)) {
                context.drawTextWithShadow(textRenderer,
                    Text.translatable("cobblemarket.auction.mine_mark").string,
                    leftX + 246, y + 7, 0x55FF55)
            }
        }

        if (hoveredRow >= 0) {
            val actualIdx = scrollOffset + hoveredRow
            if (actualIdx in displayList.indices) {
                renderTooltip(context, displayList[actualIdx], mouseX, mouseY)
            }
        }

        // 规则按钮悬停：自绘规则面板（浮层，最后画）
        if (rulesButton?.isHovered == true) {
            renderRulesPanel(context, mouseX, mouseY)
        }

        // 悬停预览大图：画在本界面内容全部之后才在面板之上。
        // **弹窗打开时一律不画**（照精灵市场）：这时注册表里只剩弹窗自己的图标，鼠标停在弹窗上
        // 照样能命中 entryInRow（它只按 y 匹配行范围 + x 在面板内）→ 左侧无故冒出大图（2026-09-15 实测）
        if (bidEntry == null) {
            val previewRowL = width / 2 - panelWidth / 2
            IconRegistry.entryInRow(mouseX.toDouble(), mouseY.toDouble(), previewRowL, previewRowL + panelWidth)
                ?.let { PokemonHoverPreview.render(context, it.renderable, it.state, previewRowL, height) }
            // 物品拍卖行的大图：物品图标不走图标注册表（那是精灵专用），从行栈缓存按**原始索引**取。
            // ⚠ 必须走 indexedFiltered 的映射，不能用 scrollOffset + hoveredRow —— 后者是**过滤后**列表的行号，
            // 而 rowStacks 的 key 是 entries（全量）的索引，有搜索/筛选时两者不是一回事
            // （2026-09-12 踩过：精灵行悬停却弹出物品大图，就是索引错位取到了同位置的物品条目）
            indexedFiltered.getOrNull(scrollOffset + hoveredRow)?.index?.let { absIdx ->
                rowStacks[absIdx]?.itemStack?.let {
                    ItemHoverPreview.render(context, it, previewRowL, height)
                }
            }
        }
    }

    // 拍卖规则悬停面板：标题金色（§6）、正文白色、重点红色（§c）、规则项间分割线
    private fun renderRulesPanel(context: DrawContext, mx: Int, my: Int) {
        val maxTextWidth = 280
        val rules = (1..7).map { i ->
            textRenderer.wrapLines(Text.translatable("cobblemarket.auction.rule.$i"), maxTextWidth)
        }
        val allLines = rules.flatten()
        var mw = 0
        allLines.forEach { mw = maxOf(mw, textRenderer.getWidth(it)) }
        val pad = 4
        val lineH = 10
        val dividerH = 4
        val panelW = mw + 2 * pad
        val panelH = allLines.size * lineH + (rules.size - 1) * dividerH + 2 * pad
        val tx = minOf(mx + 12, width - panelW - 12)
        val ty = if (my - panelH - 4 <= 0) minOf(my + 12, height - panelH) else my - panelH - 4

        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, tx, ty, panelW, panelH, 1, ROW_BACKGROUND_TEX_H)
        var y = ty + pad
        rules.forEachIndexed { ri, ruleLines ->
            if (ri > 0) {
                // 分割线画在当前 y（与上一条文字底留 2px 间隙），随后推进 dividerH
                context.fill(tx + pad, y, tx + panelW - pad, y + 1, 0xFF888888.toInt())
                y += dividerH
            }
            ruleLines.forEach { line ->
                context.drawTextWithShadow(textRenderer, line, tx + pad, y, 0xFFFFFF)
                y += lineH
            }
        }
        context.matrices.pop()
    }

    private fun renderTooltip(context: DrawContext, entry: AuctionEntry, mouseX: Int, mouseY: Int) {
        if (entry.type == "POKEMON") {
            renderPokemonTooltip(context, entry, mouseX, mouseY)
        } else {
            renderItemTooltip(context, entry, mouseX, mouseY)
        }
    }

    // 精灵悬停信息：类型/性格/特性/持有物/IV + 拍卖状态（照搬上架界面 tooltip 风格）
    private fun renderPokemonTooltip(context: DrawContext, entry: AuctionEntry, mouseX: Int, mouseY: Int) {
        // 静态行缓存：内容只取决于条目（见 tooltipCacheKey 字段注释），悬停目标变化时才重建
        if (tooltipCacheKey != entry.id) {
            tooltipCacheKey = entry.id
            val extra = entry.extraData
            val hp = StatNames.HP
            val atk = StatNames.ATK
            val def = StatNames.DEF
            val spa = StatNames.SP_ATK
            val spd = StatNames.SP_DEF
            val spe = StatNames.SPEED
            val primaryType = extra["primaryType"] ?: ""
            val secondaryType = extra["secondaryType"] ?: ""
            val typeText = (if (primaryType.isNotEmpty()) Text.translatable(primaryType).string else "-") +
                if (secondaryType.isNotEmpty()) " + ${Text.translatable(secondaryType).string}" else ""

            val staticLines = mutableListOf<Pair<Text?, Int>>()
            staticLines.add(EntryBadgeRenderer.nameWithLevelLine(
                EntryBadgeRenderer.withFusionMarker(
                    EntryBadgeRenderer.nameWithShinyStar(displayName(entry), entry.shiny),
                    EntryBadgeRenderer.isFusionmonRaw(entry.extraData["aspects"])
                ),
                primaryType, entry.level) to 0xFFFFFF)
            // 昵称行：**名字下面一行**、有才画（用户 2026-10-06 定）——
            // ⚠ 必须插在**名字行之后**（索引 0 那行会额外画公母/体型图标）
            EntryBadgeRenderer.nicknameLine(extra["nickname"])?.let { staticLines.add(it to 0xFFFFFF) }
            // 属性行（**含太晶**）：与其余各处共用同一个组装入口，别再各拼各的
            staticLines.add(
                com.shusheng.cobblemarket.util.TypeTextColors.typeLineWithTera(
                    primaryType, secondaryType, extra["teraType"].orEmpty()
                ) to 0xFFFFFF)
            // 极巨行：属性行下面、有才显示（与市场侧走同一个组装入口）
            com.shusheng.cobblemarket.util.PokemonExtraLines.dynamax(
                extra["gmaxFactor"] == "true", extra["dmaxLevel"]?.toIntOrNull() ?: 0
            )?.let { staticLines.add(it to 0xFFFFFF) }
            // 性格 + 特性同一行：走共用入口（两段间的间距只在 EntryBadgeRenderer 里定义）
            staticLines.add(
                EntryBadgeRenderer.natureAbilityLine(
                    extra["natureBase"] ?: "", extra["nature"] ?: "", extra["ability"] ?: ""
                ) to 0xFFFFFF
            )
            extra["ball"]?.takeIf { it.isNotEmpty() }?.let {
                staticLines.add(ItemNameText.ballLine(it, extra["ballItem"].orEmpty()) to 0xFFFFFF)
            }
            val heldItemId = extra["heldItemId"].orEmpty()
            val hasHeldItem = heldItemId.isNotEmpty() &&
                Identifier.tryParse(heldItemId)?.let { Registries.ITEM.get(it) != Registries.ITEM.get(Identifier.of("minecraft", "air")) } == true
            var heldItemLine = -1
            if (hasHeldItem) {
                heldItemLine = staticLines.size
                staticLines.add(Text.translatable("cobblemarket.gui.tooltip_held") to 0xFFFFFF)
            }
            staticLines.add(Text.translatable("cobblemarket.gui.tooltip_ivs") to 0xFFFFFF)
            staticLines.add(Text.literal("  $hp: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsHp"]?.toIntOrNull() ?: 0, htExtra(extra, "htHp"))}").append(Text.literal("  EV: ${extra["evsHp"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)) to 0x66FF66); staticLines.add(Text.literal("  $atk: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsAtk"]?.toIntOrNull() ?: 0, htExtra(extra, "htAtk"))}").append(Text.literal("  EV: ${extra["evsAtk"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)) to 0xFF6666)
            staticLines.add(Text.literal("  $def: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsDef"]?.toIntOrNull() ?: 0, htExtra(extra, "htDef"))}").append(Text.literal("  EV: ${extra["evsDef"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)) to 0xFFCC66); staticLines.add(Text.literal("  $spa: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsSpAtk"]?.toIntOrNull() ?: 0, htExtra(extra, "htSpAtk"))}").append(Text.literal("  EV: ${extra["evsSpAtk"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)) to 0x6699FF)
            staticLines.add(Text.literal("  $spd: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsSpDef"]?.toIntOrNull() ?: 0, htExtra(extra, "htSpDef"))}").append(Text.literal("  EV: ${extra["evsSpDef"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)) to 0x66FF99); staticLines.add(Text.literal("  $spe: ${com.shusheng.cobblemarket.util.TextUtil.ivText(extra["ivsSpd"]?.toIntOrNull() ?: 0, htExtra(extra, "htSpd"))}").append(Text.literal("  EV: ${extra["evsSpd"]?.toIntOrNull() ?: 0}").formatted(Formatting.RED)) to 0xFF99FF); staticLines.add(Text.translatable("cobblemarket.gui.friendship", extra["friendship"]?.toIntOrNull() ?: 0) to 0xFF99CC)
            // 初始训练家行：亲密度下面（与市场侧同位置）
            com.shusheng.cobblemarket.util.PokemonExtraLines.originalTrainer(extra["ot"].orEmpty())
                ?.let { staticLines.add(it to 0xFFFFFF) }

            // 技能块（**总是画** —— Cobblemon 里不存在没技能的精灵）：分割线 + 两行技能 + 分割线
            var movesLine = -1
            if (MoveText.hasAny(extra["moves"].orEmpty())) {
                movesLine = staticLines.size
                staticLines.add(null to 0)
            }
            // 证章区块：技能块下方，只有图标行（下方那条分割线由拍卖信息前的分割线充当）
            var marksLine = -1
            if (extra["marks"].orEmpty().isNotEmpty()) {
                marksLine = staticLines.size
                staticLines.add(null to 0)
            }
            var mw = 0; staticLines.forEach { it.first?.let { t -> mw = maxOf(mw, textRenderer.getWidth(t)) } }
            // 名字行尾部图标（公母 + 体型徽章）不计入文本宽度，单独补上
            staticLines[0].first?.let { mw = maxOf(mw, EntryBadgeRenderer.nameLineWidth(it, extra["gender"] ?: "", extra["size"] ?: "")) }
            if (heldItemLine >= 0) {
                mw = maxOf(mw, textRenderer.getWidth(staticLines[heldItemLine].first!!) + 14)
            }
            // 证章行宽：⚠ **不再参与** mw（原先按固定 10 个算 12px 格的方式已废弃）
            if (marksLine >= 0) {
                // ⚠ 证章**不再参与** mw（方向反过来：窗口宽度决定证章排几个，见 marksPerRow）
            }
            mw = maxOf(mw, EntryBadgeRenderer.movesBlockWidth(extra["moves"].orEmpty()))
            tooltipCacheStaticLines = staticLines
            tooltipCacheHeldLine = heldItemLine
            tooltipCacheMaxWidth = mw
            tooltipCacheMovesLine = movesLine
            tooltipCacheMarksLine = marksLine
        }
        // 动态行（当前价/倒计时/领先者随出价与时间变化）每帧构建
        val lines = tooltipCacheStaticLines.toMutableList()
        // 分割线：上方精灵信息，下方拍卖信息。
        // ⚠ **只有存在证章块时才加**：这条线本来是**证章块的下分割线**（证章块自己只往列表里加了
        //   图标行，见上面 staticLines 那边的注释「下方那条分割线由拍卖信息前的分割线充当」）——
        //   没有证章时它就是凭空多出来的一条，与市场行悬停窗对不上
        //（2026-09-29 用户报「拍卖场的精灵行在没有证章时多显示了一条分割线」）
        if (tooltipCacheMarksLine >= 0) lines.add(null to 0xFFFFFF)
        lines.add(Text.translatable("cobblemarket.auction.seller").append(entry.sellerName) to 0xFFFFFF)
        // ⚠ 货币单位**不拼进文本**，由下面的渲染循环补在行尾（物品货币时是那件物品的图标）——
        //   先记下这行的下标（lines 里还混着分割线 / 技能块 / 证章块这些 null 行，不能靠数）
        val priceRow = lines.size
        val priceLine = Text.translatable("cobblemarket.auction.current_price").append(displayPriceText(entry))
        lines.add((if (entry.bidCount > 0)
            priceLine.append(Text.literal("  ×${entry.bidCount}").formatted(Formatting.GRAY))
        else priceLine) to 0xFFFFFF)
        lines.add(
            // ⚠ 颜色与行内**同源**（RemainingTime.color）：行里不足 5 分钟是红色告警，
            //   悬停窗原来固定白 ⇒ 最该显眼的那一行反而没提示（用户 2026-09-26 报）
            Text.translatable("cobblemarket.auction.ends").append(
                com.shusheng.cobblemarket.util.RemainingTime.text(entry.endsAt, "cobblemarket.auction.ending")
            ) to com.shusheng.cobblemarket.util.RemainingTime.color(entry.endsAt))
        if (entry.currentBidderName.isNotEmpty()) {
            lines.add(Text.translatable("cobblemarket.auction.leader").append(entry.currentBidderName) to 0xFFDD66)
        }
        if (isMine(entry)) {
            lines.add(Text.literal(Text.translatable("cobblemarket.auction.mine_mark").string) to 0x55FF55)
        }

        // ⚠ 价格行还要加单位宽（单位画在行尾、不在文本里）—— 漏了提示框会算窄、图标顶出边框
        val priceUnitW = currencyUnitWidth(textRenderer, entry.isPoints)
        var mw = tooltipCacheMaxWidth
        for (i in tooltipCacheStaticLines.size until lines.size) {
            lines[i].first?.let { t -> mw = maxOf(mw, textRenderer.getWidth(t) + if (i == priceRow) priceUnitW else 0) }
        }
        val heldItemLine = tooltipCacheHeldLine
        val movesLine = tooltipCacheMovesLine
        val marksLine = tooltipCacheMarksLine
        val marks = if (marksLine >= 0) entry.extraData["marks"].orEmpty().split(",").filter { it.isNotEmpty() } else emptyList()
        val movesRaw = entry.extraData["moves"].orEmpty()
        // 能力值六边形（2026-11-05）：与市场行悬停窗同一套 —— 顶部对齐、按可用高度反算，
        // 左侧按实际标签宽度回缩；拍卖的能力值由服务端写进 extraData（键缺失 = 不画）
        val textMaxW = mw
        val chartStats = com.shusheng.cobblemarket.client.StatsChart.of(entry.extraData)
        var chartScale = 0f
        var chartW = 0
        var chartInset = 0
        if (chartStats != null) {
            val blockTopLine = when {
                movesLine >= 0 -> movesLine
                marksLine >= 0 -> marksLine
                else -> tooltipCacheStaticLines.size
            }
            chartScale = com.shusheng.cobblemarket.client.StatsChart.scaleForAvailableHeight(blockTopLine * 10 - 1)
            chartW = com.shusheng.cobblemarket.client.StatsChart.widthFor(chartScale)
            chartInset = com.shusheng.cobblemarket.client.StatsChart.leftInset(textRenderer, chartScale)
            mw = maxOf(mw, textMaxW + 4 + chartW - chartInset)
        }
        val pad = 4
        // 证章超过一行时第二行「+N」额外占 12px
        val marksExtra = if (marksLine >= 0 && marks.size > EntryBadgeRenderer.marksPerRow(mw)) 12 else 0
        // 行数按屏幕高钳制（叠上技能块 / 证章后仍可能超屏）—— 见 [clampTooltipRows]
        clampTooltipRows(lines, height) { n -> Text.translatable("cobblemarket.gui.tooltip_more", n) to 0xAAAAAA }
            .let { if (it !== lines) { lines.clear(); lines.addAll(it) } }
        val th = lines.size * 10 + pad + marksExtra + EntryBadgeRenderer.movesBlockExtra(movesRaw)
        // 悬停窗**不许把本行的出价按钮整个盖住**（自动 GUI 尺寸下会被屏幕右缘挤到按钮上）
        val (tx, ty) = TooltipPlacement.place(
            mouseX = mouseX, mouseY = mouseY,
            textW = mw, textH = th, pad = pad,
            screenW = width, screenH = height, avoid = bidButtonRects[hoveredRow]
        ) ?: return

        context.matrices.push(); context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, tx - pad, ty - pad, mw + 2 * pad, th + pad, 1, ROW_BACKGROUND_TEX_H)
        // 能力值六边形：与市场同款，从内容顶部画
        if (chartStats != null) {
            val centerX = (tx + textMaxW + 4 - chartInset + chartW / 2f).toInt()
            com.shusheng.cobblemarket.client.StatsChart.draw(
                context, textRenderer, centerX, ty, chartStats, chartScale,
            )
        }
        var rowY = ty
        lines.forEachIndexed { i, (line, color) ->
            if (line == null && i == movesLine) {
                // 技能块：分割线 + 两行技能 + 分割线（左对齐版，分割线撑满提示框全宽）
                rowY += EntryBadgeRenderer.drawMovesBlockLeft(context, movesRaw, tx, mw, rowY)
            } else if (line == null && i == marksLine) {
                // 证章图标行：**居中**排（2026-09-29 统一口径，见 docs/pokemon_info_surfaces.md 第七节；「+N」同样居中）
                rowY += EntryBadgeRenderer.drawMarksRow(context, marks, tx, rowY, mw, centered = true)
            } else if (line == null) {
                // 分割线：1px 灰线，撑满提示框全宽（与信息区分隔线一致，不随证章数量变化）
                val rowW = mw
                context.fill(tx, rowY + 4, tx + rowW, rowY + 5, 0xFF888888.toInt())
                rowY += 10
            } else if (i == heldItemLine) {
                context.drawTextWithShadow(textRenderer, line, tx, rowY, color)
                val heldIconX = tx + textRenderer.getWidth(line) + 2
                heldIconStack(entry.extraData)?.let { heldStack ->
                    com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                        itemStack = heldStack,
                        x = heldIconX.toDouble(),
                        y = rowY + 0.0,
                        scale = 0.6,
                        matrixStack = context.matrices
                    )
                }
                // 玩家把携带物设成「隐藏」时注明一句（模型上不显示它，而信息行照常列出）—— 用户 2026-09-26
                if (entry.extraData["heldItemVisible"] == "false") {
                    context.drawTextWithShadow(
                        textRenderer, Text.translatable("cobblemarket.gui.held_hidden"), heldIconX + 12, rowY, 0xAAAAAA
                    )
                }
                rowY += 10
            } else if (i == priceRow) {
                // 当前价行：货币单位补在行尾（物品货币时是那件物品的图标），颜色照金额那段的金色
                val w = context.drawTextWithShadow(textRenderer, line, tx, rowY, color)
                drawCurrencyUnit(context, textRenderer, entry.isPoints, w, rowY, 0xFFAA00)
                rowY += 10
            } else if (i == 0) {
                // 第一行（名字★Lv）带公母图标
                EntryBadgeRenderer.drawNameLineLeft(context, line, entry.extraData["gender"] ?: "", tx, rowY, color, entry.extraData["size"] ?: "")
                rowY += 10
            } else {
                context.drawTextWithShadow(textRenderer, line, tx, rowY, color)
                rowY += 10
            }
        }
        context.matrices.pop()
    }

    // 物品悬停信息（简洁版；当前价用货币蓝，与全界面统一）
    private fun renderItemTooltip(context: DrawContext, entry: AuctionEntry, mouseX: Int, mouseY: Int) {
        // 静态行（名称/卖家）缓存；价格/倒计时/领先者为动态行每帧构建（见 itemTooltipCacheKey 字段注释）
        if (itemTooltipCacheKey != entry.id) {
            itemTooltipCacheKey = entry.id
            itemTooltipCacheLines = buildItemStaticLines(entry, TooltipType.BASIC)
            var mw = 0
            itemTooltipCacheLines.forEach { mw = maxOf(mw, textRenderer.getWidth(it.first)) }
            itemTooltipCacheMaxWidth = mw
            itemTooltipAdvancedLines = null
            itemTooltipAdvancedMaxWidth = 0
        }
        // 按住 Shift 展开完整词条 / Ctrl（F3+H 开启）展开调试信息（照原版背包悬停；按需构建缓存防每帧解析 NBT 掉帧）
        var staticBase = itemTooltipCacheLines
        var maxWidth = itemTooltipCacheMaxWidth
        if (com.shusheng.cobblemarket.client.ItemComponentsDisplay.hoverExpanded()) {
            val type = com.shusheng.cobblemarket.client.ItemComponentsDisplay.tooltipTypeForHover()
            if (itemTooltipAdvancedLines == null || itemTooltipAdvancedType != type) {
                itemTooltipAdvancedType = type
                itemTooltipAdvancedLines = buildItemStaticLines(entry, type)
                var amw = 0
                itemTooltipAdvancedLines!!.forEach { amw = maxOf(amw, textRenderer.getWidth(it.first)) }
                itemTooltipAdvancedMaxWidth = amw
            }
            staticBase = itemTooltipAdvancedLines!!
            maxWidth = itemTooltipAdvancedMaxWidth
        } else {
            itemTooltipAdvancedType = null
        }
        val lines = staticBase.toMutableList()
        // ⚠ 货币单位**不拼进文本**，由下面的渲染循环补在行尾（物品货币时是那件物品的图标）——
        //   先记下这行的下标（lines 里还混着分割线 / 技能块 / 证章块这些 null 行，不能靠数）
        val priceRow = lines.size
        val priceLine = Text.translatable("cobblemarket.auction.current_price").append(displayPriceText(entry))
        lines.add((if (entry.bidCount > 0)
            priceLine.append(Text.literal("  ×${entry.bidCount}").formatted(Formatting.GRAY))
        else priceLine) to 0xFFFFFF)
        lines.add(
            // ⚠ 颜色与行内**同源**（RemainingTime.color）：行里不足 5 分钟是红色告警，
            //   悬停窗原来固定白 ⇒ 最该显眼的那一行反而没提示（用户 2026-09-26 报）
            Text.translatable("cobblemarket.auction.ends").append(
                com.shusheng.cobblemarket.util.RemainingTime.text(entry.endsAt, "cobblemarket.auction.ending")
            ) to com.shusheng.cobblemarket.util.RemainingTime.color(entry.endsAt))
        if (entry.currentBidderName.isNotEmpty()) {
            lines.add(Text.translatable("cobblemarket.auction.leader").append(entry.currentBidderName) to 0xFFDD66)
        }
        if (isMine(entry)) {
            lines.add(Text.literal(Text.translatable("cobblemarket.auction.mine_mark").string) to 0x55FF55)
        }

        // ⚠ 价格行还要加单位宽（单位画在行尾、不在文本里）—— 漏了提示框会算窄、图标顶出边框
        val priceUnitW = currencyUnitWidth(textRenderer, entry.isPoints)
        for (i in staticBase.size until lines.size) {
            maxWidth = maxOf(maxWidth, textRenderer.getWidth(lines[i].first) + if (i == priceRow) priceUnitW else 0)
        }

        // 行数按屏幕高钳制（Shift / Ctrl 展开可能几十行）—— 见 [clampTooltipRows]
        clampTooltipRows(lines, height) { n -> Text.translatable("cobblemarket.gui.tooltip_more", n) to 0xAAAAAA }
            .let { if (it !== lines) { lines.clear(); lines.addAll(it) } }
        val padding = 4
        val tooltipHeight = lines.size * 10 + padding
        // 物品行同样有「出价」按钮 → 一样不许把本行按钮盖住一半以上（与精灵行同源，见 bidButtonRects）
        val (tx, ty) = TooltipPlacement.place(
            mouseX = mouseX, mouseY = mouseY,
            textW = maxWidth, textH = tooltipHeight, pad = padding,
            screenW = width, screenH = height, avoid = bidButtonRects[hoveredRow]
        ) ?: return

        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, tx - padding, ty - padding, maxWidth + 2 * padding, lines.size * 10 + 2 * padding, 1, ROW_BACKGROUND_TEX_H)
        lines.forEachIndexed { i, (line, color) ->
            val w = context.drawTextWithShadow(textRenderer, line, tx, ty + i * 10, color)
            // 当前价行：货币单位补在行尾（物品货币时是那件物品的图标）
            if (i == priceRow) drawCurrencyUnit(context, textRenderer, entry.isPoints, w, ty + i * 10, 0xFFAA00)
        }
        context.matrices.pop()
    }

    /** 出价弹窗物品词条构建（原版 tooltip 去首行物品名；type 区分 BASIC/ADVANCED） */
    private fun buildBidItemLines(entry: AuctionEntry, type: TooltipType): List<Text> {
        val out = mutableListOf<Text>()
        entry.renderNbt()?.let { nbt ->
            client?.world?.registryManager?.let { rm ->
                val stack = ItemStack.fromNbtOrEmpty(rm, nbt)
                if (!stack.isEmpty) {
                    out.addAll(com.shusheng.cobblemarket.client.ItemComponentsDisplay.itemTooltip(stack, client?.player, type).drop(1))
                }
            }
        }
        return out
    }

    /** 物品悬停静态行构建（名称 + 物品词条 + 卖家）；type 区分 BASIC/ADVANCED（Shift 展开） */
    private fun buildItemStaticLines(entry: AuctionEntry, type: TooltipType): List<Pair<Text, Int>> {
        val staticLines = mutableListOf<Pair<Text, Int>>()
        // 物品名走**稀有度色**（原先 `Text.literal(String)` ⇒ 白字）—— 见 [EntryBadgeRenderer.auctionNameText]
        staticLines.add(EntryBadgeRenderer.auctionNameText(entry) to 0xFFFFFF)
        // 物品词条（附魔/名称等；原版 tooltip 去首行物品名，与名称行去重）
        entry.renderNbt()?.let { nbt ->
            client?.world?.registryManager?.let { rm ->
                val stack = ItemStack.fromNbtOrEmpty(rm, nbt)
                if (!stack.isEmpty) {
                    staticLines.addAll(
                        com.shusheng.cobblemarket.client.ItemComponentsDisplay.itemTooltip(stack, client?.player, type)
                            .drop(1).map { it to 0xFFFFFF }
                    )
                }
            }
        }
        staticLines.add(Text.translatable("cobblemarket.auction.seller").append(entry.sellerName) to 0xFFFFFF)
        return staticLines
    }

    // ── 交互 ──

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        // 筛选展开列表滚动
        if (filterListOpen.isNotEmpty()) {
            val total = when (filterListOpen) {
                "type" -> typeOptions.size + 1
                // ⚠ 太晶与属性共用同一份候选 ⇒ 总数也要跟这里对上，漏了 = **展开后滚不动**（用户实测报过）
                "tera" -> typeOptions.size + 1
                "ability" -> abilityOptions.size + 1
                "nature" -> natureOptions.size + 1
                else -> 0
            }
            if (total > MAX_FILTER_LIST_ROWS) {
                filterListScroll = (filterListScroll - verticalAmount.toInt()).coerceIn(0, total - MAX_FILTER_LIST_ROWS)
                rebuildFilterList()
            }
            return true
        }
        // 面板内滚动（内容比面板高时才有用）：鼠标落在面板上才滚，否则滚的是下面的列表
        if (currentTab == 0 && filterExpanded && filterPanelHeight() < FILTER_PANEL_HEIGHT &&
            mouseX >= MarketPanelBackground.filterLeft(width) &&
            mouseX < MarketPanelBackground.filterLeft(width) + MarketPanelBackground.filterWidth(width)
        ) {
            filterPanelScroll = (filterPanelScroll - verticalAmount.toInt() * 10)
                .coerceIn(0, FILTER_PANEL_HEIGHT - filterPanelHeight())
            applyFilterVisibility()
            return true
        }
        // 分类网格滚动（物品 tab；**整行**滚，保证格子始终对齐）
        if (gridShown() && gridMaxScrollRow() > 0 && isOverGrid(mouseX, mouseY)) {
            categoryScrollRow = (categoryScrollRow - verticalAmount.toInt()).coerceIn(0, gridMaxScrollRow())
            applyFilterVisibility()
            return true
        }
        scrollOffset = (scrollOffset - verticalAmount.toInt()).coerceIn(0, maxOf(0, displayCount() - getMaxVisibleRows()))
        rebuildBidButtons()
        return true
    }

    private fun isInputFieldFocused() = focused?.let { f -> f === searchField || f === bidField } ?: false

    private fun isMouseOverAnyInput(mouseX: Double, mouseY: Double): Boolean =
        searchField?.isMouseOver(mouseX, mouseY) == true ||
        bidField?.isMouseOver(mouseX, mouseY) == true

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        // 图标点击叫声：弹窗图标精确命中；**弹窗打开时不做整行触发** —— 整行判定只看 y，
        // 弹窗里精灵图标与输入框的 y 挨得近，会误把点输入框当成点图标
        // 先按图标矩形精确命中（弹窗里的图标照样能点），再考虑整行 —— 整行判定只看 y，
        // 弹窗里精灵图标与输入框挨得近，会误把点输入框当成点图标，所以弹窗时不整行触发
        if (button == 0 && !IconCryClick.playIconAt(mouseX, mouseY) && bidEntry == null) {
            val rowL = width / 2 - panelWidth / 2
            IconCryClick.playRowAt(mouseX, mouseY, rowL, rowL + panelWidth - 50)
        }
        val wasInInput = isInputFieldFocused()
        val result = super.mouseClicked(mouseX, mouseY, button)
        if (wasInInput && !isMouseOverAnyInput(mouseX, mouseY)) {
            focused = null
        }
        return result
    }

    override fun resize(client: MinecraftClient, width: Int, height: Int) {
        val wasOpen = bidEntry != null
        val savedEntry = bidEntry
        val savedText = bidField?.text ?: ""
        super.resize(client, width, height)
        if (wasOpen) {
            bidEntry = null
            openBidDialog(savedEntry!!)
            bidField?.text = savedText
        }
    }

    // 挂单 extra 中的特训值（字符串，缺省/负数 = 未特训）
    private fun htExtra(extra: Map<String, String>, key: String): Int = extra[key]?.toIntOrNull() ?: -1

    override fun shouldPause() = false

    private companion object {
        val GENDER_ICON_MALE = Identifier.of("cobblemon", "textures/gui/pc/gender_icon_male.png")
        val GENDER_ICON_FEMALE = Identifier.of("cobblemon", "textures/gui/pc/gender_icon_female.png")
        val POKEMON_SLOT_TEXTURE = Identifier.of("cobblemarket", "textures/gui/pokemon/pokemon_slot.png")
        val HAMMER_TEX_LEFT = Identifier.of("cobblemarket", "textures/gui/auction/auction_gavel_left.png")
        val HAMMER_TEX_LEFT_NO = Identifier.of("cobblemarket", "textures/gui/auction/auction_gavel_left_no.png")
        const val MAX_FILTER_LIST_ROWS = 8

        // 列表请求的最小间隔：服务端 `auction_list` 节流窗口 500ms + 100ms 余量
        // （窗口同宽时网络抖动会让请求恰好落进服务端窗口被静默丢弃，照 MarketScreen 的取值口径）
        const val LIST_REQUEST_INTERVAL_MS = 600L
    }
}
