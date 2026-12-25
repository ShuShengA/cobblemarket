package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.client.ClientConfig
import com.shusheng.cobblemarket.client.ClientPermissionCache
import com.shusheng.cobblemarket.client.CloseAnimation
import com.shusheng.cobblemarket.client.CobbleMarketClient
import com.shusheng.cobblemarket.client.PhotoTextureIds
import com.shusheng.cobblemarket.client.PlayerSkinCache
import com.shusheng.cobblemarket.client.TeleportDataCache
import com.shusheng.cobblemarket.client.TeleportIconTextures
import com.shusheng.cobblemarket.client.icon.IconRegistry
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.permission.RequestPermissionSnapshotPayload
import com.shusheng.cobblemarket.network.AddTeleportEntryPayload
import com.shusheng.cobblemarket.network.AddTeleportTabPayload
import com.shusheng.cobblemarket.network.ApplyTeleportPayload
import com.shusheng.cobblemarket.network.EditTeleportTabPayload
import com.shusheng.cobblemarket.network.RemoveTeleportEntryPayload
import com.shusheng.cobblemarket.network.RequestTeleportIconsPayload
import com.shusheng.cobblemarket.network.ReviewTeleportApplicationPayload
import com.shusheng.cobblemarket.network.SaveTeleportEntryPayload
import com.shusheng.cobblemarket.network.TeleportSaveResultPayload
import com.shusheng.cobblemarket.network.TeleportToApplicationPayload
import com.shusheng.cobblemarket.network.UseTeleportPayload
import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.teleport.DEFAULT_ENTRY_IDS
import com.shusheng.cobblemarket.teleport.DIMENSIONS_TAB_ID
import com.shusheng.cobblemarket.teleport.effectiveTeleportCooldown
import com.shusheng.cobblemarket.teleport.TELEPORT_APP_KIND_EDIT
import com.shusheng.cobblemarket.teleport.TELEPORT_APP_KIND_NEW
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_COOLDOWN_SECONDS
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_ICON_FILE_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_NAME_LENGTH
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_TABS
import com.shusheng.cobblemarket.teleport.TeleportEntry
import com.shusheng.cobblemarket.teleport.TeleportModes
import com.shusheng.cobblemarket.teleport.TeleportTab
import com.shusheng.cobblemarket.util.TextUtil
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.tooltip.Tooltip
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import java.io.ByteArrayInputStream
import org.lwjgl.glfw.GLFW
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * **位置传送**（2026-11-27）：从 X 快速展示界面左侧的入口按钮打开。
 *
 * 形态：
 * - 背景 = `dialog_background.png`（与相册同款，**不压暗全屏**；只有弹窗打开时才画遮罩）。
 * - 顶部 tab（默认「维度传送」）；下面是 **128×128** 大按钮，与精灵展示大按钮同款
 *   （九宫格背景、悬停上浮 10px、点击音效）；图标按按钮大小画（112 区域）。
 *   权限者还可点标题栏「+」新增维度（名称必填、图标可选、坐标/指令二选一）；
 *   超过 3 个时每页 3 个、底行右端 `< 1/2 >` 翻页（2026-11-27 用户要求）。
 *   **tab 栏末尾的「+」= 新增分类**（仅权限者，最多 8 个 tab）。
 * - 标题栏左侧：**添加（+ 图标）**（仅 `MarketPermissions.TELEPORT` 持有者/服主可见）、
 *   **申请列表**（仅权限者）、**申请**（所有玩家）；右侧返回按钮。
 * - **右键传送按钮 = 编辑**（仅权限者；照 RP 商城网格的交互，2026-11-27 用户要求），左键 = 使用。
 *   编辑任意维度时，弹窗右上角有「删除」（照 RP 商城的「下架」：44×16、无二次确认、点了即关窗）；
 *   内置三维度也可以删（默认条目只在首次初始化时生成，删掉后重启不会重新长出来）。
 * - Esc / 返回回 X 快速展示界面；E 走统一白名单回游戏。
 *
 * 两种目的地：
 * - **坐标**：编辑者在编辑窗里点定位图标「获取当前位置坐标」（客户端读自己的维度/坐标/朝向），
 *   使用侧只发 entryId，服务端按状态里的坐标执行（客户端不能提交坐标）。
 * - **指令**：与 8 个快捷指令完全同一路径 —— `sendChatCommand`，以玩家本人身份执行，
 *   模组不放行任何权限。
 *
 * 申请（2026-11-27）：所有玩家都能提交一个传送点申请（同「添加」表单，**不含冷却**），
 * 同一玩家同时只能有一条待审核；服主 / 权限者在「申请列表」里同意（建条目）或拒绝（直接移除）。
 * 审核结果只通知在线申请者。
 *
 * 冷却：**每个传送点各配各的**（编辑窗里的「冷却（秒）」字段，0 = 不启用，上限 3600）。
 * 指令模式在客户端拦截（服务端不知道这次“传送”），坐标模式服务端也拦（改包绕不过）。
 * 点击成功/未设置失败都**不关界面**；正常传送后关界面。
 */
class TeleportScreen : Screen(Text.literal("")) {

    // ── 布局 ──
    private var dialogX = 0
    private var dialogY = 0
    private var dialogW = 0
    private var dialogH = 0
    private var btn = BUTTON_DESIGN
    private var btnGap = BUTTON_GAP_DESIGN
    private var buttonsX = 0
    private var buttonsY = 0
    private var tabRowY = 0
    private var hintY = 0

    private var selectedTabId: String? = null
    /** 本帧的 tab 命中矩形（渲染时填，点击时读；界面先渲染后点击） */
    private val tabRects = mutableListOf<Pair<IntArray, String>>()

    // ── 分类 tab 行的翻页（tab 太多时翻页，不再压缩宽度，2026-11-27 用户要求） ──
    private var tabPage = 0
    private var tabPageCount = 1
    /** 上次自动跟过页的选中分类 id：只在**选中变化**时把页跟过去，手动翻页不弹回 */
    private var lastAutoJumpTabId: String? = null
    /** tab 行翻页箭头的命中矩形（渲染时填；单页时为空矩形） */
    private var tabPagerPrevRect = IntArray(4)
    private var tabPagerNextRect = IntArray(4)

    /** 当前页（每页 3 个；数据更新后 clamp） */
    private var page = 0
    /**
     * 「我的」筛选开关（2026-12-25 用户要求；右上角返回按钮左侧的按钮）：
     * 开 = 只显示当前分类下**自己申请的**传送点（`ownerUuid` = 自己）。
     * 切换分类保持选中；再点按钮取消 / 重新进入界面才重置（新实例默认 false）。
     */
    private var showMineOnly = false
    /** 新增成功后要跳到的条目 id（等广播数据到达后定位页码） */
    private var pendingFocusEntryId: String? = null
    /** 翻页箭头的命中矩形（渲染时填，点击时读） */
    private var pagerPrevRect = IntArray(4)
    private var pagerNextRect = IntArray(4)

    // ── 编辑弹窗 ──
    /** 正在编辑的条目 id；null = 编辑窗关闭（右键传送按钮打开，仅权限者） */
    private var editEntryId: String? = null
    /**
     * **玩家本人修改自己申请的条目**（2026-11-30）：复用编辑窗，名称 / 图标 / 坐标可改，
     * **分类与冷却不可改**；提交走 `ApplyTeleportPayload(kind = edit)`，需重新审核。
     */
    private var ownerEdit = false
    /** 新增模式：打开空白编辑窗（名称必填）；与 editEntryId 二选一 */
    private var adding = false
    /** 申请模式：复用编辑窗，**不含冷却**（所有玩家可用；提交后进申请列表） */
    private var applying = false
    /** 申请要加进哪个分类（申请窗里可切换；默认 = 当前选中的 tab） */
    private var targetTabId: String? = null
    /** 「分类」展开列表（照黑名单形态 / 玩家总览排序：点开选、选中项高亮、点外收起） */
    private var targetTabListOpen = false
    private var targetTabScroll = 0
    private val targetTabOptionButtons = mutableListOf<NineSliceButton>()
    private var editDraft: EditDraft? = null
    private var nameField: TextFieldWidget? = null
    private var iconField: TextFieldWidget? = null
    private var commandField: TextFieldWidget? = null
    private var cooldownField: TextFieldWidget? = null
    private var modeCoordsButton: NineSliceButton? = null
    private var modeCommandButton: NineSliceButton? = null
    private var saveButton: NineSliceButton? = null
    private var cancelButton: NineSliceButton? = null
    /** 坐标抓取是否已就绪（本次抓过，或条目原本就是坐标模式） */
    private var captureReady = false

    // ── 申请图标（本地相册选图 → 裁剪 → PNG，2026-11-27） ──
    /** 裁剪好的 PNG 字节（空 = 用默认图标；只在申请模式用） */
    private var chosenIconBytes: ByteArray? = null
    private var chosenIconTexture: Identifier? = null
    private var chosenIconTexW = 0
    private var chosenIconTexH = 0

    // ── 网格图标的内部区裁切（2026-11-30）：委托纹理按 `dialog_background` 的内部像素形状裁好 ──
    /** 已生成的遮罩图标：键 = (源图 id, 格子边长)，值 = 动态纹理（离开 / resize 统一销毁） */
    private class MaskedIcon(val id: Identifier, val texture: NativeImageBackedTexture)
    private val maskedIcons = HashMap<Pair<String, Int>, MaskedIcon>()
    /** 40×40 内部区遮罩布尔表（true = 原图内部填充色）；null = 还没读 / 读失败 */
    private var interiorMask: BooleanArray? = null
    private var interiorMaskFailed = false

    // ── 新增分类弹窗 ──
    private var tabAddOpen = false
    private var tabNameField: TextFieldWidget? = null
    private var pendingTabNameText = ""
    /** tab 栏末尾的「+」命中矩形（渲染时填，点击时读；不可见时为空矩形） */
    private var addTabRect = IntArray(4)

    // ── 分类编辑弹窗（右键 tab 打开：改名 / 删除；仅权限者） ──
    private var tabEditOpen = false
    /** 正在编辑的分类 id（[tabEditOpen] 时非空） */
    private var editingTabId: String? = null
    private var tabEditNameText = ""
    private var tabEditNameField: TextFieldWidget? = null
    /** 分类冷却草稿 + 输入框（2026-12-25：该分类下传送点的默认冷却，放在「维度限制」上方） */
    private var tabEditCooldownText = ""
    private var tabEditCooldownField: TextFieldWidget? = null
    /** 编辑窗的「删除」按钮（只有自定义分类有；内置「维度传送」不画） */
    private var tabDeleteButton: NineSliceButton? = null
    /** 这次分类编辑是不是删除操作（回包时据此决定要不要把选中分类切走） */
    private var pendingTabDelete = false

    // ── 分类编辑弹窗：「维度限制」多选（2026-11-29 用户要求）──
    /** 草稿：勾选中的维度 id（打开弹窗时从 tab.disabledDimensions 拷贝，保存时提交） */
    private val tabEditDisabledDims = mutableSetOf<String>()
    /** 多选列表是否展开（照精灵黑名单形态列表：行是按钮控件，展开时隐藏被覆盖的控件） */
    private var dimEditListOpen = false
    private var dimEditScroll = 0
    private var dimEditButton: NineSliceButton? = null
    /** 展开中的维度行按钮（重建时逐个移除；resize / 滚动 / 勾选都走 [rebuildDimEditList]） */
    private val dimEditListButtons = mutableListOf<NineSliceButton>()

    // ── 申请列表弹窗（仅权限者） ──
    private var appsOpen = false
    /**
     * 当前查看的申请类型 tab（2026-11-30）：[TELEPORT_APP_KIND_NEW] = 新传送点申请、
     * [TELEPORT_APP_KIND_EDIT] = 玩家的修改申请。
     */
    private var appsTab = TELEPORT_APP_KIND_NEW
    /** 申请列表顶部两枚 tab 的命中矩形（渲染时填，点击时读）：kind → rect */
    private val appsTabRects = mutableListOf<Pair<String, IntArray>>()
    /** 滚动偏移（行）：行列表用滚轮 + 滚动条，**不再翻页**（2026-11-27 用户要求） */
    private var appsScroll = 0
    private var lastAppsRequestAt = 0L
    /** 每行行尾「审核」按钮的命中矩形：applicationId → rect（渲染时填，点击时读） */
    private val appRowButtons = mutableListOf<Pair<String, IntArray>>()

    // ── 审核详情窗口（从申请列表点「审核」打开，叠在列表上） ──
    private var reviewOpen = false
    private var reviewAppId: String? = null

    /** 输入框内容跨 resize（init 重入时先接住旧值） */
    private var pendingNameText = ""
    private var pendingIconText = ""
    private var pendingCommandText = ""
    private var pendingCooldownText = ""

    /** 保存中：禁用保存按钮，3 秒无回包恢复并提示 */
    private var saving = false
    private var saveStartedAt = 0L

    // ── 数据请求状态 ──
    private var requestedThisSession = false
    private var loadStartedAt = 0L
    private var lastDataRequestAt = 0L
    private val requestedIcons = mutableSetOf<String>()

    // ── 默认图标（内置贴图存在就用，否则原版方块兜底）──
    private val defaultTexExists = mutableMapOf<String, Boolean>()
    private val defaultStacks = mutableMapOf<String, ItemStack>()
    /** 图标走到方块兜底时记过的条目 id（诊断日志去重，2026-11-29） */
    private val warnedIconFallback = mutableSetOf<String>()

    /** 编辑草稿：坐标是可变值（抓取会改），图标/指令从输入框读 */
    private data class EditDraft(
        val entryId: String,
        val label: Text,
        var mode: Int,
        var dimension: String,
        var x: Double,
        var y: Double,
        var z: Double,
        var yaw: Float,
        var pitch: Float
    )

    // ── 生命周期 ──

    override fun init() {
        super.init()
        // resize 会重入：格子边长可能变了，旧的遮罩图标纹理全部作废（下次绘制再按新尺寸生成）
        destroyMaskedIcons()
        // 去相册 / 裁剪时 removed() 已释放预览纹理；回来按字节重建（resize 时纹理还在，no-op）
        ensureChosenIconPreview()
        // resize 会重入 init：先把弹窗里已输入的内容接住，再清空重建
        if (editDialogOpen()) {
            nameField?.let { pendingNameText = it.text }
            iconField?.let { pendingIconText = it.text }
            commandField?.let { pendingCommandText = it.text }
            cooldownField?.let { pendingCooldownText = it.text }
        }
        if (tabAddOpen) {
            tabNameField?.let { pendingTabNameText = it.text }
        }
        if (tabEditOpen) {
            tabEditNameField?.let { tabEditNameText = it.text }
            tabEditCooldownField?.let { tabEditCooldownText = it.text }
        }
        clearChildren()
        setFocused(null)
        nameField = null
        iconField = null
        commandField = null
        modeCoordsButton = null
        modeCommandButton = null
        saveButton = null
        cancelButton = null
        cooldownField = null
        tabNameField = null
        tabEditNameField = null
        tabEditCooldownField = null
        tabDeleteButton = null

        layout()
        currentTab() // 数据可能还没到；到了以后 render 里再补

        if (editDialogOpen()) rebuildEditWidgets()
        if (tabAddOpen) rebuildTabAddWidgets()
        if (tabEditOpen) rebuildTabEditWidgets()
        // 审核窗口的按钮是控件：resize 后必须重建（否则只剩 Esc 能关）
        if (reviewOpen) rebuildReviewWidgets()

        if (!requestedThisSession) {
            requestedThisSession = true
            loadStartedAt = System.currentTimeMillis()
            lastDataRequestAt = loadStartedAt
            // 编辑按钮显隐兜底：玩家可能没开过市场入口，快照没拉过
            sendToServer(RequestPermissionSnapshotPayload())
            TeleportDataCache.requestRefresh()
            TeleportIconTextures.retryFailed()
            // 申请列表快照：给标题栏「申请列表」按钮的红点用（服务端只回权限者，非权限者静默丢弃）
            lastAppsRequestAt = loadStartedAt
            TeleportDataCache.requestApplications()
        }
    }

    override fun tick() {
        super.tick()
        val now = System.currentTimeMillis()

        // 保存超时：服务端回包一直不来也要恢复按钮，否则弹窗永远卡在「正在保存」
        if (saving && now - saveStartedAt > SAVE_TIMEOUT_MS) {
            saving = false
            saveButton?.active = true
            tabDeleteButton?.active = true
            red("cobblemarket.teleport.save_timeout")
        }

        // 快照还没到：每 2 秒补一次（服务端 500ms 读节流，被丢是常态）
        if (!TeleportDataCache.loaded && now - lastDataRequestAt >= DATA_RETRY_MS) {
            lastDataRequestAt = now
            TeleportDataCache.requestRefresh()
        }

        // 申请列表还没到：同理补拉（只拉权限者能拉的列表）。
        // 2026-12-25：没打开列表也要拉 —— 标题栏「申请列表」按钮的红点靠这份快照（权限者才拉）
        if ((appsOpen || canEdit()) && !TeleportDataCache.applicationsLoaded &&
            now - lastAppsRequestAt >= DATA_RETRY_MS
        ) {
            lastAppsRequestAt = now
            TeleportDataCache.requestApplications()
        }

        // 审核窗口对应的申请没了（另有权限者已处理 / 服务端移除）→ 自动关窗
        if (reviewOpen && TeleportDataCache.applications.none { it.id == reviewAppId }) {
            closeReviewDialog()
        }

        // 新增成功后等广播数据到货，再跳到新条目所在页
        pendingFocusEntryId?.let { id ->
            val index = allEntries().indexOfFirst { it.id == id }
            if (index >= 0) {
                page = index / PAGE_SIZE
                pendingFocusEntryId = null
            }
        }

        ensureIconsRequested()
    }

    private fun editDialogOpen(): Boolean = adding || applying || editEntryId != null

    /**
     * 当前分类的**可用**条目（分页 / 命中 / 右键编辑都走这里）。
     *
     * **维度限制**（2026-11-29 用户要求）：玩家所在维度命中该分类的禁用维度时，
     * 条目按钮**全部隐藏**（服务端 [TeleportService.usePosition] 也会拦，这里只是客户端 UX）。
     * 只影响「使用入口」；标题栏的添加 / 申请不经过这里。
     */
    private fun allEntries(): List<TeleportEntry> {
        val tab = currentTab() ?: return emptyList()
        if (tabDisabledHere(tab)) return emptyList()
        // 「我的」筛选（2026-12-25）：只看自己申请的条目（ownerUuid = 自己）；切 tab 保持
        return if (showMineOnly) tab.entries.filter { isOwnEntry(it) } else tab.entries
    }

    /** 玩家**当前所在维度**是否被该分类禁用（与客户端隐藏 / 服务端拦截同一判据） */
    private fun tabDisabledHere(tab: TeleportTab): Boolean {
        if (tab.disabledDimensions.isEmpty()) return false
        val dim = client?.player?.world?.registryKey?.value?.toString() ?: return false
        return dim in tab.disabledDimensions
    }

