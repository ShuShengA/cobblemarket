package com.shusheng.cobblemarket.screen

import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState
import com.cobblemon.mod.common.pokemon.RenderablePokemon
import com.cobblemon.mod.common.client.settings.ServerSettings
import com.cobblemon.mod.common.pokemon.PokemonSizeCategory
import com.cobblemon.mod.common.pokemon.Species
import com.shusheng.cobblemarket.client.CloseAnimation
import com.shusheng.cobblemarket.client.GachaTierCache
import com.shusheng.cobblemarket.client.ItemSearchIndex
import com.shusheng.cobblemarket.client.PhotoImageCodec
import com.shusheng.cobblemarket.client.PhotoTextureIds
import com.shusheng.cobblemarket.client.drawItemWithBar
import com.shusheng.cobblemarket.client.icon.IconRegistry
import com.shusheng.cobblemarket.client.icon.PokemonIconRenderer
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.currency.GACHA_SOURCE_ALL_ID
import com.shusheng.cobblemarket.currency.GACHA_TEMPLATE_SPECIES
import com.shusheng.cobblemarket.currency.GachaItemPick
import com.shusheng.cobblemarket.currency.GachaItemTemplate
import com.shusheng.cobblemarket.currency.GachaSource
import com.shusheng.cobblemarket.currency.GachaSpeciesPick
import com.shusheng.cobblemarket.currency.GachaTier
import com.shusheng.cobblemarket.currency.GachaTierKind
import com.shusheng.cobblemarket.currency.effectiveKind
import com.shusheng.cobblemarket.currency.MAX_GACHA_ITEMS
import com.shusheng.cobblemarket.currency.MAX_GACHA_TIERS
import com.shusheng.cobblemarket.network.MarketResultPayload
import com.shusheng.cobblemarket.currency.MAX_GACHA_SOURCES
import com.shusheng.cobblemarket.currency.MAX_GACHA_SPECIES_PICKS
import com.shusheng.cobblemarket.currency.MAX_GACHA_TIER_NAME_LENGTH
import com.shusheng.cobblemarket.currency.ShopItemSpec
import com.shusheng.cobblemarket.currency.ShopPokemonSpec
import com.shusheng.cobblemarket.market.ItemRuleComponents
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.util.SpeciesText
import com.shusheng.cobblemarket.util.TextUtil
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.tooltip.Tooltip
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.item.ItemStack
import net.minecraft.registry.Registries
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * **抽奖店奖池管理界面**（2026-11-28，P1b；2026-11-29 奖池重做）。
 *
 * - 档位列表：名称 · 类型 · 概率 · 闪率 · 内容数；点行编辑，底部新增
 * - **档位编辑 = 大布局**（2026-11-29 用户要求，不单开界面）：
 *   - **左栏 = 表单**（名称 / 权重 / 闪率 / 档位类型），左右紧贴背景边框内缘（`POOL_EDGE`，照抽奖店界面）
 *   - **右栏 = 精灵行列表**（物种档 / 两者档）或**物品行列表**（物品档）：
 *     全物种按**全国图鉴号**排序，行 = 20px 槽底 + 3D 模型 + `#%03d` + 属性色名字，
 *     顶部搜索框（名字 / 编号 / id），**左键切换选中**（选中 = 整行背景段 2）、
 *     右键已选精灵选形态；物品列表同款（空查询 = 全量）
 * - 生成模板（等级 / IV / 性格 / 球 …，与物种无关的生成字段）
 *
 * ⚠ 2026-11-29 用户拍板：**标签退役、禁止名单入口移除**（勾选即精确控制）。
 *   `GachaTier.labels` / `CustomShop.gachaBans` / `gachaItemBans` 字段**保留**（存档只增不改），
 *   服务端过滤也保留（旧档兼容）；本界面不再编辑它们（labels 原样写回，bans 不由界面触碰）。
 *
 * ⚠ 权限判断在服务端（`points.shop`）；本界面只是入口，客户端也判一次避免误开。
 */