    private fun pageCount(): Int = ((allEntries().size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)

    /** 当前页的条目（每页最多 3 个；page 越界时自动 clamp） */
    private fun pageEntries(): List<TeleportEntry> {
        page = page.coerceIn(0, pageCount() - 1)
        return allEntries().drop(page * PAGE_SIZE).take(PAGE_SIZE)
    }

    private fun layout() {
        dialogW = min(DIALOG_W, width - 8).coerceAtLeast(240)
        dialogH = min(DIALOG_H, height - 8).coerceAtLeast(160)
        dialogX = (width - dialogW) / 2
        dialogY = (height - dialogH) / 2

        val availableW = dialogW - PAD * 2
        // 大按钮两侧要给翻页箭头留位（各 PAGER_ARROW + PAGER_GAP），按钮相应略缩小
        val maxBtnW = (availableW - BUTTON_GAP_DESIGN * 2 - (PAGER_ARROW + PAGER_GAP) * 2) / 3
        val maxBtnH = dialogH - BUTTON_TOP - 28
        btn = min(min(BUTTON_DESIGN, maxBtnW), maxBtnH).coerceAtLeast(32)
        btnGap = (btn / 8).coerceIn(4, BUTTON_GAP_DESIGN)
        val totalW = btn * 3 + btnGap * 2
        buttonsX = dialogX + (dialogW - totalW) / 2
        buttonsY = dialogY + BUTTON_TOP
        tabRowY = dialogY + TAB_ROW_Y
        hintY = dialogY + dialogH - 24
    }

    /** 不画原版全屏背景（相册同款；弹窗打开时自己画遮罩） */
    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) = Unit

    override fun shouldPause() = false

    // ── 渲染 ──

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        // ⚠ 项目约定：必须每帧一次（本屏不画精灵图标，但保持统一）
        IconRegistry.beginFrame(mouseX, mouseY)

        if (editDialogOpen()) {
            renderEditDialog(context, mouseX, mouseY)
            return
        }
        if (tabAddOpen) {
            renderTabAddDialog(context, mouseX, mouseY)
            return
        }
        if (tabEditOpen) {
            renderTabEditDialog(context, mouseX, mouseY)
            return
        }
        if (reviewOpen) {
            // 底层列表照画（指针传 -100 冻结行悬停），审核详情窗口叠在上面
            renderApplicationsDialog(context, -100, -100)
            renderReviewDialog(context, mouseX, mouseY)
            return
        }
        if (appsOpen) {
            renderApplicationsDialog(context, mouseX, mouseY)
            return
        }

        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, dialogX, dialogY, dialogW, dialogH,
            0, DIALOG_BACKGROUND_TEX_H
        )
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.title").formatted(Formatting.GOLD),
            dialogX + dialogW / 2, dialogY + 8, 0xFFFFFF
        )
        context.fill(
            dialogX + PAD, dialogY + TITLE_DIVIDER_Y,
            dialogX + dialogW - PAD, dialogY + TITLE_DIVIDER_Y + 1,
            0xFF888888.toInt()
        )

        drawTitleButtons(context, mouseX, mouseY)
        drawMineButton(context, mouseX, mouseY)
        drawTabs(context, mouseX, mouseY)
        drawContent(context, mouseX, mouseY)
        drawFooter(context, mouseX, mouseY)

        // 标题栏纯图标按钮的悬停提示（加号按钮不写文字，靠悬停给名称）
        titleBarButtons().forEach { (kind, rect) ->
            if (kind == "add" && inRect(rect, mouseX.toDouble(), mouseY.toDouble())) {
                drawTip(context, titleBarLabel(kind), mouseX, mouseY)
            }
        }
        // tab 栏末尾「+」（纯图标）：悬停给名称
        if (addTabRect[2] > 0 && inRect(addTabRect, mouseX.toDouble(), mouseY.toDouble())) {
            drawTip(context, Text.translatable("cobblemarket.teleport.add_tab"), mouseX, mouseY)
        }
        // 分类 tab：权限者悬停提示「右键编辑分类」—— 右键改名 / 删除的发现入口
        if (canEdit()) {
            for ((rect, _) in tabRects) {
                if (inRect(rect, mouseX.toDouble(), mouseY.toDouble())) {
                    drawTip(
                        context,
                        Text.translatable("cobblemarket.teleport.right_click_edit_tab"),
                        mouseX, mouseY
                    )
                    break
                }
            }
        }
        // 返回按钮的悬停提示（与精灵市场返回按钮同一个词条）
        if (inRect(backButtonRect(), mouseX.toDouble(), mouseY.toDouble())) {
            drawTip(context, Text.translatable("cobblemarket.gui.back"), mouseX, mouseY)
        }
        // 「我的」筛选按钮的悬停提示
        if (inRect(mineButtonRect(), mouseX.toDouble(), mouseY.toDouble())) {
            drawTip(context, Text.translatable("cobblemarket.teleport.mine_tip"), mouseX, mouseY)
        }

        // 维度按钮的悬停窗：名称 + 状态（按钮上不再写文字）
        val entries = pageEntries()
        val hoveredEntry = entries.withIndex().firstOrNull { (index, _) ->
            entryButtonAt(index, mouseX.toDouble(), mouseY.toDouble())
        }?.value
        hoveredEntry?.let { drawEntryTooltip(context, it, mouseX, mouseY) }
    }

    // ── 标题栏按钮 ──

    private fun canEdit(): Boolean =
        ClientPermissionCache.has(MarketPermissions.TELEPORT)

    /** 返回按钮：**与精灵市场同款 50×16**（图标 12×12，顶行右端；不是相册那颗 16×16 小方钮） */
    private fun backButtonRect() =
        intArrayOf(dialogX + dialogW - PAD - BACK_BTN_W, dialogY + 8, BACK_BTN_W, BACK_BTN_H)

    private fun titleTextButtonWidth(key: String): Int =
        maxOf(46, textRenderer.getWidth(Text.translatable(key)) + 12)

    /**
     * 标题栏按钮（从左到右按可见性排）：
     * - **添加**（加号图标，快捷指令同款贴图；仅权限者）
     * - **申请列表**（仅权限者 —— 内容是别人的申请）
     * - **申请**（**所有玩家**）
     */
    private fun titleBarButtons(): List<Pair<String, IntArray>> {
        val out = mutableListOf<Pair<String, IntArray>>()
        var x = dialogX + PAD
        if (canEdit()) {
            out += "add" to intArrayOf(x, dialogY + 6, TITLE_ICON_BTN, TITLE_ICON_BTN)
            x += TITLE_ICON_BTN + TITLE_GAP
            val w = titleTextButtonWidth("cobblemarket.teleport.apply_list")
            out += "applications" to intArrayOf(x, dialogY + 6, w, 20)
            x += w + TITLE_GAP
        }
        val w = titleTextButtonWidth("cobblemarket.teleport.apply")
        out += "apply" to intArrayOf(x, dialogY + 6, w, 20)
        return out
    }

    private fun titleBarLabel(kind: String): Text = Text.translatable(
        when (kind) {
            "add" -> "cobblemarket.teleport.add"
            "applications" -> "cobblemarket.teleport.apply_list"
            else -> "cobblemarket.teleport.apply"
        }
    )

    private fun drawTitleButtons(context: DrawContext, mouseX: Int, mouseY: Int) {
        titleBarButtons().forEach { (kind, rect) ->
            if (kind == "add") {
                // 加号图自带圆角底色（快捷指令同一张），不垫按钮底 —— 两层边框会叠在一起
                drawTextureScaled(context, QUICK_ADD_ICON, QUICK_ADD_TEX, rect[0], rect[1], rect[2])
            } else {
                drawTextButton(
                    context, rect, titleBarLabel(kind),
                    inRect(rect, mouseX.toDouble(), mouseY.toDouble()),
                    selected = false
                )
                // 「申请列表」按钮右上角红点（2026-12-25 用户要求）：申请 / 修改任一有待审核就亮，
                // 与列表弹窗里两个 tab 的红点同一判据（applications 里按 kind 分）
                if (kind == "applications" && TeleportDataCache.applications.isNotEmpty()) {
                    val redDot = Identifier.of("cobblemarket", "textures/gui/icon/red_dot.png")
                    context.matrices.push()
                    context.matrices.translate(
                        (rect[0] + rect[2] - 6).toDouble(), (rect[1] - 2).toDouble(), 0.0
                    )
                    context.matrices.scale(1f / 6f, 1f / 6f, 1f)
                    context.drawTexture(redDot, 0, 0, 0f, 0f, 48, 48, 48, 48)
                    context.matrices.pop()
                }
            }
        }
        drawBackButton(context, mouseX, mouseY)
    }

    /** 方形贴图按边长 [size] 画到 (x, y)（48×48 图标 → 20×20 / 18×18 等） */
    private fun drawTextureScaled(
        context: DrawContext,
        tex: Identifier,
        texSize: Int,
        x: Int,
        y: Int,
        size: Int,
    ) {
        if (texSize <= 0 || size <= 0) return
        val scale = size / texSize.toFloat()
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(tex, 0, 0, 0f, 0f, texSize, texSize, texSize, texSize)
        context.matrices.pop()
    }

    private fun drawTextButton(
        context: DrawContext,
        rect: IntArray,
        label: Text,
        hovered: Boolean,
        selected: Boolean,
        textColor: Int = 0xFFFFFF,
    ) {
        val state = when {
            selected -> 2
            hovered -> 1
            else -> 0
        }
        drawNineSlice(context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3], state, BUTTON_TEX_H)
        context.drawCenteredTextWithShadow(
            textRenderer, label,
            rect[0] + rect[2] / 2, rect[1] + (rect[3] - 8) / 2, textColor
        )
    }

    /** 右上角「我的」筛选按钮（返回按钮左侧；2026-12-25 用户要求，参考精灵市场筛选里的「我的」） */
    private fun mineButtonRect(): IntArray {
        val back = backButtonRect()
        val w = maxOf(36, textRenderer.getWidth(Text.translatable("cobblemarket.gui.mine")) + 12)
        return intArrayOf(back[0] - 4 - w, back[1], w, back[3])
    }

    /** 画「我的」按钮：选中态 = 九宫格第三段 + 金字（与选中的分类 tab 同款） */
    private fun drawMineButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = mineButtonRect()
        drawTextButton(
            context, rect, Text.translatable("cobblemarket.gui.mine"),
            hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble()),
            selected = showMineOnly,
            textColor = if (showMineOnly) 0xFFD700 else 0xFFFFFF
        )
    }

    private fun drawBackButton(
        context: DrawContext,
        mouseX: Int,
        mouseY: Int,
        rect: IntArray = backButtonRect(),
    ) {
        val hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble())
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        val iconSize = BACK_ICON_SIZE
        val scale = iconSize / BACK_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            (rect[0] + (rect[2] - iconSize) / 2).toDouble(),
            (rect[1] + (rect[3] - iconSize) / 2).toDouble(), 0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(BACK_ICON, 0, 0, 0f, 0f, BACK_TEX, BACK_TEX, BACK_TEX, BACK_TEX)
        context.matrices.pop()
    }

    // ── tab ──

    private fun currentTab(): TeleportTab? {
        val tabs = TeleportDataCache.tabs
        val selected = tabs.firstOrNull { it.id == selectedTabId }
        if (selected != null) return selected
        val first = tabs.firstOrNull()
        if (first != null) selectedTabId = first.id
        return first
    }

    private fun tabLabel(tab: TeleportTab): Text =
        if (tab.name.isNotBlank()) Text.literal(tab.name)
        else Text.translatable("cobblemarket.teleport.tab.${tab.id}")

    private fun drawTabs(context: DrawContext, mouseX: Int, mouseY: Int) {
        tabRects.clear()
        addTabRect = IntArray(4)
        tabPagerPrevRect = IntArray(4)
        tabPagerNextRect = IntArray(4)
        val tabs = TeleportDataCache.tabs
        if (tabs.isEmpty()) return
        val selected = currentTab()?.id
        val labels = tabs.map { tabLabel(it) }
        val showAddTab = canEdit() && tabs.size < MAX_TELEPORT_TABS
        val available = dialogW - PAD * 2
        // 翻页时左右各一枚箭头（与传送大按钮的翻页同款；按钮与 tab 行同高）
        val pagerSpace = (TAB_PAGER + TAB_PAGER_GAP) * 2
        // 每个 tab 按**自己的名字宽**（短名窄、长名宽，2026-11-27 用户选定）；不再为塞进一行
        // 把宽度压到截断 —— 放不下就翻页。单个上限扣掉两侧箭头位，保证最宽的项也装得下
        val maxItemW = (available - pagerSpace).coerceAtLeast(TAB_H + TAB_PAGER_GAP)
        val itemWidths = labels.map { (textRenderer.getWidth(it) + 16).coerceIn(60, maxItemW) } +
            if (showAddTab) listOf(TAB_H) else emptyList<Int>()

        // 逐项装页：每页总宽 ≤ usable（项间 [TAB_PAGER_GAP]）；返回每页的元素下标
        fun pack(usable: Int): List<List<Int>> {
            val pages = mutableListOf<List<Int>>()
            var current = mutableListOf<Int>()
            var used = 0
            itemWidths.forEachIndexed { index, w ->
                if (current.isNotEmpty() && used + TAB_PAGER_GAP + w > usable) {
                    pages += current
                    current = mutableListOf()
                    used = 0
                }
                used += (if (current.isEmpty()) w else TAB_PAGER_GAP + w)
                current += index
            }
            if (current.isNotEmpty()) pages += current
            return pages
        }

        // 先按「没有箭头」试装：一页装得下 ⇒ 单页、不画箭头；装不下才让出两侧箭头位重排
        var pages = pack(available)
        val multiPage = pages.size > 1
        var usableW = available
        if (multiPage) {
            usableW = (available - pagerSpace).coerceAtLeast(TAB_H)
            pages = pack(usableW)
        }
        tabPageCount = pages.size
        tabPage = tabPage.coerceIn(0, tabPageCount - 1)
        // 选中的分类必须可见：只在**选中变化**时自动跟页 ——
        // 用户手动翻页浏览其它分类时，不该被不停弹回选中页
        val selectedIndex = tabs.indexOfFirst { it.id == selected }
        if (selected != null && selectedIndex >= 0 && selected != lastAutoJumpTabId) {
            val pageOfSelected = pages.indexOfFirst { selectedIndex in it }
            if (pageOfSelected >= 0) tabPage = pageOfSelected
            lastAutoJumpTabId = selected
        }

        if (multiPage) {
            tabPagerPrevRect = intArrayOf(dialogX + PAD, tabRowY, TAB_PAGER, TAB_H)
            tabPagerNextRect =
                intArrayOf(dialogX + dialogW - PAD - TAB_PAGER, tabRowY, TAB_PAGER, TAB_H)
            drawPagerArrow(context, tabPagerPrevRect, PREV_ICON, tabPage > 0, mouseX, mouseY)
            drawPagerArrow(context, tabPagerNextRect, NEXT_ICON, tabPage < tabPageCount - 1, mouseX, mouseY)
        }

        val items = pages[tabPage]
        val totalW = items.sumOf { itemWidths[it] } + TAB_PAGER_GAP * (items.size - 1).coerceAtLeast(0)
        var x = dialogX + PAD + (if (multiPage) TAB_PAGER + TAB_PAGER_GAP else 0) +
            ((usableW - totalW) / 2).coerceAtLeast(0)
        items.forEach { index ->
            if (index < tabs.size) {
                val tab = tabs[index]
                val w = itemWidths[index]
                val rect = intArrayOf(x, tabRowY, w, TAB_H)
                tabRects += rect to tab.id
                val hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble())
                val isSelected = tab.id == selected
                drawNineSlice(
                    context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
                    when {
                        isSelected -> 2
                        hovered -> 1
                        else -> 0
                    },
                    BUTTON_TEX_H
                )
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.literal(TextUtil.truncateString(labels[index].string, w - 12)),
                    rect[0] + rect[2] / 2, rect[1] + (TAB_H - 8) / 2,
                    if (isSelected) 0xFFD700 else 0xFFFFFF
                )
            } else {
                // 末尾「+」：新增分类（仅权限者；到上限不画）。与标题栏「添加」同一张加号图
                addTabRect = intArrayOf(x, tabRowY, TAB_H, TAB_H)
                drawTextureScaled(context, QUICK_ADD_ICON, QUICK_ADD_TEX, x, tabRowY, TAB_H)
            }
            x += itemWidths[index] + TAB_PAGER_GAP
        }
    }

    // ── 三个大按钮 ──

    private fun entryButtonOrigin(index: Int): Pair<Int, Int> =
        (buttonsX + index * (btn + btnGap)) to buttonsY

    private fun entryButtonAt(index: Int, mouseX: Double, mouseY: Double): Boolean {
        val (x, y) = entryButtonOrigin(index)
        return mouseX >= x && mouseX < x + btn &&
            mouseY >= y - LIFT && mouseY < y + btn
    }

    private fun drawContent(context: DrawContext, mouseX: Int, mouseY: Int) {
        val entries = pageEntries()

        if (entries.isEmpty()) {
            val tab = currentTab()
            val text = when {
                !TeleportDataCache.loaded &&
                    System.currentTimeMillis() - loadStartedAt > SERVER_UNSUPPORTED_MS ->
                    Text.translatable("cobblemarket.teleport.server_unsupported")
                !TeleportDataCache.loaded -> Text.translatable("cobblemarket.teleport.loading")
                // 当前维度被该分类禁用 ⇒ 条目不画（见 [allEntries]），这里给出原因
                tab != null && tabDisabledHere(tab) ->
                    Text.translatable("cobblemarket.teleport.tab_disabled_dimension")
                // 「我的」筛选开着但当前分类没有自己申请的条目
                showMineOnly -> Text.translatable("cobblemarket.teleport.empty_mine")
                else -> Text.translatable("cobblemarket.teleport.empty")
            }
            context.drawCenteredTextWithShadow(
                textRenderer, text,
                dialogX + dialogW / 2, buttonsY + btn / 2 - 4, 0xAAAAAA
            )
            return
        }

        entries.forEachIndexed { index, entry ->
            drawEntryButton(context, entry, index, mouseX, mouseY)
        }
        // 翻页箭头：三个大按钮两侧、垂直居中（超过一页才画）
        drawSidePager(context, mouseX, mouseY)
    }

    private fun drawEntryButton(
        context: DrawContext,
        entry: TeleportEntry,
        index: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        val (x, baseY) = entryButtonOrigin(index)
        val hovered = entryButtonAt(index, mouseX.toDouble(), mouseY.toDouble())
        val y = if (hovered) baseY - LIFT else baseY

        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, btn, btn, 0, DIALOG_BACKGROUND_TEX_H)

        // 纹理图标（相册照片 / 内置维度图 / 图钉）：**按格子内部区的像素形状裁切后铺满** ——
        //   与抽奖档位色用的是同一张内部遮罩（2026-11-30 用户要求）。
        //   ⚠ 只把绘制区域缩到边框内缘（6px）不够：内部区不是矩形、还包含边框带上被拉伸的
        //   3px 边，缩进去仍看得出「没变化」⇒ 这里生成一张遮罩后的图标纹理，1:1 贴满整格。
        // ⚠ **不再给「未设置坐标」的条目画置暗方块**：黑底就是用户多次反馈的「未设置维度图黑底」，
        //   不是渲染 bug（2026-11-30 用户明确纠正）。状态信息由悬停窗的「尚未设置」承担。
        val masked = maskedIconFor(entry, btn)
        if (masked != null) {
            context.drawTexture(masked, x, y, 0f, 0f, btn, btn, btn, btn)
        } else {
            // 回退：遮罩读不到 / 源图加载失败 → 仍按边框内缘内缩绘制（至少不丢图标）
            val inset = NINE_SLICE_BORDER
            drawEntryIcon(context, entry, x + inset, y + inset, btn - inset * 2)
        }
        // 按钮上**不写文字**（2026-11-27 用户要求）：名称与状态统一放到悬停窗 [drawEntryTooltip]。
        // ⚠ 编辑入口是**右键**（照 RP 商城网格），不再有编辑态 / 铅笔角标。
    }

    private fun entryName(entry: TeleportEntry): Text =
        if (entry.name.isNotBlank()) Text.literal(entry.name)
        else Text.translatable("cobblemarket.teleport.entry.${entry.id}")

    private fun drawEntryIcon(
        context: DrawContext,
        entry: TeleportEntry,
        areaX: Int,
        areaY: Int,
        area: Int,
    ) {
        // 1) 服主配置的自定义图标（按文件名缓存；没到货/失败就回退默认）
        if (entry.iconFile.isNotBlank()) {
            TeleportIconTextures.get(entry.iconFile)?.let { icon ->
                drawTextureFit(context, icon.id, icon.width, icon.height, areaX, areaY, area)
                return
            }
        }
        // 2) 内置维度贴图（用户提供的三张 256×256；资源存在才用）：
        //    内置条目按 id 映射；**自定义坐标条目按目标维度兜底** —— 删掉默认 tab 后
        //    新建的「主世界 / 下界 / 末地」传送点也能用上这三张图（2026-11-29 用户问）。
        //    ⚠ 手动配的图标（相册图 / 文件名）在上面第 1 步，优先级更高
        val defaultTex = DEFAULT_ICON_TEX[entry.id]
            ?: if (entry.mode == TeleportModes.COORDS) DEFAULT_ICON_TEX_BY_DIMENSION[entry.dimension] else null
        if (defaultTex != null && defaultTextureExists(defaultTex)) {
            drawTextureFit(context, defaultTex, DEFAULT_ICON_TEX_SIZE, DEFAULT_ICON_TEX_SIZE, areaX, areaY, area)
            return
        }
        // 2.5) 新加的自定义条目没配图标 → 通用图钉（不是原版 COMPASS）
        if (entry.id !in DEFAULT_ENTRY_IDS && defaultTextureExists(GENERIC_ICON)) {
            drawTextureFit(context, GENERIC_ICON, GENERIC_ICON_SIZE, GENERIC_ICON_SIZE, areaX, areaY, area)
            return
        }
        // 3) 原版方块兜底（内置图没装时也不会出现紫黑格）
        // ⚠ 诊断（2026-11-29）：走到这里说明图标链全都没命中 —— 每个条目只记一次，别刷屏。
        //   「默认图时不时黑底」复现时搜日志里的 Teleport icon fallback 就能看出走了哪条路
        if (warnedIconFallback.add(entry.id)) {
            CobbleMarket.LOGGER.warn(
                "Teleport icon fallback to item for entry id={} name={} mode={} dim={} iconFile={} (defaultTexExists dims={})",
                entry.id, entry.name, entry.mode, entry.dimension, entry.iconFile,
                DEFAULT_ICON_TEX_BY_DIMENSION.keys.joinToString { "$it=" + defaultTextureExists(DEFAULT_ICON_TEX_BY_DIMENSION.getValue(it)) }
            )
        }
        val stack = defaultStacks.getOrPut(entry.id) {
            ItemStack(DEFAULT_ICON_ITEM[entry.id] ?: Items.COMPASS)
        }
        val scale = area / 16f
        context.matrices.push()
        context.matrices.translate(areaX.toDouble(), areaY.toDouble(), 0.0)
        context.matrices.scale(scale, scale, 1f)
        context.drawItem(stack, 0, 0)
        context.matrices.pop()
    }

    // ── 网格图标的内部区裁切（2026-11-30）──

    /**
     * 读取 `dialog_background_inner_mask.png`（白 = 原图内部填充色）为 40×40 布尔表，只读一次。
     * 读失败退回 null（调用方改用内缩绘制，不至于不显示图标）。
     */
    private fun loadInteriorMask(): BooleanArray? {
        interiorMask?.let { return it }
        if (interiorMaskFailed) return null
        val mc = client ?: return null
        val img = runCatching {
            mc.resourceManager.getResource(DIALOG_BACKGROUND_INNER_MASK).orElseThrow()
                .inputStream.use { NativeImage.read(it) }
        }.getOrNull()
        if (img == null) {
            interiorMaskFailed = true
            return null
        }
        val arr = BooleanArray(NINE_SLICE_TEX_W * NINE_SLICE_TEX_W)
        try {
            for (y in 0 until NINE_SLICE_TEX_W) {
                for (x in 0 until NINE_SLICE_TEX_W) {
                    // NativeImage 的 packed color：alpha 在最高字节
                    arr[y * NINE_SLICE_TEX_W + x] =
                        ((img.getColor(x, y) ushr 24) and 0xFF) > 0
                }
            }
        } finally {
            img.close()
        }
        interiorMask = arr
        return arr
    }

    /**
     * 九宫格几何下：目标边长为 [n] 的格子里第 [d] 个像素，对应 40×40 遮罩图的哪一行/列。
     * 与 `drawNineSlice` 完全一致：四边固定 6px 1:1，中心 6..33 拉伸。
     */
    private fun maskCoord(d: Int, n: Int): Int {
        val b = NINE_SLICE_BORDER
        return when {
            d < b -> d
            d >= n - b -> NINE_SLICE_TEX_W - (n - d)
            else -> (b + (d - b) * (NINE_SLICE_TEX_W - 2 * b) / (n - 2 * b))
                .coerceIn(b, NINE_SLICE_TEX_W - b - 1)
        }
    }

    /**
     * 取（或生成）一张**按格子内部区裁切**的图标纹理：目标 [n]×[n]，遮罩外的像素透明。
     *
     * 源图链与 [drawEntryIcon] 相同：自定义图（相册照片）→ 内置维度图 → 通用图钉；
     * 都没有（物品兜底）→ 返回 null，由调用方画物品图标。
     * 生成一次后按 (源图 id, n) 缓存；resize / 离开界面时统一销毁。
     */
    private fun maskedIconFor(entry: TeleportEntry, n: Int): Identifier? {
        // 先确定「用哪张源图」，不读像素（避免缓存命中时每帧重新解码资源图）
        var key: String? = null
        var open: (() -> Pair<NativeImage, Boolean>?)? = null
        if (entry.iconFile.isNotBlank()) {
            TeleportIconTextures.get(entry.iconFile)?.let { icon ->
                key = icon.id.toString()
                open = { icon.image to false }   // 图像所有权归纹理，不 close
            }
        }
        if (key == null) {
            val defaultTex = DEFAULT_ICON_TEX[entry.id]
                ?: if (entry.mode == TeleportModes.COORDS) DEFAULT_ICON_TEX_BY_DIMENSION[entry.dimension] else null
            if (defaultTex != null && defaultTextureExists(defaultTex)) {
                key = defaultTex.toString()
                open = { loadIconResourceImage(defaultTex)?.let { it to true } }
            } else if (entry.id !in DEFAULT_ENTRY_IDS && defaultTextureExists(GENERIC_ICON)) {
                key = GENERIC_ICON.toString()
                open = { loadIconResourceImage(GENERIC_ICON)?.let { it to true } }
            }
        }
        val cacheKey = (key ?: return null) to n
        maskedIcons[cacheKey]?.let { return it.id }
        val mask = loadInteriorMask() ?: return null
        val mc = client ?: return null
        val (src, owned) = open?.invoke() ?: return null
        val tw = src.width
        val th = src.height
        if (tw <= 0 || th <= 0) {
            if (owned) src.close()
            return null
        }
        val img = NativeImage(n, n, true)
        try {
            // 居中等比缩放（与 [drawTextureFit] 同口径），再按内部遮罩逐像素裁切
            val scale = min(n.toFloat() / tw, n.toFloat() / th)
            val dw = tw * scale
            val dh = th * scale
            val ox = (n - dw) / 2f
            val oy = (n - dh) / 2f
            for (dy in 0 until n) {
                val my = maskCoord(dy, n)
                for (dx in 0 until n) {
                    val mx = maskCoord(dx, n)
                    if (!mask[my * NINE_SLICE_TEX_W + mx]) continue
                    val u = dx - ox
                    val v = dy - oy
                    if (u < 0f || v < 0f || u >= dw || v >= dh) continue
                    val sx = (u / scale).toInt().coerceIn(0, tw - 1)
                    val sy = (v / scale).toInt().coerceIn(0, th - 1)
                    val c = src.getColor(sx, sy)
                    if (((c ushr 24) and 0xFF) == 0) continue
                    img.setColor(dx, dy, c)
                }
            }
        } finally {
            if (owned) src.close()
        }
        val id = PhotoTextureIds.next("teleport_icon_mask")
        val texture = NativeImageBackedTexture(img)
        return try {
            mc.textureManager.registerTexture(id, texture)
            maskedIcons[cacheKey] = MaskedIcon(id, texture)
            id
        } catch (e: Exception) {
            runCatching { texture.close() }
            CobbleMarket.LOGGER.warn("Failed to register masked teleport icon: {}", e.message)
            null
        }
    }

    /** 读一张内置资源图（临时，调用方负责 close） */
    private fun loadIconResourceImage(tex: Identifier): NativeImage? = runCatching {
        client?.resourceManager?.getResource(tex)?.orElse(null)
            ?.inputStream?.use { NativeImage.read(it) }
    }.getOrNull()

    /** 销毁所有生成的遮罩图标纹理（resize / 离开界面） */
    private fun destroyMaskedIcons() {
        if (maskedIcons.isEmpty()) return
        val tm = client?.textureManager
        maskedIcons.values.forEach { entry ->
            tm?.let { runCatching { it.destroyTexture(entry.id) } }
        }
        maskedIcons.clear()
    }

    /**
     * 内置贴图是否存在（带缓存）。
     * ⚠ **只缓存 true、不缓存 false**：资源重载（F3+T / 材质包切换）或开局资源未就绪时
     * 查到的 false 若被缓存，内置图就永远画不出来（图钉 / 方块兜底）——2026-11-29 用户报
     * 默认维度图时不时「黑底」，这条先排除掉。
     */
    private fun defaultTextureExists(tex: Identifier): Boolean {
        if (defaultTexExists[tex.toString()] == true) return true
        val exists = runCatching {
            client?.resourceManager?.getResource(tex)?.isPresent == true
        }.getOrDefault(false)
        if (exists) defaultTexExists[tex.toString()] = true
        return exists
    }

    private fun drawTextureFit(
        context: DrawContext,
        tex: Identifier,
        texW: Int,
        texH: Int,
        areaX: Int,
        areaY: Int,
        area: Int,
    ) {
        if (texW <= 0 || texH <= 0) return
        // ⚠ 先 flush 已排队的 GUI（九宫格底等），让图标进**新批次**提交：
        //   半透明纹理的顶点在 TRANSLUCENT 层里按距离排序，和底同批时偶尔会重排出
        //   「底后画、盖住半透明图标」——看起来就是默认图时不时变成一块黑底
        //   （2026-11-29 用户报；与奖池带「物品图标前后 flush」同一套做法）
        context.draw()
        val scale = min(area.toFloat() / texW, area.toFloat() / texH)
        val drawW = texW * scale
        val drawH = texH * scale
        // ⚠ 缩放必须走 matrices：drawTexture 的 width/height 是采样区域，直接传缩放尺寸会只取左上角
        context.matrices.push()
        context.matrices.translate(
            (areaX + (area - drawW) / 2f).toDouble(),
            (areaY + (area - drawH) / 2f).toDouble(), 0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(tex, 0, 0, 0f, 0f, texW, texH, texW, texH)
        context.matrices.pop()
    }

    private fun drawFooter(context: DrawContext, mouseX: Int, mouseY: Int) {
        val text = Text.translatable(
            if (canEdit()) "cobblemarket.teleport.hint_admin" else "cobblemarket.teleport.hint"
        )
        context.drawCenteredTextWithShadow(
            textRenderer, text,
            dialogX + dialogW / 2, hintY, 0xAAAAAA
        )
    }

    /**
     * 翻页箭头：**放在三个大按钮两侧、垂直居中**（2026-11-27 用户要求，替代右下角页码器）。
     * 只有超过一页才画；**第一页「上一页」置灰、最后一页「下一页」置灰**；不显示页码数字。
     */
    private fun drawSidePager(context: DrawContext, mouseX: Int, mouseY: Int) {
        if (pageCount() <= 1) {
            pagerPrevRect = IntArray(4)
            pagerNextRect = IntArray(4)
            return
        }
        val arrowY = buttonsY + (btn - PAGER_ARROW) / 2
        val totalW = btn * 3 + btnGap * 2
        // 箭头位置 = **按钮组外缘与背景边缘之间的空隙正中**（2026-11-27 用户要求 ——
        // 贴着第一 / 第三个按钮太近，放空隙中间才平衡）
        val prevGap = buttonsX - dialogX
        val nextGap = dialogX + dialogW - (buttonsX + totalW)
        pagerPrevRect = intArrayOf(
            dialogX + (prevGap - PAGER_ARROW) / 2, arrowY, PAGER_ARROW, PAGER_ARROW
        )
        pagerNextRect = intArrayOf(
            buttonsX + totalW + (nextGap - PAGER_ARROW) / 2, arrowY, PAGER_ARROW, PAGER_ARROW
        )
        drawPagerArrow(context, pagerPrevRect, PREV_ICON, page > 0, mouseX, mouseY)
        drawPagerArrow(context, pagerNextRect, NEXT_ICON, page < pageCount() - 1, mouseX, mouseY)
    }

    /**
     * 翻页按钮：**用项目现成的上一页 / 下一页图标**（不画 `<` / `>` 文字）。
     * [enabled] = false 时置灰（半透明黑遮罩，与项目其余禁用按钮同款），不可点。
     */
    private fun drawPagerArrow(
        context: DrawContext,
        rect: IntArray,
        icon: Identifier,
        enabled: Boolean,
        mouseX: Int,
        mouseY: Int,
    ) {
        val hovered = enabled && inRect(rect, mouseX.toDouble(), mouseY.toDouble())
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        drawTextureScaled(
            context, icon, PAGER_ICON_TEX,
            rect[0] + (rect[2] - PAGER_ICON_SIZE) / 2,
            rect[1] + (rect[3] - PAGER_ICON_SIZE) / 2,
            PAGER_ICON_SIZE
        )
        if (!enabled) {
            context.fill(
                rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3],
                0x66000000
            )
        }
    }

    // ── 鼠标 ──

    /** 分类下拉超过 4 项时滚轮滚动（照黑名单形态列表） */
    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontalAmount: Double,
        verticalAmount: Double,
    ): Boolean {
        // 申请列表：行列表用滚轮滚动（不翻页）；数量按当前 tab 过滤（2026-11-30）
        if (appsOpen && !reviewOpen && inRect(appsListRect(), mouseX, mouseY)) {
            val total = TeleportDataCache.applications.count { it.kind == appsTab }
            if (total > APPS_ROWS) {
                appsScroll = (appsScroll - verticalAmount.toInt())
                    .coerceIn(0, total - APPS_ROWS)
                return true
            }
        }
        if ((applying || adding) && targetTabListOpen) {
            val tabs = TeleportDataCache.tabs
            if (tabs.size > APPLY_TAB_LIST_ROWS && inRect(targetTabListRect(), mouseX, mouseY)) {
                targetTabScroll = (targetTabScroll - verticalAmount.toInt())
                    .coerceIn(0, tabs.size - APPLY_TAB_LIST_ROWS)
                rebuildTargetTabList()
                return true
            }
        }
        // 分类编辑弹窗的「维度限制」多选列表：滚轮滚动（照黑名单形态列表：滚动后重建行按钮）。
        // ⚠ **不判鼠标是否在列表上** —— 黑名单的形态列表也是展开就全局可滚：
        //   列表只有 4 行高，要求鼠标精准停在上面会很别扭
        if (tabEditOpen && dimEditListOpen) {
            val rows = visibleDimRows()
            val total = TeleportDataCache.worldIds.size
            if (total > rows) {
                dimEditScroll = (dimEditScroll - verticalAmount.toInt()).coerceIn(0, total - rows)
                rebuildDimEditList()
                return true
            }
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        // 编辑窗：控件由 super 分发（输入框/按钮），点弹窗内空白显式失焦；点外面不关闭
        if (editDialogOpen()) {
            // 分类下拉展开时：点列表外 ⇒ 收起（照玩家总览排序下拉），并消费这次点击
            if ((applying || adding) && targetTabListOpen && button == 0 &&
                !inRect(targetTabButtonRect(), mouseX, mouseY) &&
                !inRect(targetTabListRect(), mouseX, mouseY)
            ) {
                targetTabListOpen = false
                targetTabScroll = 0
                rebuildTargetTabList()
                return true
            }
            val wasInInput = nameField?.isMouseOver(mouseX, mouseY) == true ||
                iconField?.isMouseOver(mouseX, mouseY) == true ||
                commandField?.isMouseOver(mouseX, mouseY) == true ||
                cooldownField?.isMouseOver(mouseX, mouseY) == true
            val clickedCapture = editDraft?.mode == TeleportModes.COORDS &&
                !((applying || adding) && targetTabListOpen) &&
                inRect(captureButtonRect(), mouseX, mouseY)
            val clickedIconButton = inRect(iconButtonRect(), mouseX, mouseY)
            val clickedTargetTab = (applying || adding) && button == 0 &&
                inRect(targetTabButtonRect(), mouseX, mouseY)
            // 下拉选项压在定位按钮上：这一击已经交给选项按钮处理，
            // ⚠ 不能再往下走「抓取当前位置」的分支（否则选分类会顺手把坐标抓了，2026-11-27 实测报出）
            val clickedTabOption = (applying || adding) && targetTabListOpen &&
                inRect(targetTabListRect(), mouseX, mouseY)
            super.mouseClicked(mouseX, mouseY, button)
            if (clickedTabOption) return true
            if (clickedTargetTab) {
                playButtonClickSound()
                toggleTargetTabList()
                return true
            }
            if (clickedIconButton && button == 0) {
                playButtonClickSound()
                openIconPicker()
                return true
            }
            if (clickedIconButton && button == 1 && chosenIconBytes != null) {
                playButtonClickSound()
                clearChosenIcon()
                return true
            }
            if (button == 0 && clickedCapture) {
                playButtonClickSound()
                captureCurrentPosition()
            }
            if (button == 0 && !wasInInput) {
                nameField?.setFocused(false)
                iconField?.setFocused(false)
                commandField?.setFocused(false)
                cooldownField?.setFocused(false)
                setFocused(null)
            }
            return true
        }
        // 新增分类弹窗：控件由 super 分发，点空白失焦（与编辑窗同一套）
        if (tabAddOpen) {
            val wasInInput = tabNameField?.isMouseOver(mouseX, mouseY) == true
            super.mouseClicked(mouseX, mouseY, button)
            if (button == 0 && !wasInInput) {
                tabNameField?.setFocused(false)
                setFocused(null)
            }
            return true
        }
        // 分类编辑弹窗：同上
        if (tabEditOpen) {
            // 「维度限制」多选列表：行是按钮控件（点击由 super 分发）——
            // 点**列表外面** = 收起（照黑名单形态列表：展开时被覆盖的控件已隐藏，
            // 列表内点击交给行按钮，不会误点穿到保存 / 取消）
            if (dimEditListOpen) {
                if (button == 0 && !inRect(dimEditListRect(), mouseX, mouseY)) {
                    playButtonClickSound()
                    closeDimEditList()
                    return true
                }
                super.mouseClicked(mouseX, mouseY, button)
                return true
            }
            val wasInInput = tabEditNameField?.isMouseOver(mouseX, mouseY) == true ||
                tabEditCooldownField?.isMouseOver(mouseX, mouseY) == true
            super.mouseClicked(mouseX, mouseY, button)
            if (button == 0 && !wasInInput) {
                tabEditNameField?.setFocused(false)
                tabEditCooldownField?.setFocused(false)
                setFocused(null)
            }
            return true
        }
        // 审核详情窗口（叠在列表上）：按钮是普通控件
        if (reviewOpen) {
            super.mouseClicked(mouseX, mouseY, button)
            return true
        }
        // 申请列表：行按钮 / 返回 / tab / 滚动条全部自绘（矩形由渲染时填）
        if (appsOpen) {
            if (button == 0) {
                if (inRect(appsBackButtonRect(), mouseX, mouseY)) {
                    playButtonClickSound()
                    closeApplicationsDialog()
                    return true
                }
                // 顶部「申请 / 修改」tab 切换（2026-11-30）
                appsTabRects.forEach { (kind, rect) ->
                    if (inRect(rect, mouseX, mouseY)) {
                        if (appsTab != kind) {
                            appsTab = kind
                            appsScroll = 0
                            playButtonClickSound()
                        }
                        return true
                    }
                }
                appRowButtons.forEach { (id, reviewRect) ->
                    if (inRect(reviewRect, mouseX, mouseY)) {
                        playButtonClickSound()
                        openReviewDialog(id)
                        return true
                    }
                }
                // 行优先、滚动条在后（ScrollBar 的命中区左右各放宽 3px）
                ScrollBar.shared.mouseClicked(mouseX, mouseY, appsScroll)?.let {
                    appsScroll = it
                    return true
                }
            }
            return true
        }
        // 右键分类 tab = 编辑分类（改名 / 删除；仅权限者，与「+」「右键传送按钮」同权限）
        if (button == 1 && canEdit()) {
            tabRects.forEach { (rect, id) ->
                if (inRect(rect, mouseX, mouseY)) {
                    playButtonClickSound()
                    openTabEditDialog(id)
                    return true
                }
            }
        }
        // 右键传送按钮 = 编辑：权限者完整编辑（照 RP 商城网格的交互）；
        // **玩家本人**对自己申请来的条目可提交「修改申请」（2026-11-30）。左键仍是传送。
        if (button == 1) {
            val entries = pageEntries()
            entries.forEachIndexed { index, entry ->
                if (entryButtonAt(index, mouseX, mouseY)) {
                    when {
                        canEdit() -> {
                            playButtonClickSound()
                            openEditDialog(entry)
                        }
                        isOwnEntry(entry) -> {
                            playButtonClickSound()
                            openOwnerEditDialog(entry)
                        }
                    }
                    return true
                }
            }
            return true
        }
        if (button != 0) return true

        // 「我的」筛选开关（2026-12-25）：切换只影响显示，不重置到别的 tab；再点取消
        if (inRect(mineButtonRect(), mouseX, mouseY)) {
            playButtonClickSound()
            showMineOnly = !showMineOnly
            page = 0
            return true
        }

        if (inRect(backButtonRect(), mouseX, mouseY)) {
            playButtonClickSound()
            returnToQuickShowcase()
            return true
        }

        titleBarButtons().forEach { (kind, rect) ->
            if (inRect(rect, mouseX, mouseY)) {
                playButtonClickSound()
                when (kind) {
                    "add" -> openAddDialog()
                    "applications" -> openApplicationsDialog()
                    else -> openApplyDialog()
                }
                return true
            }
        }

        // 分类 tab 翻页箭头（只在多页时画；点击时用上一帧的矩形）
        if (tabPagerPrevRect[2] > 0 && inRect(tabPagerPrevRect, mouseX, mouseY)) {
            if (tabPage > 0) {
                playButtonClickSound()
                tabPage--
            }
            return true
        }
        if (tabPagerNextRect[2] > 0 && inRect(tabPagerNextRect, mouseX, mouseY)) {
            if (tabPage < tabPageCount - 1) {
                playButtonClickSound()
                tabPage++
            }
            return true
        }

        tabRects.forEach { (rect, id) ->
            if (inRect(rect, mouseX, mouseY)) {
                playButtonClickSound()
                selectedTabId = id
                page = 0
                return true
            }
        }

        // tab 栏末尾「+」= 新增分类（仅权限者，超上限时不画）
        if (addTabRect[2] > 0 && inRect(addTabRect, mouseX, mouseY)) {
            playButtonClickSound()
            openTabAddDialog()
            return true
        }

        // 翻页箭头（只在超过一页时画；点击时用上一帧的矩形）
        if (pageCount() > 1) {
            if (inRect(pagerPrevRect, mouseX, mouseY)) {
                if (page > 0) {
                    playButtonClickSound()
                    page--
                }
                return true
            }
            if (inRect(pagerNextRect, mouseX, mouseY)) {
                if (page < pageCount() - 1) {
                    playButtonClickSound()
                    page++
                }
                return true
            }
        }

        val entries = pageEntries()
        entries.forEachIndexed { index, entry ->
            if (entryButtonAt(index, mouseX, mouseY)) {
                onEntryPressed(entry)
                return true
            }
        }
        return true
    }

    private fun onEntryPressed(entry: TeleportEntry) {
        // 左键 = 使用（编辑是右键，见 mouseClicked）
        if (entry.mode == TeleportModes.UNSET) {
            playFailSound()
            red("cobblemarket.teleport.not_set")
            return
        }

        val remain = TeleportDataCache.remainingSeconds(entry)
        if (remain > 0) {
            playFailSound()
            red("cobblemarket.teleport.cooldown_wait", remain)
            return
        }

        when (entry.mode) {
            TeleportModes.COORDS -> {
                playButtonClickSound()
                TeleportDataCache.startCooldown(entry.tabId)
                sendToServer(UseTeleportPayload(entry.id))
                client?.setScreen(null)
            }
            TeleportModes.COMMAND -> {
                val command = entry.command.trim()
                if (command.isEmpty()) {
                    playFailSound()
                    red("cobblemarket.teleport.not_set")
                    return
                }
                playButtonClickSound()
                TeleportDataCache.startCooldown(entry.tabId)
                // ⚠ 与快捷指令完全同一条路：sendChatCommand（不是 sendCommand），权限由服务端判
                client?.player?.networkHandler?.sendChatCommand(command)
                client?.setScreen(null)
            }
            else -> {
                playFailSound()
                red("cobblemarket.teleport.not_set")
            }
        }
    }

    // ── 编辑弹窗 ──

    private fun editDialogRect(): IntArray {
        val w = minOf(EDIT_DIALOG_W, width - 8).coerceAtLeast(260)
        // 添加窗多了「分类」选择行（264）；申请 / 编辑沿用 242
        val designH = if (adding) ADD_DIALOG_H else EDIT_DIALOG_H
        val h = minOf(designH, height - 8).coerceAtLeast(150)
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    /** 这个条目是不是**玩家自己申请的**（ownerUuid = 自己）——决定能否走「修改申请」 */
    private fun isOwnEntry(entry: TeleportEntry): Boolean {
        val uuid = client?.player?.uuid?.toString() ?: return false
        return entry.ownerUuid.isNotEmpty() && entry.ownerUuid == uuid
    }

    /**
     * 玩家本人修改自己申请的条目（2026-11-30 用户要求）：
     * 名称 / 图标 / 坐标（或指令）可改，**分类与冷却不可改**；保存 = 提交「修改申请」等待审核。
     */
    private fun openOwnerEditDialog(entry: TeleportEntry) {
        adding = false
        applying = false
        ownerEdit = true
        editEntryId = entry.id
        pendingNameText = if (entry.name.isNotBlank()) entry.name else entryName(entry).string
        pendingIconText = entry.iconFile
        pendingCommandText = entry.command
        pendingCooldownText = entry.cooldownSeconds.toString()
        clearChosenIcon()
        targetTabListOpen = false
        targetTabScroll = 0
        captureReady = entry.mode == TeleportModes.COORDS
        editDraft = EditDraft(
            entryId = entry.id,
            label = Text.translatable("cobblemarket.teleport.apply_edit_title"),
            mode = if (entry.mode == TeleportModes.UNSET) TeleportModes.COORDS else entry.mode,
            dimension = entry.dimension,
            x = entry.x, y = entry.y, z = entry.z,
            yaw = entry.yaw, pitch = entry.pitch
        )
        rebuildEditWidgets()
        setFocused(null)
    }

    private fun openEditDialog(entry: TeleportEntry) {
        adding = false
        applying = false
        ownerEdit = false
        editEntryId = entry.id
        pendingNameText = if (entry.name.isNotBlank()) entry.name else entryName(entry).string
        pendingIconText = entry.iconFile
        pendingCommandText = entry.command
        // 局部冷却（2026-12-25）：没设（0）就留空 —— 空 = 跟随当前 tab 全局冷却（placeholder 显示）；别填 0
        pendingCooldownText = if (entry.cooldownSeconds > 0) entry.cooldownSeconds.toString() else ""
        clearChosenIcon()
        targetTabListOpen = false
        targetTabScroll = 0
        captureReady = entry.mode == TeleportModes.COORDS
        editDraft = EditDraft(
            entryId = entry.id,
            label = entryName(entry),
            mode = if (entry.mode == TeleportModes.UNSET) TeleportModes.COORDS else entry.mode,
            dimension = entry.dimension,
            x = entry.x, y = entry.y, z = entry.z,
            yaw = entry.yaw, pitch = entry.pitch
        )
        rebuildEditWidgets()
        setFocused(null)
    }

    /** 新增条目：空白草稿（名称必填；坐标需抓取，或切到指令模式） */
    private fun openAddDialog() {
        adding = true
        applying = false
        ownerEdit = false
        editEntryId = null
        pendingNameText = ""
        pendingIconText = ""
        pendingCommandText = ""
        // 局部冷却留空 = 跟随当前 tab 全局冷却（2026-12-25；空输入保存为 0）
        pendingCooldownText = ""
        clearChosenIcon()
        targetTabId = currentTab()?.id ?: DIMENSIONS_TAB_ID
        targetTabListOpen = false
        targetTabScroll = 0
        captureReady = false
        editDraft = EditDraft(
            entryId = "",
            label = Text.translatable("cobblemarket.teleport.add_title"),
            mode = TeleportModes.COORDS,
            dimension = "",
            x = 0.0, y = 0.0, z = 0.0,
            yaw = 0f, pitch = 0f
        )
        rebuildEditWidgets()
        setFocused(null)
    }

    /**
     * 玩家申请：复用编辑窗（名称 / 图标 / 坐标或指令），**不含冷却**（冷却由服主批准后设置）。
     * 提交后进「申请列表」，等待服主 / 位置传送权限者审核。
     */
    private fun openApplyDialog() {
        adding = false
        applying = true
        ownerEdit = false
        editEntryId = null
        pendingNameText = ""
        pendingIconText = ""
        pendingCommandText = ""
        clearChosenIcon()
        targetTabId = currentTab()?.id ?: DIMENSIONS_TAB_ID
        targetTabListOpen = false
        targetTabScroll = 0
        captureReady = false
        editDraft = EditDraft(
            entryId = "",
            label = Text.translatable("cobblemarket.teleport.apply_title"),
            mode = TeleportModes.COORDS,
            dimension = "",
            x = 0.0, y = 0.0, z = 0.0,
            yaw = 0f, pitch = 0f
        )
        rebuildEditWidgets()
        setFocused(null)
    }

    /**
     * 重建编辑窗控件（打开 / resize / 切模式）。
     * ⚠ resize 时输入内容由 [pendingIconText] / [pendingCommandText] 接住，不能靠读已清掉的控件。
     */
    private fun rebuildEditWidgets() {
        val draft = editDraft ?: return
        clearChildren()
        nameField = null
        iconField = null
        commandField = null
        cooldownField = null
        modeCoordsButton = null
        modeCommandButton = null
        saveButton = null
        cancelButton = null

        val rect = editDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]

        val fieldW = (w - 80).coerceAtLeast(80)

        // 右上角「删除」：编辑任意已有维度时出现（照 RP 商城「下架」；新加 / 申请 / 玩家修改模式没有）
        if (!adding && !applying && !ownerEdit && draft.entryId.isNotBlank()) {
            addDrawableChild(
                NineSliceButton(
                    x + w - 10 - DELETE_W, y + 10, DELETE_W, DELETE_H,
                    Text.translatable("cobblemarket.teleport.delete"),
                    { removeEditEntry() }
                )
            )
        }

        // 名称：内置三维度固定走词条（只读回显）；新加/自定义条目可改（必填）
        val name = TextFieldWidget(textRenderer, x + 70, y + 30, fieldW, 16, Text.literal(""))
        name.setMaxLength(MAX_TELEPORT_NAME_LENGTH)
        name.text = pendingNameText
        name.setPlaceholder(Text.translatable("cobblemarket.teleport.name_hint"))
        name.setChangedListener { pendingNameText = it }
        // 名称可改：新加 / 申请 / 玩家修改；编辑模式对**自定义条目**也可改（内置三维度固定走词条）
        name.setEditable(adding || applying || ownerEdit || draft.entryId !in DEFAULT_ENTRY_IDS)
        nameField = name
        addDrawableChild(name)

        // 图标：**所有模式**都有相册按钮（自绘，见 [drawIconRow]）；
        // 添加 / 编辑模式另有服务端图标目录的文件名输入框（二选一：输入文件名 = 不用相册图）；
        // 申请 / 玩家修改模式不显示文件名框（玩家用相册选图）
        if (!applying && !ownerEdit) {
            val icon = TextFieldWidget(
                textRenderer, x + 96, y + 52, (fieldW - 26).coerceAtLeast(80), 16, Text.literal("")
            )
            icon.setMaxLength(MAX_TELEPORT_ICON_FILE_LENGTH)
            icon.setTextPredicate { s -> !s.contains('/') && !s.contains('\\') }
            icon.text = pendingIconText
            // 占位符直接显示**服务端图标目录**（放哪才能识别）；完整说明放悬停窗。
            // ⚠ 长版按量出来的宽度自动退回短版（英文放不下就只显示路径）
            icon.setPlaceholder(
                TextUtil.fieldHint(
                    icon,
                    "cobblemarket.teleport.icon_hint",
                    "cobblemarket.teleport.icon_hint_short"
                )
            )
            icon.setTooltip(Tooltip.of(Text.translatable("cobblemarket.teleport.icon_tip")))
            icon.setChangedListener {
                pendingIconText = it
                // 改文件名 = 改用服务端现成图标，清掉相册选图（两种来源二选一）
                if (it.isNotBlank() && chosenIconBytes != null) clearChosenIcon()
            }
            iconField = icon
            addDrawableChild(icon)
        }

        val coordsBtn = NineSliceButton(
            x + 70, y + 74, 72, 20,
            Text.translatable("cobblemarket.teleport.mode_coords"),
            { draft.mode = TeleportModes.COORDS; applyEditModeUi() }
        ).also { it.selectedVisual = draft.mode == TeleportModes.COORDS }
        val commandBtn = NineSliceButton(
            x + 146, y + 74, 72, 20,
            Text.translatable("cobblemarket.teleport.mode_command"),
            { draft.mode = TeleportModes.COMMAND; applyEditModeUi() }
        ).also { it.selectedVisual = draft.mode == TeleportModes.COMMAND }
        modeCoordsButton = coordsBtn
        modeCommandButton = commandBtn
        addDrawableChild(coordsBtn)
        addDrawableChild(commandBtn)

        val command = TextFieldWidget(textRenderer, x + 70, y + 102, fieldW, 16, Text.literal(""))
        command.setMaxLength(256)
        command.text = pendingCommandText
        command.setPlaceholder(Text.translatable("cobblemarket.teleport.command_hint"))
        command.setChangedListener { pendingCommandText = it }
        commandField = command
        addDrawableChild(command)

        // 每个传送点自己的冷却（0 = 不启用）；坐标/指令两种模式都显示，位置固定。
        // ⚠ 申请 / 玩家修改模式没有冷却（由服主批准后设），那一行改画提示文字
        if (!applying && !ownerEdit) {
            val cooldown = TextFieldWidget(textRenderer, x + 70, y + 150, fieldW, 16, Text.literal(""))
            cooldown.setMaxLength(4)
            cooldown.setTextPredicate { s -> s.all { it.isDigit() } }
            cooldown.text = pendingCooldownText
            cooldown.setPlaceholder(Text.translatable("cobblemarket.teleport.cooldown_hint"))
            cooldown.setChangedListener { pendingCooldownText = it }
            cooldownField = cooldown
            addDrawableChild(cooldown)
        }

        val saveText = Text.translatable(
            when {
                applying -> "cobblemarket.teleport.apply_submit"
                ownerEdit -> "cobblemarket.teleport.apply_edit_submit"
                else -> "cobblemarket.teleport.save"
            }
        )
        val cancelText = Text.translatable("cobblemarket.teleport.cancel")
        val saveW = maxOf(60, maxOf(textRenderer.getWidth(saveText), textRenderer.getWidth(cancelText)) + 12)
        val buttonsX = x + (w - (saveW * 2 + 4)) / 2
        val save = NineSliceButton(
            buttonsX, y + h - 30, saveW, 20, saveText, { saveEdit() },
            // 申请 / 玩家修改模式：审核说明放悬停窗（原来占的那一行改成「目标分类」选择）
            tooltip = when {
                applying -> Text.translatable("cobblemarket.teleport.apply_hint")
                ownerEdit -> Text.translatable("cobblemarket.teleport.apply_edit_hint")
                else -> null
            }
        )
        val cancel = NineSliceButton(buttonsX + saveW + 4, y + h - 30, saveW, 20, cancelText, { closeEditDialog() })
        saveButton = save
        cancelButton = cancel
        addDrawableChild(save)
        addDrawableChild(cancel)

        applyEditModeUi()
        // 分类展开列表是「每次全清全建」的控件（resize / 切模式重建时要把开着的列表补回来）
        rebuildTargetTabList()
    }

    /** 坐标/指令模式切换：只改可见性（输入框文字保留） */
    private fun applyEditModeUi() {
        val draft = editDraft ?: return
        modeCoordsButton?.selectedVisual = draft.mode == TeleportModes.COORDS
        modeCommandButton?.selectedVisual = draft.mode == TeleportModes.COMMAND
        commandField?.visible = draft.mode == TeleportModes.COMMAND
    }

    /** 坐标抓取按钮（纯图标，照片确认界面同款定位图；22×22，**水平居中**，点击整块都能点） */
    private fun captureButtonRect(): IntArray {
        val rect = editDialogRect()
        return intArrayOf(
            rect[0] + (rect[2] - LOCATION_BTN_SIZE) / 2,
            // 添加窗多一行「分类」⇒ 抓取按钮下移一行
            rect[1] + if (adding) 198 else 174,
            LOCATION_BTN_SIZE,
            LOCATION_BTN_SIZE
        )
    }

    // ── 申请图标：本地相册 → 方形裁剪 → 本地预览（2026-11-27） ──

    /** 目标分类按钮（申请 / 添加窗）：点击**展开选项列表**（不是循环切换）；编辑窗没有这一行 */
    private fun targetTabButtonRect(): IntArray {
        val rect = editDialogRect()
        val rowY = rect[1] + if (adding) 172 else 150
        return intArrayOf(rect[0] + 70, rowY, min(160, rect[2] - 80), 20)
    }

    /** 展开的选项列表区域（按钮下方；打开时覆盖抓取按钮 + 保存/取消） */
    private fun targetTabListRect(): IntArray {
        val btn = targetTabButtonRect()
        val rows = min(APPLY_TAB_LIST_ROWS, max(1, TeleportDataCache.tabs.size))
        return intArrayOf(
            btn[0], btn[1] + btn[3],
            btn[2], rows * APPLY_TAB_ROW_STEP - 2
        )
    }

    private fun targetTab(): TeleportTab? {
        val tabs = TeleportDataCache.tabs
        val id = targetTabId ?: DIMENSIONS_TAB_ID
        return tabs.firstOrNull { it.id == id }
            ?: tabs.firstOrNull { it.id == DIMENSIONS_TAB_ID }
            ?: tabs.firstOrNull()
    }

    private fun toggleTargetTabList() {
        targetTabListOpen = !targetTabListOpen
        if (targetTabListOpen) targetTabScroll = 0
        rebuildTargetTabList()
    }

    private fun selectTargetTab(tab: TeleportTab) {
        targetTabId = tab.id
        targetTabListOpen = false
        targetTabScroll = 0
        rebuildTargetTabList()
    }

    /**
     * 重建「分类」展开选项（照 `BlacklistScreen.rebuildFormList` / `PlayerOverviewScreen.rebuildSortList`）：
     * - 列表打开时**把所有被它盖住的控件藏起来**（坐标抓取按钮是自绘，在 [renderEditDialog] 里判 open；
     *   保存/取消是控件，这里置 visible）；
     * - 每次全清全建，选中项靠按钮自己的 `selectedVisual` 高亮；
     * - 超过 [APPLY_TAB_LIST_ROWS] 行用滚轮滚动。
     */
    private fun rebuildTargetTabList() {
        targetTabOptionButtons.forEach { remove(it) }
        targetTabOptionButtons.clear()
        val open = (applying || adding) && targetTabListOpen
        saveButton?.visible = !open
        cancelButton?.visible = !open
        if (!open) return

        val tabs = TeleportDataCache.tabs
        if (tabs.isEmpty()) return
        targetTabScroll = targetTabScroll.coerceIn(
            0, max(0, tabs.size - APPLY_TAB_LIST_ROWS)
        )
        val btn = targetTabButtonRect()
        val y0 = btn[1] + btn[3]
        val selected = targetTabId ?: DIMENSIONS_TAB_ID
        tabs.drop(targetTabScroll).take(APPLY_TAB_LIST_ROWS).forEachIndexed { i, tab ->
            val option = NineSliceButton(
                btn[0], y0 + i * APPLY_TAB_ROW_STEP, btn[2], APPLY_TAB_ROW_H,
                Text.literal(TextUtil.truncateString(tabLabel(tab).string, btn[2] - 8)),
                { selectTargetTab(tab) }
            )
            option.selectedVisual = tab.id == selected
            targetTabOptionButtons += option
            addDrawableChild(option)
        }
    }

    private fun drawTargetTabButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = targetTabButtonRect()
        val tab = targetTab()
        val label = tab?.let { tabLabel(it) }
            ?: Text.translatable("cobblemarket.teleport.tab.$DIMENSIONS_TAB_ID")
        val text = Text.literal(TextUtil.truncateString(label.string, rect[2] - 8))
        val hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble())
        drawTextButton(context, rect, text, hovered, selected = targetTabListOpen)
        // 不再挂悬停说明（2026-11-27 用户：这个悬浮窗不需要）
        if (targetTabListOpen) {
            // 选项底板：**纯色不透明**、与选项按钮完全重合（照玩家总览排序列表的踩坑结论，
            // 九宫格底板会与选项按钮自己的边框叠成双层边）
            val listRect = targetTabListRect()
            context.fill(
                listRect[0], listRect[1],
                listRect[0] + listRect[2], listRect[1] + listRect[3],
                0xF0101010.toInt()
            )
        }
    }

    /** 唯一的图标按钮：**左键从相册选 / 换，右键清除**（有图时显示已选的图，没图显示相册图标） */
    private fun iconButtonRect(): IntArray {
        val rect = editDialogRect()
        return intArrayOf(rect[0] + 70, rect[1] + 49, APPLY_ICON_BTN, APPLY_ICON_BTN)
    }

    private fun drawIconRow(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = iconButtonRect()
        val hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble())
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        val inner = rect[2] - 4
        val tex = chosenIconTexture
        // 玩家修改模式（2026-12-25）：没选新图时默认显示条目**当前图标**（上次提交 / 同意的那个），
        // 而不是相册占位图；点相册重新选才算更换（服务端在没传新图时也会沿用原图标）
        val currentIcon = if (tex == null && ownerEdit) {
            editDraft?.entryId?.let { TeleportDataCache.findEntry(it) }?.iconFile
                ?.takeIf { it.isNotBlank() }?.let { TeleportIconTextures.get(it) }
        } else null
        if (tex != null) {
            drawTextureFit(
                context, tex, chosenIconTexW, chosenIconTexH,
                rect[0] + 2, rect[1] + 2, inner
            )
        } else if (currentIcon != null) {
            drawTextureFit(
                context, currentIcon.id, currentIcon.width, currentIcon.height,
                rect[0] + 2, rect[1] + 2, inner
            )
        } else {
            // 未选图：相册图标（与快速界面的相册入口同一张）
            drawTextureScaled(context, GALLERY_ICON, GALLERY_ICON_TEX, rect[0] + 2, rect[1] + 2, inner)
        }
        if (hovered) {
            drawTip(
                context,
                Text.translatable(
                    when {
                        chosenIconBytes != null -> "cobblemarket.teleport.icon_pick_tip_selected"
                        currentIcon != null -> "cobblemarket.teleport.icon_current_tip"
                        else -> "cobblemarket.teleport.icon_choose"
                    }
                ),
                mouseX, mouseY
            )
        }
    }

    private fun openIconPicker() {
        val minecraft = client ?: return
        minecraft.setScreen(
            PhotoGalleryScreen(
                pickMode = true,
                returnScreen = this,
                onPick = { bytes -> openIconCrop(bytes) }
            )
        )
    }

    private fun openIconCrop(bytes: ByteArray) {
        val minecraft = client ?: return
        minecraft.setScreen(
            TeleportIconCropScreen(
                sourceBytes = bytes,
                returnScreen = this,
                onCropped = { png -> setChosenIcon(png) }
            )
        )
    }

    /** 裁剪结果 → 本地预览纹理（PNG 用 NativeImage.read 直接解） */
    private fun setChosenIcon(bytes: ByteArray) {
        chosenIconBytes = bytes
        // 二选一：选了相册图 ⇒ 清掉文件名输入框（服务端优先用上传字节）
        iconField?.setText("")
        pendingIconText = ""
        destroyChosenIconTexture()
        ensureChosenIconPreview()
    }

    /** 预览纹理不在（首次选图 / 从相册或裁剪界面回来）时按当前字节重建 */
    private fun ensureChosenIconPreview() {
        if (chosenIconTexture != null) return
        val bytes = chosenIconBytes ?: return
        val minecraft = client ?: return
        val image = runCatching { NativeImage.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return
        if (image.width <= 0 || image.height <= 0) {
            image.close()
            return
        }
        val id = PhotoTextureIds.next("teleport_apply_icon")
        val texture = NativeImageBackedTexture(image)
        if (runCatching { minecraft.textureManager.registerTexture(id, texture) }.isSuccess) {
            chosenIconTexture = id
            chosenIconTexW = image.width
            chosenIconTexH = image.height
        } else {
            runCatching { texture.close() }
        }
    }

    private fun clearChosenIcon() {
        chosenIconBytes = null
        destroyChosenIconTexture()
    }

    private fun destroyChosenIconTexture() {
        val id = chosenIconTexture ?: return
        chosenIconTexture = null
        chosenIconTexW = 0
        chosenIconTexH = 0
        runCatching { client?.textureManager?.destroyTexture(id) }
    }

    /**
     * 删除当前维度（照 RP 商城「下架」）：无二次确认，点了即关窗，服务端删完广播新快照。
     * 内置三维度也可以删（默认条目只在首次初始化时生成，重启不会重新长出来）。
     */
    private fun removeEditEntry() {
        val id = editEntryId ?: return
        sendToServer(RemoveTeleportEntryPayload(id))
        closeEditDialog()
    }

    private fun captureCurrentPosition() {
        val player = client?.player ?: return
        val draft = editDraft ?: return
        draft.dimension = player.world.registryKey.value.toString()
        draft.x = player.x
        draft.y = player.y
        draft.z = player.z
        draft.yaw = player.yaw
        draft.pitch = player.pitch
        captureReady = true
    }

    private fun saveEdit() {
        if (saving) return
        val draft = editDraft ?: return
        val entryId = editEntryId
        if (!adding && !applying && entryId == null) return

        val commandText = commandField?.text ?: pendingCommandText
        val iconText = iconField?.text ?: pendingIconText
        val nameText = (nameField?.text ?: pendingNameText).trim()
        val cooldownText = (cooldownField?.text ?: pendingCooldownText).trim()
        val cooldownSeconds = if (cooldownText.isEmpty()) 0 else cooldownText.toIntOrNull() ?: 0

        // 名称：新加/申请/玩家修改/自定义条目必填；内置三维度只读回显，提交的名字服务端会忽略
        if ((adding || applying || ownerEdit || draft.entryId !in DEFAULT_ENTRY_IDS) && nameText.isEmpty()) {
            playFailSound()
            red("cobblemarket.teleport.need_name")
            return
        }
        if (!applying && !ownerEdit && cooldownSeconds !in 0..MAX_TELEPORT_COOLDOWN_SECONDS) {
            playFailSound()
            red("cobblemarket.teleport.cooldown_out_of_range")
            return
        }
        if (draft.mode == TeleportModes.COMMAND && commandText.trim().isEmpty()) {
            playFailSound()
            red("cobblemarket.teleport.need_command")
            return
        }
        if (draft.mode == TeleportModes.COORDS && !captureReady) {
            playFailSound()
            red("cobblemarket.teleport.need_coords")
            return
        }

        saving = true
        saveStartedAt = System.currentTimeMillis()
        saveButton?.active = false
        if (applying) {
            sendToServer(
                ApplyTeleportPayload(
                    tabId = targetTabId ?: currentTab()?.id ?: DIMENSIONS_TAB_ID,
                    name = nameText,
                    mode = draft.mode,
                    dimension = draft.dimension,
                    x = draft.x, y = draft.y, z = draft.z,
                    yaw = draft.yaw, pitch = draft.pitch,
                    command = commandText.trim(),
                    iconBytes = chosenIconBytes ?: ByteArray(0)
                )
            )
        } else if (ownerEdit) {
            // 玩家修改自己的条目：走「修改申请」（名称 / 图标 / 坐标），分类与冷却不可改；
            // tabId 服务端会忽略（沿用目标条目的分类）
            sendToServer(
                ApplyTeleportPayload(
                    tabId = "",
                    name = nameText,
                    mode = draft.mode,
                    dimension = draft.dimension,
                    x = draft.x, y = draft.y, z = draft.z,
                    yaw = draft.yaw, pitch = draft.pitch,
                    command = commandText.trim(),
                    iconBytes = chosenIconBytes ?: ByteArray(0),
                    kind = TELEPORT_APP_KIND_EDIT,
                    targetEntryId = draft.entryId
                )
            )
        } else if (adding) {
            sendToServer(
                AddTeleportEntryPayload(
                    tabId = targetTabId ?: currentTab()?.id ?: DIMENSIONS_TAB_ID,
                    name = nameText,
                    iconFile = iconText.trim(),
                    mode = draft.mode,
                    dimension = draft.dimension,
                    x = draft.x, y = draft.y, z = draft.z,
                    yaw = draft.yaw, pitch = draft.pitch,
                    command = commandText.trim(),
                    cooldownSeconds = cooldownSeconds,
                    iconBytes = chosenIconBytes ?: ByteArray(0)
                )
            )
        } else {
            sendToServer(
                SaveTeleportEntryPayload(
                    entryId = entryId!!,
                    iconFile = iconText.trim(),
                    mode = draft.mode,
                    dimension = draft.dimension,
                    x = draft.x, y = draft.y, z = draft.z,
                    yaw = draft.yaw, pitch = draft.pitch,
                    command = commandText.trim(),
                    name = nameText,
                    cooldownSeconds = cooldownSeconds,
                    iconBytes = chosenIconBytes ?: ByteArray(0)
                )
            )
        }
    }

    private fun renderEditDialog(context: DrawContext, mouseX: Int, mouseY: Int) {
        val draft = editDraft ?: return
        val rect = editDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]

        drawScreenDimMask(context, width, height)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, w, h, 0, DIALOG_BACKGROUND_TEX_H)

        val hasDelete = !adding && !applying && !ownerEdit && draft.entryId.isNotBlank()
        val title = when {
            adding -> Text.translatable("cobblemarket.teleport.add_title").formatted(Formatting.GOLD)
            applying -> Text.translatable("cobblemarket.teleport.apply_title").formatted(Formatting.GOLD)
            ownerEdit -> Text.translatable("cobblemarket.teleport.apply_edit_title").formatted(Formatting.GOLD)
            else -> {
                // 右上角有「删除」时标题预算缩窄，避免长名字压到按钮上
                val combined = Text.translatable("cobblemarket.teleport.edit_title")
                    .append("  ")
                    .append(draft.label)
                TextUtil.truncateStyled(combined, if (hasDelete) w - 116 else w - 28)
                    .copy()
                    .formatted(Formatting.GOLD)
            }
        }
        context.drawCenteredTextWithShadow(textRenderer, title, x + w / 2, y + 10, 0xFFFFFF)

        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.name_label"),
            x + 10, y + 34, 0xFFFFFF
        )
        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.icon_label"),
            x + 10, y + 56, 0xFFFFFF
        )
        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.mode_label"),
            x + 10, y + 78, 0xFFFFFF
        )
        if (applying) {
            // 目标分类（申请）：原冷却行位置
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.target_tab_label"),
                x + 10, y + 154, 0xFFFFFF
            )
            drawTargetTabButton(context, mouseX, mouseY)
        } else if (ownerEdit) {
            // 玩家修改：分类与冷却都不可改 —— 原冷却行位置画一行灰色说明（提交需重新审核）
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.apply_edit_hint"),
                x + 10, y + 158, 0x888888
            )
        } else {
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.cooldown_label"),
                x + 10, y + 154, 0xFFFFFF
            )
            if (adding) {
                // 目标分类（添加）：冷却下面一行（添加窗高度 +22）
                context.drawTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.teleport.target_tab_label"),
                    x + 10, y + 176, 0xFFFFFF
                )
                drawTargetTabButton(context, mouseX, mouseY)
            }
        }
        // 图标行：所有模式都有相册按钮（添加/编辑另有文件名输入框，由 super 画）
        drawIconRow(context, mouseX, mouseY)

        if (draft.mode == TeleportModes.COORDS) {
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.dimension_label"),
                x + 10, y + 106, 0xAAAAAA
            )
            context.drawTextWithShadow(
                textRenderer, dimensionName(draft.dimension),
                x + 70, y + 106, 0xFFFFFF
            )
            val coords = if (captureReady) {
                String.format(
                    Locale.ROOT, "%.1f / %.1f / %.1f",
                    draft.x, draft.y, draft.z
                )
            } else null
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.coords_label"),
                x + 10, y + 120, 0xAAAAAA
            )
            context.drawTextWithShadow(
                textRenderer,
                coords?.let { Text.literal(it) }
                    ?: Text.translatable("cobblemarket.teleport.coords_none"),
                x + 70, y + 120, if (coords == null) 0x888888 else 0xFFFFFF
            )
            if (captureReady) {
                context.drawTextWithShadow(
                    textRenderer, Text.translatable("cobblemarket.teleport.facing_label"),
                    x + 10, y + 134, 0xAAAAAA
                )
                context.drawTextWithShadow(
                    textRenderer,
                    Text.literal(String.format(Locale.ROOT, "%.1f / %.1f", draft.yaw, draft.pitch)),
                    x + 70, y + 134, 0xFFFFFF
                )
            }
        } else {
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.command_label"),
                x + 10, y + 106, 0xAAAAAA
            )
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.command_warn"),
                x + 10, y + 128, 0x888888
            )
        }

        // 控件（输入框 / 模式 / 保存取消）由 super 统一画
        super.render(context, mouseX, mouseY, 0f)

        // 抓取当前位置：**纯图标按钮**（照片确认界面同款定位图，22×22；悬停给文字）
        // ⚠ 分类下拉展开时这一块被列表盖住 ⇒ 不画（点击也会被「点外面收起」拦下）
        if (draft.mode == TeleportModes.COORDS && !((applying || adding) && targetTabListOpen)) {
            val capRect = captureButtonRect()
            val hovered = inRect(capRect, mouseX.toDouble(), mouseY.toDouble())
            drawNineSlice(
                context, BUTTON_TEXTURE, capRect[0], capRect[1], capRect[2], capRect[3],
                if (hovered) 1 else 0, BUTTON_TEX_H
            )
            drawTextureScaled(
                context, GENERIC_ICON, GENERIC_ICON_SIZE,
                capRect[0] + 2, capRect[1] + 2, capRect[2] - 4
            )
            if (hovered) {
                drawTip(
                    context,
                    Text.translatable("cobblemarket.teleport.grab_coords"),
                    mouseX, mouseY
                )
            }
        }
    }

    private fun closeEditDialog() {
        clearChildren()
        setFocused(null)
        editEntryId = null
        adding = false
        applying = false
        ownerEdit = false
        editDraft = null
        nameField = null
        iconField = null
        commandField = null
        cooldownField = null
        modeCoordsButton = null
        modeCommandButton = null
        saveButton = null
        cancelButton = null
        saving = false
        captureReady = false
        pendingNameText = ""
        pendingIconText = ""
        pendingCommandText = ""
        pendingCooldownText = ""
        targetTabId = null
        targetTabListOpen = false
        targetTabScroll = 0
        targetTabOptionButtons.clear()
        clearChosenIcon()
    }

    /** 申请列表滚动条拖动 */
    override fun mouseDragged(
        mouseX: Double,
        mouseY: Double,
        button: Int,
        deltaX: Double,
        deltaY: Double,
    ): Boolean {
        if (appsOpen && !reviewOpen) {
            ScrollBar.shared.mouseDragged(mouseY, appsScroll)?.let {
                appsScroll = it
                return true
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (appsOpen && ScrollBar.shared.mouseReleased()) return true
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun removed() {
        super.removed()
        // 一律释放预览纹理；回来的 init 会按 [chosenIconBytes] 重建
        destroyChosenIconTexture()
        destroyMaskedIcons()
        ScrollBar.shared.cancel()
    }

    // ── 新增分类（tab）弹窗 ──

    private fun tabAddDialogRect(): IntArray {
        val w = minOf(TAB_ADD_DIALOG_W, width - 8).coerceAtLeast(220)
        val h = minOf(TAB_ADD_DIALOG_H, height - 8).coerceAtLeast(110)
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    private fun openTabAddDialog() {
        tabAddOpen = true
        pendingTabNameText = ""
        rebuildTabAddWidgets()
        setFocused(null)
    }

    private fun rebuildTabAddWidgets() {
        val rect = tabAddDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]
        clearChildren()
        tabNameField = null

        val field = TextFieldWidget(
            textRenderer, x + 70, y + 36, (w - 80).coerceAtLeast(80), 16, Text.literal("")
        )
        field.setMaxLength(MAX_TELEPORT_NAME_LENGTH)
        field.text = pendingTabNameText
        field.setPlaceholder(Text.translatable("cobblemarket.teleport.tab_name_hint"))
        field.setChangedListener { pendingTabNameText = it }
        tabNameField = field
        addDrawableChild(field)

        val saveText = Text.translatable("cobblemarket.teleport.save")
        val cancelText = Text.translatable("cobblemarket.teleport.cancel")
        val saveW = maxOf(60, maxOf(textRenderer.getWidth(saveText), textRenderer.getWidth(cancelText)) + 12)
        val buttonsX = x + (w - (saveW * 2 + 4)) / 2
        saveButton = NineSliceButton(buttonsX, y + h - 30, saveW, 20, saveText, { saveTabAdd() })
        cancelButton = NineSliceButton(
            buttonsX + saveW + 4, y + h - 30, saveW, 20, cancelText, { closeTabAddDialog() }
        )
        addDrawableChild(saveButton!!)
        addDrawableChild(cancelButton!!)
    }

    private fun renderTabAddDialog(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = tabAddDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        drawScreenDimMask(context, width, height)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, w, rect[3], 0, DIALOG_BACKGROUND_TEX_H)
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.add_tab").formatted(Formatting.GOLD),
            x + w / 2, y + 10, 0xFFFFFF
        )
        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.name_label"),
            x + 10, y + 40, 0xFFFFFF
        )
        super.render(context, mouseX, mouseY, 0f)
    }

    private fun saveTabAdd() {
        if (saving) return
        val name = (tabNameField?.text ?: pendingTabNameText).trim()
        if (name.isEmpty()) {
            playFailSound()
            red("cobblemarket.teleport.need_tab_name")
            return
        }
        saving = true
        saveStartedAt = System.currentTimeMillis()
        saveButton?.active = false
        sendToServer(AddTeleportTabPayload(name))
    }

    private fun closeTabAddDialog() {
        clearChildren()
        setFocused(null)
        tabAddOpen = false
        tabNameField = null
        saveButton = null
        cancelButton = null
        saving = false
        pendingTabNameText = ""
    }

    // ── 分类编辑弹窗（右键 tab：改名 / 删除；仅权限者） ──

    private fun tabEditDialogRect(): IntArray {
        val w = minOf(TAB_ADD_DIALOG_W, width - 8).coerceAtLeast(220)
        val h = minOf(TAB_EDIT_DIALOG_H, height - 8).coerceAtLeast(130)
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    private fun openTabEditDialog(tabId: String) {
        if (!canEdit()) return
        val tab = TeleportDataCache.tabs.firstOrNull { it.id == tabId } ?: return
        tabEditOpen = true
        editingTabId = tab.id
        pendingTabDelete = false
        // ⚠ 输入框预填**存档里的字面名**（内置分类没改过名时为空）——
        //   别预填词条名再原样保存：那会把中文/英文写死进存档，切换语言也不变。
        //   内置分类留空 = 恢复默认名，placeholder 显示默认词条名。
        tabEditNameText = tab.name
        // 分类冷却草稿（2026-12-25）：从当前分类拷贝
        tabEditCooldownText = tab.cooldownSeconds.toString()
        // 维度限制草稿：从当前分类拷贝（保存时原样提交）
        tabEditDisabledDims.clear()
        tabEditDisabledDims.addAll(tab.disabledDimensions)
        dimEditListOpen = false
        dimEditScroll = 0
        rebuildTabEditWidgets()
        setFocused(null)
    }

    private fun rebuildTabEditWidgets() {
        val rect = tabEditDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]
        clearChildren()
        tabEditNameField = null
        tabEditCooldownField = null
        tabDeleteButton = null

        val field = TextFieldWidget(
            textRenderer, x + 70, y + 36, (w - 80).coerceAtLeast(80), 16, Text.literal("")
        )
        field.setMaxLength(MAX_TELEPORT_NAME_LENGTH)
        field.text = tabEditNameText
        field.setPlaceholder(
            if (editingTabId == DIMENSIONS_TAB_ID) {
                Text.translatable("cobblemarket.teleport.tab.$DIMENSIONS_TAB_ID")
            } else {
                Text.translatable("cobblemarket.teleport.tab_name_hint")
            }
        )
        field.setChangedListener { tabEditNameText = it }
        tabEditNameField = field
        addDrawableChild(field)

        // 分类冷却（2026-12-25）：该分类的**共用冷却**，0 = 不启用。
        // ⚠ 放在「维度限制」**上方**（用户要求）：放下方会被展开的维度列表盖住
        // ⚠ 输入框起点按标签实际宽度让出来（英文「Tab cooldown」比中文长，写死 x+70 会压到标签上）
        val cdLabelW = textRenderer.getWidth(Text.translatable("cobblemarket.teleport.cooldown_tab_label"))
        val cdX = maxOf(x + 70, x + 10 + cdLabelW + 6)
        val cdField = TextFieldWidget(
            textRenderer, cdX, y + 58, (x + w - 10 - cdX).coerceAtLeast(80), 16, Text.literal("")
        )
        cdField.setMaxLength(4)
        cdField.setTextPredicate { s -> s.all { it.isDigit() } }
        cdField.text = tabEditCooldownText
        cdField.setPlaceholder(Text.translatable("cobblemarket.teleport.cooldown_tab_hint"))
        cdField.setChangedListener { tabEditCooldownText = it }
        tabEditCooldownField = cdField
        addDrawableChild(cdField)

        // 「维度限制」按钮（2026-11-29）：点开多选面板（服务器所有维度，选中 = 该分类在这些
        // 维度下不可用）。按钮文字 = 已选数量 / 不限制
        val dimRect = dimEditButtonRect()
        dimEditButton = NineSliceButton(
            dimRect[0], dimRect[1], dimRect[2], dimRect[3],
            dimLimitButtonLabel(), { openDimEditList() }
        ).also { addDrawableChild(it) }

        val deleteText = Text.translatable("cobblemarket.teleport.delete")
        val saveText = Text.translatable("cobblemarket.teleport.save")
        val cancelText = Text.translatable("cobblemarket.teleport.cancel")
        // 内置「维度传送」不可删除（服务端 ensureDefaults 启动时会把它补回来）⇒ 不画删除按钮
        val showDelete = editingTabId != DIMENSIONS_TAB_ID
        val btnW = maxOf(
            60,
            maxOf(textRenderer.getWidth(deleteText), maxOf(textRenderer.getWidth(saveText), textRenderer.getWidth(cancelText))) + 12
        )
        val count = if (showDelete) 3 else 2
        val by = y + h - 30
        var bx = x + (w - (btnW * count + 4 * (count - 1))) / 2
        if (showDelete) {
            tabDeleteButton = NineSliceButton(bx, by, btnW, 20, deleteText, { deleteTabEdit() })
            addDrawableChild(tabDeleteButton!!)
            bx += btnW + 4
        }
        saveButton = NineSliceButton(bx, by, btnW, 20, saveText, { saveTabEdit() })
        addDrawableChild(saveButton!!)
        bx += btnW + 4
        cancelButton = NineSliceButton(bx, by, btnW, 20, cancelText, { closeTabEditDialog() })
        addDrawableChild(cancelButton!!)
        // 维度多选列表若处于展开态（resize 重建），按新几何重建行按钮；收起时只恢复控件可见性
        rebuildDimEditList()
    }

    private fun renderTabEditDialog(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = tabEditDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        drawScreenDimMask(context, width, height)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, w, rect[3], 0, DIALOG_BACKGROUND_TEX_H)
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.edit_tab").formatted(Formatting.GOLD),
            x + w / 2, y + 10, 0xFFFFFF
        )
        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.name_label"),
            x + 10, y + 40, 0xFFFFFF
        )
        // 分类冷却行标签（2026-12-25；右邻输入框控件，由 super.render 画）
        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.cooldown_tab_label"),
            x + 10, y + 62, 0xFFFFFF
        )
        // 「维度限制」行标签（右邻是按钮控件，由 super.render 画）
        context.drawTextWithShadow(
            textRenderer, Text.translatable("cobblemarket.teleport.dim_limit_label"),
            x + 10, y + 84, 0xFFFFFF
        )
        super.render(context, mouseX, mouseY, 0f)
    }

    // ── 分类编辑弹窗：「维度限制」多选面板（2026-11-29 用户要求） ──

    /**
     * 「维度限制」按钮的矩形。
     * ⚠ 起点按**标签实际宽度**让出来、不能写死（英文「Dimension limit: 」比中文长得多，
     *   写死 x+70 会把按钮压到标签上 —— 2026-11-29 用户报英文重叠）。
     * 与 [renderTabEditDialog] 里画标签共用同一词条，天然同源。
     */
    private fun dimEditButtonRect(): IntArray {
        val rect = tabEditDialogRect()
        val labelW = textRenderer.getWidth(
            Text.translatable("cobblemarket.teleport.dim_limit_label")
        )
        val btnX = rect[0] + 10 + labelW + 6
        val btnW = (rect[0] + rect[2] - 10 - btnX).coerceAtLeast(80)
        // 2026-12-25：上面多了一行「分类冷却」，维度限制行从 y+58 下移到 y+80
        return intArrayOf(btnX, rect[1] + 80, btnW, 16)
    }

    private fun visibleDimRows(): Int = minOf(TeleportDataCache.worldIds.size, DIM_EDIT_LIST_ROWS)

    /** 多选列表矩形（按钮**下方**展开；行数按实际维度数、最多 [DIM_EDIT_LIST_ROWS] 行） */
    private fun dimEditListRect(): IntArray {
        val btn = dimEditButtonRect()
        return intArrayOf(btn[0], btn[1] + btn[3] + 2, btn[2], visibleDimRows() * DIM_EDIT_ROW_H)
    }

    /** 维度 id 的显示名：原版维度走 `dimension.minecraft.overworld` 词条；模组维度同规则，无翻译显示 key 原文 */
    private fun dimensionDisplayName(id: String): Text =
        Text.translatable("dimension.${id.substringBefore(':')}.${id.substringAfter(':')}")

    /** 「维度限制」按钮文字：不限制 / 已选 N 个维度 */
    private fun dimLimitButtonLabel(): Text =
        if (tabEditDisabledDims.isEmpty()) Text.translatable("cobblemarket.teleport.dim_limit_none")
        else Text.translatable("cobblemarket.teleport.dim_limit_count", tabEditDisabledDims.size)

    private fun openDimEditList() {
        playButtonClickSound()
        dimEditListOpen = true
        dimEditScroll = 0
        rebuildDimEditList()
    }

    private fun closeDimEditList() {
        dimEditListOpen = false
        dimEditScroll = 0
        rebuildDimEditList()
    }

    private fun toggleDimSelection(dim: String) {
        if (!tabEditDisabledDims.remove(dim)) tabEditDisabledDims.add(dim)
        playButtonClickSound()
        dimEditButton?.setMessage(dimLimitButtonLabel())
        // 多选：勾选后**不收起**，只就地刷新行按钮的选中态
        rebuildDimEditList()
    }

    /**
     * 展开的维度多选列表（2026-11-29 用户口径）：
     * **展开 = 维度按钮保留、从按钮下方往下弹出列表；再点按钮 = 收起**。
     * 每行一个 [NineSliceButton]（行背景 + 选中态 `selectedVisual`，照精灵黑名单形态列表），
     * 最多 4 行可见、滚轮滚动。
     *
     * ⚠ 展开时只隐藏**被列表盖住**的底部按钮（保存 / 取消 / 删除，y 与列表重叠）；
     *   **名称输入框和维度按钮都在列表上方、保留可见**（按钮还要用来收起）。
     *   MC 点击按添加顺序遍历：不隐藏被覆盖的控件，点击会被它们拦截、行按钮永远点不到。
     */
    private fun rebuildDimEditList() {
        dimEditListButtons.forEach { remove(it) }
        dimEditListButtons.clear()
        // 被列表盖住的底部按钮：展开 = 隐藏、收起 = 恢复；名称输入框 / 维度按钮始终可见
        val covered = dimEditListOpen
        saveButton?.visible = !covered
        cancelButton?.visible = !covered
        tabDeleteButton?.visible = !covered
        if (!dimEditListOpen) return
        val worlds = TeleportDataCache.worldIds
        if (worlds.isEmpty()) return
        val list = dimEditListRect()
        val rows = visibleDimRows()
        dimEditScroll = dimEditScroll.coerceIn(0, maxOf(0, worlds.size - rows))
        worlds.drop(dimEditScroll).take(rows).forEachIndexed { i, dim ->
            // 行按钮与黑名单同款：默认三段按钮贴图、高 14、步进 16；选中靠 selectedVisual（第三段）
            // ⚠ 文字按**像素宽**截断（模组维度名可能很长，按钮放不下会溢出）——
            //   截断后悬停显示完整名（九宫格按钮自带 tooltip）
            val btn = NineSliceButton(
                list[0], list[1] + i * DIM_EDIT_ROW_H, list[2], DIM_EDIT_ROW_H - 2,
                Text.literal(
                    TextUtil.truncateString(dimensionDisplayName(dim).string, list[2] - 10)
                ),
                { toggleDimSelection(dim) },
                tooltip = dimensionDisplayName(dim)
            )
            btn.selectedVisual = dim in tabEditDisabledDims
            dimEditListButtons += btn
            addDrawableChild(btn)
        }
    }

    private fun saveTabEdit() {
        if (saving) return
        val tabId = editingTabId ?: return
        val name = (tabEditNameField?.text ?: tabEditNameText).trim()
        // 自定义分类必须有名字；内置分类允许清空（= 恢复默认词条名）
        if (tabId != DIMENSIONS_TAB_ID && name.isEmpty()) {
            playFailSound()
            red("cobblemarket.teleport.need_tab_name")
            return
        }
        // 分类冷却（2026-12-25）：空 = 0（不启用），范围校验与服务端一致（0~3600）
        val cooldownText = (tabEditCooldownField?.text ?: tabEditCooldownText).trim()
        val cooldownSeconds = if (cooldownText.isEmpty()) 0 else cooldownText.toIntOrNull() ?: 0
        if (cooldownSeconds !in 0..MAX_TELEPORT_COOLDOWN_SECONDS) {
            playFailSound()
            red("cobblemarket.teleport.cooldown_out_of_range")
            return
        }
        saving = true
        saveStartedAt = System.currentTimeMillis()
        saveButton?.active = false
        tabDeleteButton?.active = false
        pendingTabDelete = false
        sendToServer(
            EditTeleportTabPayload(
                tabId, name, delete = false,
                disabledDimensions = tabEditDisabledDims.toList(),
                cooldownSeconds = cooldownSeconds
            )
        )
    }

    private fun deleteTabEdit() {
        if (saving) return
        val tabId = editingTabId ?: return
        if (tabId == DIMENSIONS_TAB_ID) return   // 内置分类不画删除按钮；这里再兜一道
        saving = true
        saveStartedAt = System.currentTimeMillis()
        saveButton?.active = false
        tabDeleteButton?.active = false
        pendingTabDelete = true
        sendToServer(EditTeleportTabPayload(tabId, "", delete = true))
    }

    private fun closeTabEditDialog() {
        clearChildren()
        setFocused(null)
        tabEditOpen = false
        editingTabId = null
        tabEditNameField = null
        tabEditCooldownField = null
        saveButton = null
        cancelButton = null
        tabDeleteButton = null
        saving = false
        tabEditNameText = ""
        tabEditCooldownText = ""
        pendingTabDelete = false
        tabEditDisabledDims.clear()
        dimEditListOpen = false
        dimEditScroll = 0
        dimEditButton = null
        dimEditListButtons.clear()
    }

    // ── 申请列表弹窗（仅权限者；申请内容只下发给权限者） ──

    private fun appsDialogRect(): IntArray {
        val w = minOf(APPS_DIALOG_W, width - 8).coerceAtLeast(260)
        val h = minOf(APPS_DIALOG_H, height - 8).coerceAtLeast(150)
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    private fun appsBackButtonRect(): IntArray {
        val rect = appsDialogRect()
        return intArrayOf(
            rect[0] + rect[2] - PAD - BACK_BTN_W, rect[1] + 8, BACK_BTN_W, BACK_BTN_H
        )
    }

    /** 行区域（滚轮 / 滚动条）：宽度扣掉右侧滚动条的留白 */
    private fun appsListRect(): IntArray {
        val rect = appsDialogRect()
        return intArrayOf(
            rect[0] + PAD,
            rect[1] + APPS_ROW_START,
            rect[2] - PAD * 2 - APP_SCROLL_GAP,
            APPS_ROWS * APPS_ROW_H
        )
    }

    private fun openApplicationsDialog() {
        appsOpen = true
        appsScroll = 0
        appsTab = TELEPORT_APP_KIND_NEW
        lastAppsRequestAt = System.currentTimeMillis()
        TeleportDataCache.requestApplications()
        setFocused(null)
    }

    private fun closeApplicationsDialog() {
        if (reviewOpen) closeReviewDialog()
        appsOpen = false
        appsScroll = 0
        appsTab = TELEPORT_APP_KIND_NEW
        appRowButtons.clear()
        appsTabRects.clear()
        ScrollBar.shared.cancel()
        setFocused(null)
    }

    private fun renderApplicationsDialog(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = appsDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]
        drawScreenDimMask(context, width, height)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, w, h, 0, DIALOG_BACKGROUND_TEX_H)
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.applications_title").formatted(Formatting.GOLD),
            x + w / 2, y + 10, 0xFFFFFF
        )
        // 分割线在 **tab 下方**（标题 → tab → 分割线 → 行，2026-11-30 用户要求）
        context.fill(
            x + PAD, y + APPS_DIVIDER_Y,
            x + w - PAD, y + APPS_DIVIDER_Y + 1, 0xFF888888.toInt()
        )
        drawBackButton(context, mouseX, mouseY, appsBackButtonRect())
        if (inRect(appsBackButtonRect(), mouseX.toDouble(), mouseY.toDouble())) {
            drawTip(context, Text.translatable("cobblemarket.gui.back"), mouseX, mouseY)
        }

        // 顶部「申请 / 修改」两枚 tab（2026-11-30 用户要求：审核窗口分两 tab，**整体水平居中**）
        appsTabRects.clear()
        val tabY = y + APPS_TAB_Y
        val tabW = 80
        var tabX = x + (w - (tabW * 2 + 4)) / 2
        listOf(
            TELEPORT_APP_KIND_NEW to Text.translatable("cobblemarket.teleport.applications_tab_new"),
            TELEPORT_APP_KIND_EDIT to Text.translatable("cobblemarket.teleport.applications_tab_edit")
        ).forEach { (kind, label) ->
            val rect = intArrayOf(tabX, tabY, tabW, 16)
            appsTabRects += kind to rect
            val hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble())
            drawNineSlice(
                context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
                when {
                    kind == appsTab -> 2
                    hovered -> 1
                    else -> 0
                },
                BUTTON_TEX_H
            )
            context.drawCenteredTextWithShadow(
                textRenderer, label, rect[0] + rect[2] / 2, rect[1] + (rect[3] - 8) / 2,
                if (kind == appsTab) 0xFFD700 else 0xFFFFFF
            )
            // 该 tab **有未处理行 → 右上角红点**（2026-11-30 用户要求；
            // 样式与精灵 / 物品市场待领取按钮右上角的红点同款：48×48 贴图缩到 8×8、贴角）
            if (TeleportDataCache.applications.any { it.kind == kind }) {
                val redDot = Identifier.of("cobblemarket", "textures/gui/icon/red_dot.png")
                context.matrices.push()
                context.matrices.translate(
                    (rect[0] + rect[2] - 6).toDouble(), (rect[1] - 2).toDouble(), 0.0
                )
                context.matrices.scale(1f / 6f, 1f / 6f, 1f)
                context.drawTexture(redDot, 0, 0, 0f, 0f, 48, 48, 48, 48)
                context.matrices.pop()
            }
            tabX += tabW + 4
        }

        val apps = TeleportDataCache.applications.filter { it.kind == appsTab }
        appsScroll = appsScroll.coerceIn(0, max(0, apps.size - APPS_ROWS))
        appRowButtons.clear()
        val rowX = x + PAD
        val rowW = w - PAD * 2 - APP_SCROLL_GAP
        val startY = y + APPS_ROW_START

        if (apps.isEmpty()) {
            val text = if (TeleportDataCache.applicationsLoaded) {
                Text.translatable(
                    if (appsTab == TELEPORT_APP_KIND_EDIT) "cobblemarket.teleport.applications_empty_edit"
                    else "cobblemarket.teleport.applications_empty"
                )
            } else {
                Text.translatable("cobblemarket.teleport.loading")
            }
            context.drawCenteredTextWithShadow(textRenderer, text, x + w / 2, startY + 24, 0xAAAAAA)
            return
        }

        val pageApps = apps.drop(appsScroll).take(APPS_ROWS)
        pageApps.forEachIndexed { index, app ->
            val rowY = startY + index * APPS_ROW_H
            val hovered = mouseX in rowX until rowX + rowW &&
                mouseY in rowY until rowY + APPS_ROW_H
            drawNineSlice(
                context, ROW_BACKGROUND_TEXTURE, rowX, rowY, rowW, APPS_ROW_H,
                if (hovered) 1 else 0, ROW_BACKGROUND_TEX_H
            )

            // 玩家头像（**与精灵市场同一套**：PlayerSkinCache 的 8×8 脸部贴图，非 3D 头颅物品）
            drawPlayerAvatar(
                context,
                runCatching { UUID.fromString(app.applicantUuid) }.getOrNull(),
                app.applicantName,
                rowX + 4, rowY + 4, 16
            )

            // 行尾「审核」按钮；申请时间右对齐排在按钮左侧
            val reviewRect = intArrayOf(rowX + rowW - 4 - APP_BTN_W, rowY + 4, APP_BTN_W, APP_BTN_H)
            val timeText = Text.literal(formatApplyTime(app.createdAt, APPLY_ROW_TIME_FORMAT))
            val timeX = reviewRect[0] - 6 - textRenderer.getWidth(timeText)
            context.drawTextWithShadow(textRenderer, timeText, timeX, rowY + 8, 0xAAAAAA)
            context.drawTextWithShadow(
                textRenderer,
                Text.literal(
                    TextUtil.truncateString(
                        app.applicantName,
                        (timeX - 6 - (rowX + 24)).coerceAtLeast(20)
                    )
                ),
                rowX + 24, rowY + 8, 0xFFFFFF
            )

            appRowButtons += app.id to reviewRect
            drawRowButton(
                context, reviewRect,
                Text.translatable("cobblemarket.teleport.review"), mouseX, mouseY
            )
        }

        // 滚动条（条目多于可见行才画；拖动 / 点击轨道都走项目统一的 ScrollBar）
        ScrollBar.shared.draw(
            context,
            rowX + rowW + 4, startY, APPS_ROWS * APPS_ROW_H,
            apps.size, APPS_ROWS, appsScroll
        )
    }

    private fun drawRowButton(
        context: DrawContext,
        rect: IntArray,
        label: Text,
        mouseX: Int,
        mouseY: Int,
    ) {
        val hovered = inRect(rect, mouseX.toDouble(), mouseY.toDouble())
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        context.drawCenteredTextWithShadow(
            textRenderer, label,
            rect[0] + rect[2] / 2, rect[1] + (rect[3] - 8) / 2, 0xFFFFFF
        )
    }

    /**
     * 玩家头像：**与精灵市场卖家头像完全同一套**（`PlayerSkinCache` 的皮肤纹理，
     * 只采脸部 8×8 区域按 [size] 缩放）。uuid 解析失败时回退默认皮肤。
     */
    private fun drawPlayerAvatar(
        context: DrawContext,
        uuid: UUID?,
        name: String,
        x: Int,
        y: Int,
        size: Int,
    ) {
        val texture = if (uuid != null) {
            PlayerSkinCache.skinFor(uuid, name)
        } else {
            Identifier.of("minecraft", "textures/entity/player/wide/steve.png")
        }
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        context.matrices.scale(size / 8f, size / 8f, 1f)
        context.drawTexture(texture, 0, 0, 8f, 8f, 8, 8, 64, 64)
        context.matrices.pop()
    }

    /** 申请时间：坏值（0 / 负数）显示空串，不画 1970 */
    private fun formatApplyTime(timestamp: Long, formatter: DateTimeFormatter): String =
        if (timestamp <= 0L) "" else formatter.format(
            Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault())
        )

    // ── 审核详情窗口 ──

    private fun reviewDialogRect(): IntArray {
        val w = minOf(REVIEW_DIALOG_W, width - 8).coerceAtLeast(280)
        // 高度下限保住「行 + 图标 + 按钮」不互相压到（窗口极小时宁可贴出屏幕）
        val h = minOf(REVIEW_DIALOG_H, height - 8).coerceAtLeast(224)
        return intArrayOf((width - w) / 2, (height - h) / 2, w, h)
    }

    private fun openReviewDialog(applicationId: String) {
        reviewOpen = true
        reviewAppId = applicationId
        rebuildReviewWidgets()
        setFocused(null)
    }

    private fun rebuildReviewWidgets() {
        clearChildren()
        val rect = reviewDialogRect()
        val gap = 4
        val btnW = 60
        val app = TeleportDataCache.applications.firstOrNull { it.id == reviewAppId }
        // 只有坐标类申请能「传送到这里勘察」；指令类没有落点，不显示按钮
        val showTeleport = app?.mode == TeleportModes.COORDS
        val count = if (showTeleport) 4 else 3
        val totalW = btnW * count + gap * (count - 1)
        var x = rect[0] + (rect[2] - totalW) / 2
        val by = rect[1] + rect[3] - 30
        if (showTeleport) {
            addDrawableChild(
                NineSliceButton(
                    x, by, btnW, 20,
                    Text.translatable("cobblemarket.teleport.review_teleport"),
                    { teleportToApplication() },
                    tooltip = Text.translatable("cobblemarket.teleport.review_teleport_tip")
                )
            )
            x += btnW + gap
        }
        addDrawableChild(
            NineSliceButton(
                x, by, btnW, 20,
                Text.translatable("cobblemarket.teleport.approve"),
                { reviewCurrentApplication(true) }
            )
        )
        x += btnW + gap
        addDrawableChild(
            NineSliceButton(
                x, by, btnW, 20,
                Text.translatable("cobblemarket.teleport.reject"),
                { reviewCurrentApplication(false) }
            )
        )
        x += btnW + gap
        addDrawableChild(
            NineSliceButton(
                x, by, btnW, 20,
                Text.translatable("cobblemarket.teleport.cancel"),
                { closeReviewDialog() }
            )
        )
    }

    /**
     * 审核前勘察：发 applicationId，服务端按申请里的坐标传送；**客户端立即收起界面回游戏**
     * （带遮罩的弹窗留在屏幕上就看不到实景了）。审核结果回来后重新打开申请列表即可。
     */
    private fun teleportToApplication() {
        val id = reviewAppId ?: return
        sendToServer(TeleportToApplicationPayload(id))
        closeApplicationsDialog()
        client?.setScreen(null)
    }

    /** 同意 / 拒绝：点完即关窗（结果由服务端聊天回执 + 列表广播体现；失败时条目仍在） */
    private fun reviewCurrentApplication(approve: Boolean) {
        val id = reviewAppId ?: return
        // 审核结果要等服务端回执，点击时先给反馈：同意 = 成功音；拒绝 = 收起音（screen_close，0.5 档）。
        // ⚠ 拒绝不播 result_fail/fail —— fail 代表"操作失败"，用在这里语义不对（2026-11-27 用户指出）
        if (approve) CobbleMarketClient.playResultSound(true) else CloseAnimation.playCloseSound()
        sendToServer(ReviewTeleportApplicationPayload(id, approve))
        closeReviewDialog()
    }

    private fun closeReviewDialog() {
        clearChildren()
        setFocused(null)
        reviewOpen = false
        reviewAppId = null
    }

    private fun renderReviewDialog(context: DrawContext, mouseX: Int, mouseY: Int) {
        val app = TeleportDataCache.applications.firstOrNull { it.id == reviewAppId } ?: return
        val rect = reviewDialogRect()
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]

        // ⚠ 弹窗叠在**列表之上**：文字/贴图 z≈0，弹窗不抬 z 会被深度测试漏出来（项目反复踩的坑）。
        //   照精灵市场确认弹窗分层：遮罩 z=100、弹窗内容（含控件）z=200、悬停窗 z=400。
        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 100.0)
        drawScreenDimMask(context, width, height)
        context.matrices.pop()

        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 200.0)
        drawNineSlice(context, DIALOG_BACKGROUND_TEXTURE, x, y, w, rect[3], 0, DIALOG_BACKGROUND_TEX_H)
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.review_title").formatted(Formatting.GOLD),
            x + w / 2, y + 10, 0xFFFFFF
        )
        context.fill(
            x + PAD, y + TITLE_DIVIDER_Y,
            x + w - PAD, y + TITLE_DIVIDER_Y + 1, 0xFF888888.toInt()
        )

        // ── 内容：先量出「标签列 + 值列」的宽度，整块**水平居中**（不要全挤在左边） ──
        val rows = mutableListOf<Pair<Text, Text>>()
        rows += Text.translatable("cobblemarket.teleport.apply_time_label") to
            Text.literal(formatApplyTime(app.createdAt, APPLY_FULL_TIME_FORMAT))
        rows += Text.translatable("cobblemarket.teleport.name_label") to
            Text.literal(TextUtil.truncateString(app.name, 200))
        // 申请的目标分类（2026-11-27 用户要求：审核时要看得到申请到哪个 tab）
        rows += Text.translatable("cobblemarket.teleport.target_tab_label") to
            applicationTabLabel(app.tabId)
        rows += Text.translatable("cobblemarket.teleport.mode_label") to
            Text.translatable(
                if (app.mode == TeleportModes.COORDS) "cobblemarket.teleport.mode_coords"
                else "cobblemarket.teleport.mode_command"
            )
        if (app.mode == TeleportModes.COORDS) {
            rows += Text.translatable("cobblemarket.teleport.dimension_label") to
                dimensionName(app.dimension)
            rows += Text.translatable("cobblemarket.teleport.coords_label") to
                Text.literal(
                    String.format(Locale.ROOT, "%.1f / %.1f / %.1f", app.x, app.y, app.z)
                )
            rows += Text.translatable("cobblemarket.teleport.facing_label") to
                Text.literal(String.format(Locale.ROOT, "%.1f / %.1f", app.yaw, app.pitch))
        }
        val iconLabel = Text.translatable("cobblemarket.teleport.icon_label")
        val labelW = (rows.map { it.first } + iconLabel).maxOf { textRenderer.getWidth(it) }
        val maxValueW = (w - 2 * PAD - labelW - REVIEW_ROW_GAP).coerceAtLeast(40)
        val valueW = rows.maxOf { textRenderer.getWidth(it.second) }.coerceAtMost(maxValueW)
        val startX = x + (w - (labelW + REVIEW_ROW_GAP + valueW)) / 2
        val valueX = startX + labelW + REVIEW_ROW_GAP

        // 申请人：头像 + 名字，整组居中
        val applicantLine = Text.translatable(
            "cobblemarket.teleport.applicant_line",
            Text.literal(TextUtil.truncateString(app.applicantName, w - 120))
        )
        val headSize = 24
        val groupW = headSize + 8 + textRenderer.getWidth(applicantLine)
        val headX = x + (w - groupW) / 2
        drawPlayerAvatar(
            context,
            runCatching { UUID.fromString(app.applicantUuid) }.getOrNull(),
            app.applicantName, headX, y + 38, headSize
        )
        context.drawTextWithShadow(
            textRenderer, applicantLine, headX + headSize + 8, y + 44, 0xFFFFFF
        )

        // 两列行：标签右对齐、值左对齐，整块左右留白对称
        var rowY = y + REVIEW_ROW_TOP
        rows.forEach { (label, value) ->
            context.drawTextWithShadow(
                textRenderer, label,
                valueX - 8 - textRenderer.getWidth(label), rowY, 0xAAAAAA
            )
            context.drawTextWithShadow(
                textRenderer,
                Text.literal(TextUtil.truncateString(value.string, valueW)),
                valueX, rowY, 0xFFFFFF
            )
            rowY += REVIEW_ROW_STEP
        }
        // 指令：折行显示在「类型」之后（坐标类的维度/坐标/朝向已经在 rows 里）
        if (app.mode == TeleportModes.COMMAND) {
            val commandLabel = Text.translatable("cobblemarket.teleport.command_label")
            context.drawTextWithShadow(
                textRenderer, commandLabel,
                valueX - 8 - textRenderer.getWidth(commandLabel), rowY, 0xAAAAAA
            )
            textRenderer.wrapLines(
                Text.literal(app.command),
                (x + w - PAD - valueX).coerceAtLeast(40)
            ).take(3).forEachIndexed { index, line ->
                context.drawTextWithShadow(textRenderer, line, valueX, rowY + index * 10, 0xFFFFFF)
            }
        }

        // 图标：**显示玩家上传的图**（服务端读盘 → S2C 字节 → 动态纹理，与按钮图标同一条链路）
        val iconY = y + REVIEW_ICON_ROW_TOP  // 172：最后一行（坐标类 156）留 1px 余量再画 24×24 预览
        context.drawTextWithShadow(
            textRenderer, iconLabel,
            valueX - 8 - textRenderer.getWidth(iconLabel), iconY, 0xAAAAAA
        )
        if (app.iconFile.isBlank()) {
            context.drawTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.teleport.icon_default"),
                valueX, iconY, 0x888888
            )
        } else {
            val icon = TeleportIconTextures.get(app.iconFile)
            if (icon != null) {
                drawTextureFit(context, icon.id, icon.width, icon.height, valueX, iconY - 6, 24)
            } else {
                context.drawTextWithShadow(
                    textRenderer,
                    if (TeleportIconTextures.isFailed(app.iconFile)) Text.literal("—")
                    else Text.translatable("cobblemarket.gui.loading"),
                    valueX, iconY, 0x888888
                )
            }
        }

        // 控件（同意 / 拒绝 / 取消）也必须画在抬高的 z 上
        super.render(context, mouseX, mouseY, 0f)
        context.matrices.pop()
    }

    /** 申请的目标分类显示名（缓存里找不到时退回默认 tab 词条 / 原始 id） */
    private fun applicationTabLabel(tabId: String): Text {
        TeleportDataCache.tabs.firstOrNull { it.id == tabId }?.let { return tabLabel(it) }
        return if (tabId.isBlank() || tabId == DIMENSIONS_TAB_ID) {
            Text.translatable("cobblemarket.teleport.tab.$DIMENSIONS_TAB_ID")
        } else {
            Text.literal(tabId)
        }
    }

    private fun dimensionName(dim: String): Text = when (dim) {
        "minecraft:overworld" -> Text.translatable("cobblemarket.teleport.dimension.overworld")
        "minecraft:the_nether" -> Text.translatable("cobblemarket.teleport.dimension.nether")
        "minecraft:the_end" -> Text.translatable("cobblemarket.teleport.dimension.end")
        else -> if (dim.isBlank()) Text.translatable("cobblemarket.teleport.coords_none") else Text.literal(dim)
    }

    // ── 保存结果（由 CobbleMarketClient 分发）──

    fun onSaveResult(payload: TeleportSaveResultPayload) {
        // 新增结果（失败时 entryId 为空，所以必须先判 adding）
        if (adding) {
            saving = false
            saveButton?.active = true
            client?.player?.sendMessage(payload.message, false)
            CobbleMarketClient.playResultSound(payload.success)
            if (payload.success) {
                pendingFocusEntryId = payload.entryId
                closeEditDialog()
            }
            return
        }

        // 申请 / 玩家修改提交结果（服务端 entryId 固定为空；失败保持弹窗方便改后重提）
        if (applying || ownerEdit) {
            saving = false
            saveButton?.active = true
            client?.player?.sendMessage(payload.message, false)
            CobbleMarketClient.playResultSound(payload.success)
            if (payload.success) closeEditDialog()
            return
        }

        // 新建分类结果（成功时 entryId = 新 tab id：直接切过去）
        if (tabAddOpen) {
            saving = false
            saveButton?.active = true
            client?.player?.sendMessage(payload.message, false)
            CobbleMarketClient.playResultSound(payload.success)
            if (payload.success) {
                if (payload.entryId.isNotBlank()) selectedTabId = payload.entryId
                page = 0
                closeTabAddDialog()
            }
            return
        }

        // 分类改名 / 删除结果：删除成功时若正选中被删分类，切到剩余的第一个
        if (tabEditOpen) {
            saving = false
            saveButton?.active = true
            tabDeleteButton?.active = true
            client?.player?.sendMessage(payload.message, false)
            CobbleMarketClient.playResultSound(payload.success)
            if (payload.success) {
                if (pendingTabDelete && selectedTabId == editingTabId) selectedTabId = null
                pendingTabDelete = false
                page = 0
                closeTabEditDialog()
            } else {
                pendingTabDelete = false
            }
            return
        }

        if (editEntryId != payload.entryId) return
        saving = false
        saveButton?.active = true
        client?.player?.sendMessage(payload.message, false)
        CobbleMarketClient.playResultSound(payload.success)
        if (payload.success) closeEditDialog()
    }

    // ── 键盘 ──

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (editDialogOpen()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                // 分类下拉先收起（再按一次才关整个弹窗）
                if ((applying || adding) && targetTabListOpen) {
                    playButtonClickSound()
                    targetTabListOpen = false
                    targetTabScroll = 0
                    rebuildTargetTabList()
                } else {
                    playButtonClickSound()
                    closeEditDialog()
                }
                return true
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                // 下拉展开时不提交（避免选分类时误提交）
                if ((applying || adding) && targetTabListOpen) return true
                saveEdit()
                return true
            }
            return super.keyPressed(keyCode, scanCode, modifiers)
        }
        if (tabAddOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                playButtonClickSound()
                closeTabAddDialog()
                return true
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                saveTabAdd()
                return true
            }
            return super.keyPressed(keyCode, scanCode, modifiers)
        }
        if (tabEditOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                // 「维度限制」多选列表先收起（再按一次才关整个弹窗）
                if (dimEditListOpen) {
                    playButtonClickSound()
                    closeDimEditList()
                } else {
                    playButtonClickSound()
                    closeTabEditDialog()
                }
                return true
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                // 多选面板展开时不提交（避免勾选时误触保存）
                if (dimEditListOpen) return true
                saveTabEdit()
                return true
            }
            return super.keyPressed(keyCode, scanCode, modifiers)
        }
        if (reviewOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                playButtonClickSound()
                closeReviewDialog()
                return true
            }
            return super.keyPressed(keyCode, scanCode, modifiers)
        }
        if (appsOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                playButtonClickSound()
                closeApplicationsDialog()
                return true
            }
            return super.keyPressed(keyCode, scanCode, modifiers)
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            CloseAnimation.playCloseSound()
            returnToQuickShowcase()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    /**
     * 按住 X 打开本界面、又在编辑窗里输入时，X 的自动重复会打出 "xxxx" ——
     * 与快捷指令绑定弹窗同一防护（见 `QuickShowcaseScreen.charTyped`）。
     */
    override fun charTyped(chr: Char, modifiers: Int): Boolean {
        if ((editDialogOpen() || tabAddOpen || tabEditOpen) && CobbleMarketClient.isQuickShowcaseKeyHeld()) {
            val keyChar = CobbleMarketClient.quickShowcaseKeyChar()
            if (keyChar != null && chr.equals(keyChar, ignoreCase = true)) return true
        }
        return super.charTyped(chr, modifiers)
    }

    // ── 返回 X / 小工具 ──

    /** 回快速功能界面（与相册 / 拍照取消同一路径） */
    private fun returnToQuickShowcase() {
        val minecraft = client ?: return
        val quick = QuickShowcaseScreen(instantDrop = true)
        minecraft.setScreen(quick)
        if (!ClientConfig.quickShowcasePressOnce && !CobbleMarketClient.isQuickShowcaseKeyHeld()) {
            quick.requestClose()
        }
    }

    private fun ensureIconsRequested() {
        val missing = LinkedHashSet<String>()
        TeleportDataCache.tabs.forEach { tab ->
            tab.entries.forEach entryLoop@{ entry ->
                val file = entry.iconFile
                if (file.isBlank()) return@entryLoop
                if (TeleportIconTextures.get(file) != null) return@entryLoop
                if (TeleportIconTextures.isFailed(file)) return@entryLoop
                if (file in requestedIcons) return@entryLoop
                missing += file
            }
        }
        // 申请图标（玩家上传的图，仅权限者能拿到申请列表）—— 审核窗要显示它
        TeleportDataCache.applications.forEach appLoop@{ app ->
            val file = app.iconFile
            if (file.isBlank()) return@appLoop
            if (TeleportIconTextures.get(file) != null) return@appLoop
            if (TeleportIconTextures.isFailed(file)) return@appLoop
            if (file in requestedIcons) return@appLoop
            missing += file
        }
        if (missing.isEmpty()) return
        val batch = missing.take(MAX_ICON_BATCH).toList()
        batch.forEach { requestedIcons += it }
        sendToServer(RequestTeleportIconsPayload(batch))
    }

    private fun inRect(rect: IntArray, mx: Double, my: Double): Boolean =
        mx >= rect[0] && mx < rect[0] + rect[2] && my >= rect[1] && my < rect[1] + rect[3]

    private fun red(key: String, vararg args: Any) {
        client?.player?.sendMessage(
            Text.translatable(key, *args).formatted(Formatting.RED), false
        )
    }

    /**
     * 维度按钮的悬停窗：第一行名称（词条），第二行状态（点击传送 / 尚未设置）；
     * 权限者再多一行「右键编辑」。按钮本身不写文字，玩家悬停即可确认是哪个维度、当前能不能用。
     */
    private fun drawEntryTooltip(context: DrawContext, entry: TeleportEntry, mouseX: Int, mouseY: Int) {
        val name = entryName(entry)
        val statusKey =
            if (entry.mode == TeleportModes.UNSET) "cobblemarket.teleport.not_set"
            else "cobblemarket.teleport.hint"
        val lines = mutableListOf(name, Text.translatable(statusKey).formatted(Formatting.GRAY))
        // 冷却提示（2026-12-25）：生效冷却（局部 > 0 用局部，否则用分类冷却），不标「跟随分类」后缀
        //（用户 2026-12-25：不用加）；冷却中再追加红色「（剩余 X 秒）」，与聊天栏冷却提示同色
        val tab = TeleportDataCache.tabs.firstOrNull { it.id == entry.tabId }
        val cooldown = effectiveTeleportCooldown(entry, tab)
        if (cooldown > 0) {
            val remaining = TeleportDataCache.remainingSeconds(entry)
            val baseLine = Text.translatable("cobblemarket.teleport.cooldown_tip", cooldown)
                .formatted(Formatting.GRAY)
            lines += if (remaining > 0) {
                // 两段平级挂在临时根节点下（颜色各写自己身上，别让带色的当父节点）
                Text.literal("").append(baseLine).append(
                    Text.translatable("cobblemarket.teleport.cooldown_tip_remaining", remaining)
                        .formatted(Formatting.RED)
                )
            } else {
                baseLine
            }
        }
        // 访问次数（2026-12-25）：始终在冷却行下面；指令传送服务端统计不到 ⇒ 指令条目不显示
        if (entry.mode != TeleportModes.COMMAND) {
            lines += Text.translatable("cobblemarket.teleport.visits_tip", entry.visitCount)
                .formatted(Formatting.GRAY)
        }
        if (canEdit()) {
            lines += Text.translatable("cobblemarket.teleport.right_click_edit").formatted(Formatting.GRAY)
        } else if (isOwnEntry(entry)) {
            // 玩家本人：右键 = 提交「修改申请」（2026-11-30）
            lines += Text.translatable("cobblemarket.teleport.right_click_edit_own")
                .formatted(Formatting.GRAY)
        }
        val padding = 4
        val lineH = textRenderer.fontHeight + 2
        val w = lines.maxOf { textRenderer.getWidth(it) } + padding * 2
        val h = lines.size * lineH + padding * 2 - 2
        // 与 [drawTip] 同一口径：**优先右侧**，右边放不下才翻到左侧
        var x = mouseX + 12
        if (x + w > width - 4) x = mouseX - 12 - w
        if (x < 4) x = 4
        var y = mouseY + 12
        if (y + h > height - 4) y = mouseY - 12 - h
        if (y < 4) y = 4
        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        context.fill(x, y, x + w, y + h, 0xF0101010.toInt())
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, x, y, w, h, 1, ROW_BACKGROUND_TEX_H)
        lines.forEachIndexed { index, text ->
            context.drawTextWithShadow(
                textRenderer, text,
                x + padding, y + padding + index * lineH,
                if (index == 0) 0xFFFFFF else 0xAAAAAA
            )
        }
        context.matrices.pop()
    }

    /**
     * 鼠标旁的小提示：**优先放鼠标右侧**（原实现固定 `mouseX - 宽` 全在左侧，
     * 2026-11-27 用户指出整个界面所有悬停窗都贴左边）；右边放不下再翻到左侧，
     * 上下同理（下方放不下翻到上方）。
     */
    private fun drawTip(context: DrawContext, text: Text, mouseX: Int, mouseY: Int) {
        val padding = 4
        val w = textRenderer.getWidth(text) + padding * 2
        val h = textRenderer.fontHeight + padding * 2
        var x = mouseX + 12
        if (x + w > width - 4) x = mouseX - 12 - w
        if (x < 4) x = 4
        var y = mouseY + 12
        if (y + h > height - 4) y = mouseY - 12 - h
        if (y < 4) y = 4
        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        context.fill(x, y, x + w, y + h, 0xF0101010.toInt())
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, x, y, w, h, 1, ROW_BACKGROUND_TEX_H)
        context.drawTextWithShadow(textRenderer, text, x + padding, y + padding, 0xFFFFFF)
        context.matrices.pop()
    }

    private companion object {
        private const val DIALOG_W = 480
        private const val DIALOG_H = 232
        private const val PAD = 14
        private const val TITLE_DIVIDER_Y = 32
        private const val TAB_ROW_Y = 38
        private const val TAB_H = 20
        /** 分类 tab 行的翻页箭头：与 tab 行同高，间距 4（tab 太多时翻页用） */
        private const val TAB_PAGER = 20
        private const val TAB_PAGER_GAP = 4
        private const val BUTTON_TOP = 68
        private const val BUTTON_DESIGN = 128
        private const val BUTTON_GAP_DESIGN = 16
        // 图标内缩 = 九宫格边框宽度 [NINE_SLICE_BORDER]（6px），见 drawEntryButton。
        // ⚠ 曾是按比例算的 ICON_INSET_DESIGN = 4，会压到边框上（2026-11-30 用户报），已删除。
        /** 悬停上浮：与精灵展示大按钮一致 */
        private const val LIFT = 10

        /** 返回按钮尺寸与精灵市场一致：50×16，返回图标 48→12 */
        private const val BACK_BTN_W = 50
        private const val BACK_BTN_H = 16
        private const val BACK_ICON_SIZE = 12
        private const val BACK_TEX = 48
        private val BACK_ICON = Identifier.of("cobblemarket", "textures/gui/button/back.png")


        /** 标题栏纯图标按钮（加号）边长 + 与相邻按钮的间距 */
        private const val TITLE_ICON_BTN = 20
        private const val TITLE_GAP = 4

        private const val EDIT_DIALOG_W = 320
        private const val EDIT_DIALOG_H = 242
        /** 添加窗：多了「分类」选择行（冷却下面一行），高度 +22 */
        private const val ADD_DIALOG_H = 264
        /** 编辑窗右上角「删除」尺寸（照 RP 商城「下架」的 44×16） */
        private const val DELETE_W = 44
        private const val DELETE_H = 16
        /** 坐标抓取纯图标按钮（照片确认界面同款 22×22） */
        private const val LOCATION_BTN_SIZE = 22
        /** 申请图标的唯一按钮（相册图标 / 已选图预览） */
        private const val APPLY_ICON_BTN = 22

        /** 申请窗「分类」展开列表：最多 4 行可见（弹窗内空间），每行 14 高、步进 16 */
        private const val APPLY_TAB_LIST_ROWS = 4
        private const val APPLY_TAB_ROW_H = 14
        private const val APPLY_TAB_ROW_STEP = 16

        /** 相册图标（与快速界面的相册入口同一张，48×48） */
        private val GALLERY_ICON = Identifier.of("cobblemarket", "textures/gui/icon/photos.png")
        private const val GALLERY_ICON_TEX = 48

        /** 翻页按钮图标：项目现成的上一页 / 下一页（48×48，与精灵市场底部翻页同款） */
        private val PREV_ICON = Identifier.of("cobblemarket", "textures/gui/button/previous.png")
        private val NEXT_ICON = Identifier.of("cobblemarket", "textures/gui/button/next.png")
        private const val PAGER_ICON_TEX = 48
        /** 翻页按钮（大按钮两侧）：边长 22、图标 16（48/3 整数缩放）、与大按钮间距 4 */
        private const val PAGER_ARROW = 22
        private const val PAGER_GAP = 4
        private const val PAGER_ICON_SIZE = 16

        /** 新增分类弹窗 */
        private const val TAB_ADD_DIALOG_W = 260
        private const val TAB_ADD_DIALOG_H = 120
        /** 分类**编辑**弹窗更高：多「维度限制」（2026-11-29）与「分类冷却」（2026-12-25）两行 */
        private const val TAB_EDIT_DIALOG_H = 174
        /** 「维度限制」多选面板：行高与最多可见行（超出用滚轮） */
        private const val DIM_EDIT_ROW_H = 16
        private const val DIM_EDIT_LIST_ROWS = 4

        /** 申请列表弹窗：一屏 7 行、行距 24（列表类界面基准）；超出**滚动**，不翻页 */
        /**
         * 申请审核窗的纵向布局（2026-11-30 用户要求）：标题 → **tab** → 分割线 → 行列表。
         * 原来是「标题 → 分割线 → tab → 行」，tab 被压到分割线下面了。
         */
        private const val APPS_TAB_Y = 22        // tab 顶（相对窗口顶；标题 y+10 下方）
        private const val APPS_DIVIDER_Y = 42    // **tab 下方**的分割线（行列表与 tab 区隔开）
        private const val APPS_DIALOG_W = 420
        // 2026-11-30：顶部加「申请 / 修改」两枚 tab（+20 高），列表行起点相应下移
        private const val APPS_DIALOG_H = 244
        private const val APPS_ROW_START = 46    // 行区起始（在 APPS_DIVIDER_Y 下方 4px）
        private const val APPS_ROWS = 7
        private const val APPS_ROW_H = 24
        private const val APP_BTN_W = 48
        private const val APP_BTN_H = 16
        /** 行区域右侧给滚动条留的空白（行宽要扣掉它，滚动条画在留白里） */
        private const val APP_SCROLL_GAP = 8

        /** 审核详情窗口（从列表行尾「审核」打开；内容整块居中，见 renderReviewDialog） */
        private const val REVIEW_DIALOG_W = 340
        private const val REVIEW_DIALOG_H = 248
        private const val REVIEW_ROW_TOP = 72
        private const val REVIEW_ROW_STEP = 14
        private const val REVIEW_ROW_GAP = 12
        private const val REVIEW_ICON_ROW_TOP = 172
        private val APPLY_ROW_TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm")
        private val APPLY_FULL_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        /** 每页 3 个（超过时底行右端翻页） */
        private const val PAGE_SIZE = 3

        private const val SAVE_TIMEOUT_MS = 3000L
        private const val DATA_RETRY_MS = 2000L
        private const val SERVER_UNSUPPORTED_MS = 5000L
        private const val MAX_ICON_BATCH = 8

        /** 快捷指令同款加号图（「添加」按钮 + tab 栏「新增分类」都用它；图自带按钮外观） */
        private val QUICK_ADD_ICON =
            Identifier.of("cobblemarket", "textures/gui/icon/quick_command_add.png")
        private const val QUICK_ADD_TEX = 48

        /** 内置维度图（用户提供，256×256）；不存在时用原版方块兜底 */
        private const val DEFAULT_ICON_TEX_SIZE = 256
        /** 新加条目没配图标时的通用图钉（48×48） */
        private const val GENERIC_ICON_SIZE = 48
        private val GENERIC_ICON = Identifier.of("cobblemarket", "textures/gui/icon/location.png")
        private val DEFAULT_ICON_TEX = mapOf(
            "overworld" to Identifier.of("cobblemarket", "textures/gui/teleport/dim_overworld.png"),
            "nether" to Identifier.of("cobblemarket", "textures/gui/teleport/dim_nether.png"),
            "end" to Identifier.of("cobblemarket", "textures/gui/teleport/dim_end.png")
        )

        /**
         * 内置维度图（按**坐标条目的目标维度**）：自定义条目 id 是 UUID，靠这个兜底 ——
         * 删掉默认 tab 后新建的主世界 / 下界 / 末地传送点照样显示对应的内置图（2026-11-29）。
         * 指令模式条目没有目标维度，退回通用图钉。
         */
        private val DEFAULT_ICON_TEX_BY_DIMENSION = mapOf(
            "minecraft:overworld" to Identifier.of("cobblemarket", "textures/gui/teleport/dim_overworld.png"),
            "minecraft:the_nether" to Identifier.of("cobblemarket", "textures/gui/teleport/dim_nether.png"),
            "minecraft:the_end" to Identifier.of("cobblemarket", "textures/gui/teleport/dim_end.png")
        )
        private val DEFAULT_ICON_ITEM = mapOf(
            "overworld" to Items.GRASS_BLOCK,
            "nether" to Items.NETHERRACK,
            "end" to Items.END_STONE
        )
    }
}