class GachaTierAdminScreen(
    private val shopId: String,
    private val shopName: String,
    private val returnScreen: Screen? = null,
) : Screen(Text.literal(shopName.ifEmpty { shopId })) {

    private data class BgRect(val x: Int, val y: Int, val w: Int, val h: Int)

    private enum class Dialog { NONE, TIER, TEMPLATE }

    /** 候选浮层：档位编辑右栏「选形态」+ 模板窗「球种」小窗口 */
    private enum class Picker { NONE, ASPECT, BALL }

    /** 候选行：显示文本 + 值 + 命中矩形 + 是否已选 + 行首物品图标（球种用） */
    private class PickerRow(
        val value: String,
        val label: Text,
        val rect: IntArray = IntArray(4),
        val checked: Boolean = false,
        val stack: ItemStack? = null,
    )

    /** 行首 3D 图标缓存项：RenderablePokemon 与 FloatingState 成对复用（照黑名单面板列表的 iconData） */
    private class RowIcon(val renderable: RenderablePokemon, val state: FloatingState)

    private var backButton: NineSliceButton? = null
    private var dialog = Dialog.NONE

    /** 正在编辑的档位 id；null = 新建 */
    private var editTierId: String? = null

    // 档位编辑草稿
    private var draftName = ""
    private var draftWeight = "1"
    private var draftShiny = ""
    /** 档位播报（2026-11-29）：抽到本档任何奖品时全服播报；草稿，保存档位时写入 */
    private var draftAnnounce = false
    /**
     * 档位颜色（2026-11-30）：0xRRGGBB，只替换奖池格子九宫格内部区的底色；**0 = 不覆盖**。
     * 草稿，保存档位时写入（取消 / 关窗即丢弃）。
     */
    private var draftTierColor = 0
    /** 头目概率（百分数原文；档位级设置，存 `GachaTier.alphaChance`） */
    private var draftAlphaPct = ""

    // ── 档位颜色盘（照搬照片编辑器的色相条 + 饱和度/明度方块，2026-11-30）──
    private var tierColorPickerOpen = false
    private var tierColorButton: NineSliceButton? = null
    private var tierPickerHue = 0f
    private var tierPickerSat = 0f
    private var tierPickerVal = 0f
    /** 0 = 没在拖；1 = 拖 SV 方块；2 = 拖色相条 */
    private var tierPickerDragMode = 0
    private var tierSvTextureId: Identifier? = null
    private var tierSvTexture: NativeImageBackedTexture? = null
    private var tierSvImage: NativeImage? = null
    private var tierPickerRect = IntArray(4)
    private var tierPickerSvRect = IntArray(4)
    private var tierPickerHueRect = IntArray(4)
    private var tierPickerPreviewRect = IntArray(4)
    private var tierPickerResetRect = IntArray(4)
    /**
     * 当前**编辑中的内容 tab**（右栏列出哪类候选）：POKEMON = 精灵、ITEM = 物品。
     *
     * ⚠ 这**不是档位类型**（2026-11-29 用户拍板：那三个按钮不是类型）—— 档位的实际类型
     * 由内容自动推导（`GachaTier.effectiveKind`）：只有精灵 = 精灵档、只有物品 = 物品档、
     * 两类都有 = 两者档。「两者」不再是可选状态。
     */
    private var editorTab = GachaTierKind.POKEMON
    /** 奖池成员（**全局唯一列表**；来源行只是筛选视图，勾选态跨行共享 —— 2026-11-29 用户拍板） */
    private val draftSpecies = mutableListOf<GachaSpeciesPick>()
    private val draftItems = mutableListOf<GachaItemPick>()

    // ── 来源行（筛选书签，2026-11-29）──
    // 「所有物种」/「gen1」等行各自是「从哪个范围看奖池」；成员不挂在行上。
    /** 来源行书签（同一筛选只留一行；标签行 id = `label_<标签>`） */
    private val draftSources = mutableListOf<GachaSource>()
    /** 当前选中的来源行 id（null = 未选，右侧不显示精灵列表） */
    private var selectedSourceId: String? = null
    private var sourceScroll = 0
    /** 「精灵标签」按钮展开态（容器区显示标签候选） */
    private var labelExpanded = false
    private var labelScroll = 0
    /** 标签物种集合 / 排序列表缓存（按行计数与右侧候选用） */
    private val labelSpeciesIdsCache = HashMap<String, Set<String>>()
    private val labelSpeciesListCache = HashMap<String, List<Species>>()
    /** 容器区滚动条（⚠ 一帧两条滚动条必须各持一个实例，见 ScrollBar 类注释） */
    private val sourceScrollBar = ScrollBar()
    /** 容器区命中区（背景阶段填） */
    private val sourceRowHits = mutableListOf<Pair<GachaSource, IntArray>>()
    private val sourceDeleteHits = mutableListOf<Pair<GachaSource, IntArray>>()
    private val labelHits = mutableListOf<Pair<String, IntArray>>()

    /**
     * 物品 tab 左栏：**创造模式物品栏分组行**（用户 2026-11-29 口径 —— 与精灵标签行同构：
     * 点一个分组，右栏只列该栏位的物品）。
     * [selectedItemGroup] = 选中的分组下标（-1 = 所有物品 / 未选）。
     */
    private var selectedItemGroup = -1
    /** 物品分组行的命中区（全局行下标 to 矩形；背景阶段填，点击 / 前景读） */
    private val itemGroupHits = mutableListOf<Pair<Int, IntArray>>()
    /** 物品分组行尾「清除」按钮的命中区（该组已选 > 0 才出现；点击 = 清空该组已选物品） */
    private val itemGroupClearHits = mutableListOf<Pair<Int, IntArray>>()

    // ── 生成模板草稿（2026-11-28，P1b-2b）──
    // 只放**与物种无关**的字段：特性 / 技能 / 变体依赖具体物种（抽中什么物种用什么物种的默认），
    // 不放进模板。数据在档位「保存」时写进 GachaTier.template（SNBT 随奖池一起存）。
    // ⚠ 性别 / 性格 / 太晶**不进模板**（2026-11-29 用户拍板）：抽奖是开盲盒，不是指定购买，
    //   这些一律随机；数据类里字段仍在（RP 商城共用），抽奖模板只是永远不写它们。
    //   **球种例外**：默认随机（空 = 不写），但允许从候选里指定（用户 2026-11-29 单独要求）。
    private var tplLevel = ""
    private var tplMinIvs = ""
    /** 球种（"" = 随机 / 用工厂默认；用户可从候选里选 —— 2026-11-29 拍板） */
    private var tplBall = ""
    /** 体型档位下标：0 = 随机，1..N = PokemonSizeCategory 对应档（照 RP 商城循环按钮） */
    private var tplSize = 0
    private var tplTradeable = true
    /** 极巨等级（0~10；默认 "0"，照 RP 商城预填 0） */
    private var tplDmax = "0"
    /** 打开模板弹窗前的一份快照（点「取消」时恢复） */
    private var tplBackup: ShopPokemonSpec? = null

    // 模板窗控件（2026-11-29 清空重搬：只保留窗口外壳 + **闪光按钮 / 概率框**，
    // 其余生成字段按 RP 商城添加精灵窗**逐个元素**重新搬进来）
    /** 闪光概率（档位级设置，存 `GachaTier.shinyChance`；输入框才是真值） */
    private var tplShinyField: TextFieldWidget? = null
    /** 闪光快捷档位按钮（照 RP 商城：点一下循环档位，把值填进旁边输入框） */
    private var tplShinyButton: NineSliceButton? = null
    /** 等级（1~100，可空 = 不设 / 用默认；左边画「Lv.」前缀） */
    private var tplLevelField: TextFieldWidget? = null
    /** 球种按钮（点开出小窗口候选；随机 = 空值，选中时按钮上带球图标） */
    private var tplBallButton: NineSliceButton? = null
    /** 体型按钮（循环：随机 → XS → S → M → L → XL，照 RP 商城） */
    private var tplSizeButton: NineSliceButton? = null
    /** 极巨等级（0~10，可空 = 不设；左边画「极巨等级」前缀） */
    private var tplDmaxField: TextFieldWidget? = null
    /** 可交易（是/否 切换按钮；默认「是」） */
    private var tplTradeableButton: NineSliceButton? = null
    /**
     * 保底 V 数（循环按钮：不限 → 1V → … → 6V）。
     * ⚠ 与「IV 六项逐项指定」**互斥**（照 RP 商城）—— 本模板**不搬 IV/EV 六项**（用户 2026-11-29 拍板舍弃），
     * 所以这里不需要上锁。
     */
    private var tplMinIvsButton: NineSliceButton? = null
    /** 头目按钮（照闪光按钮：快捷档位循环 + 头目徽章；0% 时置灰） */
    private var tplAlphaButton: NineSliceButton? = null
    /** 头目概率输入框（真实值，支持小数、`%` 占位） */
    private var tplAlphaField: TextFieldWidget? = null
    /** 打开模板窗时的闪光概率快照（点「取消」恢复） */
    private var tplShinyBackup = ""
    /** 打开模板窗时的头目概率快照（点「取消」恢复） */
    private var tplAlphaBackup = ""

    // ── 物品模板（2026-11-29：模板窗分割线下方 —— 抽中物品时的数量范围）──
    /** 数量范围下限（空 = 默认 1） */
    private var tplItemMin = ""
    /** 数量范围上限（空 = 跟下限） */
    private var tplItemMax = ""
    private var tplItemMinBackup = ""
    private var tplItemMaxBackup = ""
    private var tplItemMinField: TextFieldWidget? = null
    private var tplItemMaxField: TextFieldWidget? = null

    private var tplSaveButton: NineSliceButton? = null
    private var tplCancelButton: NineSliceButton? = null
    private var tplCloseButton: NineSliceButton? = null

    // 档位编辑窗控件
    private var nameField: TextFieldWidget? = null
    private var weightField: TextFieldWidget? = null
    private val dialogButtons = mutableListOf<NineSliceButton>()

    // 候选浮层
    private var picker = Picker.NONE
    /** 形态选择的目标：draftSpecies 下标 */
    private var pickerAspectIndex = -1
    private val pickerRows = mutableListOf<PickerRow>()
    /** 候选浮层滚动偏移（候选多于一屏时滚轮滚动） */
    private var pickerScroll = 0
    /** 候选浮层几何 / 总行数（[drawPickerBackground] 背景阶段填，前景 / 滚动计数用） */
    private var pickerStartX = 0
    private var pickerStartY = 0
    private var pickerRowW = 0
    private var pickerTotalRows = 0

    // ── 右栏：全物种 / 全物品行列表（2026-11-29 奖池重做：勾选即精确控制）──
    private var pickerSelField: TextFieldWidget? = null
    /** 右栏顶部「全选」按钮（选中态 = 当前列表已全部选中；点击在全选 / 取消全选之间切换） */
    private var pickerSelectAllButton: NineSliceButton? = null
    /** 上次「全选」是否被上限截断 —— 真时下一次点击改走取消（防列表比上限多时永远取消不了） */
    private var lastSelectAllCapped = false
    private var pickerSelQuery = ""
    private var pickerSelScroll = 0
    /** 过滤后的物种（搜索词变化才重算；全量按图鉴号排序） */
    private var filteredSpecies: List<Species> = emptyList()
    private var lastSpeciesQuery: String? = null
    /** 全物品列表（itemId → 显示名；随语言懒构建一次） */
    private var allItemsCache: List<Pair<String, Text>>? = null
    private var allItemsLang: String? = null
    private var filteredItems: List<Pair<String, Text>> = emptyList()
    private var lastItemQuery: String? = null
    /** 右栏列表的行命中区（值 → 矩形） */
    private val pickerSelRows = mutableListOf<Pair<String, IntArray>>()
    /** 上次「条目数量已达上限」提示的时间（2 秒节流） */
    private var lastTooManyAt = 0L

    /** 行首 3D 图标缓存：键 = 物种 id + 形态；右栏列表与候选浮层共用 */
    private val rowIcons = HashMap<String, RowIcon>()

    /** 点行编辑的命中区（主界面，渲染时填） */
    private val tierRows = mutableListOf<Pair<String, IntArray>>()

    private var lastCacheVersion = -1

    /**
     * 全物种（按全国图鉴号排序；0 = 无编号的附属物种排最后，再按名字）——
     * 照 CobbleKit 图鉴列表的排序/搜索口径。
     */
    private val allSpeciesSorted: List<Species> by lazy {
        // ⚠ 完整注册表：未实现物种也可以放进奖池（召唤时会用通用模型，2026-12-05 用户确认）
        com.cobblemon.mod.common.api.pokemon.PokemonSpecies.species.sortedWith(
            compareBy<Species>(
                { if (it.nationalPokedexNumber > 0) it.nationalPokedexNumber else Int.MAX_VALUE },
                { it.name.lowercase() }
            )
        )
    }

    // ── 背景 / 位置（与抽奖店同一套口径） ──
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

    private fun texPx(value: Int): Int = (value * bgScale()).roundToInt()

    private fun drawBackgroundScaled(context: DrawContext, x: Int, y: Int, w: Int, h: Int) {
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        context.matrices.scale(w.toFloat() / TEX_W, h.toFloat() / TEX_H, 1f)
        context.drawTexture(BACKGROUND, 0, 0, 0f, 0f, TEX_W, TEX_H, TEX_W, TEX_H)
        context.matrices.pop()
    }

    // ── 档位编辑 = 大布局（2026-11-29 用户要求：不单开界面，左表单 + 右精灵行列表） ──

    /**
     * 档位编辑的**内容区**：左右紧贴主背景边框内缘（[POOL_EDGE]，照抽奖店界面已记录的边界），
     * 上下与主界面的红条分割线 / 底栏对齐。
     */
    private fun tierContentRect(): IntArray {
        val bg = bgRect()
        val inset = borderInset()
        val edge = texPx(POOL_EDGE)
        // 2026-11-29 用户要求「内容上移、下方多显示一行」：顶从 inset+26 收到 inset+6（省 20px）
        val top = bg.y + inset + 6
        val bottom = bg.y + bg.h - texPx(BACK_BOTTOM) - 20 - DIVIDER_GAP
        return intArrayOf(bg.x + edge, top, bg.w - edge * 2, (bottom - top).coerceAtLeast(80))
    }

    /** 左栏（表单）宽：内容宽 45%，限定 280~340（窄窗口下右栏至少留 140） */
    private fun tierLeftW(): Int {
        val contentW = tierContentRect()[2]
        return (contentW * 0.45f).roundToInt().coerceIn(TIER_LEFT_MIN, TIER_LEFT_MAX)
            .coerceAtMost(contentW - 140)
    }

    private fun tierRightX(): Int = tierContentRect().let { it[0] + tierLeftW() + 16 }

    private fun tierRightW(): Int = tierContentRect().let { it[0] + it[2] - tierRightX() }

    /** 右栏列表一屏几行（搜索框占 24，底部提示占 14；行高照 CobbleKit = [SEL_ROW_H]） */
    private fun tierVisibleRows(): Int {
        val rect = tierContentRect()
        // 22 = 搜索框 16 + 间距 6；底部预留 10（提示行 9 + 1px 间隙）——
        // 2026-11-29 用户要求「下方多显示一行」：底部预留从 14 收到 10、列表顶 24→22
        return ((rect[3] - 22 - 10) / SEL_ROW_H).coerceAtLeast(1)
    }

    // ── 控件 ──

    override fun init() {
        super.init()
        // resize 会重跑 init（并把控件重建回主界面）——色盘浮层一并收起，
        // 否则它保持打开、几何停在旧尺寸上，还会继续吞点击
        closeTierColorPicker()
        GachaTierCache.request(shopId)
        rebuildMain()
    }

    private fun rebuildMain() {
        clearChildren()
        tierRows.clear()
        dialogButtons.clear()
        backButton = null
        val bg = bgRect()
        val inset = borderInset()

        backButton = NineSliceButton(
            bg.x + bg.w - inset - BACK_W, bg.y + inset + 3, BACK_W, BACK_H,
            Text.literal(""),
            {
                if (returnScreen != null) {
                    client?.setScreen(returnScreen)
                } else {
                    CloseAnimation.start(null)
                }
            },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        )
        addDrawableChild(backButton!!)

        val footerY = bg.y + bg.h - texPx(BACK_BOTTOM) - 20
        val addW = 100
        val startX = bg.x + bg.w / 2 - addW / 2
        val addTierButton = NineSliceButton(
            startX, footerY, addW, 20,
            Text.translatable("cobblemarket.gacha.admin.add_tier"),
            {
                // 数量上限在**点按钮时**就拦（2026-11-29 用户报：满 8 档后点新增只有失败音、无提示）——
                // 服务端保存时还会再拒一次（最终判据），这里只是把失败原因当场说清楚
                if (GachaTierCache.tiers.size >= MAX_GACHA_TIERS) {
                    fail("cobblemarket.gacha.admin.too_many_tiers")
                } else {
                    openTierDialog(null)
                }
            }
        )
        addDrawableChild(addTierButton)
        // ⚠ 禁止名单入口 2026-11-29 移除（用户拍板：勾选即精确控制，不再需要排除名单）；
        //   存档字段 gachaBans / gachaItemBans 与服务端过滤保留，旧档照旧生效
    }

    // ── 渲染 ──

    /**
     * **所有「底」画在这里**（商店背景 → 行背景 / 槽底 / 弹窗底 / 遮罩）。
     *
     * ⚠⚠ `Screen.render`（`super.render`）第一件事就是重画 `renderBackground`（反汇编确认：
     *   `invokevirtual renderBackground` → 再画 drawables）——**画在 `render()` 里（super.render 之前）
     *   的贴图底色会被这一遍背景整个盖掉**（2026-11-29 实测：行背景/槽底一个像素都不显示，
     *   文字 / 3D 图标因为是独立渲染路径才幸存）。精灵市场 / 上架选择界面同样是
     *   「背景之后画行背景」（它们的行背景就在 renderBackground 里）。
     *
     * ⇒ 顺序约定：**底在 [renderBackground]**（背景之后、控件之前）、
     *   **前景（文字 / 3D 图标）在 `render()` 的 `super.render` 之后**、控件夹在中间。
     */
    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        val bg = bgRect()
        drawBackgroundScaled(context, bg.x, bg.y, bg.w, bg.h)
        when (dialog) {
            Dialog.NONE -> drawMainRowBackgrounds(context, mouseX, mouseY)
            Dialog.TIER -> {
                // 档位色盘打开中：**下层不参与悬停**（鼠标已交给浮层）—— 行背景 / 行尾按钮
                // 不能再按真实鼠标位置高亮（2026-11-30 用户实测报「下层的行还能进入悬停状态」）
                val hoverX = if (tierColorPickerOpen) -1 else mouseX
                val hoverY = if (tierColorPickerOpen) -1 else mouseY
                drawTierRowBackgrounds(context, hoverX, hoverY)
                drawSourceAreaBackgrounds(context, hoverX, hoverY)
                if (picker != Picker.NONE) drawPickerBackground(context, mouseX, mouseY)
            }
            Dialog.TEMPLATE -> {
                drawScreenDimMask(context, width, height)
                val rect = dialogRect()
                drawNineSlice(
                    context, DIALOG_BACKGROUND_TEXTURE,
                    rect[0], rect[1], rect[2], rect[3], 0, DIALOG_BACKGROUND_TEX_H
                )
                if (picker != Picker.NONE) drawPickerBackground(context, mouseX, mouseY)
            }
        }
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        IconRegistry.beginFrame(mouseX, mouseY)
        // 色盘打开时隐藏与它相交的控件 —— **必须在 super.render 之前**（控件就在那里画；
        // 控件文字落屏晚于色盘贴图，见 [updateColorPickerOccludedWidgets] 的说明）
        updateColorPickerOccludedWidgets()
        // ⚠ 前景（文字 / 3D 图标）画在 `super.render` **之后** —— 见 [renderBackground] 的顺序说明
        super.render(context, mouseX, mouseY, delta)
        val bg = bgRect()
        if (dialog == Dialog.NONE) {
            val lineTop = bg.y + borderInset() + 16 + DIVIDER_GAP
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.gacha.admin.title", Text.literal(shopName.ifEmpty { shopId }))
                    .formatted(Formatting.GOLD),
                bg.x + bg.w / 2, bg.y + texPx(TITLE_TOP), 0xFFFFFF
            )
            drawTierListForeground(context, lineTop + 4)
        } else {
            renderDialogForeground(context, mouseX, mouseY, delta)
            // 档位色盘浮层：最后画，盖在列表 / 输入框之上（右栏的 3D 精灵图标已在
            // renderTierForeground 里按色盘打开态隐藏，避免模型「透窗」）
            if (dialog == Dialog.TIER && tierColorPickerOpen) {
                drawTierColorPicker(context, mouseX, mouseY)
            }
        }
    }

    /** 主界面：上下分割线 + 档位行背景（画在 [renderBackground] 里，背景之后） */
    private fun drawMainRowBackgrounds(context: DrawContext, mouseX: Int, mouseY: Int) {
        val bg = bgRect()
        val lineLeft = bg.x + texPx(POOL_EDGE) - DIVIDER_EXTEND
        val lineRight = bg.x + bg.w - texPx(POOL_EDGE) + DIVIDER_EXTEND
        val lineTop = bg.y + borderInset() + 16 + DIVIDER_GAP
        val lineBottom = bg.y + bg.h - texPx(BACK_BOTTOM) - 20 - DIVIDER_GAP
        context.fill(lineLeft, lineTop, lineRight, lineTop + 1, com.shusheng.cobblemarket.client.GuiColors.DIVIDER)
        context.fill(lineLeft, lineBottom, lineRight, lineBottom + 1, com.shusheng.cobblemarket.client.GuiColors.DIVIDER)
        val tiers = GachaTierCache.tiers
        if (tiers.isEmpty()) return
        val listLeft = bg.x + texPx(POOL_EDGE) + 4
        val listW = bg.w - texPx(POOL_EDGE) * 2 - 8
        var y = lineTop + 4
        tiers.forEach { _ ->
            val hovered = mouseX in listLeft..(listLeft + listW) && mouseY in y until (y + ROW_H)
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE, listLeft, y, listW, ROW_H,
                if (hovered) 1 else 0, ROW_BACKGROUND_TEX_H
            )
            y += ROW_H
        }
    }

    /** 主界面档位行的文字（前景，画在 `super.render` 之后）；同时填点击命中区 */
    private fun drawTierListForeground(context: DrawContext, startY: Int) {
        tierRows.clear()
        val bg = bgRect()
        val tiers = GachaTierCache.tiers
        val listLeft = bg.x + texPx(POOL_EDGE) + 4
        val listW = bg.w - texPx(POOL_EDGE) * 2 - 8
        if (tiers.isEmpty()) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.gacha.admin.empty"),
                bg.x + bg.w / 2, startY + 20, 0xAAAAAA
            )
            return
        }
        var y = startY
        val totalWeight = tiers.sumOf { it.weight }.coerceAtLeast(1)
        tiers.forEach { tier ->
            tierRows += tier.id to intArrayOf(listLeft, y, listW, ROW_H)
            val prob = if (tier.weight > 0) tier.weight * 100.0 / totalWeight else 0.0
            // 类型由**内容**推导（与编辑窗 / 服务端保存同一入口）：别读存储字段 kind ——
            // 旧档里的 kind 可能和实际内容对不上
            val kind = tier.effectiveKind()
            // 七列（2026-11-30 追加物品数量列）：名称 / 类型 / 概率 / 闪光 / 头目 / 数量 / 内容数
            // —— 闪 / 头目只对精灵侧有意义（纯物品档「—」），数量只对物品侧有意义（纯精灵档「—」），
            //    两者档全显示（用户 2026-11-30：「两者档也有物品，数量也要显示」）
            val colStep = listW / 7
            var x = listLeft + 6
            // **档位网格预览**（2026-11-30 用户要求）：名称前的迷你**空槽**——
            // 与奖池带/十连结果窗同款「杯子」九宫格底 + `drawDialogInnerTint` 内部染色，
            // 即**渐变处理后的最终网格样子**（同一套预混合渐变，不用点进编辑窗就能看到各档颜色）。
            // 未设色（color=0）= 默认弹窗底色的空槽。只做展示，点行仍进入编辑
            val miniCell = TIER_MINI_CELL
            val miniY = y + (ROW_H - miniCell) / 2
            drawNineSlice(
                context, DIALOG_BACKGROUND_TEXTURE, x, miniY, miniCell, miniCell,
                0, DIALOG_BACKGROUND_TEX_H
            )
            drawDialogInnerTint(context, x, miniY, miniCell, miniCell, tier.color)
            x += miniCell + 6
            context.drawTextWithShadow(textRenderer, Text.literal(tier.name), x, y + 8, 0xFFFFFF)
            x += colStep
            context.drawTextWithShadow(
                textRenderer,
                Text.translatable(
                    when (kind) {
                        GachaTierKind.POKEMON -> "cobblemarket.shop_admin.type.pokemon"
                        GachaTierKind.ITEM -> "cobblemarket.shop_admin.type.item"
                        GachaTierKind.BOTH -> "cobblemarket.shop_admin.type.both"
                    }
                ),
                x, y + 8, 0xAAAAAA
            )
            x += colStep
            context.drawTextWithShadow(textRenderer, Text.literal("${"%.1f".format(prob)}%"), x, y + 8, 0xFFD700)
            x += colStep
            // **纯物品档没有闪光 / 头目概念**（物品不闪、不头目）—— 两列显示「—」。
            // 别把模板里的残留值画出来：精灵档改成物品档后字段还存着旧概率，显示 50% 会
            // 让人以为物品也会闪光（2026-11-29 用户报「纯物品档还显示闪光和阿尔法概率」）
            val hasPokemonSide = kind != GachaTierKind.ITEM // 精灵 / 两者档有闪 / 头目
            val hasItemSide = kind != GachaTierKind.POKEMON // 物品 / 两者档有物品数量
            // 闪光
            if (hasPokemonSide) {
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.gacha.admin.shiny_pct", "%.1f".format(tier.shinyChance * 100.0)),
                    x, y + 8, 0x55FF55
                )
            } else {
                context.drawTextWithShadow(textRenderer, Text.literal("—"), x, y + 8, 0x666666)
            }
            x += colStep
            // 头目
            if (hasPokemonSide) {
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.gacha.admin.alpha_pct", "%.1f".format(tier.alphaChance * 100.0)),
                    x, y + 8, 0xFF9F43
                )
            } else {
                context.drawTextWithShadow(textRenderer, Text.literal("—"), x, y + 8, 0x666666)
            }
            x += colStep
            // **物品数量范围**（2026-11-30 用户要求）：物品 / 两者档显示模板的每件数量范围；
            // 模板未设置 = 每件 1 个，**默认也要显示**；纯精灵档没有数量概念（「—」）
            if (hasItemSide) {
                val minCount = tier.itemTemplate?.minCount ?: 1
                val maxCount = tier.itemTemplate?.maxCount ?: 1
                context.drawTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.gacha.admin.item_qty", minCount, maxCount),
                    x, y + 8, 0xFFFFFF
                )
            } else {
                context.drawTextWithShadow(textRenderer, Text.literal("—"), x, y + 8, 0x666666)
            }
            x += colStep
            context.drawTextWithShadow(
                textRenderer,
                Text.translatable(
                    "cobblemarket.gacha.admin.content_count",
                    // 标签已退役（sources 接管），旧档残留的 labels 不是内容条目 —— 别算进「共 N 项」
                    tier.speciesPicks.size + tier.items.size
                ),
                x, y + 8, 0xAAAAAA
            )
            y += ROW_H
        }
    }

    // ── 弹窗几何（模板窗仍是居中小弹窗；档位编辑用 tierContentRect） ──

    private fun dialogRect(): IntArray {
        // 模板窗是**小腿窗**（284×120）：窄屏时按屏幕收，下限保住 3 格还能放得下（240）
        val w = minOf(TEMPLATE_DIALOG_W, width - 24).coerceAtLeast(240)
        val h = minOf(TEMPLATE_DIALOG_H, height - 24).coerceAtLeast(110)
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    // ── 档位颜色盘（2026-11-30，照搬照片编辑器的色相条 + SV 方块）──

    /** 色盘浮层几何：居中于档位编辑的内容区，窄屏时夹回屏幕内 */
    private fun layoutTierColorPicker() {
        val rect = tierContentRect()
        val x = (rect[0] + (rect[2] - TIER_PICKER_W) / 2)
            .coerceIn(4, (width - TIER_PICKER_W - 4).coerceAtLeast(4))
        val y = (rect[1] + (rect[3] - TIER_PICKER_H) / 2)
            .coerceAtLeast(4)
            .coerceAtMost((height - TIER_PICKER_H - 4).coerceAtLeast(4))
        tierPickerRect = intArrayOf(x, y, TIER_PICKER_W, TIER_PICKER_H)
        tierPickerSvRect = intArrayOf(x + TIER_PICKER_PAD, y + TIER_PICKER_PAD, TIER_PICKER_SV_W, TIER_PICKER_SV_H)
        tierPickerHueRect = intArrayOf(
            x + TIER_PICKER_PAD + TIER_PICKER_SV_W + TIER_PICKER_GAP, y + TIER_PICKER_PAD,
            TIER_PICKER_HUE_W, TIER_PICKER_SV_H
        )
        tierPickerPreviewRect = intArrayOf(
            x + TIER_PICKER_PAD, y + TIER_PICKER_PAD + TIER_PICKER_SV_H + TIER_PICKER_GAP,
            TIER_PICKER_SV_W + TIER_PICKER_GAP + TIER_PICKER_HUE_W, TIER_PICKER_PREVIEW_H
        )
        tierPickerResetRect = intArrayOf(
            x + TIER_PICKER_PAD,
            y + TIER_PICKER_PAD + TIER_PICKER_SV_H + TIER_PICKER_GAP +
                TIER_PICKER_PREVIEW_H + TIER_PICKER_RESET_GAP,
            TIER_PICKER_SV_W + TIER_PICKER_GAP + TIER_PICKER_HUE_W, TIER_PICKER_RESET_H
        )
    }

    /** 被色盘浮层遮挡而临时隐藏的控件 —— 关闭色盘 / 每帧重算时恢复（2026-11-30） */
    private val pickerOccludedWidgets =
        mutableListOf<net.minecraft.client.gui.widget.ClickableWidget>()

    /**
     * 色盘打开时：**与色盘矩形相交的控件暂时隐藏**。
     *
     * 控件（按钮 / 输入框）由 `super.render` 绘制 —— 控件文字落屏晚于色盘贴图，
     * 前景的 scissor 分区裁不到它们 ⇒「Species labels」的 s 会透到色盘上（2026-11-30 用户实测）。
     * 相交说明本来就被浮层盖住，隐藏不损失可见信息；不相交的控件照常显示。
     *
     * ⚠ **每帧在 `super.render` 之前调用**：resize 会重建控件（新实例默认 visible），必须重算；
     *   先恢复上一轮的、再按当前几何重新隐藏。
     */
    private fun updateColorPickerOccludedWidgets() {
        pickerOccludedWidgets.forEach { it.visible = true }
        pickerOccludedWidgets.clear()
        if (!tierColorPickerOpen) return
        val r = tierPickerRect
        if (r[2] <= 0 || r[3] <= 0) return
        children().filterIsInstance<net.minecraft.client.gui.widget.ClickableWidget>().forEach { w ->
            val intersects = w.x < r[0] + r[2] && w.x + w.width > r[0] &&
                w.y < r[1] + r[3] && w.y + w.height > r[1]
            if (intersects) {
                w.visible = false
                pickerOccludedWidgets += w
            }
        }
    }

    /** 打开色盘：用当前档位颜色（未设 = 默认底色）初始化色相 / 饱和度 / 明度 */
    private fun openTierColorPicker() {
        if (tierColorPickerOpen) return
        // 与候选浮层互斥（两个浮层不叠加）——setPicker 打开时会关色盘，这里补反向
        if (picker != Picker.NONE) setPicker(Picker.NONE)
        val hsv = rgbToHsv(if (draftTierColor != 0) draftTierColor else TIER_DEFAULT_CELL_COLOR)
        tierPickerHue = hsv[0]
        tierPickerSat = hsv[1]
        tierPickerVal = hsv[2]
        ensureTierSvTexture()
        updateTierSvTexture()
        tierPickerDragMode = 0
        tierColorPickerOpen = true
        layoutTierColorPicker()
        // 键盘输入别打进即将被隐藏的输入框
        setFocused(null)
    }

    private fun closeTierColorPicker() {
        tierColorPickerOpen = false
        tierPickerDragMode = 0
        destroyTierSvTexture()
        // 恢复被色盘遮挡而隐藏的控件
        pickerOccludedWidgets.forEach { it.visible = true }
        pickerOccludedWidgets.clear()
    }

    // SV 方块用一张动态纹理画（与照片编辑器同一手法：比逐格 fill 平滑，也比几千个 quad 便宜）
    private fun ensureTierSvTexture() {
        if (tierSvTexture != null) return
        val minecraft = client ?: return
        val id = PhotoTextureIds.next("gacha_tier_color_sv")
        val image = NativeImage(TIER_PICKER_SV_W, TIER_PICKER_SV_H, false)
        val texture = NativeImageBackedTexture(image)
        try {
            minecraft.textureManager.registerTexture(id, texture)
        } catch (e: Exception) {
            runCatching { texture.close() }
            com.shusheng.cobblemarket.client.CobbleMarketClient.LOGGER
                .warn("Failed to register gacha tier color picker texture", e)
            return
        }
        tierSvTextureId = id
        tierSvTexture = texture
        tierSvImage = image
    }

    private fun updateTierSvTexture() {
        val image = tierSvImage ?: return
        fillTierSvImage(image, tierPickerHue)
        tierSvTexture?.upload()
    }

    private fun destroyTierSvTexture() {
        tierSvTextureId?.let { id ->
            runCatching { client?.textureManager?.destroyTexture(id) }
        }
        tierSvTextureId = null
        tierSvTexture = null
        tierSvImage = null
    }

    private fun fillTierSvImage(image: NativeImage, hue: Float) {
        val w = image.width
        val h = image.height
        for (y in 0 until h) {
            val v = 1f - y.toFloat() / (h - 1).coerceAtLeast(1)
            for (x in 0 until w) {
                val s = x.toFloat() / (w - 1).coerceAtLeast(1)
                image.setColor(x, y, PhotoImageCodec.packOpaqueAbgr(hsvToRgb(hue, s, v)))
            }
        }
    }

    /** 点 / 拖：把鼠标位置换算成颜色（[tierPickerDragMode] 决定改 SV 还是色相） */
    private fun updateTierPickerFromMouse(mouseX: Double, mouseY: Double) {
        when (tierPickerDragMode) {
            1 -> {
                val s = ((mouseX - tierPickerSvRect[0]) /
                    (tierPickerSvRect[2] - 1).coerceAtLeast(1)).toFloat()
                val v = (1.0 - (mouseY - tierPickerSvRect[1]) /
                    (tierPickerSvRect[3] - 1).coerceAtLeast(1)).toFloat()
                tierPickerSat = s.coerceIn(0f, 1f)
                tierPickerVal = v.coerceIn(0f, 1f)
            }
            2 -> {
                val h = ((mouseY - tierPickerHueRect[1]) /
                    (tierPickerHueRect[3] - 1).coerceAtLeast(1)).toFloat()
                tierPickerHue = h.coerceIn(0f, 1f)
                updateTierSvTexture()
            }
            else -> return
        }
        // 点选即生效：直接改草稿颜色，浮层保持打开方便微调（与照片编辑器同交互）
        draftTierColor = hsvToRgb(tierPickerHue, tierPickerSat, tierPickerVal)
    }

    private fun drawTierColorPicker(context: DrawContext, mouseX: Int, mouseY: Int) {
        val r = tierPickerRect
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
            0, DIALOG_BACKGROUND_TEX_H
        )
        // 饱和度 × 明度方块（动态纹理，1:1 绘制）
        tierSvTextureId?.let { id ->
            context.drawTexture(
                id, tierPickerSvRect[0], tierPickerSvRect[1], 0f, 0f,
                tierPickerSvRect[2], tierPickerSvRect[3],
                tierPickerSvRect[2], tierPickerSvRect[3]
            )
        }
        context.drawBorder(
            tierPickerSvRect[0] - 1, tierPickerSvRect[1] - 1,
            tierPickerSvRect[2] + 2, tierPickerSvRect[3] + 2, 0xFF808080.toInt()
        )
        // 色相条：逐行填色（84 行，便宜且平滑）
        val hue = tierPickerHueRect
        for (i in 0 until hue[3]) {
            val h = i.toFloat() / (hue[3] - 1).coerceAtLeast(1)
            context.fill(
                hue[0], hue[1] + i, hue[0] + hue[2], hue[1] + i + 1,
                0xFF000000.toInt() or hsvToRgb(h, 1f, 1f)
            )
        }
        context.drawBorder(
            hue[0] - 1, hue[1] - 1, hue[2] + 2, hue[3] + 2, 0xFF808080.toInt()
        )
        // 当前颜色预览（所见即所得）：先铺默认底色，再叠**最终的透明 + 纵向渐变**色膜
        val p = tierPickerPreviewRect
        context.fill(
            p[0], p[1], p[0] + p[2], p[1] + p[3], 0xFF000000.toInt() or TIER_DEFAULT_CELL_COLOR
        )
        if (draftTierColor != 0) {
            val (top, bottom) = dialogInnerTintPreviewColors(draftTierColor)
            context.fillGradient(p[0], p[1], p[0] + p[2], p[1] + p[3], top, bottom)
        }
        context.drawBorder(p[0] - 1, p[1] - 1, p[2] + 2, p[3] + 2, 0xFF808080.toInt())
        // SV 选点标记（阴影 + 白色圆环）
        val sx = tierPickerSvRect[0] + (tierPickerSat * (tierPickerSvRect[2] - 1)).roundToInt()
        val sy = tierPickerSvRect[1] + ((1f - tierPickerVal) * (tierPickerSvRect[3] - 1)).roundToInt()
        drawRing(context, sx + 1f, sy + 1f, 3.5f, 1f, 0xB0000000.toInt())
        drawRing(context, sx.toFloat(), sy.toFloat(), 3.5f, 1f, 0xFFFFFFFF.toInt())
        // 色相滑块：右指三角（盖在色相条左缘；本身可抓取拖动）
        val hy = hue[1] + (tierPickerHue * (hue[3] - 1)).roundToInt()
        fillRightTriangle(context, hue[0] - 10, hue[0], hy, 5, 0xFF000000.toInt())
        fillRightTriangle(context, hue[0] - 9, hue[0] - 1, hy, 4, 0xFFFFFFFF.toInt())
        // 「恢复默认」按钮（0 = 不覆盖、回到弹窗底图原色）
        val rr = tierPickerResetRect
        val hovered = mouseX >= rr[0] && mouseX < rr[0] + rr[2] &&
            mouseY >= rr[1] && mouseY < rr[1] + rr[3]
        context.fill(
            rr[0], rr[1], rr[0] + rr[2], rr[1] + rr[3],
            if (hovered) 0xFF3A3A3A.toInt() else 0xFF242424.toInt()
        )
        context.drawBorder(rr[0], rr[1], rr[2], rr[3], 0xFF808080.toInt())
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.gacha.admin.color_reset"),
            rr[0] + rr[2] / 2, rr[1] + (rr[3] - 8) / 2,
            if (hovered) 0xFFFFFF else 0xCCCCCC
        )
    }

    /** 右指三角（竖向，一个角朝右）：逐行填充，用来画色相滑块（照照片编辑器） */
    private fun fillRightTriangle(
        context: DrawContext,
        baseX: Int,
        apexX: Int,
        centerY: Int,
        halfHeight: Int,
        color: Int,
    ) {
        if (halfHeight <= 0 || apexX <= baseX) return
        for (i in -halfHeight..halfHeight) {
            val t = 1f - abs(i) / halfHeight.toFloat()
            val right = baseX + ((apexX - baseX) * t).roundToInt()
            if (right > baseX) {
                context.fill(baseX, centerY + i, right, centerY + i + 1, color)
            }
        }
    }

    /** 色相条的命中区：把左侧滑块三角也算进去（与照片编辑器同一口径） */
    private fun inTierPickerHueHit(mouseX: Double, mouseY: Double): Boolean {
        val hue = tierPickerHueRect
        return mouseX >= hue[0] - 12 && mouseX < hue[0] + hue[2] &&
            mouseY >= hue[1] - 5 && mouseY < hue[1] + hue[3] + 5
    }

    /** 圆环（SV 选点标记）：步数随周长走（照照片编辑器） */
    private fun drawRing(
        context: DrawContext,
        cx: Float,
        cy: Float,
        radius: Float,
        thickness: Float,
        color: Int,
    ) {
        if (radius <= 0f || thickness <= 0f) return
        val steps = max(12, (radius * 6).toInt())
        val half = (thickness / 2f).coerceAtLeast(0.5f)
        for (i in 0 until steps) {
            val angle = i * Math.PI * 2 / steps
            val x = cx + cos(angle).toFloat() * radius
            val y = cy + sin(angle).toFloat() * radius
            context.fill(
                floor(x - half).toInt(), floor(y - half).toInt(),
                ceil(x + half).toInt(), ceil(y + half).toInt(),
                color
            )
        }
    }

    /** 0xRRGGBB → [h(0..1), s, v] */
    private fun rgbToHsv(rgb: Int): FloatArray {
        val r = ((rgb shr 16) and 0xFF) / 255f
        val g = ((rgb shr 8) and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val d = maxC - minC
        val h = when {
            d <= 0f -> 0f
            maxC == r -> ((g - b) / d) / 6f
            maxC == g -> (2f + (b - r) / d) / 6f
            else -> (4f + (r - g) / d) / 6f
        }
        return floatArrayOf((h + 1f) % 1f, if (maxC <= 0f) 0f else d / maxC, maxC)
    }

    /** h(0..1), s(0..1), v(0..1) → 0xRRGGBB */
    private fun hsvToRgb(h: Float, s: Float, v: Float): Int {
        val hh = ((h % 1f + 1f) % 1f) * 6f
        val i = floor(hh).toInt()
        val f = hh - i
        val p = v * (1f - s)
        val q = v * (1f - s * f)
        val t = v * (1f - s * (1f - f))
        val (r, g, b) = when (i % 6) {
            0 -> Triple(v, t, p)
            1 -> Triple(q, v, p)
            2 -> Triple(p, v, t)
            3 -> Triple(p, q, v)
            4 -> Triple(t, p, v)
            else -> Triple(v, p, q)
        }
        return ((r * 255f).roundToInt().coerceIn(0, 255) shl 16) or
            ((g * 255f).roundToInt().coerceIn(0, 255) shl 8) or
            (b * 255f).roundToInt().coerceIn(0, 255)
    }

    // ── 弹窗渲染 ──

    /** 弹窗前景（文字 / 3D 图标）——底（弹窗底 / 遮罩 / 行背景）由 [renderBackground] 负责 */
    private fun renderDialogForeground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        val title = Text.translatable(
            when (dialog) {
                Dialog.TIER ->
                    if (editTierId == null) "cobblemarket.gacha.admin.add_tier"
                    else "cobblemarket.gacha.admin.edit_tier"
                Dialog.TEMPLATE -> "cobblemarket.gacha.admin.template_title"
                else -> "cobblemarket.gacha.admin.title"
            }
        ).formatted(Formatting.GOLD)
        if (dialog == Dialog.TEMPLATE) {
            // 模板窗的标题画在**弹窗内部**顶部（弹窗居中，画在红条位置会飘到窗口外 —— 2026-11-29 用户报）
            // ⚠ 候选小窗口打开时不画：小窗口几乎撑满弹窗，标题会压在浮层顶边上
            if (picker == Picker.NONE) {
                val rect = dialogRect()
                context.drawCenteredTextWithShadow(
                    textRenderer, title,
                    rect[0] + rect[2] / 2, rect[1] + 8, 0xFFFFFF
                )
            }
        } else {
            // 档位编辑的标题画在**顶部红色横幅中央** —— 与主界面标题（「奖池管理：x」）**同一位置**
            val bg = bgRect()
            context.drawCenteredTextWithShadow(
                textRenderer, title,
                bg.x + bg.w / 2, bg.y + texPx(TITLE_TOP), 0xFFFFFF
            )
        }
        when (dialog) {
            Dialog.TIER -> {
                if (tierColorPickerOpen) {
                    // 档位色盘打开：**矩形之外的前景照常画**（4 块 scissor 分区绕开色盘）。
                    // 文字是独立批次、落屏晚于贴图 ⇒ 与色盘相交的部分必须裁掉，否则行内文字 /
                    // 行尾「清除」会「透」到色盘上（2026-11-30 用户实测报过）。
                    // ⚠ 同日用户指出**不能整块隐藏**：色盘是小窗口（152×146、居中），
                    //   名称 / 档位 / 权重 / 每行开头的文字根本碰不到它。3D 行图标在函数里跳过
                    //   （模型写深度、色盘盖不住，必然透窗 —— 与候选浮层同理）。
                    drawTierForegroundAroundColorPicker(context, mouseX, mouseY, delta)
                } else {
                    // 左栏标签 / 提示 / 容器区始终画；**右侧列表内容**在浮层打开时跳过（浮层盖在它上面）
                    renderTierForeground(context, mouseX, mouseY, delta)
                    if (picker != Picker.NONE) drawPickerForeground(context, mouseX, mouseY, delta)
                    renderSourceAreaForeground(context, mouseX, mouseY)
                }
            }
            // 模板窗：候选小窗口打开时只画浮层（控件已隐藏），否则画输入框前缀标签
            Dialog.TEMPLATE -> {
                if (picker == Picker.NONE) renderTemplateDialog(context)
                else drawPickerForeground(context, mouseX, mouseY, delta)
            }
            Dialog.NONE -> Unit
        }
    }

    /**
     * 档位色盘打开时：前景按「色盘矩形**之外**」的 4 块区域分区绘制
     * （上 / 下 / 左 / 右，屏幕坐标 scissor）。
     *
     * 为什么需要：GUI 文字是独立批次、落屏晚于贴图 ⇒ 色盘（贴图）盖不住先画的文字，
     * 与色盘相交的文字必须不画；但色盘只是居中的小窗口（152×146），把整个前景全藏掉
     * 会让左栏标签 / 行首文字也消失（2026-11-30 用户指出）。
     * ⚠ 每次分区都会整段重画前景（文字测量 ×4，可接受）；**3D 行图标在
     *   [renderTierForeground] 里按 `tierColorPickerOpen` 跳过**（模型写深度、色盘盖不住）。
     */
    private fun drawTierForegroundAroundColorPicker(
        context: DrawContext, mouseX: Int, mouseY: Int, delta: Float
    ) {
        val r = tierPickerRect
        val regions = arrayOf(
            intArrayOf(0, 0, width, r[1]),
            intArrayOf(0, r[1] + r[3], width, height - r[1] - r[3]),
            intArrayOf(0, r[1], r[0], r[3]),
            intArrayOf(r[0] + r[2], r[1], width - r[0] - r[2], r[3])
        )
        regions.forEach { g ->
            if (g[2] <= 0 || g[3] <= 0) return@forEach
            context.enableScissor(g[0], g[1], g[0] + g[2], g[1] + g[3])
            // 鼠标交给浮层：悬停传 -1（与 renderBackground 里的行背景同一处理）
            renderTierForeground(context, -1, -1, delta)
            renderSourceAreaForeground(context, -1, -1)
            context.disableScissor()
        }
    }

    private fun drawLabel(context: DrawContext, key: String, x: Int, y: Int) {
        context.drawTextWithShadow(textRenderer, Text.translatable(key), x, y, 0xFFFFFF)
    }

    /**
     * 档位编辑：**左栏表单 + 右栏精灵（/物品）行列表**，左右紧贴背景边框内缘。
     *
     * 右栏列表照 CobbleKit 图鉴列表：行高 24、行首 20px 槽底 + 3D 模型、
     * `#%03d` 不设色 + 属性色名字；**选中态 = 整行九宫格背景段 2**（不加勾）。
     */
    // ── 容器区（分割线下方：来源行 / 标签候选，2026-11-29）──

    /** 容器区几何：分割线下方 4px 起、到内容底 */
    private fun sourceAreaRect(): IntArray {
        val rect = tierContentRect()
        val top = rect[1] + 52 + 16 + 6 + 16 + 6 + 4
        return intArrayOf(rect[0], top, rect[2], rect[3] - (top - rect[1]))
    }

    /** 鼠标是否在容器区（**只算左栏宽度**！内容区全宽会把右栏的滚轮也吃掉） */
    private fun inSourceArea(mouseX: Double, mouseY: Double): Boolean {
        val rect = sourceAreaRect()
        return mouseX >= rect[0] && mouseX < rect[0] + tierLeftW() &&
            mouseY >= rect[1] && mouseY < rect[1] + rect[3]
    }

    /** 容器区的**底**（行背景 / 行尾删除按钮底），画在 [renderBackground]；同时填命中区 */
    private fun drawSourceAreaBackgrounds(context: DrawContext, mouseX: Int, mouseY: Int) {
        sourceRowHits.clear()
        sourceDeleteHits.clear()
        labelHits.clear()
        itemGroupHits.clear()
        if (editorTab == GachaTierKind.ITEM) {
            // 物品 tab：容器区换成**创造模式物品栏分组行**（与精灵来源行同构，2026-11-29 用户口径）
            drawItemGroupBackgrounds(context, mouseX, mouseY)
            return
        }
        val rect = sourceAreaRect()
        val leftX = rect[0]
        // 行宽 = 竖分割线前**再让出滚动条宽度**（2026-11-29 用户报「行太长、和滚动条重合」）——
        // 滚动条画在让出的这一条里，行尾数量 / 删除按钮不再被压住
        val rowW = (tierRightX() - 1) - leftX - SEL_SCROLLBAR_W
        val visible = (rect[3] / SOURCE_ROW_H).coerceAtLeast(1)
        var y = rect[1]
        if (labelExpanded) {
            val labels = GachaTierCache.labels
            labelScroll = labelScroll.coerceIn(0, maxOf(0, labels.size - visible))
            labels.drop(labelScroll).take(visible).forEach { label ->
                val r = intArrayOf(leftX, y, rowW, SOURCE_ROW_H)
                labelHits += label to r
                val hovered = inRect(r, mouseX.toDouble(), mouseY.toDouble())
                drawNineSlice(
                    context, ROW_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
                    if (hovered) 1 else 0, ROW_BACKGROUND_TEX_H
                )
                y += SOURCE_ROW_H
            }
            sourceScrollBar.draw(
                context, leftX + rowW + SEL_SCROLLBAR_W - 2, rect[1], visible * SOURCE_ROW_H,
                labels.size, visible, labelScroll
            )
        } else {
            sourceScroll = sourceScroll.coerceIn(0, maxOf(0, draftSources.size - visible))
            draftSources.drop(sourceScroll).take(visible).forEach { src ->
                val r = intArrayOf(leftX, y, rowW, SOURCE_ROW_H)
                sourceRowHits += src to r
                val selected = src.id == selectedSourceId
                val hovered = inRect(r, mouseX.toDouble(), mouseY.toDouble())
                drawNineSlice(
                    context, ROW_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
                    when {
                        selected -> 2
                        hovered -> 1
                        else -> 0
                    },
                    ROW_BACKGROUND_TEX_H
                )
                // 行尾删除按钮（照精灵市场行尾「✕」按钮：38×16 九宫格底 + 前景红 ✕）
                val btnX = r[0] + r[2] - SOURCE_BTN_W - 8
                val btnY = y + (SOURCE_ROW_H - SOURCE_BTN_H) / 2
                val btnRect = intArrayOf(btnX, btnY, SOURCE_BTN_W, SOURCE_BTN_H)
                sourceDeleteHits += src to btnRect
                val btnHovered = inRect(btnRect, mouseX.toDouble(), mouseY.toDouble())
                drawNineSlice(
                    context, BUTTON_TEXTURE, btnX, btnY, SOURCE_BTN_W, SOURCE_BTN_H,
                    if (btnHovered) 1 else 0, BUTTON_TEX_H
                )
                y += SOURCE_ROW_H
            }
            sourceScrollBar.draw(
                context, leftX + rowW + SEL_SCROLLBAR_W - 2, rect[1], visible * SOURCE_ROW_H,
                draftSources.size, visible, sourceScroll
            )
        }
    }

    /** 容器区前景：行文字（名称 · 数量）/ 标签候选名 / 行尾红 ✕ / 滚动计数 */
    private fun renderSourceAreaForeground(context: DrawContext, mouseX: Int, mouseY: Int) {
        if (editorTab == GachaTierKind.ITEM) {
            renderItemGroupForeground(context)
            return
        }
        val rect = sourceAreaRect()
        if (labelExpanded) {
            if (GachaTierCache.labels.isEmpty()) {
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.gacha.admin.no_labels"),
                    rect[0] + (tierLeftW() - SEL_SCROLLBAR_W) / 2, rect[1] + 20, 0xAAAAAA
                )
                return
            }
            labelHits.forEach { (label, r) ->
                var text: Text = Text.literal(label)
                val maxW = r[2] - 12
                if (textRenderer.getWidth(text) > maxW) text = TextUtil.truncateStyled(text, maxW)
                context.drawTextWithShadow(textRenderer, text, r[0] + 6, r[1] + (SOURCE_ROW_H - 9) / 2, 0xFFFFFF)
            }
            drawSourceScrollHint(context, GachaTierCache.labels.size, labelScroll, rect)
        } else {
            sourceRowHits.forEach { (src, r) ->
                val name = if (src.label.isEmpty()) {
                    Text.translatable("cobblemarket.gacha.admin.add_manual")
                } else {
                    Text.literal(src.label)
                }
                // 数量**紧跟名字**（2026-11-29 用户要求：不要贴行尾）；名字截断到删除按钮左缘之前
                val countText = Text.literal(sourceCount(src).toString())
                val countW = textRenderer.getWidth(countText)
                val limitX = r[0] + r[2] - SOURCE_BTN_W - 8
                val nameX = r[0] + 6
                val maxNameW = limitX - countW - 6 - nameX
                var shownName: Text = name
                if (textRenderer.getWidth(name) > maxNameW) shownName = TextUtil.truncateStyled(name, maxNameW)
                val ty = r[1] + (SOURCE_ROW_H - 9) / 2
                context.drawTextWithShadow(textRenderer, shownName, nameX, ty, 0xFFFFFF)
                context.drawTextWithShadow(
                    textRenderer, countText,
                    nameX + textRenderer.getWidth(shownName) + 6, ty, 0xFFFFFF
                )
            }
            // 行尾红 ✕（按钮底已在背景阶段画）
            sourceDeleteHits.forEach { (_, r) ->
                context.drawCenteredTextWithShadow(
                    textRenderer, Text.literal("✕").formatted(Formatting.RED),
                    r[0] + r[2] / 2, r[1] + (r[3] - 8) / 2, 0xFF5555
                )
            }
            drawSourceScrollHint(context, draftSources.size, sourceScroll, rect)
        }
    }

    /**
     * 物品 tab 的容器区（底）：**创造模式物品栏分组行** —— 第 0 行「所有物品」，
     * 其后是各创造栏分组（建筑方块 / 自然方块 / 战斗用品 …）。视觉与精灵来源行同一套。
     */
    private fun drawItemGroupBackgrounds(context: DrawContext, mouseX: Int, mouseY: Int) {
        itemGroupHits.clear()
        itemGroupClearHits.clear()
        val rect = sourceAreaRect()
        val leftX = rect[0]
        // 与精灵来源行同口径：行宽让出滚动条（2026-11-29 用户报行与滚动条重合）
        val rowW = (tierRightX() - 1) - leftX - SEL_SCROLLBAR_W
        val visible = (rect[3] / SOURCE_ROW_H).coerceAtLeast(1)
        // 第 0 行「所有物品」、第 1 行「手持物品」（小手加入的带组件条目），其后是创造栏各分组
        val total = 2 + ItemSearchIndex.itemGroups().size
        sourceScroll = sourceScroll.coerceIn(0, maxOf(0, total - visible))
        var y = rect[1]
        for (idx in sourceScroll until minOf(total, sourceScroll + visible)) {
            val r = intArrayOf(leftX, y, rowW, SOURCE_ROW_H)
            itemGroupHits += idx to r
            val selected = when {
                idx == 0 -> selectedItemGroup == -1
                idx == 1 -> selectedItemGroup == ITEM_GROUP_CUSTOM
                else -> idx - 2 == selectedItemGroup
            }
            val hovered = inRect(r, mouseX.toDouble(), mouseY.toDouble())
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
                when {
                    selected -> 2
                    hovered -> 1
                    else -> 0
                },
                ROW_BACKGROUND_TEX_H
            )
            // 行尾「清除」按钮：把**该分组里已选的物品全部清掉**（分组行本身是固定分类，不删除）
            if (itemGroupPickedCount(idx) > 0) {
                val btnX = r[0] + r[2] - SOURCE_BTN_W - 8
                val btnY = r[1] + (SOURCE_ROW_H - SOURCE_BTN_H) / 2
                val btnRect = intArrayOf(btnX, btnY, SOURCE_BTN_W, SOURCE_BTN_H)
                itemGroupClearHits += idx to btnRect
                val btnHovered = inRect(btnRect, mouseX.toDouble(), mouseY.toDouble())
                drawNineSlice(
                    context, BUTTON_TEXTURE, btnX, btnY, SOURCE_BTN_W, SOURCE_BTN_H,
                    if (btnHovered) 1 else 0, BUTTON_TEX_H
                )
            }
            y += SOURCE_ROW_H
        }
        sourceScrollBar.draw(
            context, leftX + rowW + SEL_SCROLLBAR_W - 2, rect[1], visible * SOURCE_ROW_H,
            total, visible, sourceScroll
        )
    }

    /** 草稿里**带组件**的自定义条目（小手加入的；顺序稳定，伪 id 下标以此为准） */
    private fun customDraftItems(): List<GachaItemPick> =
        draftItems.filter { it.item.componentsSpec != null }

    /** 按物品规格重建一个展示栈（带组件时按完整组件重建；失败退回基础物品） */
    private fun specStack(spec: ShopItemSpec): ItemStack? {
        val id = Identifier.tryParse(spec.itemId) ?: return null
        val item = Registries.ITEM.get(id)
        if (item == net.minecraft.item.Items.AIR) return null
        val comps = spec.componentsSpec ?: return ItemStack(item)
        val lookup = client?.world?.registryManager ?: return ItemStack(item)
        return runCatching {
            ItemStack.fromNbtOrEmpty(lookup, net.minecraft.nbt.NbtCompound().apply {
                putString("id", spec.itemId)
                putInt("count", 1)
                put("components", comps.copy())
            })
        }.getOrNull()?.takeIf { !it.isEmpty } ?: ItemStack(item)
    }

    /** 某物品分组行范围内已选的物品数（0 行 = 所有物品；1 行 = 手持物品（带组件条目）） */
    private fun itemGroupPickedCount(idx: Int): Int {
        if (idx == 0) return draftItems.size
        if (idx == 1) return customDraftItems().size
        val group = ItemSearchIndex.itemGroups().getOrNull(idx - 2) ?: return 0
        return draftItems.count { it.item.itemId in group.itemIdSet }
    }

    /**
     * 行尾「清除」：把该分组里**已选的物品**全部清掉（分组行本身是固定分类，不删除 ——
     * 与精灵来源行的「删除 = 移除范围成员 + 移除行」语义不同，2026-11-29 用户要求）。
     * 0 行 = 所有物品 ⇒ 清空全部已选物品。
     */
    private fun clearItemGroup(idx: Int) {
        val before = draftItems.size
        when {
            idx == 0 -> draftItems.clear()
            idx == 1 -> draftItems.removeAll { it.item.componentsSpec != null }
            else -> {
                val group = ItemSearchIndex.itemGroups().getOrNull(idx - 2) ?: return
                draftItems.removeAll { it.item.itemId in group.itemIdSet }
            }
        }
        if (draftItems.size != before) playButtonClickSound()
        // 右栏过滤范围内容变了：强制重算（按 query 缓存）
        lastItemQuery = null
        rebuildTierDialogKeepDraft()
    }

    /** 物品分组行前景：行首分组图标 + 行名 + **紧跟名字的数量** / 行尾「清除」按钮 / 滚动计数 */
    private fun renderItemGroupForeground(context: DrawContext) {
        val groups = ItemSearchIndex.itemGroups()
        val rect = sourceAreaRect()
        itemGroupHits.forEach { (idx, r) ->
            val ty = r[1] + (SOURCE_ROW_H - 9) / 2
            val name: Text
            val selectedCount: Int
            when {
                idx == 0 -> {
                    name = Text.translatable("cobblemarket.gacha.admin.item_all")
                    selectedCount = draftItems.size
                }
                idx == 1 -> {
                    // 「手持物品」行：小手加入的带组件条目（2026-11-29 用户要求）
                    name = Text.translatable("cobblemarket.gacha.admin.item_custom")
                    selectedCount = customDraftItems().size
                    // 行首图标 = 小手（同一素材，48×48 缩 0.25）
                    context.matrices.push()
                    context.matrices.translate((r[0] + 2).toDouble(), (r[1] + (SOURCE_ROW_H - 12) / 2).toDouble(), 0.0)
                    context.matrices.scale(0.25f, 0.25f, 1f)
                    context.drawTexture(HAND_ICON, 0, 0, 0f, 0f, 48, 48, 48, 48)
                    context.matrices.pop()
                }
                else -> {
                    val group = groups.getOrNull(idx - 2) ?: return@forEach
                    name = group.name
                    selectedCount = draftItems.count { it.item.itemId in group.itemIdSet }
                    // 行首图标（原版创造栏该分组的图标物品，16×16）
                    context.drawItem(group.icon, r[0] + 2, r[1] + (SOURCE_ROW_H - 16) / 2)
                }
            }
            // 数量**紧跟名字**（2026-11-29 用户要求：不要贴行尾）；名字截断到按钮左缘之前
            val countText = Text.literal(selectedCount.toString())
            val countW = textRenderer.getWidth(countText)
            val limitX = r[0] + r[2] - SOURCE_BTN_W - 8
            val nameX = if (idx == 0) r[0] + 6 else r[0] + 22
            val maxNameW = limitX - countW - 6 - nameX
            var shown: Text = name
            if (textRenderer.getWidth(name) > maxNameW) {
                shown = TextUtil.truncateStyled(name, maxNameW)
            }
            context.drawTextWithShadow(textRenderer, shown, nameX, ty, 0xFFFFFF)
            context.drawTextWithShadow(
                textRenderer, countText,
                nameX + textRenderer.getWidth(shown) + 6, ty, 0xFFFFFF
            )
        }
        // 行尾「清除」按钮文字（按钮底已在背景阶段画；红色 = 清空该分组已选物品）
        itemGroupClearHits.forEach { (_, r) ->
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.gacha.admin.clear_group").formatted(Formatting.RED),
                r[0] + r[2] / 2, r[1] + (r[3] - 8) / 2, 0xFF5555
            )
        }
        drawSourceScrollHint(context, 2 + groups.size, sourceScroll, rect)
    }

    private fun drawSourceScrollHint(context: DrawContext, total: Int, scroll: Int, rect: IntArray) {
        val visible = (rect[3] / SOURCE_ROW_H).coerceAtLeast(1)
        if (total <= visible) return
        val text = Text.literal("${scroll + 1}-${scroll + visible.coerceAtMost(total - scroll)}/$total")
        // 右对齐到**行的右缘**（行宽让出滚动条后，行右缘 = 竖分割线前 8px）
        val rowRight = tierRightX() - 1 - SEL_SCROLLBAR_W
        context.drawTextWithShadow(
            textRenderer, text,
            rowRight - 6 - textRenderer.getWidth(text),
            rect[1] + rect[3] - 9, 0x888888
        )
    }

    /**
     * 右栏行背景 + 槽底（底，画在 [renderBackground]），同时填 [pickerSelRows] 命中区。
     * ⚠ 过滤结果在同一帧的前景阶段复用（[renderTierForeground]）。
     */
    private fun drawTierRowBackgrounds(context: DrawContext, mouseX: Int, mouseY: Int) {
        pickerSelRows.clear()
        val rect = tierContentRect()
        val leftX = rect[0]
        val rightX = tierRightX()
        // 「档位类型」行下方：左栏表单与右栏列表之间的分割线 ——
        // 左端贴内容区左缘、右端对齐精灵列表左缘（2026-11-29 用户要求）；
        // 中间隔了一行按钮（手动添加 / 按标签添加），分割线相应下移。
        // ⚠ 颜色用**项目通用的分割线灰** `0xFF888888`（同 `drawPanelDivider` / 拍卖场分隔线），
        //   不再用 `GuiColors.DIVIDER` 的深红 —— 用户在深色背景上看着扎眼（2026-11-29 拍板）
        val dividerY = rect[1] + 52 + 16 + 6 + 16 + 6
        val dividerColor = 0xFF888888.toInt()
        context.fill(leftX, dividerY, rightX, dividerY + 1, dividerColor)
        // 竖向分割线：隔开左栏（来源行）与右栏列表 ——
        // **上端延伸到搜索框顶部**（用户 2026-11-29 要求：两栏分界从顶通到底），下端到内容区底部。
        // 位置取列表左缘前一像素（[rightX] 本身是行的左边缘，画在 rightX 会被行背景盖住）
        context.fill(rightX - 1, rect[1], rightX, rect[1] + rect[3], dividerColor)
        // 行右侧缩短，给滚动条让位（2026-11-29 用户要求）
        val rightW = tierRightW() - SEL_SCROLLBAR_W
        val startY = rect[1] + 22
        val visible = tierVisibleRows()
        val speciesMode = editorTab != GachaTierKind.ITEM
        // 精灵档：**必须选中一个来源行才显示右侧列表**（2026-11-29 用户拍板：行 = 容器）
        if (speciesMode && selectedSource() == null) return
        if (speciesMode) refreshSpeciesFilter() else refreshItemFilter()
        // 「全选」按钮的选中态 = 当前列表已全部选中（列表随搜索 / 来源行 / 分组变化，每帧重算）
        pickerSelectAllButton?.selectedVisual = isAllVisiblePicked()
        val ids: List<String> = if (speciesMode) {
            filteredSpecies.map { it.resourceIdentifier.toString() }
        } else {
            filteredItems.map { it.first }
        }
        pickerSelScroll = pickerSelScroll.coerceIn(0, maxOf(0, ids.size - visible))
        val shown = ids.drop(pickerSelScroll).take(visible)
        var y = startY
        shown.forEach { id ->
            val r = intArrayOf(rightX, y, rightW, SEL_ROW_H)
            pickerSelRows += id to r
            val picked = if (speciesMode) {
                draftSpecies.any { it.species == id }
            } else if (id.startsWith(ITEM_CUSTOM_ROW_PREFIX)) {
                // 手持物品行的条目：它们本来就在草稿里（恒选中态；点击 = 移除）
                true
            } else {
                // 只认**基础项**（无组件）；小手加进来的带组件条目与列表行各算各的
                draftItems.any { it.item.itemId == id && it.item.componentsSpec == null }
            }
            val hovered = inRect(r, mouseX.toDouble(), mouseY.toDouble())
            // 选中态 = 整行九宫格背景段 2（照 CobbleKit 图鉴列表：不要额外的勾/星标）
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
                when {
                    picked -> 2
                    hovered -> 1
                    else -> 0
                },
                ROW_BACKGROUND_TEX_H
            )
            if (speciesMode) {
                // 行首精灵槽底（3D 模型在前景阶段画）
                drawPokemonSlot(context, r[0] + 2, y + (SEL_ROW_H - SEL_ICON) / 2, SEL_ICON)
            }
            y += SEL_ROW_H
        }
        // 滚动条（共用 ScrollBar，可拖动 / 点轨道跳转；装得下时它自己不画）
        ScrollBar.shared.draw(
            context,
            rightX + rightW + SEL_SCROLLBAR_W - 2, startY, visible * SEL_ROW_H,
            ids.size, visible, pickerSelScroll
        )
        // 列表底部的水平分割线（2026-11-30 用户要求）：左端接**竖向分割线**、右端到
        // **滚动条右缘**（= 内容区右缘）。y 比列表底**再下移 3px** —— 紧贴最后一行时
        // 会粘在行背景的边缘上看不出来（用户："不用贴这么死"）
        val listBottom = startY + visible * SEL_ROW_H + 3
        context.fill(rightX - 1, listBottom, rightX + tierRightW(), listBottom + 1, dividerColor)
    }

    /** 右栏前景：左栏标签 / 已选数量 / 底部提示 / 行内容（图标 + 文字） */
    private fun renderTierForeground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        val rect = tierContentRect()
        val leftX = rect[0]
        val top = rect[1]
        val rightX = tierRightX()
        val rightW = tierRightW()
        val contentH = rect[3]
        // ⚠ 色盘打开时本函数**照常被调用**（由 [drawTierForegroundAroundColorPicker] 分区裁剪），
        //   只是行内 3D 图标按 `tierColorPickerOpen` 跳过（见行循环）——别再在这里整块 return
        //   （2026-11-30 用户报「名称 / 档位 / 权重 / 行首文字根本碰不到色盘也被藏掉了」）。
        // 左栏标签（闪光概率已移到模板窗，2026-11-29）
        // ⚠ 整组右移 [FORM_INDENT]（2026-11-29 用户要求：「档位类型」贴近精灵按钮，上方两行跟着右移）
        //   与 [buildTierDialog] 里输入框的 x 同源 —— 改一处记得改另一处
        val labelX = leftX + FORM_INDENT
        drawLabel(context, "cobblemarket.gacha.admin.name_label", labelX, top + 4)
        drawLabel(context, "cobblemarket.gacha.admin.weight_label", labelX, top + 30)
        drawLabel(context, "cobblemarket.gacha.admin.tier_type", labelX, top + 56)
        // 档位颜色按钮的**当前色块**（按钮底由控件层画，这里在它上面叠色块）：
        // 0 = 默认底色（弹窗底图内部区原色），画成深灰 + 描边，与「已选颜色」区分
        tierColorButton?.let { b ->
            // 色块 = 最终效果（透明混默认底色后的纵向渐变），未设色 = 纯默认底色
            context.fill(
                b.x + 4, b.y + 4, b.x + b.width - 4, b.y + b.height - 4,
                0xFF000000.toInt() or TIER_DEFAULT_CELL_COLOR
            )
            if (draftTierColor != 0) {
                val (top, bottom) = dialogInnerTintPreviewColors(draftTierColor)
                context.fillGradient(
                    b.x + 4, b.y + 4, b.x + b.width - 4, b.y + b.height - 4, top, bottom
                )
            }
            context.drawBorder(
                b.x + 3, b.y + 3, b.width - 6, b.height - 6, 0xFF808080.toInt()
            )
        }
        // ⚠ 右上角「已选 N」已删除（2026-11-29 用户：与来源行尾的数量重复）
        val speciesMode = editorTab != GachaTierKind.ITEM
        val hasSource = !speciesMode || selectedSource() != null
        // 候选浮层打开时：只保留左栏标签（浮层只盖右栏，这些不会被盖）——
        // 底部提示 / 列表内容是前景层画的，留着会「透」到浮层上（2026-11-29 用户报）
        if (picker != Picker.NONE) return
        // 底部提示（右栏列表下方；未选来源行时换成「先在上方选择范围」）。
        // 水平居中于右栏（2026-11-29 用户要求：别贴左边）
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable(
                when {
                    !hasSource -> "cobblemarket.gacha.admin.no_source_hint"
                    speciesMode -> "cobblemarket.gacha.admin.pick_hint"
                    else -> "cobblemarket.gacha.admin.pick_item_hint"
                }
            ),
            rightX + rightW / 2, top + contentH - 9, 0xAAAAAA
        )
        // 行内容：行矩形由 [drawTierRowBackgrounds] 填好（同一帧）
        pickerSelRows.forEach { (id, r) ->
            val y = r[1]
            val hovered = inRect(r, mouseX.toDouble(), mouseY.toDouble())
            if (speciesMode) {
                val species = Identifier.tryParse(id)
                    ?.let { com.cobblemon.mod.common.api.pokemon.PokemonSpecies.getByIdentifier(it) }
                    ?: return@forEach
                val picked = draftSpecies.firstOrNull { it.species == id }
                val aspects = picked?.aspects.orEmpty()
                // 色盘打开时跳过 3D 模型（写深度、色盘盖不住必透窗）；文字照画（分区已裁掉相交部分）
                if (!tierColorPickerOpen) {
                    drawRowIcon(
                        context, id, aspects, null,
                        r[0] + 2, y + (SEL_ROW_H - SEL_ICON) / 2, delta, size = SEL_ICON,
                        preview = hovered || picked != null
                    )
                }
                // `#编号` 不设色、名字按主属性着色 —— 两段平级挂在空节点下（名字带色、陪衬文字不设色）
                val dex = if (species.nationalPokedexNumber > 0) "#%03d ".format(species.nationalPokedexNumber) else ""
                val line = Text.literal("")
                line.append(Text.literal(dex))
                line.append(
                    Text.literal(species.translatedName.string)
                        .setStyle(net.minecraft.text.Style.EMPTY.withColor(EntryBadgeRenderer.speciesTypeColor(id, aspects)))
                )
                // 已选形态：显示**官方形态名**（`/` 连接各段，与 RP 商城的形态按钮同一口径），别甩原始 aspect 串
                if (aspects.isNotEmpty()) {
                    line.append(Text.literal(" @${aspects.joinToString("/") { SpeciesText.aspectLabel(it) }}"))
                }
                val textX = r[0] + SEL_ICON + 6
                val maxW = r[0] + r[2] - 8 - textX
                val shownLine = if (textRenderer.getWidth(line) > maxW) TextUtil.truncateStyled(line, maxW) else line
                context.drawTextWithShadow(textRenderer, shownLine, textX, y + (SEL_ROW_H - 9) / 2, 0xFFFFFF)
            } else {
                // 手持物品行（伪 id）：按完整组件重建展示栈（图标带附魔光效等）—— 同一帧只建一次
                val customIdx = if (id.startsWith(ITEM_CUSTOM_ROW_PREFIX)) {
                    id.removePrefix(ITEM_CUSTOM_ROW_PREFIX).toIntOrNull()
                } else null
                val customSpec = customIdx?.let { customDraftItems().getOrNull(it)?.item }
                val customStack = customSpec?.let { specStack(it) }
                drawRowIcon(
                    context, null, emptyList(),
                    customStack ?: itemIconStack(id),
                    r[0] + 2, y + (SEL_ROW_H - ROW_ICON) / 2, delta
                )
                val name = customStack?.name
                    ?: customSpec?.let { Text.literal(it.itemId) }
                    ?: itemLine(id)
                val textX = r[0] + ROW_ICON + 6
                val maxW = r[0] + r[2] - 8 - textX
                val shownLine = if (textRenderer.getWidth(name) > maxW) TextUtil.truncateStyled(name, maxW) else name
                context.drawTextWithShadow(textRenderer, shownLine, textX, y + (SEL_ROW_H - 9) / 2, 0xFFFFFF)
            }
        }
        // 空列表提示 / 滚动计数（未选来源行时底部已有提示，列表区不画）
        val visible = tierVisibleRows()
        val total = if (speciesMode) filteredSpecies.size else filteredItems.size
        if (speciesMode && !hasSource) {
            // 未选来源行 —— 底部提示已说明，这里留空
        } else if (total == 0) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable(
                    if (speciesMode) "cobblemarket.gacha.admin.pick_empty"
                    else "cobblemarket.gacha.admin.pick_item_empty"
                ),
                rightX + rightW / 2, top + 22 + 20, 0xAAAAAA
            )
        } else if (total > visible) {
            val text = Text.literal(
                "${pickerSelScroll + 1}-${pickerSelScroll + visible.coerceAtMost(total - pickerSelScroll)}/$total"
            )
            context.drawTextWithShadow(
                textRenderer, text,
                rightX + rightW - SEL_SCROLLBAR_W - textRenderer.getWidth(text), top + contentH - 9, 0x888888
            )
        }
    }

    /**
     * 市场结果回执（保存档位 / 删除档位 / 保存模板 / 奖池保存 —— 都走同一条保存路径）：
     * **成功绿字、失败红字**，一律进聊天栏（2026-11-29 用户报「这些操作都没加提示」——
     * 之前全局处理器只播音效，消息若没人接就丢了，成功失败都毫无文字反馈）。
     * 音效由全局结果处理统一播放（成功 / 失败各一声），这里只管把话说清楚。
     */
    fun onResult(payload: MarketResultPayload) {
        val color = if (payload.success) Formatting.GREEN else Formatting.RED
        client?.player?.sendMessage(payload.message.copy().formatted(color), false)
    }

    // ── 档位弹窗 ──

    private fun openTierDialog(tierId: String?) {
        editTierId = tierId
        setPicker(Picker.NONE)
        closeTierColorPicker()
        ScrollBar.shared.cancel()
        sourceScrollBar.cancel()
        draftSpecies.clear()
        draftSources.clear()
        draftItems.clear()
        pickerSelQuery = ""
        pickerSelScroll = 0
        lastSpeciesQuery = null
        lastItemQuery = null
        sourceScroll = 0
        labelExpanded = false
        labelScroll = 0
        selectedItemGroup = -1
        val tier = tierId?.let { id -> GachaTierCache.tiers.firstOrNull { it.id == id } }
        if (tier != null) {
            draftName = tier.name
            draftWeight = tier.weight.toString()
            // 闪光 / 头目概率的输入框原文（0 → 空串；小数照原样 —— 照 RP 商城）
            draftShiny = if (tier.shinyChance > 0f) formatChance(tier.shinyChance * 100f) else ""
            draftAlphaPct = if (tier.alphaChance > 0f) formatChance(tier.alphaChance * 100f) else ""
            draftAnnounce = tier.announce
            draftTierColor = tier.color and 0xFFFFFF
            // 打开时按**内容**决定初始 tab（有物品没精灵 ⇒ 物品 tab；否则精灵 tab）
            editorTab = if (tier.effectiveKind() == GachaTierKind.ITEM) {
                GachaTierKind.ITEM
            } else {
                GachaTierKind.POKEMON
            }
            draftSpecies += tier.speciesPicks
            draftSources += tier.sources
            draftItems += tier.items
            // 物品模板（数量范围）：默认 1~1 ⇒ 显示为空（等价于不配）
            val itemTpl = tier.itemTemplate
            val nonDefault = itemTpl != null && (itemTpl.minCount > 1 || itemTpl.maxCount > 1)
            tplItemMin = if (nonDefault) itemTpl!!.minCount.toString() else ""
            tplItemMax = if (nonDefault) itemTpl!!.maxCount.toString() else ""
        } else {
            draftName = ""
            draftWeight = "1"
            draftShiny = ""
            draftAlphaPct = ""
            draftAnnounce = false
            draftTierColor = 0
            editorTab = GachaTierKind.POKEMON
            tplItemMin = ""
            tplItemMax = ""
        }
        // 兜底：「所有物种」行始终存在（旧档 / 新建档）
        if (draftSources.isEmpty()) draftSources += GachaSource(GACHA_SOURCE_ALL_ID)
        selectedSourceId = draftSources.firstOrNull()?.id
        loadTemplateDraft(tier?.template)
        dialog = Dialog.TIER
        buildTierDialog()
    }

    // ── 生成模板草稿 ──

    /** 把存档里的模板读进草稿（null = 清空为默认） */
    private fun loadTemplateDraft(t: ShopPokemonSpec?) {
        tplLevel = t?.level?.toString() ?: ""
        tplMinIvs = t?.minPerfectIvs?.takeIf { it > 0 }?.toString() ?: ""
        tplBall = t?.ball ?: ""
        tplSize = sizeIndexOf(t?.scale)
        tplTradeable = t?.tradeable != false
        // ⚠ 默认预填 0（照 RP 商城）—— 空着会让占位符「极巨等级」顶上来、与左边标签重复还放不下
        tplDmax = (t?.dmaxLevel ?: 0).toString()
    }

    /**
     * 物品模板草稿 → 数据（两框都空 = null = 单件；顺序填反自动纠正、夹到 1~64）。
     * 只在精灵 / 物品两类都有或只有物品时才有意义，但保存无条件带上（纯精灵档没填就是 null）。
     */
    private fun buildItemTemplateDraft(): GachaItemTemplate? {
        val min = tplItemMin.trim().toIntOrNull()
        val max = tplItemMax.trim().toIntOrNull()
        if (min == null && max == null) return null
        // ⚠ 单向填写的语义（2026-11-30 用户报「只填最大 3、最小留空 ⇒ 变成 3~3」）：
        //   最小留空 = **默认 1**（不是拿最大值顶）；最大留空 = 与最小相同；两框都填但写反了就交换纠正。
        val rawLo = (min ?: 1).coerceIn(1, 64)
        val rawHi = (max ?: rawLo).coerceIn(1, 64)
        val lo = minOf(rawLo, rawHi)
        val hi = maxOf(rawLo, rawHi)
        return if (lo <= 1 && hi <= 1) null else GachaItemTemplate(lo, hi)
    }

    /** 草稿 → 模板规格（全空 = null，抽取时按物种默认生成） */
    private fun buildTemplateDraft(): ShopPokemonSpec? {
        val hasAny = tplLevel.isNotBlank() || tplMinIvs.isNotBlank() || tplBall.isNotBlank() ||
            tplSize > 0 || !tplTradeable || tplDmax.toIntOrNull()?.let { it > 0 } == true
        if (!hasAny) return null
        return ShopPokemonSpec(
            // 占位物种：模板存进奖池时统一用 GACHA_TEMPLATE_SPECIES，抽取时被实际物种覆盖
            species = GACHA_TEMPLATE_SPECIES,
            level = tplLevel.toIntOrNull()?.coerceIn(1, 100),
            ball = tplBall.ifBlank { null },
            scale = sizeScale(),
            tradeable = tplTradeable,
            dmaxLevel = tplDmax.toIntOrNull()?.coerceIn(0, 10) ?: 0,
            minPerfectIvs = tplMinIvs.toIntOrNull()?.coerceIn(0, 6) ?: 0
        )
    }

    // ── 模板弹窗（生成参数：只放与物种无关的字段） ──

    private fun openTemplateDialog() {
        // 档位窗输入框的值先收回草稿（返回重建时靠草稿还原）
        syncTierFields()
        tplBackup = buildTemplateDraft()
        // 闪光 / 头目概率的快照（模板窗「取消」时恢复）
        tplShinyBackup = draftShiny
        tplAlphaBackup = draftAlphaPct
        // 物品模板快照（同上）
        tplItemMinBackup = tplItemMin
        tplItemMaxBackup = tplItemMax
        dialog = Dialog.TEMPLATE
        setPicker(Picker.NONE)
        buildTemplateDialog()
    }

    /** 模板窗 → 档位窗；[saved]=false 时恢复打开前的快照（取消语义） */
    private fun backToTierDialog(saved: Boolean) {
        if (!saved) {
            loadTemplateDraft(tplBackup)
            // 闪光 / 头目概率也是模板窗里编辑的 —— 取消时一起恢复
            draftShiny = tplShinyBackup
            draftAlphaPct = tplAlphaBackup
            // 物品模板同样恢复
            tplItemMin = tplItemMinBackup
            tplItemMax = tplItemMaxBackup
        }
        tplBackup = null
        dialog = Dialog.TIER
        setPicker(Picker.NONE)
        tplShinyField = null
        tplShinyButton = null
        tplLevelField = null
        tplBallButton = null
        tplSizeButton = null
        tplDmaxField = null
        tplTradeableButton = null
        tplMinIvsButton = null
        tplItemMinField = null
        tplItemMaxField = null

        tplAlphaButton = null
        tplAlphaField = null
        tplSaveButton = null
        tplCancelButton = null
        tplCloseButton = null
        buildTierDialog()
    }

    private fun saveTemplateDialog() {
        // 输入框监听器已同步；保险起见读一次当前文本
        draftShiny = tplShinyField?.text ?: draftShiny
        draftAlphaPct = tplAlphaField?.text ?: draftAlphaPct
        tplLevel = tplLevelField?.text ?: tplLevel
        tplDmax = tplDmaxField?.text ?: tplDmax
        backToTierDialog(saved = true)
    }

    private fun tplColW(): Int =
        (dialogRect()[2] - TEMPLATE_PAD * 2 - (TEMPLATE_COLS - 1) * TEMPLATE_COL_GAP) / TEMPLATE_COLS

    private fun tplColX(col: Int): Int = dialogRect()[0] + TEMPLATE_PAD + col * (tplColW() + TEMPLATE_COL_GAP)

    private fun tplRowY(row: Int): Int = dialogRect()[1] + TEMPLATE_ROWS_TOP + row * TEMPLATE_ROW_STEP

    /** 物品模板行（**分割线下方**，2026-11-29）的 y：第 3 行底 + 分隔区间隔 */
    private fun tplItemRowY(): Int = tplRowY(3) + 30

    /**
     * 物品数量行的水平几何（**整行在窗内居中**，2026-11-29 用户拍板）：
     * 「物品数量：」标签 + 最小 / 最大两个数字框。
     * 返回 `[标签x, 标签宽, 框1x, 框2x, 框宽]` —— 建控件（[buildTemplateDialog]）与画标签
     * （[renderTemplateDialog]）**必须同源**，别两处各算一遍。
     * 框宽按窗口宽自适应（窄屏自动收窄；上限 82 = 与上面一排按钮同宽）。
     * ⚠ 占位符只写「最小 / 最大」（英文 Min / Max）—— 原来的「物品最少数量」放框里
     *   英文侧必然溢出（2026-11-29 用户报）。
     */
    private fun tplItemRowGeom(): IntArray {
        val rect = dialogRect()
        val labelW = textRenderer.getWidth(
            Text.translatable("cobblemarket.gacha.admin.tpl_item_count")
        )
        val gap = 6
        val fieldW = ((rect[2] - TEMPLATE_PAD * 2 - labelW - gap * 2) / 2).coerceIn(40, 82)
        val totalW = labelW + gap * 2 + fieldW * 2
        val x = rect[0] + (rect[2] - totalW) / 2
        return intArrayOf(x, labelW, x + labelW + gap, x + labelW + gap * 2 + fieldW, fieldW)
    }

    /**
     * 模板窗控件（2026-11-29 **清空重搬**，按 RP 商城添加精灵窗**逐个元素**搬，搬一个加一个）。
     *
     * 当前已搬：
     * - 第 0 行第 1 格：闪光按钮（快捷档位循环 + 星标状态，点一下把值填进旁边的框）
     * - 第 0 行第 2 格：闪光概率框（真实值，支持小数、`%` 占位）
     * - 第 0 行第 3 格：等级（「Lv.」前缀 + 数字框，1~100，空 = 不设）
     * - 第 1 行第 1 格：头目按钮（照闪光按钮：档位循环 + 头目徽章，0% 置灰）
     * - 第 1 行第 2 格：头目概率框（同闪光概率框）
     * - 第 1 行第 3 格：球种（整格宽 = RP 商城同长；点开出**小窗口**候选，随机 / 全量球种）
     * - 第 2 行第 1 格：体型（循环按钮：随机 → XS → S → M → L → XL）
     * - 第 2 行第 2 格：极巨等级（「极巨等级」前缀 + 数字框，0~10，空 = 不设）
     * - 第 2 行第 3 格：可交易（是/否 切换；默认「是」）
     * - 第 3 行第 1 格：保底 V 数（循环：不限 → 1V → … → 6V）
     *
     * **不搬**（2026-11-29 用户逐项拍板）：
     * - 依赖具体物种的：形态 / 变体 / 特性 / 技能 / 超极巨化
     * - 抽奖默认随机的：性别 / 性格 / 太晶（开盲盒不指定）
     * - 用户明确说「不用加」的：亲密度 / 携带物 / IV·EV 六项 / 初训家 / 证章
     * - 「添加精灵」窗里与模板无关的：物种行 / 右侧大图 / 快照 / 锁 / 非法 / 价格库存 / 下架
     */
    private fun buildTemplateDialog() {
        clearChildren()
        dialogButtons.clear()
        val rect = dialogRect()
        val dx = rect[0]
        val dy = rect[1]
        val dh = rect[3]
        val colW = tplColW()
        val rowH = TEMPLATE_ROW_H

        // 第 0 行：闪光按钮（第 1 格）+ 概率输入框（第 2 格）—— 照 RP 商城原样挨着排
        val shinyY = tplRowY(0)
        tplShinyButton = NineSliceButton(
            tplColX(0), shinyY, colW, rowH, Text.literal(""), { cycleTemplateShiny() }
        ).also { dialogButtons += it; addDrawableChild(it) }
        tplShinyField = TextFieldWidget(
            textRenderer, tplColX(1), shinyY, colW, rowH, Text.literal("")
        ).apply {
            // 照 RP 商城：最多 6 字符、允许小数点（`0.5` = 千分之五）；空 = 不闪
            setTextPredicate { s -> s.length <= 6 && s.all { it.isDigit() || it == '.' } }
            setPlaceholder(Text.literal("%"))
            text = draftShiny
            setChangedListener { t ->
                draftShiny = t
                refreshTemplateShinyButton()
            }
            addSelectableChild(this); addDrawableChild(this)
        }
        refreshTemplateShinyButton()

        // 第 0 行第 3 格：等级（照 RP 商城：「Lv.」前缀 + 数字框，前缀宽度从框里让出来）
        val levelLabelW = textRenderer.getWidth(Text.translatable(LEVEL_LABEL_KEY))
        tplLevelField = TextFieldWidget(
            textRenderer, tplColX(2) + levelLabelW, shinyY, colW - levelLabelW, rowH, Text.literal("")
        ).apply {
            setTextPredicate(intInputIn(1..100))
            setPlaceholder(Text.translatable("cobblemarket.points.store.field.level_hint"))
            text = tplLevel
            setChangedListener { t -> tplLevel = t }
            addSelectableChild(this); addDrawableChild(this)
        }

        // 第 1 行：头目按钮（第 1 格）+ 概率输入框（第 2 格）—— 与闪光同一套排法
        // 按钮图标 = 头目徽章（与列表行同一个记号；37×16 原图缩一半），0% 时整块置灰
        val alphaY = tplRowY(1)
        tplAlphaButton = NineSliceButton(
            tplColX(0), alphaY, colW, rowH, Text.literal(""), { cycleTemplateAlphaPct() },
            iconLeft = ALPHA_BADGE_ICON, iconTexW = ALPHA_BADGE_TEX_W, iconTexH = ALPHA_BADGE_TEX_H,
            iconScale = ALPHA_BADGE_SCALE
        ).also { dialogButtons += it; addDrawableChild(it) }
        tplAlphaField = TextFieldWidget(
            textRenderer, tplColX(1), alphaY, colW, rowH, Text.literal("")
        ).apply {
            // 与闪光概率框同口径：最多 6 字符、允许小数点；空 = 不头目
            setTextPredicate { s -> s.length <= 6 && s.all { it.isDigit() || it == '.' } }
            setPlaceholder(Text.literal("%"))
            text = draftAlphaPct
            setChangedListener { t ->
                draftAlphaPct = t
                refreshTemplateAlphaButton()
            }
            addSelectableChild(this); addDrawableChild(this)
        }
        refreshTemplateAlphaButton()

        // 第 1 行第 3 格：球种（整格宽 = RP 商城球种按钮同宽 82px）
        // 随机 = 空值（按钮显示「球种：随机」）；选中 = 物品图标排在「球种：」之后（照 RP 商城）
        tplBallButton = NineSliceButton(
            tplColX(2), alphaY, colW, rowH, Text.literal(""),
            { setPicker(Picker.BALL) },
            iconAfterText = true
        ).also { dialogButtons += it; addDrawableChild(it) }
        refreshTemplateBallButton()

        // 第 2 行第 1 格：体型（照 RP 商城**循环按钮**：随机 → XS → S → M → L → XL）
        tplSizeButton = NineSliceButton(
            tplColX(0), tplRowY(2), colW, rowH, Text.literal(""), { cycleTemplateSize() }
        ).also { dialogButtons += it; addDrawableChild(it) }
        refreshTemplateSizeButton()

        // 第 2 行第 2 格：极巨等级（照 RP 商城：「极巨等级」前缀 + 数字框，0~10，空 = 不设）
        val dmaxLabelW = dmaxLabelW()
        tplDmaxField = TextFieldWidget(
            textRenderer, tplColX(1) + dmaxLabelW, tplRowY(2), colW - dmaxLabelW, rowH, Text.literal("")
        ).apply {
            setTextPredicate(intInputIn(0..10))
            setPlaceholder(Text.translatable("cobblemarket.points.store.field.dmax_hint"))
            text = tplDmax
            setChangedListener { t -> tplDmax = t }
            addSelectableChild(this); addDrawableChild(this)
        }

        // 第 2 行第 3 格：可交易（照 RP 商城：是/否 切换；英文标签过长走 `_short` + 悬停完整文案）
        tplTradeableButton = NineSliceButton(
            tplColX(2), tplRowY(2), colW, rowH, Text.literal(""), { toggleTemplateTradeable() }
        ).also { dialogButtons += it; addDrawableChild(it) }
        refreshTemplateTradeableButton()

        // 第 3 行第 1 格：保底 V 数（循环按钮：不限 → 1V → … → 6V，照 RP 商城）
        tplMinIvsButton = NineSliceButton(
            tplColX(0), tplRowY(3), colW, rowH, Text.literal(""), { cycleTemplateMinIvs() }
        ).also { dialogButtons += it; addDrawableChild(it) }
        refreshTemplateMinIvsButton()

        // 第 4 行（**分割线下方 = 物品模板区**，2026-11-29 用户要求）：
        // 抽中该档物品时的数量范围 —— 「物品数量：」标签 + 最小 / 最大两个数字框，
        // **整行在窗内居中**（2026-11-29 用户拍板：标签放框外、占位符只留「最小 / 最大」，
        // 原来的长文案在英文侧必然放不下）。空 = 默认 1。
        // ⚠ 位置与 [renderTemplateDialog] 里画的标签必须同源（[tplItemRowGeom]）
        val itemGeom = tplItemRowGeom()
        val itemRowY = tplItemRowY()
        tplItemMinField = TextFieldWidget(
            textRenderer, itemGeom[2], itemRowY, itemGeom[4], rowH, Text.literal("")
        ).apply {
            setTextPredicate(intInputIn(1..64))
            setPlaceholder(Text.translatable("cobblemarket.gacha.admin.tpl_item_min"))
            text = tplItemMin
            setChangedListener { t -> tplItemMin = t }
            addSelectableChild(this); addDrawableChild(this)
        }
        tplItemMaxField = TextFieldWidget(
            textRenderer, itemGeom[3], itemRowY, itemGeom[4], rowH, Text.literal("")
        ).apply {
            setTextPredicate(intInputIn(1..64))
            setPlaceholder(Text.translatable("cobblemarket.gacha.admin.tpl_item_max"))
            text = tplItemMax
            setChangedListener { t -> tplItemMax = t }
            addSelectableChild(this); addDrawableChild(this)
        }

        // 左上「×」关闭（照 RP 商城添加精灵窗的左上角关闭钮）= 取消
        val closeBtn = NineSliceButton(
            dx + 8, dy + 6, 20, 16,
            Text.literal("×"),
            { backToTierDialog(saved = false) }
        )
        tplCloseButton = closeBtn
        dialogButtons += closeBtn
        addDrawableChild(closeBtn)

        val btnW = 80
        val gap = 8
        var bx = dx + (rect[2] - (btnW * 2 + gap)) / 2
        // 弹窗底部按钮距边框统一 10px（项目约定）
        val by = dy + dh - 28
        val ok = NineSliceButton(bx, by, btnW, 18,
            Text.translatable("cobblemarket.teleport.save"), { saveTemplateDialog() })
        tplSaveButton = ok
        dialogButtons += ok
        addDrawableChild(ok)
        bx += btnW + gap
        val cancel = NineSliceButton(bx, by, btnW, 18,
            Text.translatable("cobblemarket.teleport.cancel"), { backToTierDialog(saved = false) })
        tplCancelButton = cancel
        dialogButtons += cancel
        addDrawableChild(cancel)
    }

    /** 闪光档位循环：不闪 → 1 → … → 必闪，值**填进输入框**（输入框才是真值）；非档位值 → 回到「不闪」 */
    private fun cycleTemplateShiny() {
        val cur = draftShiny.trim()
        val idx = CHANCE_PRESETS.indexOfFirst { it == cur }
        val next = CHANCE_PRESETS[(idx + 1).mod(CHANCE_PRESETS.size)]
        draftShiny = next
        tplShinyField?.text = next
        refreshTemplateShinyButton()
    }

    /** 头目档位循环：与闪光同一套档位（不头目 → 1% → … → 必头目），值填进输入框 */
    private fun cycleTemplateAlphaPct() {
        val cur = draftAlphaPct.trim()
        val idx = CHANCE_PRESETS.indexOfFirst { it == cur }
        val next = CHANCE_PRESETS[(idx + 1).mod(CHANCE_PRESETS.size)]
        draftAlphaPct = next
        tplAlphaField?.text = next
        refreshTemplateAlphaButton()
    }

    /**
     * 球种按钮（照 RP 商城）：随机 = 「球种：随机」无图标；选中 = 「球种：」+ 球图标（图标在文字之后）。
     * 球名字**不写**在按钮上（长名一格放不下，RP 商城同款做法）。
     */
    private fun refreshTemplateBallButton() {
        val btn = tplBallButton ?: return
        if (tplBall.isBlank()) {
            btn.message = Text.translatable(
                "cobblemarket.points.store.field.ball",
                Text.translatable("cobblemarket.points.store.value.random")
            )
            btn.iconStack = null
        } else {
            btn.message = Text.translatable("cobblemarket.points.store.field.ball", "")
            btn.iconStack = itemIconStack(tplBall)
        }
    }

    /** 体型循环：随机 → XS → S → M → L → XL → 随机（照 RP 商城同序；0 = 随机） */
    private fun cycleTemplateSize() {
        tplSize = (tplSize + 1) % (PokemonSizeCategory.entries.size + 1)
        refreshTemplateSizeButton()
    }

    /** 体型档位的显示名（0 = 随机；其余取枚举名，与 RP 商城一致） */
    private fun sizeLabel(): String =
        PokemonSizeCategory.entries.getOrNull(tplSize - 1)?.name
            ?: Text.translatable("cobblemarket.points.store.value.random").string

    /** 体型按钮文字「体型：值」（照 RP 商城：放不下就截断，别溢出按钮） */
    private fun refreshTemplateSizeButton() {
        val btn = tplSizeButton ?: return
        val head = Text.translatable("cobblemarket.points.store.field.size", "").string
        val room = (tplColW() - 8 - textRenderer.getWidth(head)).coerceAtLeast(12)
        btn.message = Text.translatable(
            "cobblemarket.points.store.field.size",
            TextUtil.truncateString(sizeLabel(), room)
        )
    }

    /** 保底 V 数循环：不限 → 1V → … → 6V → 不限（照 RP 商城；0 = 不限） */
    private fun cycleTemplateMinIvs() {
        val n = tplMinIvs.toIntOrNull() ?: 0
        val next = (n + 1) % 7
        tplMinIvs = if (next == 0) "" else next.toString()
        refreshTemplateMinIvsButton()
    }

    /** 「保底V数：不限 / 3V」——放不下截断（照 RP 商城的 label 口径） */
    private fun refreshTemplateMinIvsButton() {
        val btn = tplMinIvsButton ?: return
        val n = tplMinIvs.toIntOrNull() ?: 0
        val value = if (n <= 0) Text.translatable("cobblemarket.points.store.value.any").string else "${n}V"
        val head = Text.translatable("cobblemarket.points.store.field.min_ivs", "").string
        val room = (tplColW() - 8 - textRenderer.getWidth(head)).coerceAtLeast(12)
        btn.message = Text.translatable(
            "cobblemarket.points.store.field.min_ivs",
            TextUtil.truncateString(value, room)
        )
    }

    /** 可交易切换（是 ↔ 否） */
    private fun toggleTemplateTradeable() {
        tplTradeable = !tplTradeable
        refreshTemplateTradeableButton()
    }

    /** 「可交易：是 / Trade: Yes」——短标签放不下就截断，**完整文案挂悬停**（照 RP 商城） */
    private fun refreshTemplateTradeableButton() {
        val btn = tplTradeableButton ?: return
        val value = Text.translatable(
            if (tplTradeable) "cobblemarket.points.store.value.yes" else "cobblemarket.points.store.value.no"
        )
        val valueStr = value.string
        val head = Text.translatable("cobblemarket.points.store.field.tradeable_short", "").string
        val room = (tplColW() - 8 - textRenderer.getWidth(head)).coerceAtLeast(12)
        btn.message = Text.translatable(
            "cobblemarket.points.store.field.tradeable_short",
            TextUtil.truncateString(valueStr, room)
        )
        btn.setTooltip(
            Tooltip.of(Text.translatable("cobblemarket.points.store.field.tradeable", valueStr))
        )
    }

    /** 体型档位 → scale 倍率（取该档**中点**；分档边界是游戏配置算的，不能写死 —— 与 RP 商城同一套） */
    private fun sizeScale(): Float? {
        val category = PokemonSizeCategory.entries.getOrNull(tplSize - 1) ?: return null
        val min = ServerSettings.pokemonIntrinsicSizeMin
        val max = ServerSettings.pokemonIntrinsicSizeMax
        val segment = (max - min) / PokemonSizeCategory.entries.size
        return min + segment * (category.ordinal + 0.5f)
    }

    /** scale 倍率 → 体型档位下标（0 = 随机） */
    private fun sizeIndexOf(scale: Float?): Int {
        val s = scale ?: return 0
        return PokemonSizeCategory.fromScale(s).ordinal + 1
    }

    /**
     * 头目按钮的状态（照闪光按钮）：0% = 整块置灰；按概率 = 徽章 + 「：x%」；≥100% = 纯徽章。
     * 百分比文本走 [shiny_chance_suffix] 词条（中英冒号不同），别在代码里拼。
     */
    private fun refreshTemplateAlphaButton() {
        val btn = tplAlphaButton ?: return
        val raw = draftAlphaPct.trim()
        val percent = raw.toFloatOrNull()
        val always = percent != null && percent >= 100f
        val hasAlpha = percent != null && percent > 0f
        btn.dimmed = !hasAlpha
        btn.message = if (!hasAlpha || always) Text.literal("")
        else Text.translatable("cobblemarket.points.store.shiny_chance_suffix", "$raw%")
    }

    /**
     * 闪光按钮的星标（照 RP 商城，与编辑窗 / 列表行同一套记号）：
     * 不闪 = 灰星、按概率 = 金星 + 百分比、≥100 = 纯金星。
     */
    private fun refreshTemplateShinyButton() {
        val btn = tplShinyButton ?: return
        val raw = draftShiny.trim()
        val percent = raw.toFloatOrNull()
        val always = percent != null && percent >= 100f
        val hasShiny = percent != null && percent > 0f
        val star = Text.literal(SHINY_STAR).formatted(if (hasShiny) Formatting.GOLD else Formatting.DARK_GRAY)
        btn.message = if (!hasShiny || always) star else Text.literal("")
            .append(star)
            .append(Text.translatable("cobblemarket.points.store.shiny_chance_suffix", "$raw%"))
    }

    /** 存档里的 0~1 概率 → 输入框的百分数原文（整数不带小数点，小数照原样） */
    private fun formatChance(percent: Float): String =
        if (percent == percent.toInt().toFloat()) percent.toInt().toString() else percent.toString()

    /**
     * 数值输入框的输入限制（照 RP 商城）：**空串放行**（= 不设 / 用默认），
     * 其余必须落在 [range] 里、最多 3 位、无前导零（单独一个 `0` 仍合法）。
     * 超范围**当场拒收**，别指望提交时 coerce（那会让框里显示的和存下的不是一回事）。
     */
    private fun intInputIn(range: IntRange): (String) -> Boolean = { s ->
        s.isEmpty() ||
            (s.length <= 3 && s.all { it.isDigit() } && (s.length == 1 || s[0] != '0') &&
                (s.toIntOrNull() ?: -1) in range)
    }

    /** 模板窗的前景：输入框行左边的前缀标签（「Lv.」）—— 与输入框让出的宽度同源 */
    private fun renderTemplateDialog(context: DrawContext) {
        val labelY = tplRowY(0) + (TEMPLATE_ROW_H - 8) / 2
        if (tplLevelField != null) {
            context.drawTextWithShadow(textRenderer, Text.translatable(LEVEL_LABEL_KEY), tplColX(2), labelY, 0xFFFFFF)
        }
        // 物品模板区的**分割线**（第 3 行与物品行之间；灰色 = 项目通用分割线口径）——
        // 精灵生成参数与物品生成参数在视觉上分开（2026-11-29 用户要求）
        val lineY = tplRowY(3) + TEMPLATE_ROW_H + 7
        val rect = dialogRect()
        context.fill(
            rect[0] + TEMPLATE_PAD, lineY,
            rect[0] + rect[2] - TEMPLATE_PAD, lineY + 1, 0xFF888888.toInt()
        )
        // 物品数量行的「物品数量：」标签（框是控件、自己画；标签在框**外**左侧，
        // 与 [buildTemplateDialog] 的控件位置同源 —— 2026-11-29 用户拍板：文字别放框里）
        if (tplItemMinField != null) {
            val geom = tplItemRowGeom()
            context.drawTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.gacha.admin.tpl_item_count"),
                geom[0], tplItemRowY() + (TEMPLATE_ROW_H - 8) / 2, 0xFFFFFF
            )
        }
        // 极巨等级的前缀（格子太窄时标签宽 = 0 ⇒ 不画，输入框吃满整格 —— 照 RP 商城的判据）
        val dmaxLabelW = dmaxLabelW()
        if (tplDmaxField != null && dmaxLabelW > 0) {
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.points.store.field.dmax_label"),
                tplColX(1), tplRowY(2) + (TEMPLATE_ROW_H - 8) / 2, 0xFFFFFF
            )
        }
    }

    /**
     * 「极巨等级」输入框前缀占的宽度（前缀绘制与输入框让位**共用这一个数**）。
     * 放不下就返回 0：不画标签、输入框吃满整格（判据同 RP 商城）。
     */
    private fun dmaxLabelW(): Int {
        val w = textRenderer.getWidth(Text.translatable("cobblemarket.points.store.field.dmax_label"))
        return if (tplColW() - w >= MIN_INPUT_AFTER_LABEL) w else 0
    }

    /**
     * 档位编辑窗控件：**左栏表单**（紧贴背景左边框内缘）+ **右栏搜索框/行列表** + 底部按钮。
     * 行列表本身由 [renderTierEditor] 每帧绘制。
     */
    private fun buildTierDialog() {
        clearChildren()
        dialogButtons.clear()
        pickerRows.clear()
        pickerSelRows.clear()
        val rect = tierContentRect()
        val leftX = rect[0]
        val top = rect[1]
        val leftW = tierLeftW()
        val rightX = tierRightX()
        val rightW = tierRightW()
        val bg = bgRect()

        // 名称 / 权重 / 闪光（左栏；整组右移 [FORM_INDENT]，与标签同源 —— 见 renderTierForeground）
        val nameW = (leftW - FORM_INDENT - 40).coerceAtMost(160)
        nameField = TextFieldWidget(textRenderer, leftX + FORM_INDENT + 36, top, nameW, 16, Text.literal("")).apply {
            setMaxLength(MAX_GACHA_TIER_NAME_LENGTH)
            text = draftName
            setChangedListener { draftName = it }
            setPlaceholder(Text.translatable("cobblemarket.gacha.admin.name_hint"))
            addSelectableChild(this); addDrawableChild(this)
        }
        weightField = TextFieldWidget(textRenderer, leftX + FORM_INDENT + 36, top + 26, 60, 16, Text.literal("")).apply {
            setMaxLength(6)
            text = draftWeight
            setChangedListener { draftWeight = it.filter(Char::isDigit) }
            addSelectableChild(this); addDrawableChild(this)
        }
        // **档位播报开关**（2026-11-29 用户要求；样式照监察者模式的广播按钮：方形九宫格 + 广播图标，可选中）：
        // 打开后，抽到本档的**任何**奖品（精灵 / 物品、不论闪不闪）都会在滚动停格时全服播报
        lateinit var announceBtn: NineSliceButton
        announceBtn = NineSliceButton(
            // y 上移 2px：按钮 20 高、输入框 16 高 —— 顶部对齐会显得「偏下」，垂直居中对齐输入框
            leftX + FORM_INDENT + 36 + 60 + 8, top + 24, 20, 20,
            Text.literal(""),
            {
                draftAnnounce = !draftAnnounce
                announceBtn.selectedVisual = draftAnnounce
            },
            iconLeft = BROADCAST_ICON,
            iconTexW = 48, iconTexH = 48, iconScale = 16f / 48f,
            tooltip = Text.translatable("cobblemarket.gacha.admin.announce_tip")
        )
        announceBtn.selectedVisual = draftAnnounce
        dialogButtons += announceBtn
        addDrawableChild(announceBtn)
        // **档位颜色按钮**（2026-11-30 用户要求）：播报按钮**右侧**，点开照片编辑器同款色盘 ——
        // 选中的颜色替换奖池格子九宫格内部区的底色（边框保留）。按钮上画当前色块（见 renderTierForeground）
        val colorBtn = NineSliceButton(
            leftX + FORM_INDENT + 36 + 60 + 8 + 24, top + 24, 20, 20,
            Text.literal(""),
            { openTierColorPicker() },
            tooltip = Text.translatable("cobblemarket.gacha.admin.tier_color_tip")
        )
        tierColorButton = colorBtn
        dialogButtons += colorBtn
        addDrawableChild(colorBtn)
        // ⚠ 闪光概率已移到模板窗（2026-11-29 用户建议）——档位编辑窗不再填写
        // 「精灵 / 物品」= **编辑内容的切换**（不是档位类型 —— 类型由内容自动推导，
        // 「两者」不再是可选状态：两类都有内容时档位自然是两者，2026-11-29 用户拍板）
        val typeY = top + 52
        val typeW = (leftW - 70 - 8) / 2
        listOf(
            GachaTierKind.POKEMON to "cobblemarket.shop_admin.type.pokemon",
            GachaTierKind.ITEM to "cobblemarket.shop_admin.type.item"
        ).forEachIndexed { i, (kind, key) ->
            val b = NineSliceButton(
                leftX + 70 + i * (typeW + 4), typeY, typeW, 16,
                Text.translatable(key),
                {
                    if (editorTab != kind) {
                        editorTab = kind
                        // 右栏列表类别切换：搜索词 / 滚动归零
                        pickerSelQuery = ""
                        pickerSelScroll = 0
                        lastSpeciesQuery = null
                        lastItemQuery = null
                    }
                    rebuildTierDialogKeepDraft()
                }
            )
            b.selectedVisual = editorTab == kind
            dialogButtons += b
            addDrawableChild(b)
        }

        // 「档位类型」下方、分割线上方：来源行按钮（所有物种 / 精灵标签）
        // ⚠ 物品档没有「来源行」概念（精灵专用）——不建按钮
        if (editorTab != GachaTierKind.ITEM) {
            val addRowY = top + 52 + 16 + 6
            val halfW = (leftW - 8) / 2
            val allBtn = NineSliceButton(
                leftX, addRowY, halfW, 16,
                Text.translatable("cobblemarket.gacha.admin.add_manual"),
                { ensureAllSpeciesSource() }
            )
            dialogButtons += allBtn
            addDrawableChild(allBtn)
            val labelBtn = NineSliceButton(
                leftX + halfW + 8, addRowY, halfW, 16,
                Text.translatable("cobblemarket.gacha.admin.add_by_label"),
                { toggleLabelExpanded() }
            )
            // 展开标签候选时保持选中态
            labelBtn.selectedVisual = labelExpanded
            dialogButtons += labelBtn
            addDrawableChild(labelBtn)
        }

        // 右栏顶部 = （物品 tab）[小手] + 搜索框 +「全选」按钮（2026-11-29）。
        // 全选按钮宽按中英词条里更宽的那版量（中文「全选」/ 英文 Select all）；
        // 小手 = RP 商城「取手持物品」同款（16px 图标按钮，给数据包物品 / 指定附魔书这类
        // 「列表里只有基础 id」的内容用）—— 只在物品 tab 出现
        val speciesMode = editorTab != GachaTierKind.ITEM
        val selectAllLabel = Text.translatable("cobblemarket.gacha.admin.select_all")
        val selectAllW = (textRenderer.getWidth(selectAllLabel) + 12).coerceAtLeast(48)
        val heldW = if (speciesMode) 0 else GACHA_HELD_BTN_W + 4
        val searchX = rightX + heldW
        val searchW = (rightW - heldW - selectAllW - 4).coerceAtLeast(60)
        if (!speciesMode) {
            val held = NineSliceButton(
                rightX, top, GACHA_HELD_BTN_W, 16,
                Text.literal(""),
                { pickHeldItemForPool() },
                iconLeft = Identifier.of("cobblemarket", "textures/gui/cursor/hand.png"),
                iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
                tooltip = Text.translatable("cobblemarket.points.store.pick_held")
            )
            dialogButtons += held
            addDrawableChild(held)
        }
        pickerSelField = TextFieldWidget(
            textRenderer, searchX, top, searchW, 16, Text.literal("")
        ).apply {
            setMaxLength(64)
            text = pickerSelQuery
            setChangedListener { t ->
                pickerSelQuery = t
                pickerSelScroll = 0
                lastSelectAllCapped = false
            }
            setPlaceholder(
                Text.translatable(
                    if (speciesMode) "cobblemarket.gacha.admin.pick_search_hint"
                    else "cobblemarket.gacha.admin.item_search_hint"
                )
            )
            addSelectableChild(this); addDrawableChild(this)
        }
        val selectAllBtn = NineSliceButton(
            // ⚠ 必须从 searchX 起算（物品 tab 时搜索框右边让开了小手的位置）——
            //   写成 rightX 会让全选往左错位 20px、压住搜索框右端（2026-11-29 用户报）
            searchX + searchW + 4, top, selectAllW, 16,
            selectAllLabel,
            { toggleVisibleSelection() }
        )
        pickerSelectAllButton = selectAllBtn
        dialogButtons += selectAllBtn
        addDrawableChild(selectAllBtn)
        // ⚠ **不要**默认聚焦搜索框（2026-11-29 用户报「进编辑窗右侧输入框就是输入状态」）——
        //   顶栏也不该抢焦点，进入界面应先保持无输入态，点搜索框才聚焦

        // 底部按钮（与主界面「新增档位」同一底栏位置）
        val btnW = 76
        val gap = 6
        val showDelete = editTierId != null
        // 「模板」对精灵与物品都有可编辑项（精灵生成参数 / 物品数量范围，2026-11-29）—— 恒显示
        val showTemplate = true
        val count = 2 + (if (showDelete) 1 else 0) + (if (showTemplate) 1 else 0)
        var bx = bg.x + (bg.w - (btnW * count + gap * (count - 1))) / 2
        val by = bg.y + bg.h - texPx(BACK_BOTTOM) - 20
        if (showTemplate) {
            val tplBtn = NineSliceButton(bx, by, btnW, 20,
                Text.translatable("cobblemarket.gacha.admin.template"), { openTemplateDialog() })
            dialogButtons += tplBtn
            addDrawableChild(tplBtn)
            bx += btnW + gap
        }
        if (showDelete) {
            val del = NineSliceButton(bx, by, btnW, 20,
                Text.translatable("cobblemarket.teleport.delete"), { deleteTier() })
            dialogButtons += del
            addDrawableChild(del)
            bx += btnW + gap
        }
        val ok = NineSliceButton(bx, by, btnW, 20,
            Text.translatable("cobblemarket.teleport.save"), { saveTier() })
        dialogButtons += ok
        addDrawableChild(ok)
        bx += btnW + gap
        val cancel = NineSliceButton(bx, by, btnW, 20,
            Text.translatable("cobblemarket.teleport.cancel"), { closeDialog() })
        dialogButtons += cancel
        addDrawableChild(cancel)
    }

    /** 档位窗输入框的值先收回草稿（打开子窗口前必做——返回重建时靠草稿还原） */
    private fun syncTierFields() {
        draftName = nameField?.text ?: draftName
        draftWeight = weightField?.text ?: draftWeight
    }

    private fun rebuildTierDialogKeepDraft() {
        syncTierFields()
        // 切换范围 / 搜索状态变化后，「全选被截断」的标记作废（重新判断）
        lastSelectAllCapped = false
        setPicker(Picker.NONE)
        // 切换类型 / 选行会换列表内容 —— 拖拽状态作废
        ScrollBar.shared.cancel()
        sourceScrollBar.cancel()
        buildTierDialog()
    }

    private fun saveTier() {
        val name = (nameField?.text ?: draftName).trim()
        if (name.isEmpty()) return fail("cobblemarket.gacha.admin.need_name")
        val weight = (weightField?.text ?: draftWeight).trim().toIntOrNull() ?: 1
        // 闪光 / 头目概率在模板窗里编辑（草稿已由模板窗同步；支持小数，照 RP 商城）
        val shinyPct = draftShiny.trim().toFloatOrNull() ?: 0f
        val alphaPct = draftAlphaPct.trim().toFloatOrNull() ?: 0f
        val tier = GachaTier(
            id = editTierId ?: UUID.randomUUID().toString(),
            name = name,
            // 档位类型**由内容推导**（用户拍板：编辑器不声明类型 —— 只有精灵=精灵档、
            // 只有物品=物品档、两类都有=两者档）
            kind = when {
                draftSpecies.isNotEmpty() && draftItems.isNotEmpty() -> GachaTierKind.BOTH
                draftItems.isNotEmpty() -> GachaTierKind.ITEM
                else -> GachaTierKind.POKEMON
            },
            weight = weight.coerceIn(0, 100_000),
            shinyChance = (shinyPct.coerceIn(0f, 100f) / 100f),
            alphaChance = (alphaPct.coerceIn(0f, 100f) / 100f),
            speciesPicks = draftSpecies.toList(),
            // 旧「整标签」字段退役（读端迁移时已展开进成员快照，界面不再产生）
            labels = emptyList(),
            items = draftItems.toList(),
            template = buildTemplateDraft(),
            sources = draftSources.toList(),
            itemTemplate = buildItemTemplateDraft(),
            announce = draftAnnounce,
            color = draftTierColor and 0xFFFFFF
        )
        val tiers = GachaTierCache.tiers.map { if (it.id == tier.id) tier else it }
            .let { if (it.any { t -> t.id == tier.id }) it else it + tier }
        // 禁止名单不由本界面编辑：原样传缓存值（旧档保留，服务端过滤照旧）
        GachaTierCache.save(shopId, tiers, GachaTierCache.bans)
        closeDialog()
    }

    private fun deleteTier() {
        val id = editTierId ?: return
        GachaTierCache.save(shopId, GachaTierCache.tiers.filterNot { it.id == id }, GachaTierCache.bans)
        closeDialog()
    }

    // ── 来源行（筛选书签，2026-11-29）──

    private fun selectedSource(): GachaSource? =
        selectedSourceId?.let { id -> draftSources.firstOrNull { it.id == id } }

    private fun labelSpeciesIds(label: String): Set<String> =
        labelSpeciesIdsCache.getOrPut(label) {
            allSpeciesSorted.filter { label in it.labels }
                .map { it.resourceIdentifier.toString() }
                .toSet()
        }

    private fun labelSpeciesSorted(label: String): List<Species> =
        labelSpeciesListCache.getOrPut(label) {
            allSpeciesSorted.filter { label in it.labels }
        }

    /** 某个来源行范围内的已选数（行尾显示） */
    private fun sourceCount(src: GachaSource): Int =
        if (src.label.isEmpty()) {
            draftSpecies.size
        } else {
            val ids = labelSpeciesIds(src.label)
            draftSpecies.count { it.species in ids }
        }

    /** 「所有物种」按钮：有则选中、无则新建一行再选中（同一筛选只留一行） */
    private fun ensureAllSpeciesSource() {
        if (editorTab == GachaTierKind.ITEM) return
        var src = draftSources.firstOrNull { it.label.isEmpty() }
        if (src == null) {
            src = GachaSource(GACHA_SOURCE_ALL_ID)
            draftSources.add(src)
        }
        selectSource(src.id)
        labelExpanded = false
        rebuildTierDialogKeepDraft()
    }

    /** 「精灵标签」按钮：展开 / 收起标签候选（容器区临时显示标签列表） */
    private fun toggleLabelExpanded() {
        if (editorTab == GachaTierKind.ITEM) return
        labelExpanded = !labelExpanded
        if (labelExpanded) {
            GachaTierCache.requestLabels()
            labelScroll = 0
        }
        rebuildTierDialogKeepDraft()
    }

    /** 选中来源行（切换时清搜索 —— 不同范围的同词过滤容易让人困惑） */
    private fun selectSource(id: String) {
        if (selectedSourceId == id) return
        // 自绘行没有 NineSliceButton 自带的点击音 —— 交互处自己补（2026-11-29 用户报标签行没声）
        playButtonClickSound()
        selectedSourceId = id
        pickerSelQuery = ""
        pickerSelScroll = 0
        lastSpeciesQuery = null
        lastItemQuery = null
        pickerSelField?.text = ""
    }

    /** 从标签候选里选一个 → 新建 / 选中该标签行（同一标签只留一行） */
    private fun addLabelSource(label: String) {
        if (editorTab == GachaTierKind.ITEM) return
        val id = "label_$label"
        var src = draftSources.firstOrNull { it.id == id }
        if (src == null) {
            if (draftSources.size >= MAX_GACHA_SOURCES) {
                failThrottled()
                return
            }
            src = GachaSource(id, label)
            draftSources.add(src)
        }
        // 自绘行补点击音（同 selectSource —— 2026-11-29 用户报标签行没声）
        playButtonClickSound()
        selectedSourceId = src.id
        labelExpanded = false
        pickerSelQuery = ""
        pickerSelScroll = 0
        lastSpeciesQuery = null
        lastItemQuery = null
        pickerSelField?.text = ""
        rebuildTierDialogKeepDraft()
    }

    /**
     * 删除来源行 = **删除该范围内已选的成员 + 移除这行**（2026-11-29 用户拍板）。
     * ⚠ 「所有物种」行覆盖全部 → 删除它等于清空整个奖池（语义一致）。
     */
    private fun deleteSource(src: GachaSource) {
        playButtonClickSound()
        if (src.label.isEmpty()) {
            draftSpecies.clear()
        } else {
            val ids = labelSpeciesIds(src.label)
            draftSpecies.removeAll { it.species in ids }
        }
        draftSources.removeAll { it.id == src.id }
        if (selectedSourceId == src.id) {
            selectedSourceId = draftSources.firstOrNull()?.id
            // 选中行可能变了 —— 右侧候选要按新行重算
            lastSpeciesQuery = null
            lastItemQuery = null
        }
        rebuildTierDialogKeepDraft()
    }

    // ── 右栏：全物种 / 全物品列表（勾选即精确控制） ──

    /**
     * 物种搜索：名字 / 编号（前缀，`#` 可省）/ id —— 照 CobbleKit 图鉴列表口径。
     * 候选 = **当前来源行的范围**（所有物种行 = 全量；标签行 = 该标签的物种）；未选行 = 空。
     */
    private fun refreshSpeciesFilter() {
        val raw = pickerSelQuery.trim()
        if (raw == lastSpeciesQuery) return
        lastSpeciesQuery = raw
        val src = selectedSource()
        val base: List<Species> = when {
            src == null -> emptyList()
            src.label.isEmpty() -> allSpeciesSorted
            else -> labelSpeciesSorted(src.label)
        }
        if (raw.isEmpty()) {
            filteredSpecies = base
            return
        }
        val q = raw.lowercase()
        val dexQ = raw.removePrefix("#").trim()
        filteredSpecies = base.filter { s ->
            s.name.lowercase().contains(q) ||
                s.resourceIdentifier.path.contains(q) ||
                s.translatedName.string.lowercase().contains(q) ||
                (s.nationalPokedexNumber > 0 && dexQ.isNotEmpty() &&
                    s.nationalPokedexNumber.toString().startsWith(dexQ))
        }
    }

    /** 全物品列表（itemId → 显示名）：随语言懒构建一次 */
    private fun allItemsList(): List<Pair<String, Text>> {
        val lang = MinecraftClient.getInstance().options.language
        allItemsCache?.let { if (allItemsLang == lang) return it }
        allItemsLang = lang
        val out = ItemSearchIndex.allItemIds().map { id -> id to itemLine(id) }
        allItemsCache = out
        return out
    }

    /**
     * 物品搜索：先按**当前选中的创造栏分组**取基础集合（-1 = 所有物品、按 id 排序），
     * 再叠加查询过滤（空 = 基础集合；非空 = 索引命中 ∩ 基础集合）。
     * ⚠ 切换分组时调用方把 [lastItemQuery] 置 null 强制重算（本函数按 query 缓存）。
     */
    private fun refreshItemFilter() {
        val raw = pickerSelQuery.trim()
        if (raw == lastItemQuery) return
        lastItemQuery = raw
        val base = itemGroupBase()
        filteredItems = if (raw.isEmpty()) {
            base
        } else {
            val hits = ItemSearchIndex.itemIdsMatchingStrict(raw).toHashSet()
            base.filter { it.first in hits }
        }
    }

    /**
     * 物品右栏的基础范围：选中创造栏分组 = 该组物品（按创造栏顺序）；
     * 选中「手持物品」行 = 草稿里**带组件的自定义条目**（伪 id `custom#<下标>`，点击即移除）；
     * 否则 = 全部物品。
     */
    private fun itemGroupBase(): List<Pair<String, Text>> {
        if (selectedItemGroup == ITEM_GROUP_CUSTOM) {
            val q = pickerSelQuery.trim()
            return customDraftItems().mapIndexedNotNull { i, pick ->
                val name = specStack(pick.item)?.name ?: Text.literal(pick.item.itemId)
                if (q.isEmpty() || name.string.contains(q, ignoreCase = true)) {
                    ITEM_CUSTOM_ROW_PREFIX + i to name
                } else null
            }
        }
        if (selectedItemGroup < 0) return allItemsList()
        val group = ItemSearchIndex.itemGroups().getOrNull(selectedItemGroup) ?: return allItemsList()
        return group.itemIds.map { id -> id to itemLine(id) }
    }

    /** 切换一个物种的选中状态（已选 → 全部移出；未选 → 加入） */
    private fun toggleSpeciesPick(id: String) {
        if (draftSpecies.any { it.species == id }) {
            draftSpecies.removeAll { it.species == id }
            playButtonClickSound()
            return
        }
        if (draftSpecies.size >= MAX_GACHA_SPECIES_PICKS) return failThrottled()
        draftSpecies += GachaSpeciesPick(id)
        playButtonClickSound()
    }

    /**
     * 切换一个物品的选中状态（已选 → 移出；未选 → 加入）。
     * ⚠ 只操作**基础项**（无组件）：小手加入的带组件条目（指定附魔书等）与列表行各算各的，
     *   点列表行不会误删它们（2026-11-29 加小手时明确）。
     */
    private fun toggleItemPick(id: String) {
        val idx = draftItems.indexOfFirst { it.item.itemId == id && it.item.componentsSpec == null }
        if (idx >= 0) {
            draftItems.removeAt(idx)
            playButtonClickSound()
            return
        }
        if (draftItems.size >= MAX_GACHA_ITEMS) return failThrottled()
        draftItems += GachaItemPick(ShopItemSpec(id))
        playButtonClickSound()
    }

    /**
     * 小手（照 RP 商城「取手持物品」的口径，2026-11-29 用户要求）：取**主手那件**并提取
     * **完整组件**，作为一件奖品加入物品草稿 —— 给「列表里只有基础 id」的内容用
     * （数据包类物品 / 指定附魔书等）。
     * 去重键 = itemId + 完整组件（同 id 不同附魔是不同条目；同一件不重复加）。
     */
    private fun pickHeldItemForPool() {
        val stack = client?.player?.mainHandStack ?: return
        if (stack.isEmpty) {
            playFailSound()
            return
        }
        val lookup = client?.world?.registryManager ?: return
        val itemId = Registries.ITEM.getId(stack.item).toString()
        val spec = ShopItemSpec(itemId, ItemRuleComponents.extractFullSpec(stack, lookup))
        if (draftItems.any { it.item.itemId == spec.itemId && it.item.componentsSpec == spec.componentsSpec }) {
            // 同一件（含组件完全一致）已在草稿里
            playFailSound()
            return
        }
        if (draftItems.size >= MAX_GACHA_ITEMS) return failThrottled()
        draftItems += GachaItemPick(spec)
        // 右栏若停在「手持物品」行，过滤缓存要重算（条数变了）
        lastItemQuery = null
        playButtonClickSound()
    }

    /**
     * 「全选 / 取消全选」开关（2026-11-29 用户要求）：按右栏**当前列表**
     * （来源行 / 创造栏分组 + 搜索过滤之后可见的项）整体切换 ——
     * 未全选时补齐全部未选项；已全选时把列表里的已选项**整批移出**。
     * 触到各自上限就停 + 节流提示（不做静默截断）。行选中态每帧按草稿重算，无需重建弹窗。
     */
    private fun toggleVisibleSelection() {
        val allPicked = isAllVisiblePicked()
        // ⚠ 上次全选被上限截断时，**下一次点击直接走取消** —— 否则（列表比上限还多）
        //   「全部已选」永远不成立，点了只能反复尝试补齐、看起来像取消不了（2026-11-29 用户报）
        val cancelMode = allPicked || lastSelectAllCapped
        if (editorTab == GachaTierKind.ITEM) {
            if (cancelMode) {
                lastSelectAllCapped = false
                // 手持物品行的「取消全选」= 清空全部自定义条目
                if (selectedItemGroup == ITEM_GROUP_CUSTOM) {
                    draftItems.removeAll { it.item.componentsSpec != null }
                    return
                }
                // 只整批移出**基础项**；带组件的自定义条目（小手加的）不受影响
                val ids = filteredItems.mapTo(HashSet()) { it.first }
                draftItems.removeAll { it.item.itemId in ids && it.item.componentsSpec == null }
                return
            }
            var capped = false
            for ((id, _) in filteredItems) {
                // 手持物品行的条目没有「未选」状态（都在草稿里）
                if (id.startsWith(ITEM_CUSTOM_ROW_PREFIX)) continue
                if (draftItems.any { it.item.itemId == id && it.item.componentsSpec == null }) continue
                if (draftItems.size >= MAX_GACHA_ITEMS) {
                    capped = true
                    failThrottled()
                    break
                }
                draftItems += GachaItemPick(ShopItemSpec(id))
            }
            lastSelectAllCapped = capped
            return
        }
        if (cancelMode) {
            lastSelectAllCapped = false
            val ids = filteredSpecies.mapTo(HashSet()) { it.resourceIdentifier.toString() }
            draftSpecies.removeAll { it.species in ids }
            return
        }
        var capped = false
        for (species in filteredSpecies) {
            val id = species.resourceIdentifier.toString()
            if (draftSpecies.any { it.species == id }) continue
            if (draftSpecies.size >= MAX_GACHA_SPECIES_PICKS) {
                capped = true
                failThrottled()
                break
            }
            draftSpecies += GachaSpeciesPick(id)
        }
        lastSelectAllCapped = capped
    }

    /** 右栏当前列表是否**全部已选**（空列表 = false；「全选」按钮的选中态依据） */
    private fun isAllVisiblePicked(): Boolean {
        if (editorTab == GachaTierKind.ITEM) {
            if (filteredItems.isEmpty()) return false
            // 只算**基础项**（无组件）；手持物品行（伪 id）的条目本来就都在草稿里 = 已选
            val picked = draftItems.filter { it.item.componentsSpec == null }
                .mapTo(HashSet()) { it.item.itemId }
            return filteredItems.all {
                it.first.startsWith(ITEM_CUSTOM_ROW_PREFIX) || it.first in picked
            }
        }
        if (filteredSpecies.isEmpty()) return false
        val picked = draftSpecies.mapTo(HashSet()) { it.species }
        return filteredSpecies.all { it.resourceIdentifier.toString() in picked }
    }

    /** 已选精灵右键：打开形态候选（默认 + 官方形态，**多选**：魔改形态可以叠加） */
    private fun openAspectPickerFor(id: String) {
        val index = draftSpecies.indexOfFirst { it.species == id }
        if (index < 0) return
        // 打开候选浮层也是一次点击（自绘交互补音，2026-11-29 用户要求全界面有反馈）
        playButtonClickSound()
        pickerAspectIndex = index
        setPicker(Picker.ASPECT)
    }

    /** 上限提示节流：连点不该刷出一串红字（2026-11-29 用户报过标签连刷 4 条） */
    private fun failThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastTooManyAt > 2000) {
            lastTooManyAt = now
            fail("cobblemarket.gacha.admin.too_many")
        }
    }

    /**
     * 候选浮层的**底**（浮层背景 + 行背景），画在 [renderBackground]；
     * 同时填 [pickerRows] 命中区（前景 [drawPickerForeground] 与点击都用它）。
     */
    /**
     * 模板窗的候选**小窗口**（目前只有球种）：居中浮层、行高 18 / 步进 20、行首物品图标。
     *
     * 宽度 = **两格 + 列间距**（560 窗下 173px）—— 比模板窗窄得多，是「小窗口」；
     * ⚠ 但**球种按钮本身仍是整格宽**（82px，与 RP 商城添加精灵窗的球种按钮同长）。
     * 装不下时浮层右侧出滚动条（共用 [ScrollBar.shared]，可拖可点）。
     */
    /** 模板窗小窗口一屏几行：按窗口高度现算 */
    private fun templatePickerRows(): Int =
        ((dialogRect()[3] - PICKER_PAD * 2 - 10) / PICKER_ROW_STEP).coerceAtLeast(3)

    /** 小窗口几何（x, y, w, h）—— 高度随候选数收缩（装得少就矮） */
    private fun tplPickerGeom(): IntArray {
        val visible = templatePickerRows()
        val rowsBasis = minOf(pickerCandidates().size, visible).coerceAtLeast(1)
        val w = tplColW() * 2 + TEMPLATE_COL_GAP
        val h = rowsBasis * PICKER_ROW_STEP + PICKER_PAD * 2
        val rect = dialogRect()
        return intArrayOf(rect[0] + (rect[2] - w) / 2, rect[1] + (rect[3] - h) / 2, w, h)
    }

    private fun drawTemplatePicker(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rows = pickerCandidates()
        val visible = templatePickerRows()
        pickerScroll = pickerScroll.coerceIn(0, maxOf(0, rows.size - visible))
        val shown = rows.drop(pickerScroll).take(visible)
        val rowH = PICKER_ROW_H
        val step = PICKER_ROW_STEP
        val geom = tplPickerGeom()
        val panelX = geom[0]
        val panelY = geom[1]
        val panelW = geom[2]
        val panelH = geom[3]
        val rowW = panelW - PICKER_PAD * 2
        pickerStartX = panelX + PICKER_PAD
        pickerStartY = panelY + PICKER_PAD
        pickerRowW = rowW
        pickerTotalRows = rows.size
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE,
            panelX, panelY, panelW, panelH, 0, DIALOG_BACKGROUND_TEX_H
        )
        var y = pickerStartY
        shown.forEach { row ->
            row.rect[0] = pickerStartX
            row.rect[1] = y
            row.rect[2] = rowW
            row.rect[3] = rowH
            pickerRows += row
            val hovered = inRect(row.rect, mouseX.toDouble(), mouseY.toDouble())
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE,
                row.rect[0], row.rect[1], row.rect[2], row.rect[3],
                when {
                    row.checked -> 2
                    hovered -> 1
                    else -> 0
                },
                ROW_BACKGROUND_TEX_H
            )
            y += step
        }
        // 滚动条贴在浮层内右缘（装得下就不画）
        ScrollBar.shared.draw(
            context, panelX + panelW - PICKER_PAD, pickerStartY,
            shown.size * step, rows.size, visible, pickerScroll
        )
    }

    private fun drawPickerBackground(context: DrawContext, mouseX: Int, mouseY: Int) {
        pickerRows.clear()
        if (dialog == Dialog.TEMPLATE) {
            drawTemplatePicker(context, mouseX, mouseY)
            return
        }
        val rowH = LIST_ROW_H
        val rows = pickerCandidates()
        val visible = listVisibleRows()
        pickerScroll = pickerScroll.coerceIn(0, maxOf(0, rows.size - visible))
        val shown = rows.drop(pickerScroll).take(visible)
        val listH = (shown.size.coerceAtLeast(1) * rowH) + 18
        val rect = tierContentRect()
        val startY = rect[1] + 22
        // ⚠ **形态候选（ASPECT）浮层宽度取右栏一半、在右栏内居中**（2026-11-29 用户要求：
        //   原来铺满整个右栏太宽）；球种等其它候选保持原来的铺满右栏
        val rightX = tierRightX()
        val rightW = tierRightW()
        val aspectPicker = picker == Picker.ASPECT
        val panelW = if (aspectPicker) (rightW / 2).coerceAtLeast(140) else rightW + 4
        val panelX = if (aspectPicker) rightX + (rightW - panelW) / 2 else rightX - 4
        pickerStartX = panelX + 8
        pickerStartY = startY
        pickerRowW = panelW - 16
        pickerTotalRows = rows.size
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE,
            panelX, startY - 6, panelW, listH, 0, DIALOG_BACKGROUND_TEX_H
        )
        var y = startY
        shown.forEach { row ->
            row.rect[0] = panelX + 4
            row.rect[1] = y
            row.rect[2] = panelW - 8
            row.rect[3] = rowH
            pickerRows += row
            val hovered = inRect(row.rect, mouseX.toDouble(), mouseY.toDouble())
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE,
                row.rect[0], row.rect[1], row.rect[2], row.rect[3],
                when {
                    row.checked -> 2
                    hovered -> 1
                    else -> 0
                },
                ROW_BACKGROUND_TEX_H
            )
            y += rowH
        }
        // 候选装不下时出滚动条（形态多的物种一屏放不下；可拖 / 点轨道跳转，与其余列表同一实例）
        ScrollBar.shared.draw(
            context, panelX + panelW - 6, startY, visible * LIST_ROW_H,
            rows.size, visible, pickerScroll
        )
    }

    /** 候选浮层的前景：文字（选中加「● 」前缀、居中）/ 空提示 / 滚动计数 */
    private fun drawPickerForeground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        if (pickerRows.isEmpty()) {
            context.drawTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.gacha.admin.no_candidates"),
                pickerStartX, pickerStartY + 4, 0xAAAAAA
            )
            return
        }
        pickerRows.forEach { row ->
            val y = row.rect[1]
            val rowH = row.rect[3]
            // 行首物品图标（球种）：与 RP 商城候选行同款，16×16、垂直居中
            row.stack?.let { stack ->
                drawItemWithBar(context, stack, row.rect[0] + 1, y + (rowH - ROW_ICON) / 2)
            }
            // 选中态用「● 」前缀（RP 商城同款；不再用左侧勾选位）；文字居中
            var text: Text = if (row.checked) Text.literal("● ").append(row.label) else row.label
            val maxW = row.rect[2] - 8
            if (textRenderer.getWidth(text) > maxW) text = TextUtil.truncateStyled(text, maxW)
            val drawX = row.rect[0] + (row.rect[2] - textRenderer.getWidth(text)) / 2
            context.drawTextWithShadow(textRenderer, text, drawX, y + (rowH - 8) / 2, 0xFFFFFF)
        }
        // 候选多于一屏：滚轮滚动（计数画在右端）—— 模板窗的小窗口有滚动条，不画计数
        if (dialog != Dialog.TEMPLATE && pickerTotalRows > pickerRows.size + pickerScroll) {
            val hintY = pickerStartY + pickerRows.size * LIST_ROW_H + 2
            context.drawTextWithShadow(
                textRenderer,
                Text.literal(
                    (pickerScroll + 1).toString() + "-" + (pickerScroll + pickerRows.size) + "/" + pickerTotalRows
                ),
                pickerStartX + pickerRowW - 54, hintY, 0x888888
            )
        }
    }

    /**
     * 行首 16×16 图标：物种走 3D 模型（与黑名单面板列表同一套），物品走物品图标（含耐久条）。
     *
     * ⚠ `RenderablePokemon` / `FloatingState` 走 [rowIcons] 缓存**复用** —— 渲染是每帧一次，
     *   每帧新建会让动画状态每帧归零（模型卡在第一帧）。
     */
    private fun drawRowIcon(
        context: DrawContext, speciesId: String?, aspects: List<String>, stack: ItemStack?,
        x: Int, y: Int, delta: Float,
        size: Int = ROW_ICON,
        /** 悬停 / 选中时走「走路预览」（照 CobbleKit 列表；渲染器内部还会看 hoverPreview 配置） */
        preview: Boolean = false,
    ) {
        if (speciesId != null) {
            val icon = rowIcon(speciesId, aspects) ?: return
            val useFloat = com.shusheng.cobblemarket.client.ClientConfig.iconAnimMode ==
                com.shusheng.cobblemarket.client.IconAnimMode.FLOAT
            try {
                PokemonIconRenderer.draw(
                    context = context,
                    renderable = icon.renderable,
                    state = icon.state,
                    x = x, y = y, size = size,
                    delta = delta,
                    animate = useFloat,
                    preview = preview
                )
            } catch (_: Exception) {
            }
        } else if (stack != null) {
            drawItemWithBar(context, stack, x, y)
        }
    }

    /** 取（或建）某个「物种 + 形态」的 3D 行首图标；解析不出物种时返回 null（行内不画图标） */
    private fun rowIcon(speciesId: String, aspects: List<String>): RowIcon? {
        val key = speciesId + "|" + aspects.joinToString(",")
        rowIcons[key]?.let { return it }
        val id = Identifier.tryParse(speciesId) ?: return null
        val species = com.cobblemon.mod.common.api.pokemon.PokemonSpecies.getByIdentifier(id)
            ?: return null
        val data = RowIcon(
            RenderablePokemon(species, aspects.toMutableSet(), ItemStack.EMPTY),
            FloatingState()
        )
        rowIcons[key] = data
        return data
    }

    /** itemId → 图标用 ItemStack（无法解析 / AIR 时 null） */
    private fun itemIconStack(itemId: String): ItemStack? {
        val id = Identifier.tryParse(itemId) ?: return null
        val item = Registries.ITEM.get(id)
        if (item == net.minecraft.item.Items.AIR) return null
        return ItemStack(item)
    }

    /** 候选浮层一屏可见行数（浮层盖在档位编辑右栏列表上） */
    private fun listVisibleRows(): Int = tierVisibleRows()

    private fun pickerCandidates(): List<PickerRow> = when (picker) {
        // 球种：第一项「随机」（照用户 2026-11-29 的要求，默认随机），其余全量球种
        Picker.BALL -> buildList {
            add(
                PickerRow(
                    "",
                    Text.translatable("cobblemarket.points.store.value.random"),
                    checked = tplBall.isBlank()
                )
            )
            addAll(
                com.cobblemon.mod.common.api.pokeball.PokeBalls.all().map { ball ->
                    val id = ball.name.toString()
                    PickerRow(
                        id,
                        Text.translatable("item.${ball.name.namespace}.${ball.name.path}"),
                        stack = itemIconStack(id),
                        checked = tplBall == id
                    )
                }
            )
        }.take(PICKER_MAX)
        Picker.ASPECT -> {
            // 形态（照 RP 商城）：默认 + 该物种的官方 form 列表，**显示名走官方词条**，
            // 值是一整个形态的 aspects 串（一个形态可能由多个 aspect 组成，见 [SpeciesText.selectableFormAspects]）
            //
            // ⚠ **需要前置条件的战斗形态一律不给选**（Mega / 原始回归 / 达摩模式等，判据见
            //   [SpeciesText.GATED_FORM_ASPECTS]）：抽奖没有 RP 商城的「形态警告 + 非法标记」流程，
            //   奖品是**直接发给玩家**的 —— 配出「没有 Mega 石却常驻 Mega 形态」的非法精灵
            //   谁也没法处理。RP 商城那边是"允许 + 警告 + 可标非法"，这里直接过滤。
            //   ⚠ 该表是**硬编码**的（Cobblemon 的 FormData 读不到 species json 的 battleOnly），
            //     Cobblemon 大版本升级时两边一起复核。
            val id = pickerSpeciesId() ?: return emptyList()
            val species = Identifier.tryParse(id)
                ?.let { com.cobblemon.mod.common.api.pokemon.PokemonSpecies.getByIdentifier(it) }
            // **多选**（2026-11-29 用户拍板）：一只宝可梦可能同时挂多种魔改形态，
            // 形态之间可以叠加 —— 点一下加入、再点移出，浮层保持打开；
            // 「默认」= 清空全部形态（未选任何形态时显示为选中）
            val current = pickerCurrentAspects()
            buildList {
                add(PickerRow("", Text.translatable("cobblemarket.gacha.admin.aspect_default"), checked = current.isEmpty()))
                SpeciesText.selectableFormAspects(species)
                    .filterNot { (value, _) -> SpeciesText.hasGatedAspect(value.split(",")) }
                    .forEach { (value, label) ->
                        val parts = value.split(",")
                        add(PickerRow(value, Text.literal(label), checked = parts.all { it in current }))
                    }
            }.take(PICKER_MAX)
        }
        Picker.NONE -> emptyList()
    }

    private fun pickerSpeciesId(): String? =
        draftSpecies.getOrNull(pickerAspectIndex)?.species

    private fun pickerCurrentAspects(): List<String> =
        draftSpecies.getOrNull(pickerAspectIndex)?.aspects.orEmpty()

    private fun applyPicker(value: String) {
        when (picker) {
            Picker.BALL -> {
                tplBall = value
                refreshTemplateBallButton()
            }
            Picker.ASPECT -> {
                // **多选**：点一下切换该形态（整组 aspects）的选入 / 移出；「默认」= 清空。
                // ⚠ 不关闭浮层（与证章多选同一交互），靠点外面 / Esc / 回车收起
                draftSpecies.getOrNull(pickerAspectIndex)?.let { pick ->
                    val parts = value.split(",").filter { it.isNotEmpty() }
                    val cur = pick.aspects.toMutableList()
                    when {
                        parts.isEmpty() -> cur.clear()
                        parts.all { it in cur } -> cur.removeAll(parts.toSet())
                        else -> parts.forEach { if (it !in cur) cur += it }
                    }
                    draftSpecies[pickerAspectIndex] = pick.copy(aspects = cur)
                }
                return
            }
            Picker.NONE -> Unit
        }
        setPicker(Picker.NONE)
    }

    // ── 交互 ──

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (dialog == Dialog.NONE) {
            if (button != 0) return true
            tierRows.forEach { (id, rect) ->
                if (inRect(rect, mouseX, mouseY)) {
                    playButtonClickSound()
                    openTierDialog(id)
                    return true
                }
            }
            return super.mouseClicked(mouseX, mouseY, button)
        }
        // 候选浮层打开中：只处理候选行（点外部 / **右键** = 收起浮层，不关窗）
        if (picker != Picker.NONE) {
            if (button == 1) {
                // 右键 = 收起浮层（与「右键精灵行打开形态窗」对称：再右键一次就是关闭，
                // 2026-11-29 用户要求 —— 原先右键在浮层打开时被吞掉，只能开不能关）
                playButtonClickSound()
                setPicker(Picker.NONE)
                return true
            }
            if (button == 0) {
                // ① 浮层行优先（命中就选、不惊动底层控件）
                pickerRows.forEach { row ->
                    if (inRect(row.rect, mouseX, mouseY)) {
                        // 选中候选 = 一次按钮点击（照 RP 商城：先响再选中）
                        playButtonClickSound()
                        applyPicker(row.value)
                        return true
                    }
                }
                // ② 候选浮层的滚动条（行判定优先，见 ScrollBar 类注释；两个弹窗共用这一条）
                ScrollBar.shared.mouseClicked(mouseX, mouseY, pickerScroll)?.let {
                    pickerScroll = it
                    return true
                }
                // ③ 点浮层外：收起
                setPicker(Picker.NONE)
            }
            return true
        }
        // 档位色盘打开中：只处理色盘（点外面 = 收起，这一次点击不穿透到底下的按钮 / 行）
        if (tierColorPickerOpen) {
            if (button == 1) {
                playButtonClickSound()
                closeTierColorPicker()
                return true
            }
            if (button == 0) {
                // SV 方块 / 色相条：点下即取色，拖拽持续取色（与照片编辑器同一交互）
                if (inRect(tierPickerSvRect, mouseX, mouseY)) {
                    tierPickerDragMode = 1
                    updateTierPickerFromMouse(mouseX, mouseY)
                    return true
                }
                if (inTierPickerHueHit(mouseX, mouseY)) {
                    tierPickerDragMode = 2
                    updateTierPickerFromMouse(mouseX, mouseY)
                    return true
                }
                // 「恢复默认」：回到 0 = 不覆盖（弹窗底图原色）
                if (inRect(tierPickerResetRect, mouseX, mouseY)) {
                    playButtonClickSound()
                    draftTierColor = 0
                    return true
                }
                // 点在浮层空白处：吞掉，不关
                if (inRect(tierPickerRect, mouseX, mouseY)) return true
                closeTierColorPicker()
            }
            return true
        }
        // 档位编辑：左键切换选中；右键已选精灵选形态
        if (dialog == Dialog.TIER) {
            val speciesMode = editorTab != GachaTierKind.ITEM
            if (button == 1) {
                if (speciesMode) {
                    pickerSelRows.forEach { (id, rect) ->
                        if (inRect(rect, mouseX, mouseY) && draftSpecies.any { it.species == id }) {
                            openAspectPickerFor(id)
                            return true
                        }
                    }
                }
                return true
            }
            if (button != 0) return true
            // ⚠ 必须先记「点之前是不是点在输入框上」：super 会把焦点给被点的输入框；
            //   此前末尾无条件 `setFocused(搜索框)` 把名称 / 权重 / 闪光的焦点抢回去
            //   ⇒ 三个输入框点不进去、搜索框点别处也不失焦（2026-11-29 用户实测报）
            val fields = listOfNotNull(nameField, weightField, pickerSelField)
            val overField = fields.any { it.isMouseOver(mouseX, mouseY) }
            super.mouseClicked(mouseX, mouseY, button)
            // 保存 / 取消 / 模板按钮可能已在 super 里切走 —— 换了界面就到此为止
            if (dialog != Dialog.TIER) return true
            // ① 容器区：物品分类行 /（精灵）标签候选（展开中）/ 行尾删除 / 行选中
            if (editorTab == GachaTierKind.ITEM) {
                // 物品 tab：行尾「清除」按钮优先判定（清空该分组已选物品，分组行本身保留）
                itemGroupClearHits.forEach { (idx, r) ->
                    if (inRect(r, mouseX, mouseY)) {
                        clearItemGroup(idx)
                        return true
                    }
                }
                // 点分组行 = 切换右栏过滤范围（0 行 = 所有物品、1 行 = 手持物品、其余 = 创造栏各分组）
                itemGroupHits.forEach { (idx, r) ->
                    if (inRect(r, mouseX, mouseY)) {
                        val next = when (idx) {
                            0 -> -1
                            1 -> ITEM_GROUP_CUSTOM
                            else -> idx - 2
                        }
                        if (next != selectedItemGroup) {
                            selectedItemGroup = next
                            // ⚠ 强制重算过滤（refreshItemFilter 按 query 缓存，范围变了缓存失效）
                            lastItemQuery = null
                            pickerSelScroll = 0
                            playButtonClickSound()
                            rebuildTierDialogKeepDraft()
                        }
                        return true
                    }
                }
                sourceScrollBar.mouseClicked(mouseX, mouseY, sourceScroll)?.let {
                    sourceScroll = it
                    return true
                }
            } else if (editorTab != GachaTierKind.ITEM) {
                if (labelExpanded) {
                    labelHits.forEach { (label, r) ->
                        if (inRect(r, mouseX, mouseY)) {
                            addLabelSource(label)
                            return true
                        }
                    }
                } else {
                    sourceDeleteHits.forEach { (src, r) ->
                        if (inRect(r, mouseX, mouseY)) {
                            deleteSource(src)
                            return true
                        }
                    }
                    sourceRowHits.forEach { (src, r) ->
                        if (inRect(r, mouseX, mouseY)) {
                            if (src.id != selectedSourceId) {
                                selectSource(src.id)
                                rebuildTierDialogKeepDraft()
                            }
                            return true
                        }
                    }
                }
                // 容器区滚动条（行判定优先，见 ScrollBar 类注释）
                sourceScrollBar.mouseClicked(
                    mouseX, mouseY,
                    if (labelExpanded) labelScroll else sourceScroll
                )?.let {
                    if (labelExpanded) labelScroll = it else sourceScroll = it
                    return true
                }
            }
            // ② 右侧行勾选（手持物品行的伪 id = 移除该自定义条目）
            pickerSelRows.forEach { (id, rect) ->
                if (inRect(rect, mouseX, mouseY)) {
                    if (speciesMode) {
                        toggleSpeciesPick(id)
                    } else if (id.startsWith(ITEM_CUSTOM_ROW_PREFIX)) {
                        val idx = id.removePrefix(ITEM_CUSTOM_ROW_PREFIX).toIntOrNull()
                        val pick = idx?.let { customDraftItems().getOrNull(it) }
                        if (pick != null) {
                            draftItems.removeAll {
                                it.item.itemId == pick.item.itemId &&
                                    it.item.componentsSpec == pick.item.componentsSpec
                            }
                            lastItemQuery = null
                            playButtonClickSound()
                        }
                    } else {
                        toggleItemPick(id)
                    }
                    return true
                }
            }
            // ③ 右侧滚动条（行优先判定之后再判，ScrollBar 的命中区比视觉宽）
            ScrollBar.shared.mouseClicked(mouseX, mouseY, pickerSelScroll)?.let {
                pickerSelScroll = it
                return true
            }
            // 点非输入框处：失焦（标准行为；点搜索框 / 名称 / 权重 / 闪光时 super 已把焦点给它）
            if (!overField) {
                fields.forEach { it.setFocused(false) }
                setFocused(null)
            }
            return true
        }
        // 模板窗：右键不做事
        if (button == 1) return true
        // 极巨等级框**不允许空着**（与 RP 商城同一口径，2026-11-29 用户定）：
        // 空着只在失焦后露出占位符「极巨等级」，与左边的前缀标签重复、还会被 46px 的窄框裁掉。
        // 点别处（含按钮 / 空白）前先补回 0 —— 0 就是 Cobblemon 的默认值。
        tplDmaxField?.let { f ->
            if (f.text.isEmpty() && !f.isMouseOver(mouseX, mouseY)) f.text = "0"
        }
        // ⚠ 必须先记「点之前是不是点在输入框上」：super 会把焦点给输入框，
        //   我们随后若无条件清焦点，输入框就**永远点不进去**（本项目反复踩过的坑）
        // ⚠ 模板窗**所有输入框**都必须在这个名单里：漏了的框会被当成「点空白」——
        //   super 聚焦之后又立刻被下面的 setFocused(null) 抢走，表现为「点不进去」
        //   （2026-11-29 用户报物品数量两框点不了 —— 加字段时忘了同步这里）
        val fields = listOfNotNull(
            tplShinyField, tplAlphaField, tplLevelField, tplDmaxField,
            tplItemMinField, tplItemMaxField
        )
        val overField = fields.any { it.isMouseOver(mouseX, mouseY) }
        super.mouseClicked(mouseX, mouseY, button)
        if (button == 0 && !overField) {
            fields.forEach { it.setFocused(false) }
            setFocused(null)
        }
        return true
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontalAmount: Double,
        verticalAmount: Double,
    ): Boolean {
        // 档位色盘打开中：滚轮不滚动后面的列表
        if (tierColorPickerOpen) return true
        if (dialog == Dialog.TIER) {
            if (picker != Picker.NONE) {
                pickerScroll = (pickerScroll - verticalAmount.toInt()).coerceAtLeast(0)
                return true
            }
            // 鼠标在容器区 → 滚来源行 / 标签候选 /（物品 tab）创造栏分组
            if (inSourceArea(mouseX, mouseY)) {
                if (editorTab == GachaTierKind.ITEM) {
                    sourceScroll = (sourceScroll - verticalAmount.toInt()).coerceAtLeast(0)
                } else if (labelExpanded) {
                    labelScroll = (labelScroll - verticalAmount.toInt()).coerceAtLeast(0)
                } else {
                    sourceScroll = (sourceScroll - verticalAmount.toInt()).coerceAtLeast(0)
                }
                return true
            }
            pickerSelScroll = (pickerSelScroll - verticalAmount.toInt()).coerceAtLeast(0)
            return true
        }
        // 模板窗：候选小窗口打开时滚候选
        if (dialog == Dialog.TEMPLATE && picker != Picker.NONE) {
            pickerScroll = (pickerScroll - verticalAmount.toInt()).coerceAtLeast(0)
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, deltaX: Double, deltaY: Double): Boolean {
        // 档位色盘拖动取色（打开期间吞掉其它拖动）
        if (tierColorPickerOpen) {
            if (tierPickerDragMode != 0) updateTierPickerFromMouse(mouseX, mouseY)
            return true
        }
        // 滚动条拖动（ScrollBar 记着上一次 draw 的几何；只有正在拖的那条返回非 null）
        if (dialog == Dialog.TIER) {
            // 候选浮层开着：本帧只有浮层那条在画，拖动归它
            if (picker != Picker.NONE) {
                ScrollBar.shared.mouseDragged(mouseY, pickerScroll)?.let {
                    pickerScroll = it
                    return true
                }
            }
            sourceScrollBar.mouseDragged(mouseY, if (labelExpanded) labelScroll else sourceScroll)?.let {
                if (labelExpanded) labelScroll = it else sourceScroll = it
                return true
            }
            ScrollBar.shared.mouseDragged(mouseY, pickerSelScroll)?.let {
                pickerSelScroll = it
                return true
            }
        } else if (dialog == Dialog.TEMPLATE && picker != Picker.NONE) {
            ScrollBar.shared.mouseDragged(mouseY, pickerScroll)?.let {
                pickerScroll = it
                return true
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (tierColorPickerOpen && tierPickerDragMode != 0) {
            tierPickerDragMode = 0
            return true
        }
        if (sourceScrollBar.mouseReleased()) return true
        if (ScrollBar.shared.mouseReleased()) return true
        return super.mouseReleased(mouseX, mouseY, button)
    }

    /** 界面关闭 / 换屏时销毁色盘纹理（动态纹理不随界面自动回收） */
    override fun removed() {
        closeTierColorPicker()
        super.removed()
    }

    private fun closeDialog() {
        clearChildren()
        setFocused(null)
        dialog = Dialog.NONE
        setPicker(Picker.NONE)
        closeTierColorPicker()
        ScrollBar.shared.cancel()
        sourceScrollBar.cancel()
        labelExpanded = false
        sourceScroll = 0
        labelScroll = 0
        sourceRowHits.clear()
        sourceDeleteHits.clear()
        labelHits.clear()
        rowIcons.clear()
        tplBackup = null
        tplShinyField = null
        tplShinyButton = null
        tplLevelField = null
        tplBallButton = null
        tplSizeButton = null
        tplDmaxField = null
        tplTradeableButton = null
        tplMinIvsButton = null
        tplItemMinField = null
        tplItemMaxField = null

        tplAlphaButton = null
        tplAlphaField = null
        tplSaveButton = null
        tplCancelButton = null
        tplCloseButton = null
        nameField = null
        weightField = null
        pickerSelField = null
        tierColorButton = null
        dialogButtons.clear()
        pickerRows.clear()
        pickerSelRows.clear()
        pickerSelQuery = ""
        pickerSelScroll = 0
        lastSpeciesQuery = null
        lastItemQuery = null
        rebuildMain()
    }

    override fun tick() {
        super.tick()
        if (dialog == Dialog.NONE && lastCacheVersion != GachaTierCache.version) {
            lastCacheVersion = GachaTierCache.version
            rebuildMain()
        }
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val enter = keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
        if (enter) {
            // 档位色盘开着：回车只收色盘（别把整窗保存掉 —— 用户可能想「确认颜色」）
            if (tierColorPickerOpen) {
                closeTierColorPicker()
                return true
            }
            // 候选小窗口开着：回车只收浮层（别把整窗保存掉 —— 携带物搜索框里常按回车）
            if (picker != Picker.NONE) {
                setPicker(Picker.NONE)
                return true
            }
            if (dialog == Dialog.TEMPLATE) {
                saveTemplateDialog()
                return true
            }
            if (dialog == Dialog.TIER) {
                saveTier()
                return true
            }
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            // 档位色盘开着：Esc 只收色盘（草稿颜色保留），不关编辑窗
            if (tierColorPickerOpen) {
                closeTierColorPicker()
                return true
            }
            if (picker != Picker.NONE) {
                setPicker(Picker.NONE)
                return true
            }
            if (dialog == Dialog.TEMPLATE) {
                backToTierDialog(saved = false)
                return true
            }
            if (dialog != Dialog.NONE) {
                closeDialog()
            } else {
                if (returnScreen != null) client?.setScreen(returnScreen)
                else CloseAnimation.start(null)
            }
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun shouldPause() = false

    /** 切换候选浮层的统一入口：切到新候选时滚动归零（滚轮滚的是 [pickerScroll]） */
    private fun setPicker(p: Picker) {
        if (picker != p) pickerScroll = 0
        picker = p
        // 浮层打开时输入框失焦（别让按键还打进看不见的框里）
        if (p != Picker.NONE) setFocused(null)
        if (dialog == Dialog.TEMPLATE) updateTemplateFieldVisibility()
    }

    /** 模板窗：候选小窗口打开期间隐藏其余控件（否则按钮会画在浮层上面，还能被误点） */
    private fun updateTemplateFieldVisibility() {
        val v = picker == Picker.NONE
        listOfNotNull(
            tplShinyButton, tplShinyField, tplLevelField, tplAlphaButton, tplAlphaField, tplBallButton,
            tplSizeButton, tplDmaxField, tplTradeableButton, tplMinIvsButton,
            tplItemMinField, tplItemMaxField,
            tplSaveButton, tplCancelButton, tplCloseButton
        ).forEach { it.visible = v }
    }

    private fun inRect(rect: IntArray, mx: Double, my: Double): Boolean =
        mx >= rect[0] && mx < rect[0] + rect[2] && my >= rect[1] && my < rect[1] + rect[3]

    private fun fail(key: String) {
        playFailSound()
        client?.player?.sendMessage(Text.translatable(key).formatted(Formatting.RED), false)
    }

    private fun itemLine(itemId: String): Text {
        val id = Identifier.tryParse(itemId)
        val name = id?.let { Registries.ITEM.get(it) }?.let { item ->
            if (item == net.minecraft.item.Items.AIR) itemId else ItemStack(item).name.string
        } ?: itemId
        return Text.literal(name).formatted(Formatting.YELLOW)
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
        const val TITLE_TOP = 28
        /** 背景内边框左右边缘（照抽奖店界面已记录的边界，见 points_market_bg_inset） */
        const val POOL_EDGE = 78
        const val DIVIDER_EXTEND = 2
        const val DIVIDER_GAP = 6
        const val BACK_BOTTOM = 75
        const val ROW_H = 24

        /**
         * 档位汇总行行首的**网格预览**格子尺寸（2026-11-30）：与奖池带同款九宫格 + 内部染色。
         * 行高 24 里取 20，九宫格边框（6px）之外内部区还剩 8px，能看清渐变颜色。
         */
        const val TIER_MINI_CELL = 20

        /** 候选浮层行高（目前只有档位编辑的「形态」候选） */
        const val LIST_ROW_H = 20

        /** 行首图标尺寸（物品 16×16 原尺寸；精灵 3D 同尺寸） */
        const val ROW_ICON = 16

        /** 候选浮层一次最多构建的条数（滚轮滚动查看，防搜索结果过长拖慢渲染） */
        const val PICKER_MAX = 64

        /** 右栏列表行高：照 CobbleKit 图鉴列表（24，图标 20 + 槽底） */
        const val SEL_ROW_H = 24
        /** 右栏行内精灵槽底 / 3D 模型尺寸（照 CobbleKit） */
        const val SEL_ICON = 20
        /** 右栏行右侧给滚动条让出的宽度（滚动条本体 3px + 命中区外扩 3px，再留 2px 空隙） */
        const val SEL_SCROLLBAR_W = 8

        /** 容器区行高 / 行尾删除按钮尺寸（照精灵市场行尾「✕」按钮） */
        const val SOURCE_ROW_H = 24
        const val SOURCE_BTN_W = 38
        const val SOURCE_BTN_H = 16

        /** 档位编辑左栏宽范围（窄窗口下右栏至少留 140） */
        const val TIER_LEFT_MIN = 280
        const val TIER_LEFT_MAX = 340

        /** 左栏表单的整体右移量（标签贴近「档位类型」按钮列；上方两行一起移，2026-11-29 用户要求） */
        const val FORM_INDENT = 20

        // ── 档位颜色盘（2026-11-30）：尺寸照搬照片编辑器（`PhotoEditScreen` 的 PICKER_*），
        //    额外多一行「恢复默认」按钮 ──
        const val TIER_PICKER_PAD = 10
        const val TIER_PICKER_SV_W = 110
        const val TIER_PICKER_SV_H = 84
        const val TIER_PICKER_HUE_W = 12
        const val TIER_PICKER_GAP = 10
        const val TIER_PICKER_PREVIEW_H = 12
        const val TIER_PICKER_RESET_GAP = 6
        const val TIER_PICKER_RESET_H = 14
        const val TIER_PICKER_W = TIER_PICKER_PAD * 2 + TIER_PICKER_SV_W + TIER_PICKER_GAP + TIER_PICKER_HUE_W
        const val TIER_PICKER_H = TIER_PICKER_PAD * 2 + TIER_PICKER_SV_H + TIER_PICKER_GAP +
            TIER_PICKER_PREVIEW_H + TIER_PICKER_RESET_GAP + TIER_PICKER_RESET_H

        /**
         * 弹窗底图**内部区**的原色（`dialog_background.png` 28×28 纯色填充 `#2F2F2F`）。
         * 档位没设颜色时，色盘预览 / 按钮色块都显示它 —— 所见即所得（就是格子的默认底色）。
         */
        const val TIER_DEFAULT_CELL_COLOR = 0x2F2F2F

        /**
         * 概率快捷档位（百分数原文，空串 = 不触发）：闪光按钮与头目按钮**共用这一套**，
         * 点一下填进旁边的概率输入框。档位只是方便，真值以输入框为准（可以敲 `0.5` 这种小数）。
         */
        val CHANCE_PRESETS = listOf("", "1", "5", "10", "25", "50", "100")

        /** 闪光星标（与列表行 / 悬停窗同一个记号；颜色见 [refreshTemplateShinyButton]） */
        const val SHINY_STAR = "★"

        /** 头目徽章（与列表行 / RP 商城头目按钮同一个记号）：37×16 原图缩一半显示 */
        val ALPHA_BADGE_ICON = Identifier.of("cobblemon", "textures/gui/summary/icon_size_alpha.png")
        const val ALPHA_BADGE_TEX_W = 37
        const val ALPHA_BADGE_TEX_H = 16
        const val ALPHA_BADGE_SCALE = 0.5f

        /** 等级输入框的前缀（与全项目等级行同一个词条） */
        const val LEVEL_LABEL_KEY = "cobblemarket.gui.lv"

        // ── 模板窗（2026-11-29 清空重搬：尺寸与商城编辑窗同一档 560 宽）──
        // 6 列网格、行距 19 / 行高 16 / 内边距 10 / 顶距 44 —— 元素按 RP 商城添加精灵窗逐个搬，
        // 目前只有第 0 行的闪光按钮（第 1 格）+ 概率框（第 2 格）
        // ⚠ 2026-11-29 用户要求「整体收缩窗口、按钮居中」：
        //   宽 = 3 格 × 82 + 2 间隔 × 9 + 左右内边距 10×2 = **284**（网格不再留右半边空位，内容天然居中）
        //   高 = 标题 8 + 两行字段 + 底部按钮（距底 10）—— 只按当前已搬的元素收紧，加元素时再放
        const val TEMPLATE_DIALOG_W = 284
        // 143 → 177（2026-11-29：分割线 + 物品模板行）
        const val TEMPLATE_DIALOG_H = 177
        const val TEMPLATE_PAD = 10
        const val TEMPLATE_COL_GAP = 9
        const val TEMPLATE_COLS = 3
        const val TEMPLATE_ROWS_TOP = 34
        const val TEMPLATE_ROW_STEP = 19
        const val TEMPLATE_ROW_H = 16

        /** 输入框左边让出前缀标签后，至少要剩这么宽；否则不画标签（同 RP 商城 MIN_FRIENDSHIP_INPUT_W） */
        const val MIN_INPUT_AFTER_LABEL = 20

        /** 物品 tab 右栏顶部的「小手」按钮宽（照 RP 商城 OPTION_HELD_BTN_W = 16） */
        const val GACHA_HELD_BTN_W = 16

        /**
         * 左栏「手持物品」行（2026-11-29）：`selectedItemGroup = -2` 表示选中它；
         * 右栏里该行的条目用**伪 id** `custom#<下标>` 表示（下标 = [customDraftItems] 中的位置）。
         */
        const val ITEM_GROUP_CUSTOM = -2
        const val ITEM_CUSTOM_ROW_PREFIX = "custom#"

        /** 小手图标（与小手按钮同一个素材） */
        val HAND_ICON: Identifier = Identifier.of("cobblemarket", "textures/gui/cursor/hand.png")

        /** 广播图标（与监察者模式的广播按钮同一个素材，48×48） */
        val BROADCAST_ICON: Identifier = Identifier.of("cobblemarket", "textures/gui/icon/broadcast.png")

        // 模板窗候选**小窗口**（球种）：行高 18 / 步进 20（照 RP 商城展开列表），内边距 5
        // 可见行数按窗口高度现算（见 [templatePickerRows]），别写死
        const val PICKER_ROW_H = 18
        const val PICKER_ROW_STEP = 20
        const val PICKER_PAD = 5
    }
}
