package com.shusheng.cobblemarket.screen

import com.mojang.blaze3d.systems.RenderSystem
import com.shusheng.cobblemarket.client.ClientConfig
import com.shusheng.cobblemarket.client.CloseAnimation
import com.shusheng.cobblemarket.client.CobbleMarketClient
import com.shusheng.cobblemarket.client.LoadedSticker
import com.shusheng.cobblemarket.client.PhotoCanvas
import com.shusheng.cobblemarket.client.PhotoCompressor
import com.shusheng.cobblemarket.client.PhotoFavorites
import com.shusheng.cobblemarket.client.PhotoHeadStickers
import com.shusheng.cobblemarket.client.PhotoImageCodec
import com.shusheng.cobblemarket.client.PhotoStickerItems
import com.shusheng.cobblemarket.client.PhotoStickers
import com.shusheng.cobblemarket.client.PhotoTextureIds
import com.shusheng.cobblemarket.client.PhotoTips
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.client.playSecretClickSound
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.item.ItemStack
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import net.minecraft.util.math.RotationAxis
import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL11
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * **照片编辑器**（2026-11-21）：从「分享这张照片」确认界面的相框右上角进入。
 *
 * 界面上方是照片（按画布比例最大居中显示），底部两行工具栏：
 * - 第一行：画笔 / 橡皮擦 / 贴图（点开选择窗口）/ 12 色调色板 / 3 档粗细 / 撤销
 * - 第二行：状态提示 + 完成 / 取消
 *
 * 像素画布见 [PhotoCanvas]：编辑直接改 [NativeImage] 的像素，再 `upload()` 刷新纹理（约 50ms 节流），
 * 所见即所得。「完成」在后台线程重新走 [PhotoCompressor]（≤256KB JPEG），回到确认界面用新照片发送；
 * 「取消 / Esc」复制原始像素回确认界面（名字与位置开关不丢）。
 *
 * ⚠ **Esc 必须自己处理、不能把 super 交给 `Screen.keyPressed`**：`ScreenMixin` 会拦截模组界面的 Esc
 *   并启动「上滑回游戏」动画，编辑草稿会被一起丢掉。
 * ⚠ 本界面**在** `isMarketScreen` 白名单里（2026-11-25 用户要求）：E 键走统一关闭流程**直接回游戏**
 *   （编辑草稿与这张未发送的照片一起放弃，与确认界面按 E 一致；保存中按 E 也安全 —— 保存线程
 *   检测到界面已关会丢弃结果）。Esc 仍由本界面自己处理（关子窗口 → 回确认界面），两者语义不同是刻意的。
 * ⚠ 纹理 / 画布 / 撤销栈只建一次（resize 的 init 只重算布局）；纹理销毁在 [removed]。
 */
class PhotoEditScreen(
    /** 确认界面纹理的像素副本（所有权转移给本界面，removed 负责 close） */
    private val sourceImage: NativeImage,
    /** 原始 JPEG 字节；取消时原样带回确认界面 */
    private val originalBytes: ByteArray,
    private val captureLocation: Triple<Int, Int, Int>?,
    /** 拍摄时间（epoch 毫秒；原样带回确认界面，存入相册时用） */
    private val capturedAt: Long,
    private val initialName: String,
    private val initialShareLocation: Boolean,
    /** 非 null = 从相册打开的编辑（编辑完回「相册模式的确认界面」，而不是拍照流程） */
    private val albumEntryId: java.util.UUID? = null,
    /** 署名者 uuid（原样带回确认界面；空 = 无主照片） */
    private val signatureUuid: String = "",
    /** 署名者名字快照（原样带回） */
    private val signatureName: String = "",
    /** 署名开关的当前状态（原样带回） */
    private val initialSignatureOn: Boolean = true,
) : Screen(Text.literal("")) {

    private enum class Tool { BRUSH, ERASER, STICKER }

    private var canvas: PhotoCanvas? = null
    private var texture: NativeImageBackedTexture? = null
    private var textureId: Identifier? = null
    private var stickers: List<LoadedSticker> = emptyList()

    private var disposed = false
    private var busy = false
    private var dirty = false
    private var lastUploadAt = 0L

    private var drawing = false
    private var lastSrcX = 0f
    private var lastSrcY = 0f
    private var modified = false
    /** 画笔 / 橡皮的笔尖指针是否正在生效（每帧 render 更新；自定义光标据此让位） */
    private var brushPointerActive = false

    // ── 形状绘制（2026-11-24）：Shift 直线 / Ctrl 圆 / Alt 椭圆 ──
    /** 0 = 普通画笔笔画；其它见 SHAPE_*。形状在**松手时**一次性落笔。 */
    private var shapeMode = 0
    private var shapeStartX = 0f
    private var shapeStartY = 0f
    private var shapeCurX = 0f
    private var shapeCurY = 0f

    private var tool = Tool.BRUSH
    private var colorIndex = DEFAULT_COLOR_INDEX
    /** 自定义颜色（0xRRGGBB）；null = 用 12 个预设里选中的那个 */
    private var customColor: Int? = null
    /**
     * 贴图当前大小（画布高的比例，默认 [DEFAULT_STICKER_RATIO]）。
     * 只由滚轮连续缩放 —— 工具栏的三档「粗细」按钮**只服务画笔 / 橡皮**，贴图模式下整组禁用。
     */
    private var stickerRatio = DEFAULT_STICKER_RATIO
    /** 贴图旋转角度（度，0..360）；Shift+滚轮调整，重新选贴图时归零 */
    private var stickerAngle = 0f
    /** 滚轮调大小 / Shift+滚轮转角度后，光标旁的读数（内容 + 显示到什么时候） */
    private var stickerReadout: String? = null
    private var stickerReadoutUntil = 0L
    private var stickerWindowOpen = false

    // ── 贴图窗口（2026-11-23 改 tab 版）：文件贴图 + 创造模式物品分类 ──
    /** 选中的贴图来源：文件贴图（现有 stickers）或创造模式物品 */
    private sealed interface StickerChoice {
        data class File(val index: Int) : StickerChoice
        data class Item(val stack: ItemStack) : StickerChoice
    }

    private var stickerChoice: StickerChoice? = null
    /** 选中物品的图标像素（离屏渲染一次，盖印 / 光标预览都用它；由本界面负责 close） */
    private var itemIconImage: NativeImage? = null
    /** 待渲染图标的物品（点击后下一帧 render 开头渲染，避免在事件回调里动 GL 状态） */
    private var pendingItemIcon: ItemStack? = null

    /** 创造分类 tab（首次打开贴图窗口时构建，空分类已过滤） */
    private var stickerTabs: List<PhotoStickerItems.Tab> = emptyList()
    private var stickerTabsReady = false
    /** 当前 tab：0 = 收藏夹，1 = 内置贴图，2.. = [stickerTabs] 的下标 + 2 */
    private var stickerTab = TAB_STICKERS
    /** tab 行的第一个可见 tab 下标（左右箭头翻页） */
    private var tabScroll = 0
    /** 分类 → 物品列表（懒加载缓存） */
    private val itemStacksCache = HashMap<Identifier, List<ItemStack>>()
    /** 内容区滚动的行号（物品多于一屏时） */
    private var itemScrollRow = 0
    /** 彩蛋：本次打开贴图窗口内「置灰的下一页箭头」被点的次数（关窗 / 重开清零；解锁后不再计） */
    private var secretArrowClicks = 0

    private val tabRects = ArrayList<IntArray>()
    /** 与 [tabRects] 对应：该格子里是第几个 tab（绝对下标） */
    private val tabRectIndexes = ArrayList<Int>()
    private var tabPrevRect = IntArray(4)
    private var tabNextRect = IntArray(4)
    private var tabRowY = 0
    private var tabStripX = 0
    private var tabStripW = 0
    private var stickerContentX = 0
    private var stickerContentY = 0

    // ── 收藏夹（2026-11-24）：右键贴图 → 格子中心的收藏按钮；收藏过的格子右上角小星标 ──
    /** 收藏夹里的一项：内置贴图（按当前 stickers 下标）或物品图标 */
    private sealed interface FavoriteEntry {
        data class File(val stickerIndex: Int) : FavoriteEntry
        data class Item(val stack: ItemStack) : FavoriteEntry
    }

    /** 右键贴图后收藏按钮指向的目标 */
    private sealed interface FavoriteTarget {
        data class File(val id: Identifier) : FavoriteTarget
        data class Item(val stack: ItemStack) : FavoriteTarget
    }

    private var favoriteMenuOpen = false
    private var favoriteMenuTarget: FavoriteTarget? = null
    private var favoriteMenuRect = IntArray(4)

    // ── 取色窗口（2026-11-23）：色相条 + 饱和度/明度方块，点哪里取哪里 ──
    private var colorPickerOpen = false
    private var pickerHue = 0f
    private var pickerSat = 1f
    private var pickerVal = 1f
    /** 0 = 没拖，1 = 拖 SV 方块，2 = 拖色相条 */
    private var pickerDragMode = 0
    private var svTextureId: Identifier? = null
    private var svTexture: NativeImageBackedTexture? = null
    /** 动态纹理的像素（改色相时原地重填再 upload；纹理销毁时一并回收） */
    private var svImage: NativeImage? = null
    private var colorPickerRect = IntArray(4)
    private var pickerSvRect = IntArray(4)
    private var pickerHueRect = IntArray(4)
    private var pickerPreviewRect = IntArray(4)
    private var moreColorsRect = IntArray(4)
    /** 调色盘图标是否存在（用户提供后自动用图标，没有就先画四色占位） */
    private var hasPaletteIcon = false

    private var errorText: Text? = null
    private var errorUntil = 0L

    /** 左下角的随机绘画技巧（每次新建编辑器抽一句；resize 不换句） */
    private var photoTip: String? = null

    /** 是否由编辑器把系统光标藏起来了（只恢复自己动过的状态，别替引擎猜） */
    private var cursorHiddenByUs = false

    /** 画笔 / 橡皮的粗细（图片像素，直径）；由工具栏的输入框直接控制 */
    private var customDiameter = DEFAULT_BRUSH_DIAMETER
    private var sizeField: TextFieldWidget? = null

    // 布局（init 每次 resize 重算）
    private var dialogX = 0
    private var dialogY = 0
    private var dialogW = 0
    private var dialogH = 0
    private var toolbarContentW = 0
    private var photoLeft = 0.0
    private var photoTop = 0.0
    private var photoW = 0.0
    private var photoH = 0.0
    private var row1Y = 0
    private var row2Y = 0
    private var sizeLabelX = 0
    private var sizeLabelW = 0
    private var sizeFieldRect = IntArray(4)
    private val toolRects = Array(3) { IntArray(4) }
    private val swatchRects = Array(PALETTE.size) { IntArray(4) }
    private val sizeRects = Array(3) { IntArray(4) }
    private var undoRect = IntArray(4)
    private var redoRect = IntArray(4)
    private var doneRect = IntArray(4)
    private var cancelRect = IntArray(4)
    private var stickerWindowRect = IntArray(4)
    private val stickerCells = ArrayList<IntArray>()
    /** 与 [stickerCells] 对应：该格子是当前内容里的第几项 */
    private val stickerCellIndexes = ArrayList<Int>()

    override fun init() {
        super.init()
        ensureCanvas()
        drawing = false
        // 随机绘画技巧：按语言加载 json；layout 之后按可用宽度挑选（只挑能完整放下的）
        client?.let { PhotoTips.load(it.resourceManager, it.options.language) }
        layout()
        pickPhotoTip()
        createSizeField()
    }

    /**
     * 选一条左下角技巧：只从**当前可用宽度能完整放下**的句子里随机抽
     *（用户 2026-11-24：宁可换一条也不截断）；resize 时当前这条放得下就保留。
     */
    private fun pickPhotoTip() {
        val prefix = Text.translatable("cobblemarket.photo.tip_prefix")
        val avail = (doneRect[0] - (dialogX + DIALOG_PAD_X) - 8).coerceAtLeast(0)
        val maxW = (avail - textRenderer.getWidth(prefix)).coerceAtLeast(0)
        val current = photoTip
        if (current != null && textRenderer.getWidth(current) <= maxW) return
        val all = PhotoTips.all()
        if (all.isEmpty()) {
            photoTip = null
            return
        }
        val fitting = all.filter { textRenderer.getWidth(it) <= maxW }
        photoTip = fitting.randomOrNull() ?: all.minByOrNull { textRenderer.getWidth(it) }
    }

    /** 画布 / 纹理 / 贴图只建一次；resize 反复 init 时直接复用。 */
    private fun ensureCanvas() {
        if (canvas != null) return
        val minecraft = client ?: return
        val working = runCatching {
            NativeImage(sourceImage.width, sourceImage.height, false).also { it.copyFrom(sourceImage) }
        }.getOrNull()
        if (working == null) {
            showError("cobblemarket.photo.apply_failed")
            return
        }
        val id = PhotoTextureIds.next("photo_edit")
        val newTexture = NativeImageBackedTexture(working)
        try {
            minecraft.textureManager.registerTexture(id, newTexture)
        } catch (e: Exception) {
            runCatching { newTexture.close() }
            CobbleMarketClient.LOGGER.warn("Failed to register photo editor texture", e)
            showError("cobblemarket.photo.apply_failed")
            return
        }
        textureId = id
        texture = newTexture
        canvas = PhotoCanvas(sourceImage, working)
        stickers = PhotoStickers.load(minecraft)
        // 收藏夹：客户端本地 json（懒加载一次）
        PhotoFavorites.load(minecraft)
        // 调色盘图标：用户提供后自动启用，没有就先画四色占位（资源包重载后重新进编辑器即可生效）
        hasPaletteIcon = runCatching {
            minecraft.resourceManager.getResource(MORE_COLORS_ICON).isPresent
        }.getOrDefault(false)
        // ⚠ 不默认选中任何贴图：打开窗口时不该出现「第一张已经被选中」的黄框（用户 2026-11-23 指出）
    }

    // ── 布局 ──

    private fun layout() {
        val cw = canvas?.width ?: sourceImage.width
        val ch = canvas?.height ?: sourceImage.height
        val aspect = cw.toDouble() / ch.coerceAtLeast(1)

        // 第一行内容的总宽（决定弹窗最小宽度）
        val sizeLabel = Text.translatable("cobblemarket.photo.size_label")
        sizeLabelW = textRenderer.getWidth(sizeLabel)
        val historyW = TOOL_BTN * 2 + TOOL_GAP
        // 12 个预设色块 + 间隔 + 「更多颜色」按钮（22×22，与工具按钮同款）
        val swatchTotal = PALETTE.size * SWATCH + (PALETTE.size - 1) * SWATCH_GAP +
            SWATCH_GAP + TOOL_BTN
        val sizesTotal = SIZE_BTN_W * 3 + SIZE_GAP * 2
        val toolsTotal = TOOL_BTN * 3 + TOOL_GAP * 2
        val inputW = sizeLabelW + SIZE_LABEL_GAP + SIZE_FIELD_W
        toolbarContentW = toolsTotal + GROUP_GAP + swatchTotal + GROUP_GAP + sizesTotal +
            GROUP_GAP + inputW + GROUP_GAP + historyW

        // 编辑器整体装进放大的弹窗背景（用户 2026-11-22 要求，不再压暗整个屏幕）
        val toolbarH = TOOLBAR_TOP_PAD + ROW1_H + ROW_GAP + ROW2_H + TOOLBAR_BOTTOM_PAD
        val maxDialogW = (width - DIALOG_SCREEN_MARGIN * 2).coerceAtLeast(1)
        val maxDialogH = (height - DIALOG_SCREEN_MARGIN * 2).coerceAtLeast(1)
        val innerMaxH = (maxDialogH - DIALOG_PAD_TOP - DIALOG_PAD_BOTTOM).coerceAtLeast(1)
        val photoAreaH = (innerMaxH - TITLE_BLOCK_H - TOOLBAR_GAP - toolbarH).coerceAtLeast(1)
        val photoWFromH = photoAreaH * aspect
        dialogW = min(
            maxDialogW.toDouble(),
            max(photoWFromH + DIALOG_PAD_X * 2, (toolbarContentW + DIALOG_PAD_X * 2).toDouble())
        ).toInt().coerceAtLeast(1)
        val innerW = (dialogW - DIALOG_PAD_X * 2).coerceAtLeast(1)
        photoW = min(
            min(innerW.toDouble(), photoWFromH),
            MAX_PHOTO_W.toDouble()
        ).coerceAtLeast(1.0)
        photoH = (photoW / aspect).coerceAtLeast(1.0)
        dialogH = (DIALOG_PAD_TOP + TITLE_BLOCK_H + photoH + TOOLBAR_GAP + toolbarH +
            DIALOG_PAD_BOTTOM).toInt()
        dialogX = (width - dialogW) / 2
        dialogY = (height - dialogH) / 2
        photoLeft = dialogX + (dialogW - photoW) / 2.0
        photoTop = (dialogY + DIALOG_PAD_TOP + TITLE_BLOCK_H).toDouble()
        row1Y = (photoTop + photoH + TOOLBAR_GAP + TOOLBAR_TOP_PAD).toInt()
        row2Y = row1Y + ROW1_H + ROW_GAP

        layoutToolbarRows(sizeLabelW)
        layoutStickerWindow()
        layoutColorPicker()
    }

    private fun layoutToolbarRows(labelW: Int) {
        var x = dialogX + (dialogW - toolbarContentW) / 2
        for (i in 0 until 3) {
            // 工具按钮 22×22，比文字行略高，垂直居中于第一行
            toolRects[i] = intArrayOf(x, row1Y + (ROW1_H - TOOL_BTN) / 2, TOOL_BTN, TOOL_BTN)
            x += TOOL_BTN + TOOL_GAP
        }
        x += GROUP_GAP - TOOL_GAP
        for (i in PALETTE.indices) {
            swatchRects[i] = intArrayOf(x, row1Y + (ROW1_H - SWATCH) / 2, SWATCH, SWATCH)
            x += SWATCH + SWATCH_GAP
        }
        // 「更多颜色」按钮：紧跟在 12 个预设后面（与工具按钮同款 22×22）
        moreColorsRect = intArrayOf(x, row1Y + (ROW1_H - TOOL_BTN) / 2, TOOL_BTN, TOOL_BTN)
        x += TOOL_BTN + SWATCH_GAP
        x += GROUP_GAP - SWATCH_GAP
        for (i in 0 until 3) {
            sizeRects[i] = intArrayOf(x, row1Y, SIZE_BTN_W, ROW1_H)
            x += SIZE_BTN_W + SIZE_GAP
        }
        x += GROUP_GAP - SIZE_GAP
        sizeLabelX = x
        x += labelW + SIZE_LABEL_GAP
        sizeFieldRect = intArrayOf(
            x, row1Y + (ROW1_H - SIZE_FIELD_H) / 2, SIZE_FIELD_W, SIZE_FIELD_H
        )
        x += SIZE_FIELD_W + GROUP_GAP
        undoRect = intArrayOf(x, row1Y + (ROW1_H - TOOL_BTN) / 2, TOOL_BTN, TOOL_BTN)
        x += TOOL_BTN + TOOL_GAP
        redoRect = intArrayOf(x, row1Y + (ROW1_H - TOOL_BTN) / 2, TOOL_BTN, TOOL_BTN)

        // 完成 / 取消：整组在弹窗内居中
        val actionsX = dialogX + dialogW / 2 - (ACTION_W * 2 + TOOL_GAP) / 2
        doneRect = intArrayOf(actionsX, row2Y, ACTION_W, ACTION_H)
        cancelRect = intArrayOf(actionsX + ACTION_W + TOOL_GAP, row2Y, ACTION_W, ACTION_H)
    }

    /**
     * 贴图窗口是**固定尺寸**（tab 行 + 分割线 + 9×5 网格）：不再按贴图数量伸缩，
     * 切 tab / 滚动只重算格子和 tab 位置（[layoutStickerTabs] / [layoutStickerCells]）。
     */
    private fun layoutStickerWindow() {
        val x = (photoLeft + (photoW - STICKER_WIN_W) / 2).toInt()
            .coerceIn(4, (width - STICKER_WIN_W - 4).coerceAtLeast(4))
        val y = (photoTop + (photoH - STICKER_WIN_H) / 2).toInt()
            .coerceAtLeast((photoTop + 4).toInt())
            .coerceAtMost((height - STICKER_WIN_H - 4).coerceAtLeast(4))
        stickerWindowRect = intArrayOf(x, y, STICKER_WIN_W, STICKER_WIN_H)
        tabRowY = y + STICKER_PAD
        tabStripX = x + STICKER_PAD + STICKER_ARROW + STICKER_ARROW_GAP
        tabStripW = STICKER_STRIP_W
        val arrowY = tabRowY + (STICKER_TAB_H - STICKER_ARROW) / 2
        tabPrevRect = intArrayOf(x + STICKER_PAD, arrowY, STICKER_ARROW, STICKER_ARROW)
        tabNextRect = intArrayOf(
            x + STICKER_WIN_W - STICKER_PAD - STICKER_ARROW, arrowY,
            STICKER_ARROW, STICKER_ARROW
        )
        stickerContentX = x + STICKER_PAD
        stickerContentY = y + STICKER_CONTENT_TOP
        layoutStickerTabs()
        layoutStickerCells()
    }

    /** tab 行：7 个固定槽位，只摆当前页里存在的 tab（左右箭头翻 [tabScroll]） */
    private fun layoutStickerTabs() {
        tabRects.clear()
        tabRectIndexes.clear()
        val total = totalStickerTabs()
        tabScroll = tabScroll.coerceIn(0, maxTabScroll())
        val slotW = STICKER_TAB + STICKER_TAB_GAP
        val allW = STICKER_TABS_VISIBLE * slotW - STICKER_TAB_GAP
        val startX = tabStripX + (tabStripW - allW) / 2
        for (slot in 0 until STICKER_TABS_VISIBLE) {
            val index = tabScroll + slot
            if (index >= total) break
            tabRects += intArrayOf(
                startX + slot * slotW, tabRowY, STICKER_TAB, STICKER_TAB
            )
            tabRectIndexes += index
        }
    }

    /** 内容格：只布局当前滚动窗口里的格子（9 列 × 5 行） */
    private fun layoutStickerCells() {
        stickerCells.clear()
        stickerCellIndexes.clear()
        val count = stickerContentCount()
        itemScrollRow = itemScrollRow.coerceIn(0, maxStickerScrollRow())
        val first = itemScrollRow * STICKER_COLS
        val last = min(count, first + STICKER_COLS * STICKER_ROWS)
        for (i in first until last) {
            val col = i % STICKER_COLS
            val row = i / STICKER_COLS - itemScrollRow
            stickerCells += intArrayOf(
                stickerContentX + col * (STICKER_CELL + STICKER_GAP),
                stickerContentY + row * (STICKER_CELL + STICKER_GAP),
                STICKER_CELL, STICKER_CELL
            )
            stickerCellIndexes += i
        }
        // 格子重排后把收藏按钮重新锚定到它的目标格（取消收藏 / 滚轮 / resize 都会走到这里）
        reanchorFavoriteMenu()
    }

    // ── 取色窗口（2026-11-23）：色相条 + 饱和度/明度方块 ──

    private fun layoutColorPicker() {
        val x = (photoLeft + (photoW - PICKER_W) / 2).toInt()
            .coerceIn(4, (width - PICKER_W - 4).coerceAtLeast(4))
        val y = (photoTop + (photoH - PICKER_H) / 2).toInt()
            .coerceAtLeast((photoTop + 4).toInt())
            .coerceAtMost((height - PICKER_H - 4).coerceAtLeast(4))
        colorPickerRect = intArrayOf(x, y, PICKER_W, PICKER_H)
        pickerSvRect = intArrayOf(x + PICKER_PAD, y + PICKER_PAD, PICKER_SV_W, PICKER_SV_H)
        pickerHueRect = intArrayOf(
            x + PICKER_PAD + PICKER_SV_W + PICKER_GAP, y + PICKER_PAD,
            PICKER_HUE_W, PICKER_SV_H
        )
        pickerPreviewRect = intArrayOf(
            x + PICKER_PAD, y + PICKER_PAD + PICKER_SV_H + PICKER_GAP,
            PICKER_SV_W + PICKER_GAP + PICKER_HUE_W, PICKER_PREVIEW_H
        )
    }

    /** 打开取色窗口：用当前画笔颜色初始化色相 / 饱和度 / 明度 */
    private fun openColorPicker() {
        if (colorPickerOpen || stickerWindowOpen) return
        val hsv = rgbToHsv(activeColor())
        pickerHue = hsv[0]
        pickerSat = hsv[1]
        pickerVal = hsv[2]
        ensureSvTexture()
        updateSvTexture()
        pickerDragMode = 0
        colorPickerOpen = true
        layoutColorPicker()
    }

    private fun closeColorPicker() {
        colorPickerOpen = false
        pickerDragMode = 0
        destroySvTexture()
    }

    // SV 方块用一张动态纹理画（比逐格 fill 平滑，也比几千个 quad 便宜）
    private fun ensureSvTexture() {
        if (svTexture != null) return
        val minecraft = client ?: return
        val id = PhotoTextureIds.next("photo_color_sv")
        val image = NativeImage(PICKER_SV_W, PICKER_SV_H, false)
        val texture = NativeImageBackedTexture(image)
        try {
            minecraft.textureManager.registerTexture(id, texture)
        } catch (e: Exception) {
            runCatching { texture.close() }
            CobbleMarketClient.LOGGER.warn("Failed to register color picker texture", e)
            return
        }
        svTextureId = id
        svTexture = texture
        svImage = image
    }

    private fun updateSvTexture() {
        val image = svImage ?: return
        fillSvImage(image, pickerHue)
        svTexture?.upload()
    }

    private fun destroySvTexture() {
        svTextureId?.let { id ->
            runCatching { client?.textureManager?.destroyTexture(id) }
        }
        svTextureId = null
        svTexture = null
        svImage = null
    }

    private fun fillSvImage(image: NativeImage, hue: Float) {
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

    /** 点 / 拖：把鼠标位置换算成颜色（[pickerDragMode] 决定改 SV 还是色相） */
    private fun updatePickerFromMouse(mouseX: Double, mouseY: Double) {
        when (pickerDragMode) {
            1 -> {
                val s = ((mouseX - pickerSvRect[0]) /
                    (pickerSvRect[2] - 1).coerceAtLeast(1)).toFloat()
                val v = (1.0 - (mouseY - pickerSvRect[1]) /
                    (pickerSvRect[3] - 1).coerceAtLeast(1)).toFloat()
                pickerSat = s.coerceIn(0f, 1f)
                pickerVal = v.coerceIn(0f, 1f)
            }
            2 -> {
                val h = ((mouseY - pickerHueRect[1]) /
                    (pickerHueRect[3] - 1).coerceAtLeast(1)).toFloat()
                pickerHue = h.coerceIn(0f, 1f)
                updateSvTexture()
            }
            else -> return
        }
        // 点选即生效：直接改画笔颜色，窗口保持打开方便微调
        customColor = hsvToRgb(pickerHue, pickerSat, pickerVal)
    }

    private fun drawColorPicker(context: DrawContext, mouseX: Int, mouseY: Int) {
        val r = colorPickerRect
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
            0, DIALOG_BACKGROUND_TEX_H
        )
        // 饱和度 × 明度方块（动态纹理，1:1 绘制）
        svTextureId?.let { id ->
            context.drawTexture(
                id, pickerSvRect[0], pickerSvRect[1], 0f, 0f,
                pickerSvRect[2], pickerSvRect[3], pickerSvRect[2], pickerSvRect[3]
            )
        }
        context.drawBorder(
            pickerSvRect[0] - 1, pickerSvRect[1] - 1,
            pickerSvRect[2] + 2, pickerSvRect[3] + 2, 0xFF808080.toInt()
        )
        // 色相条：逐行填色（84 行，便宜且平滑）
        val hue = pickerHueRect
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
        // 当前颜色预览
        val p = pickerPreviewRect
        context.fill(p[0], p[1], p[0] + p[2], p[1] + p[3], 0xFF000000.toInt() or activeColor())
        context.drawBorder(p[0] - 1, p[1] - 1, p[2] + 2, p[3] + 2, 0xFF808080.toInt())
        // SV 选点标记（阴影 + 白色圆环）
        val sx = pickerSvRect[0] + (pickerSat * (pickerSvRect[2] - 1)).roundToInt()
        val sy = pickerSvRect[1] + ((1f - pickerVal) * (pickerSvRect[3] - 1)).roundToInt()
        drawRing(context, sx + 1f, sy + 1f, 3.5f, 1f, 0xB0000000.toInt())
        drawRing(context, sx.toFloat(), sy.toFloat(), 3.5f, 1f, 0xFFFFFFFF.toInt())
        // 色相滑块：右指三角（竖着、一个角朝右），盖在色相条左缘；本身可抓取拖动
        val hy = hue[1] + (pickerHue * (hue[3] - 1)).roundToInt()
        fillRightTriangle(context, hue[0] - 10, hue[0], hy, 5, 0xFF000000.toInt())
        fillRightTriangle(context, hue[0] - 9, hue[0] - 1, hy, 4, 0xFFFFFFFF.toInt())
    }

    /** 右指三角（竖向，一个角朝右）：逐行填充，用来画色相滑块 */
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

    /** 色相条的命中区：把左侧滑块三角也算进去（用户 2026-11-23 反馈滑块抓不住） */
    private fun inPickerHueHit(mouseX: Double, mouseY: Double): Boolean {
        val hue = pickerHueRect
        return mouseX >= hue[0] - 12 && mouseX < hue[0] + hue[2] &&
            mouseY >= hue[1] - 5 && mouseY < hue[1] + hue[3] + 5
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

    // ── 贴图窗口：tab / 内容数据 ──

    /** 固定两枚（收藏夹 + 内置贴图）+ 创造分类 +（解锁后的）隐藏「玩家头颅」tab */
    private fun totalStickerTabs(): Int =
        2 + stickerTabs.size + if (ClientConfig.photoSecretTabUnlocked) 1 else 0

    /** 彩蛋 tab 的下标（固定在所有创造分类之后；未解锁时不计入总数） */
    private fun secretTabIndex(): Int = 2 + stickerTabs.size

    private fun maxTabScroll(): Int =
        max(0, totalStickerTabs() - STICKER_TABS_VISIBLE)

    /** 当前 tab 的内容数量（收藏夹 / 内置贴图 / 分类物品） */
    private fun stickerContentCount(): Int = when (stickerTab) {
        TAB_FAVORITES -> currentFavorites().size
        TAB_STICKERS -> stickers.size
        else -> currentItemStacks().size
    }

    /** 收藏夹当前内容：内置贴图按 id 找回当前已加载的下标；物品按保存顺序 */
    private fun currentFavorites(): List<FavoriteEntry> {
        val out = ArrayList<FavoriteEntry>()
        for (id in PhotoFavorites.fileIds()) {
            val index = stickers.indexOfFirst { it.id == id }
            if (index >= 0) out += FavoriteEntry.File(index)
        }
        PhotoFavorites.itemStacks().forEach { out += FavoriteEntry.Item(it) }
        return out
    }

    /** 物品格的悬停提示：彩蛋头颅在物品名下方逐行追加上身份说明，其余照旧只显示物品名 */
    private fun itemHoverTip(stack: ItemStack): Text {
        val labels = PhotoHeadStickers.labelsFor(stack)
        if (labels.isEmpty()) return stack.name
        val text = Text.empty().append(stack.name)
        for (key in labels) text.append("\n").append(Text.translatable(key))
        return text
    }

    /** 选中一件物品当贴图（懒渲染图标；同一物品 + 组件不重复渲染） */
    private fun selectItemSticker(stack: ItemStack) {
        val old = (stickerChoice as? StickerChoice.Item)?.stack
        stickerChoice = StickerChoice.Item(stack)
        if (itemIconImage == null || old == null ||
            !ItemStack.areItemsAndComponentsEqual(old, stack)
        ) {
            pendingItemIcon = stack
        }
    }

    /** 内容总行数 / 最多可滚动到第几行 */
    private fun stickerContentRows(): Int =
        (stickerContentCount() + STICKER_COLS - 1) / STICKER_COLS

    private fun maxStickerScrollRow(): Int = max(0, stickerContentRows() - STICKER_ROWS)

    private fun currentItemStacks(): List<ItemStack> {
        // 彩蛋 tab：一组玩家头颅（与创造物品走同一条物品贴图管线）
        if (ClientConfig.photoSecretTabUnlocked && stickerTab == secretTabIndex()) {
            val minecraft = client ?: return emptyList()
            return PhotoHeadStickers.stacks(minecraft)
        }
        if (stickerTab < 2) return emptyList()
        val tab = stickerTabs.getOrNull(stickerTab - 2) ?: return emptyList()
        return itemStacksCache.getOrPut(tab.id) { PhotoStickerItems.stacks(tab.id) }
    }

    /** 第一次打开贴图窗口时构建创造分类（客户端本地构建，可能几十毫秒；只做一次） */
    private fun ensureStickerTabs() {
        if (stickerTabsReady) return
        stickerTabsReady = true
        val minecraft = client ?: return
        stickerTabs = runCatching { PhotoStickerItems.tabs(minecraft) }.getOrElse {
            CobbleMarketClient.LOGGER.warn("Failed to build photo sticker item tabs", it)
            emptyList()
        }
    }

    /** 保证当前选中的 tab 在可见页里（打开窗口 / 切 tab 时用） */
    private fun ensureStickerTabVisible() {
        if (stickerTab < 0 || stickerTab >= totalStickerTabs()) stickerTab = TAB_STICKERS
        if (stickerTab < tabScroll) {
            tabScroll = stickerTab
        } else if (stickerTab >= tabScroll + STICKER_TABS_VISIBLE) {
            tabScroll = stickerTab - STICKER_TABS_VISIBLE + 1
        }
        tabScroll = tabScroll.coerceIn(0, maxTabScroll())
    }

    /** 打开贴图窗口；一个贴图来源都没有时返回 false */
    private fun openStickerWindow(): Boolean {
        ensureStickerTabs()
        if (stickers.isEmpty() && stickerTabs.isEmpty()) return false
        // 每次打开都回到默认页（内置贴图），不记住上次的分类 / 收藏夹 ——
        // 否则重开时会停在上次的页、还带着上次的高亮，看起来像"默认又选中了一个"
        stickerTab = TAB_STICKERS
        tabScroll = 0
        ensureStickerTabVisible()
        itemScrollRow = 0
        secretArrowClicks = 0
        layoutStickerWindow()
        stickerWindowOpen = true
        return true
    }

    private fun closeStickerWindow() {
        stickerWindowOpen = false
        favoriteMenuOpen = false
        favoriteMenuTarget = null
        secretArrowClicks = 0
        ScrollBar.shared.cancel()
    }

    // ── 彩蛋：隐藏 tab「玩家头颅」（2026-11-25）──

    /**
     * 点一次置灰的下一页箭头：成功音效（音量按次数递增），第 3 次解锁「玩家头颅」tab 并永久保存。
     * ⚠ 计数只在本次打开贴图窗口内有效（[openStickerWindow] / [closeStickerWindow] 都会清零）。
     */
    private fun onSecretArrowClicked() {
        secretArrowClicks++
        // 第一次点就开始解析头颅皮肤（几百毫秒），真正解锁时通常已就绪
        client?.let { PhotoHeadStickers.stacks(it) }
        playSecretClickSound(secretArrowClicks)
        if (secretArrowClicks < SECRET_CLICKS_TO_UNLOCK) return
        secretArrowClicks = 0
        ClientConfig.setPhotoSecretTabUnlocked(true)
        // 揭示：直接选中新 tab（总 tab 数 +1，ensureStickerTabVisible 会把它翻进可见页）
        stickerTab = secretTabIndex()
        ensureStickerTabVisible()
        itemScrollRow = 0
        layoutStickerWindow()
    }

    /**
     * **取消**贴图窗口（点窗口外 / Esc / 右键非格子）：
     * 还没选中任何贴图就退回画笔 —— 否则窗口关了、贴图按钮还亮着，点照片又会弹窗，像死循环
     *（用户 2026-11-25 报）。已经选过贴图则保留贴图工具，方便继续盖章。
     */
    private fun cancelStickerWindow() {
        closeStickerWindow()
        if (currentStickerImage() == null && tool == Tool.STICKER) setTool(Tool.BRUSH)
    }

    // ── 收藏夹右键菜单（2026-11-24）：右键格子 → 格子中心的收藏按钮 ──

    /**
     * 右键内容格：在该格**中心**打开收藏按钮；再次右键同一贴图 = 收起（用户 2026-11-25 要求），
     * 右键另一个贴图则把按钮移过去；不在格子上返回 false（调用方按原逻辑关窗）。
     * ⚠ 按钮固定在格子内：原来放在鼠标旁，右键图标右侧时按钮落在格子外，还没移过去就
     *   被「离开格子自动收起」判定消失了（用户 2026-11-25 报）。
     */
    private fun openFavoriteMenuAt(mouseX: Double, mouseY: Double): Boolean {
        val cellIndex = stickerCells.indexOfFirst { inRect(it, mouseX, mouseY) }
        if (cellIndex < 0) return false
        val contentIndex = stickerCellIndexes.getOrNull(cellIndex) ?: return false
        val target = favoriteTargetAt(contentIndex) ?: return false
        // 再次右键同一个贴图 = 收起按钮（右键另一个贴图则把按钮移过去）
        if (favoriteMenuOpen && sameFavoriteTarget(target, favoriteMenuTarget)) {
            favoriteMenuOpen = false
            favoriteMenuTarget = null
            return true
        }
        favoriteMenuTarget = target
        favoriteMenuOpen = true
        placeFavoriteButtonOn(stickerCells[cellIndex])
        return true
    }

    /** 把收藏按钮居中放进指定格子 */
    private fun placeFavoriteButtonOn(cell: IntArray) {
        val size = FAVORITE_MENU_SIZE
        favoriteMenuRect = intArrayOf(
            cell[0] + (cell[2] - size) / 2,
            cell[1] + (cell[3] - size) / 2,
            size, size
        )
    }

    /**
     * 格子重排后重新锚定收藏按钮：目标还在当前页面 → 跟到它那一格；
     * 目标已不在（收藏夹里刚取消收藏 / 滚出可视区）→ 收起。
     * ⚠ 不重锚会残留在旧坐标：再点一下就是把刚取消的贴图加回来（用户 2026-11-25 报）。
     */
    private fun reanchorFavoriteMenu() {
        if (!favoriteMenuOpen) return
        val cellIndex = stickerCells.indices.firstOrNull { i ->
            sameFavoriteTarget(favoriteTargetAt(stickerCellIndexes[i]), favoriteMenuTarget)
        }
        if (cellIndex == null) {
            favoriteMenuOpen = false
            favoriteMenuTarget = null
            return
        }
        placeFavoriteButtonOn(stickerCells[cellIndex])
    }

    /** 当前格子对应的收藏目标（内置贴图按 id；物品按 物品 + 组件） */
    private fun favoriteTargetAt(contentIndex: Int): FavoriteTarget? = when (stickerTab) {
        TAB_STICKERS -> stickers.getOrNull(contentIndex)?.let { FavoriteTarget.File(it.id) }
        TAB_FAVORITES -> when (val entry = currentFavorites().getOrNull(contentIndex)) {
            is FavoriteEntry.File -> stickers.getOrNull(entry.stickerIndex)
                ?.let { FavoriteTarget.File(it.id) }
            is FavoriteEntry.Item -> FavoriteTarget.Item(entry.stack)
            null -> null
        }
        else -> currentItemStacks().getOrNull(contentIndex)?.let { FavoriteTarget.Item(it) }
    }

    /** 点收藏按钮：切换收藏并保存；收藏夹页内容可能少一项，重排格子 */
    private fun toggleFavoriteTarget() {
        val minecraft = client ?: return
        when (val target = favoriteMenuTarget) {
            is FavoriteTarget.File -> PhotoFavorites.toggleFile(minecraft, target.id)
            is FavoriteTarget.Item -> PhotoFavorites.toggleItem(minecraft, target.stack)
            null -> return
        }
        playButtonClickSound()
        layoutStickerWindow()
    }

    /** 收藏按钮的选中态：目标当前是否已收藏 */
    private fun isFavoriteTargetActive(): Boolean = when (val target = favoriteMenuTarget) {
        is FavoriteTarget.File -> PhotoFavorites.isFileFavorite(target.id)
        is FavoriteTarget.Item -> PhotoFavorites.isItemFavorite(target.stack)
        null -> false
    }

    /** 两个收藏目标是否指向同一个贴图 / 物品（悬停判定用） */
    private fun sameFavoriteTarget(a: FavoriteTarget?, b: FavoriteTarget?): Boolean = when {
        a is FavoriteTarget.File && b is FavoriteTarget.File -> a.id == b.id
        a is FavoriteTarget.Item && b is FavoriteTarget.Item ->
            ItemStack.areItemsAndComponentsEqual(a.stack, b.stack)
        else -> false
    }

    private fun selectStickerTab(tab: Int) {
        if (tab == stickerTab) return
        stickerTab = tab
        itemScrollRow = 0
        ensureStickerTabVisible()
        layoutStickerWindow()
    }

    /** 点内容格：选中该贴图 / 物品，关窗并切到贴图工具（与改版前一致） */
    private fun applyStickerClick(index: Int) {
        when {
            stickerTab == TAB_STICKERS -> {
                val sticker = stickers.getOrNull(index) ?: return
                stickerChoice = StickerChoice.File(index)
            }
            stickerTab == TAB_FAVORITES -> {
                when (val entry = currentFavorites().getOrNull(index)) {
                    is FavoriteEntry.File -> {
                        stickers.getOrNull(entry.stickerIndex) ?: return
                        stickerChoice = StickerChoice.File(entry.stickerIndex)
                    }
                    is FavoriteEntry.Item -> selectItemSticker(entry.stack)
                    null -> return
                }
            }
            stickerTab >= 2 -> {
                val stack = currentItemStacks().getOrNull(index) ?: return
                selectItemSticker(stack)
            }
            else -> return
        }
        // 每次重新选贴图都回到默认大小 + 角度归零，不继承上一张的大小 / 朝向
        stickerRatio = DEFAULT_STICKER_RATIO
        stickerAngle = 0f
        stickerReadout = null
        stickerReadoutUntil = 0L
        setTool(Tool.STICKER)
        closeStickerWindow()
        playButtonClickSound()
    }

    /** 当前选中贴图的像素（文件贴图 / 物品图标） */
    private fun currentStickerImage(): NativeImage? = when (val choice = stickerChoice) {
        is StickerChoice.File -> stickers.getOrNull(choice.index)?.image
        is StickerChoice.Item -> itemIconImage
        null -> null
    }

    /** 粗细输入框：数字（图片像素，1-64），在 resize 时保留已输入的值 */
    private fun createSizeField() {
        val previous = sizeField?.text
        val initial = (previous ?: customDiameter.toString()).toIntOrNull()
            ?.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER) ?: customDiameter
        customDiameter = initial
        val field = TextFieldWidget(
            textRenderer,
            sizeFieldRect[0], sizeFieldRect[1], sizeFieldRect[2], sizeFieldRect[3],
            Text.literal("")
        )
        field.setMaxLength(2)
        field.setTextPredicate { text -> text.length <= 2 && text.all { it.isDigit() } }
        field.setPlaceholder(Text.literal("px"))
        field.text = initial.toString()
        field.setChangedListener { text ->
            val value = text.toIntOrNull() ?: return@setChangedListener
            customDiameter = value.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)
        }
        // 「粗细」输入框只服务画笔 / 橡皮：贴图模式下禁用
        val enabled = tool != Tool.STICKER
        field.active = enabled
        field.setEditable(enabled)
        sizeField = field
        addDrawableChild(field)
        setFocused(null)
    }

    /** 失焦时把空值 / 越界值规范回合法数字 */
    private fun normalizeSizeField() {
        val field = sizeField ?: return
        val value = field.text.toIntOrNull()?.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)
            ?: customDiameter
        customDiameter = value
        if (field.text != value.toString()) field.text = value.toString()
    }

    private fun blurSizeField() {
        normalizeSizeField()
        sizeField?.setFocused(false)
        setFocused(null)
    }

    // ── 渲染 ──

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) = Unit

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        // 彩蛋头颅：皮肤就绪后离屏渲染一次缓存图标（重开窗口 / 切语言都不必再等皮肤）
        client?.let { PhotoHeadStickers.tick(it) }
        // 刚选中的物品图标：在画任何界面之前离屏渲染好（会短暂改 GL 状态，画完自己恢复）
        renderPendingItemIcon()
        // 每帧兜底刷新画布纹理（拖动期间的节流上传）
        maybeUpload(false)

        // 画笔 / 橡皮悬停在照片上时，藏掉系统箭头，改画工具图标 + 粗细光圈
        val showBrushCursor = !busy && !stickerWindowOpen && !colorPickerOpen &&
            (tool == Tool.BRUSH || tool == Tool.ERASER) && insidePhoto(mouseX, mouseY)
        brushPointerActive = showBrushCursor
        updateBrushCursor(showBrushCursor)

        // 整个编辑器装进放大的弹窗背景（与确认界面同一张九宫格图），不再压暗全屏
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, dialogX, dialogY, dialogW, dialogH,
            0, DIALOG_BACKGROUND_TEX_H
        )

        // 标题：弹窗内居中（右上角的操作提示已按用户要求去掉）
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.photo.editor_title").formatted(Formatting.GOLD),
            dialogX + dialogW / 2, dialogY + DIALOG_PAD_TOP, 0xFFFFFF
        )

        drawPhoto(context)
        // 形状拖动的 1px 预览线（直线 / 圆 / 椭圆），松手才按画笔粗细真正落笔
        drawShapePreview(context)
        drawToolbar(context, mouseX, mouseY)
        // 粗细输入框（由 Screen 画；放在工具栏之后保证压在背景上）
        super.render(context, mouseX, mouseY, delta)
        // 贴图模式下「粗细」输入框禁用置灰（与三档按钮同一套口径）
        if (tool == Tool.STICKER) {
            context.fill(
                sizeFieldRect[0], sizeFieldRect[1],
                sizeFieldRect[0] + sizeFieldRect[2], sizeFieldRect[1] + sizeFieldRect[3],
                0x66000000
            )
        }
        if (tool != Tool.STICKER && !stickerWindowOpen && hoveringSizeInput(mouseX, mouseY)) {
            drawTip(
                context,
                Text.translatable("cobblemarket.photo.size_tip"),
                mouseX, mouseY
            )
        }
        if (stickerWindowOpen) drawStickerWindow(context, mouseX, mouseY)
        if (colorPickerOpen) drawColorPicker(context, mouseX, mouseY)
        if (!stickerWindowOpen && !colorPickerOpen) drawCursorPreview(context, mouseX, mouseY)
    }

    private fun drawPhoto(context: DrawContext) {
        val id = textureId ?: return
        val c = canvas ?: return
        // 边框（照片外缘一圈浅白，避免暗背景上找不到边界）
        context.drawBorder(
            photoLeft.toInt() - 1, photoTop.toInt() - 1,
            photoW.toInt() + 2, photoH.toInt() + 2, 0xFF606060.toInt()
        )
        context.matrices.push()
        context.matrices.translate(photoLeft, photoTop, 0.0)
        context.matrices.scale((photoW / c.width).toFloat(), (photoH / c.height).toFloat(), 1f)
        context.drawTexture(id, 0, 0, 0f, 0f, c.width, c.height, c.width, c.height)
        context.matrices.pop()
    }

    private fun drawToolbar(context: DrawContext, mouseX: Int, mouseY: Int) {
        val hover = !busy

        // 第一行：工具（纯图标 22×22）/ 色板 / 粗细 / 撤销
        for (i in 0 until 3) {
            val hovered = hover && inRect(toolRects[i], mouseX, mouseY)
            drawToolButton(
                context, toolRects[i], TOOL_ICONS[i], TOOL_KEYS[i],
                selected = toolIndex() == i, hovered = hovered,
                mouseX = mouseX, mouseY = mouseY
            )
        }
        for (i in PALETTE.indices) {
            val r = swatchRects[i]
            context.fill(r[0], r[1], r[0] + r[2], r[1] + r[3], 0xFF000000.toInt() or PALETTE[i])
            // 选了自定义颜色时预设都不高亮（再点任意预设即回到预设色）
            val selected = customColor == null && i == colorIndex
            val hovered = hover && inRect(r, mouseX, mouseY)
            if (selected) {
                context.drawBorder(r[0] - 1, r[1] - 1, r[2] + 2, r[3] + 2, 0xFFFFFFFF.toInt())
            } else if (hovered) {
                context.drawBorder(r[0] - 1, r[1] - 1, r[2] + 2, r[3] + 2, 0xFFAAAAAA.toInt())
            }
        }
        // 「更多颜色」按钮：与工具按钮同款（普通 / 悬停 / 选中三态），取色窗口开着时是选中态。
        // ⚠ 不弹悬停提示（用户 2026-11-23 要求）。
        run {
            val r = moreColorsRect
            val hovered = hover && inRect(r, mouseX, mouseY)
            val selected = colorPickerOpen
            drawNineSlice(
                context, BUTTON_TEXTURE, r[0], r[1], r[2], r[3],
                if (selected) 2 else if (hovered) 1 else 0, BUTTON_TEX_H
            )
            val iconSize = r[2] - 4
            if (hasPaletteIcon) {
                drawTextureIcon(context, MORE_COLORS_ICON, r, iconSize)
            } else {
                // 图标缺失时的兜底：四色渐变（缩在按钮里）
                val half = iconSize / 2
                val ix = r[0] + (r[2] - iconSize) / 2
                val iy = r[1] + (r[3] - iconSize) / 2
                context.fill(ix, iy, ix + half, iy + half, 0xFFFF4040.toInt())
                context.fill(ix + half, iy, ix + iconSize, iy + half, 0xFFFFE040.toInt())
                context.fill(ix, iy + half, ix + half, iy + iconSize, 0xFF40C040.toInt())
                context.fill(
                    ix + half, iy + half, ix + iconSize, iy + iconSize,
                    0xFF4080FF.toInt()
                )
            }
        }
        // 「粗细」三档 + 标签 + 输入框只服务画笔 / 橡皮；贴图模式下整组**禁用置灰**
        // （贴图大小只由滚轮调，2026-11-24 用户拍板）
        val sizeControlsEnabled = tool != Tool.STICKER
        for (i in 0 until 3) {
            val r = sizeRects[i]
            val hovered = sizeControlsEnabled && hover && inRect(r, mouseX, mouseY)
            val selected = sizeControlsEnabled && customDiameter == PRESET_DIAMETERS[i]
            drawNineSlice(
                context, BUTTON_TEXTURE, r[0], r[1], r[2], r[3],
                if (selected) 2 else if (hovered) 1 else 0, BUTTON_TEX_H
            )
            // 用一条横线表示粗细：线越粗，笔刷越大（白点在浅色按钮上看不清）
            val lineH = SIZE_LINE_HEIGHTS[i]
            val cx = r[0] + r[2] / 2
            val cy = r[1] + r[3] / 2
            val lineColor = if (selected) 0xFFFFFFFF.toInt() else 0xFF404040.toInt()
            context.fill(
                cx - SIZE_LINE_W / 2, cy - lineH / 2,
                cx - SIZE_LINE_W / 2 + SIZE_LINE_W, cy - lineH / 2 + lineH,
                lineColor
            )
            if (!sizeControlsEnabled) {
                context.fill(r[0], r[1], r[0] + r[2], r[1] + r[3], 0x66000000)
            }
            if (hovered) {
                drawTip(
                    context,
                    Text.translatable(SIZE_KEYS[i]),
                    mouseX, mouseY
                )
            }
        }
        // 粗细输入框的标签（输入框本身由 super.render 画）
        context.drawTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.photo.size_label"),
            sizeLabelX, row1Y + (ROW1_H - textRenderer.fontHeight) / 2,
            if (sizeControlsEnabled) 0xFFFFFF else 0xA0A0A0
        )
        // 撤销 / 重做：两个图标按钮（空栈时置灰、不响应）
        val undoEnabled = canvas?.canUndo == true && !busy
        val redoEnabled = canvas?.canRedo == true && !busy
        drawHistoryButton(
            context, undoRect, HISTORY_ICONS[0], "cobblemarket.photo.undo",
            undoEnabled, hover && undoEnabled && inRect(undoRect, mouseX, mouseY), mouseX, mouseY
        )
        drawHistoryButton(
            context, redoRect, HISTORY_ICONS[1], "cobblemarket.photo.redo",
            redoEnabled, hover && redoEnabled && inRect(redoRect, mouseX, mouseY), mouseX, mouseY
        )

        // 第二行：状态 + 完成 / 取消
        val status = when {
            busy -> Text.translatable("cobblemarket.photo.processing").formatted(Formatting.GOLD)
            errorText != null && System.currentTimeMillis() < errorUntil ->
                errorText!!.copy().formatted(Formatting.RED)
            else -> null
        }
        if (status != null) {
            context.drawTextWithShadow(
                textRenderer, status,
                dialogX + DIALOG_PAD_X, row2Y + (ROW2_H - textRenderer.fontHeight) / 2, 0xFFFFFF
            )
        } else {
            // 左下角随机绘画技巧（灰字；状态提示优先，处理中 / 报错时先让位）。
            // ⚠ 只显示能**完整放下**的：宁可这次不显示，也不截断半句（用户 2026-11-24 要求）
            photoTip?.let { tip ->
                val line = Text.empty()
                    .append(Text.translatable("cobblemarket.photo.tip_prefix"))
                    .append(Text.literal(tip))
                val avail = doneRect[0] - (dialogX + DIALOG_PAD_X) - 8
                if (textRenderer.getWidth(line) <= avail) {
                    context.drawTextWithShadow(
                        textRenderer, line,
                        dialogX + DIALOG_PAD_X, row2Y + (ROW2_H - textRenderer.fontHeight) / 2,
                        0xAAAAAA
                    )
                }
            }
        }
        drawTextButton(
            context, doneRect, Text.translatable("cobblemarket.photo.done"),
            selected = false, hovered = hover && inRect(doneRect, mouseX, mouseY), enabled = hover
        )
        drawTextButton(
            context, cancelRect, Text.translatable("cobblemarket.photo.cancel"),
            selected = false, hovered = hover && inRect(cancelRect, mouseX, mouseY)
        )
    }

    private fun toolIndex(): Int = when (tool) {
        Tool.BRUSH -> 0
        Tool.ERASER -> 1
        Tool.STICKER -> 2
    }

    private fun drawTextButton(
        context: DrawContext,
        rect: IntArray,
        text: Text,
        selected: Boolean,
        hovered: Boolean,
        enabled: Boolean = true,
    ) {
        val state = when {
            selected -> 2
            hovered -> 1
            else -> 0
        }
        drawNineSlice(context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3], state, BUTTON_TEX_H)
        context.drawCenteredTextWithShadow(
            textRenderer, text,
            rect[0] + rect[2] / 2, rect[1] + (rect[3] - textRenderer.fontHeight) / 2 + 1,
            if (enabled) 0xFFFFFF else 0xAAAAAA
        )
    }

    /** 撤销 / 重做图标按钮（22×22；空栈时变淡且不响应） */
    private fun drawHistoryButton(
        context: DrawContext,
        rect: IntArray,
        icon: Identifier,
        tipKey: String,
        enabled: Boolean,
        hovered: Boolean,
        mouseX: Int,
        mouseY: Int,
    ) {
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered && enabled) 1 else 0, BUTTON_TEX_H
        )
        val iconSize = rect[2] - 4
        val scale = iconSize / TOOL_ICON_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            rect[0] + (rect[2] - iconSize) / 2.0,
            rect[1] + (rect[3] - iconSize) / 2.0,
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            icon, 0, 0, 0f, 0f,
            TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX
        )
        context.matrices.pop()
        // 置灰：与 TextureButton / NineSliceButton 的 dimmed 同款半透明黑遮罩
        // （setShaderColor 那套在这个界面的批次里不显形，别再用）
        if (!enabled) {
            context.fill(rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3], 0x66000000)
        }
        if (hovered && enabled) {
            drawTip(context, Text.translatable(tipKey), mouseX, mouseY)
        }
    }

    /** 方形图标工具按钮（22×22，三段态：普通 / 悬停 / 选中；悬停显示文字提示） */
    private fun drawToolButton(
        context: DrawContext,
        rect: IntArray,
        icon: Identifier,
        tipKey: String,
        selected: Boolean,
        hovered: Boolean,
        mouseX: Int,
        mouseY: Int,
    ) {
        val state = when {
            selected -> 2
            hovered -> 1
            else -> 0
        }
        drawNineSlice(context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3], state, BUTTON_TEX_H)
        val iconSize = rect[2] - 4
        val scale = iconSize / TOOL_ICON_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            rect[0] + (rect[2] - iconSize) / 2.0,
            rect[1] + (rect[3] - iconSize) / 2.0,
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            icon, 0, 0, 0f, 0f,
            TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX
        )
        context.matrices.pop()
        if (hovered) {
            drawTip(context, Text.translatable(tipKey), mouseX, mouseY)
        }
    }

    /** 刚选中的物品图标：下一帧 render 开头离屏渲染（失败则退回画笔并提示） */
    private fun renderPendingItemIcon() {
        val stack = pendingItemIcon ?: return
        pendingItemIcon = null
        val minecraft = client ?: return
        // 彩蛋头颅：图标由 PhotoHeadStickers 缓存（等皮肤就绪后离屏渲染一次），盖章直接拷贝缓存 ——
        // 现场 drawItem 会受皮肤提供器 15 秒缓存过期的影响（重开窗口 / 切语言后截到默认皮肤）
        if (PhotoHeadStickers.isPhotoHead(stack)) {
            val icon = PhotoHeadStickers.iconImage(stack)
            if (icon != null) {
                itemIconImage?.close()
                itemIconImage = NativeImage(icon.width, icon.height, false).also { it.copyFrom(icon) }
                return
            }
            if (!PhotoHeadStickers.iconsSettled()) {
                // 图标还在等皮肤 / 离屏渲染：先清掉上一张的图标，就绪后若仍选中就重排一次
                itemIconImage?.close()
                itemIconImage = null
                PhotoHeadStickers.whenIconsSettled {
                    if ((stickerChoice as? StickerChoice.Item)?.stack === stack) {
                        pendingItemIcon = stack
                    }
                }
                return
            }
            // 图标最终没拿到（离屏渲染失败）：退回下面的即时渲染
        }
        val image = runCatching { PhotoStickerItems.renderIcon(minecraft, stack) }.getOrNull()
        if (image == null) {
            CobbleMarketClient.LOGGER.warn("Failed to build item sticker icon: {}", stack.item)
            itemIconImage?.close()
            itemIconImage = null
            val current = (stickerChoice as? StickerChoice.Item)?.stack
            if (current != null && ItemStack.areItemsAndComponentsEqual(current, stack)) {
                stickerChoice = null
                if (tool == Tool.STICKER) setTool(Tool.BRUSH)
            }
            showError("cobblemarket.photo.apply_failed")
            playFailSound()
            return
        }
        itemIconImage?.close()
        itemIconImage = image
    }

    /**
     * 贴图窗口：第一排 tab（两边箭头翻页 + 贴图 / 创造分类），下方分割线 + 9×5 内容网格，
     * 物品多于一屏时右侧画可拖动滚动条（[ScrollBar.shared]）。
     */
    private fun drawStickerWindow(context: DrawContext, mouseX: Int, mouseY: Int) {
        val r = stickerWindowRect
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, r[0], r[1], r[2], r[3],
            0, DIALOG_BACKGROUND_TEX_H
        )
        var tip: Text? = null

        // 两边箭头：翻 tab 行（到头置灰）
        val prevEnabled = tabScroll > 0
        val nextEnabled = tabScroll < maxTabScroll()
        drawHistoryButton(
            context, tabPrevRect, PREV_ARROW_ICON, "cobblemarket.gui.prev",
            prevEnabled, prevEnabled && inRect(tabPrevRect, mouseX, mouseY), mouseX, mouseY
        )
        drawHistoryButton(
            context, tabNextRect, NEXT_ARROW_ICON, "cobblemarket.gui.next",
            nextEnabled, nextEnabled && inRect(tabNextRect, mouseX, mouseY), mouseX, mouseY
        )

        // 中间 tab：第 0 枚 = 收藏夹，第 1 枚 = 内置贴图，其后 = 创造分类
        for (slot in tabRects.indices) {
            val rect = tabRects[slot]
            val index = tabRectIndexes[slot]
            val hovered = inRect(rect, mouseX, mouseY)
            val selected = index == stickerTab
            drawNineSlice(
                context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
                if (selected) 2 else if (hovered) 1 else 0, BUTTON_TEX_H
            )
            when (index) {
                TAB_FAVORITES -> {
                    drawTextureIcon(context, FAVORITES_ICON, rect, 18)
                    if (hovered) tip = Text.translatable("cobblemarket.photo.sticker_tab_favorites")
                }
                TAB_STICKERS -> {
                    drawTextureIcon(context, TOOL_ICONS[2], rect, 18)
                    if (hovered) tip = Text.translatable("cobblemarket.photo.sticker_tab_stickers")
                }
                else -> if (ClientConfig.photoSecretTabUnlocked && index == secretTabIndex()) {
                    // 彩蛋 tab：图标 = 头颅列表的第一个（作者的头）
                    client?.let { minecraft ->
                        PhotoHeadStickers.stacks(minecraft).firstOrNull()?.let {
                            drawItemOrHeadIcon(context, it, rect, 16)
                        }
                    }
                    if (hovered) tip = Text.translatable("cobblemarket.photo.sticker_tab_heads")
                } else {
                    val tab = stickerTabs[index - 2]
                    drawItemIcon(context, tab.icon, rect, 16)
                    if (hovered) tip = tab.name
                }
            }
        }

        // 分割线（颜色与 PanelDivider 一致）
        val dividerY = r[1] + STICKER_PAD + STICKER_TAB_H + STICKER_DIVIDER_GAP
        context.fill(
            stickerContentX, dividerY,
            stickerContentX + STICKER_INNER_W, dividerY + 1,
            0xFF888888.toInt()
        )

        // 内容
        val count = stickerContentCount()
        if (count == 0) {
            val key = when (stickerTab) {
                TAB_FAVORITES -> "cobblemarket.photo.sticker_favorites_empty"
                TAB_STICKERS -> "cobblemarket.photo.sticker_empty"
                else -> "cobblemarket.photo.sticker_no_items"
            }
            context.drawCenteredTextWithShadow(
                textRenderer, Text.translatable(key),
                r[0] + r[2] / 2, stickerContentY + 8, 0xAAAAAA
            )
        } else {
            val stacks = if (stickerTab < 2) emptyList() else currentItemStacks()
            val favorites = if (stickerTab == TAB_FAVORITES) currentFavorites() else emptyList()
            val badgeCells = ArrayList<IntArray>()
            for (i in stickerCells.indices) {
                val cell = stickerCells[i]
                val contentIndex = stickerCellIndexes[i]
                val hovered = inRect(cell, mouseX, mouseY)
                // 只画悬停框：**不画"当前已选中"高亮** —— 界面一打开就该是一张干净的图，
                // 玩家上次选的贴图由工具栏 / 光标预览体现（用户 2026-11-25 再次要求）
                if (hovered) {
                    context.drawBorder(
                        cell[0] - 1, cell[1] - 1, cell[2] + 2, cell[3] + 2,
                        0xFFAAAAAA.toInt()
                    )
                }
                var favorited = false
                when (stickerTab) {
                    TAB_STICKERS -> {
                        val sticker = stickers.getOrNull(contentIndex) ?: continue
                        drawStickerThumb(context, sticker, cell)
                        favorited = PhotoFavorites.isFileFavorite(sticker.id)
                    }
                    TAB_FAVORITES -> when (val entry = favorites.getOrNull(contentIndex)) {
                        is FavoriteEntry.File -> {
                            val sticker = stickers.getOrNull(entry.stickerIndex) ?: continue
                            drawStickerThumb(context, sticker, cell)
                            favorited = true
                        }
                        is FavoriteEntry.Item -> {
                            drawItemOrHeadIcon(context, entry.stack, cell, 18)
                            if (hovered) tip = itemHoverTip(entry.stack)
                            favorited = true
                        }
                        null -> continue
                    }
                    else -> {
                        val stack = stacks.getOrNull(contentIndex) ?: continue
                        drawItemOrHeadIcon(context, stack, cell, 18)
                        if (hovered) tip = itemHoverTip(stack)
                        favorited = PhotoFavorites.isItemFavorite(stack)
                    }
                }
                if (favorited) badgeCells += cell
            }
            // ⚠ 物品图标走独立的渲染层，攒批后可能排到 GUI 层后面 —— 星标 / 收藏按钮会被压在
            //   物品图标下面（2026-11-25 实机截图）。按项目既有做法：先提交已攒的几何、清深度，
            //   再把星标等覆盖层画上去（滚动条 / 收藏按钮 / 悬停提示也在这一段之后），保证在最上层。
            context.draw()
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, MinecraftClient.IS_SYSTEM_MAC)
            for (cell in badgeCells) drawFavoriteBadge(context, cell)
        }

        // 滚动条（格子 → 滚动条 → 窗口外的判定顺序见 mouseClicked）
        if (maxStickerScrollRow() > 0) {
            ScrollBar.shared.draw(
                context,
                stickerContentX + STICKER_GRID_W + 3,
                stickerContentY,
                STICKER_GRID_H,
                stickerContentRows(),
                STICKER_ROWS,
                itemScrollRow
            )
        }

        // 收藏按钮跟随悬停：鼠标离开目标格子就收起；但停在按钮本身上时保留，
        // 否则从格子挪到按钮的途中按钮就没了、根本点不到（2026-11-25 用户要求）
        if (favoriteMenuOpen) {
            val overButton = inRect(favoriteMenuRect, mouseX, mouseY)
            val overAnchor = if (overButton) {
                true
            } else {
                val cellIndex = stickerCells.indexOfFirst { inRect(it, mouseX, mouseY) }
                cellIndex >= 0 && sameFavoriteTarget(
                    favoriteTargetAt(stickerCellIndexes[cellIndex]), favoriteMenuTarget
                )
            }
            if (!overButton && !overAnchor) favoriteMenuOpen = false
        }

        // 右键贴图后的收藏按钮：格子中心，已收藏 = 选中态
        if (favoriteMenuOpen) {
            val rect = favoriteMenuRect
            val active = isFavoriteTargetActive()
            val hovered = inRect(rect, mouseX, mouseY)
            drawNineSlice(
                context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
                if (active) 2 else if (hovered) 1 else 0, BUTTON_TEX_H
            )
            drawTextureIcon(context, FAVORITES_ICON, rect, rect[2] - 4)
            if (hovered) {
                tip = Text.translatable(
                    if (active) "cobblemarket.photo.favorite_remove"
                    else "cobblemarket.photo.favorite_add"
                )
            }
        }

        tip?.let { drawTip(context, it, mouseX, mouseY) }
    }

    /** 在格子 / 按钮里画物品图标（drawItem 恒按 16×16 画，走 matrices 缩放） */
    private fun drawItemIcon(context: DrawContext, stack: ItemStack, rect: IntArray, size: Int) {
        val scale = size / 16f
        context.matrices.push()
        context.matrices.translate(
            (rect[0] + (rect[2] - size) / 2).toDouble(),
            (rect[1] + (rect[3] - size) / 2).toDouble(),
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawItem(stack, 0, 0)
        context.matrices.pop()
    }

    /** 在格子 / 按钮里画 48×48 的图标贴图（文件贴图 tab 的图标） */
    /**
     * 物品格图标：彩蛋头颅有缓存图标就画**自己的纹理** —— 不再每帧走原版 `drawItem`，
     * 避开皮肤提供器 15 秒缓存过期（重开窗口 / 切语言后第一帧拿到默认皮肤）的问题。
     */
    private fun drawItemOrHeadIcon(context: DrawContext, stack: ItemStack, rect: IntArray, size: Int) {
        val texture = PhotoHeadStickers.iconTexture(stack)
        val image = PhotoHeadStickers.iconImage(stack)
        if (texture != null && image != null) {
            val scale = size.toFloat() / max(image.width, image.height)
            context.matrices.push()
            context.matrices.translate(
                (rect[0] + (rect[2] - size) / 2).toDouble(),
                (rect[1] + (rect[3] - size) / 2).toDouble(),
                0.0
            )
            context.matrices.scale(scale, scale, 1f)
            context.drawTexture(
                texture, 0, 0, 0f, 0f,
                image.width, image.height, image.width, image.height
            )
            context.matrices.pop()
        } else {
            drawItemIcon(context, stack, rect, size)
        }
    }

    private fun drawTextureIcon(context: DrawContext, icon: Identifier, rect: IntArray, size: Int) {
        val scale = size / TOOL_ICON_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            (rect[0] + (rect[2] - size) / 2).toDouble(),
            (rect[1] + (rect[3] - size) / 2).toDouble(),
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            icon, 0, 0, 0f, 0f,
            TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX
        )
        context.matrices.pop()
    }

    private fun drawStickerThumb(context: DrawContext, sticker: LoadedSticker, cell: IntArray) {
        val image = sticker.image
        val scale = cell[2].toFloat() / max(image.width, image.height)
        val w = image.width * scale
        val h = image.height * scale
        context.matrices.push()
        context.matrices.translate(
            cell[0] + (cell[2] - w) / 2.0,
            cell[1] + (cell[3] - h) / 2.0,
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            sticker.id, 0, 0, 0f, 0f,
            image.width, image.height, image.width, image.height
        )
        context.matrices.pop()
    }

    /** 收藏过的贴图：格子右上角一枚很小的收藏星标 */
    private fun drawFavoriteBadge(context: DrawContext, cell: IntArray) {
        val size = FAVORITE_BADGE_SIZE
        val x = cell[0] + cell[2] - size
        val y = cell[1]
        context.matrices.push()
        context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
        val scale = size / TOOL_ICON_TEX.toFloat()
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            FAVORITES_ICON, 0, 0, 0f, 0f,
            TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX
        )
        context.matrices.pop()
    }

    private fun drawCursorPreview(context: DrawContext, mouseX: Int, mouseY: Int) {
        if (busy || !insidePhoto(mouseX, mouseY)) return
        val cw = canvas?.width ?: return
        when (tool) {
            Tool.BRUSH, Tool.ERASER -> {
                // 光圈 = 实际笔刷 footprint（图片像素 → 屏幕逻辑像素）。
                // ⚠ 下限只能取 1：取 2.5 时，细档（半径 1 图片像素）和中档（半径 4）在
                //   照片显示比例约 0.6 的情况下都会撞到下限，看起来一样大（2026-11-22 用户报）。
                val displayRadius = (brushRadiusPx().toDouble() * (photoW / cw))
                    .toFloat().coerceAtLeast(1f)
                val cx = mouseX.toFloat()
                val cy = mouseY.toFloat()
                // 光圈颜色与画笔颜色实时同步；橡皮用灰色。
                // 阴影固定黑色（用户 2026-11-22 确认：效果可以，但不要按明暗变白色的那套）
                val ringRgb = if (tool == Tool.BRUSH) activeColor() else 0xB0B0B0
                drawRing(context, cx + 1f, cy + 1f, displayRadius, 1f, 0xB0000000.toInt())
                drawRing(context, cx, cy, displayRadius, 1f, 0xFF000000.toInt() or ringRgb)
                // 工具图标：左下角的笔尖对准鼠标
                drawCursorIcon(
                    context,
                    if (tool == Tool.BRUSH) TOOL_ICONS[0] else TOOL_ICONS[1],
                    mouseX, mouseY
                )
            }
            Tool.STICKER -> {
                val displaySize = stickerSizePx() * (photoW / cw)
                context.setShaderColor(1f, 1f, 1f, 0.5f)
                try {
                    when (val choice = stickerChoice) {
                        is StickerChoice.File -> {
                            val sticker = stickers.getOrNull(choice.index) ?: return
                            // 绕贴图中心旋转（与盖印的逆变换同一角度 / 方向）
                            context.matrices.push()
                            context.matrices.translate(mouseX.toDouble(), mouseY.toDouble(), 0.0)
                            context.matrices.multiply(
                                RotationAxis.POSITIVE_Z.rotationDegrees(stickerAngle)
                            )
                            context.matrices.translate(-displaySize / 2, -displaySize / 2, 0.0)
                            val scale =
                                (displaySize / max(sticker.image.width, sticker.image.height)).toFloat()
                            context.matrices.scale(scale, scale, 1f)
                            context.drawTexture(
                                sticker.id, 0, 0, 0f, 0f,
                                sticker.image.width, sticker.image.height,
                                sticker.image.width, sticker.image.height
                            )
                            context.matrices.pop()
                        }
                        is StickerChoice.Item -> {
                            // 物品图标：drawItem 按 16×16 画，缩放到贴图尺寸；
                            // 彩蛋头颅有缓存图标 → 直接画纹理（不依赖皮肤提供器的临时缓存）
                            if (itemIconImage == null) return
                            val headTexture = PhotoHeadStickers.iconTexture(choice.stack)
                            val headImage = PhotoHeadStickers.iconImage(choice.stack)
                            context.matrices.push()
                            context.matrices.translate(mouseX.toDouble(), mouseY.toDouble(), 0.0)
                            context.matrices.multiply(
                                RotationAxis.POSITIVE_Z.rotationDegrees(stickerAngle)
                            )
                            context.matrices.translate(-displaySize / 2, -displaySize / 2, 0.0)
                            if (headTexture != null && headImage != null) {
                                val scale = (displaySize / max(headImage.width, headImage.height)).toFloat()
                                context.matrices.scale(scale, scale, 1f)
                                context.drawTexture(
                                    headTexture, 0, 0, 0f, 0f,
                                    headImage.width, headImage.height,
                                    headImage.width, headImage.height
                                )
                            } else {
                                val scale = (displaySize / 16.0).toFloat()
                                context.matrices.scale(scale, scale, 1f)
                                context.drawItem(choice.stack, 0, 0)
                            }
                            context.matrices.pop()
                        }
                        null -> Unit
                    }
                } finally {
                    context.setShaderColor(1f, 1f, 1f, 1f)
                }
                // 滚轮调大小 / Shift+滚轮转角度后：光标旁短暂显示读数
                if (System.currentTimeMillis() < stickerReadoutUntil) {
                    stickerReadout?.let {
                        drawTip(context, Text.literal(it), mouseX, mouseY)
                    }
                }
            }
        }
    }

    // ── 形状绘制（2026-11-24）：Shift 直线 / Ctrl 圆 / Alt 椭圆 ──

    /** 当前按住的形状修饰键（Shift 优先，其次 Ctrl、Alt） */
    private fun currentShapeMode(): Int = when {
        Screen.hasShiftDown() -> SHAPE_LINE
        Screen.hasControlDown() -> SHAPE_CIRCLE
        Screen.hasAltDown() -> SHAPE_ELLIPSE
        else -> 0
    }

    /** 松手：按形状一次性画进画布（画笔描边；橡皮的直线擦路径、圆/椭圆填满擦） */
    private fun commitShape() {
        val c = canvas ?: return
        val radius = brushRadiusPx()
        val sx = shapeStartX
        val sy = shapeStartY
        val ex = shapeCurX
        val ey = shapeCurY
        val eraser = tool == Tool.ERASER
        when (shapeMode) {
            SHAPE_LINE -> {
                if (eraser) {
                    c.eraseSegment(sx, sy, ex, ey, radius)
                } else {
                    c.paintSegment(sx, sy, ex, ey, radius, brushColor())
                }
            }
            SHAPE_CIRCLE -> {
                val r = sqrt((ex - sx) * (ex - sx) + (ey - sy) * (ey - sy))
                if (eraser) c.eraseEllipseFill(sx, sy, r, r)
                else c.strokeEllipse(sx, sy, r, r, radius, brushColor())
            }
            SHAPE_ELLIPSE -> {
                val rx = abs(ex - sx)
                val ry = abs(ey - sy)
                if (eraser) c.eraseEllipseFill(sx, sy, rx, ry)
                else c.strokeEllipse(sx, sy, rx, ry, radius, brushColor())
            }
        }
        dirty = true
    }

    /** 拖动中的形状预览：照片坐标 → 屏幕坐标，画 1px 黑边 + 当前颜色线 */
    private fun drawShapePreview(context: DrawContext) {
        if (!drawing || shapeMode == 0 || busy) return
        val cw = canvas?.width ?: return
        val ch = canvas?.height ?: return
        fun toScreenX(v: Float): Float = (photoLeft + v / cw * photoW).toFloat()
        fun toScreenY(v: Float): Float = (photoTop + v / ch * photoH).toFloat()
        val rgb = if (tool == Tool.BRUSH) activeColor() else 0xB0B0B0
        val color = 0xFF000000.toInt() or rgb
        val shadow = 0xB0000000.toInt()
        val x0 = toScreenX(shapeStartX)
        val y0 = toScreenY(shapeStartY)
        val x1 = toScreenX(shapeCurX)
        val y1 = toScreenY(shapeCurY)
        if (shapeMode == SHAPE_LINE) {
            drawPreviewLine(context, x0 + 1f, y0 + 1f, x1 + 1f, y1 + 1f, shadow)
            drawPreviewLine(context, x0, y0, x1, y1, color)
        } else {
            val rx = if (shapeMode == SHAPE_CIRCLE) {
                sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
            } else {
                abs(x1 - x0)
            }
            val ry = if (shapeMode == SHAPE_CIRCLE) rx else abs(y1 - y0)
            drawPreviewEllipse(context, x0 + 1f, y0 + 1f, rx, ry, shadow)
            drawPreviewEllipse(context, x0, y0, rx, ry, color)
        }
    }

    private fun drawPreviewLine(
        context: DrawContext, x0: Float, y0: Float, x1: Float, y1: Float, color: Int,
    ) {
        val dx = x1 - x0
        val dy = y1 - y0
        val steps = max(1, ceil(sqrt(dx * dx + dy * dy)).toInt())
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = floor(x0 + dx * t).toInt()
            val y = floor(y0 + dy * t).toInt()
            context.fill(x, y, x + 1, y + 1, color)
        }
    }

    private fun drawPreviewEllipse(
        context: DrawContext, cx: Float, cy: Float, rx: Float, ry: Float, color: Int,
    ) {
        val ax = abs(rx)
        val ay = abs(ry)
        if (ax <= 0f && ay <= 0f) return
        // 周长近似，按 1px 一个点铺
        val perimeter = 2 * Math.PI * sqrt(((ax * ax + ay * ay) / 2.0))
        val steps = min(4096, max(48, perimeter.toInt()))
        for (i in 0 until steps) {
            val t = i * Math.PI * 2 / steps
            val x = floor(cx + ax * cos(t).toFloat()).toInt()
            val y = floor(cy + ay * sin(t).toFloat()).toInt()
            context.fill(x, y, x + 1, y + 1, color)
        }
    }

    /**
     * 自绘圆环（光圈）：沿圆周逐点 `context.fill` 小方块。
     * ⚠ 不用 Tessellator + POSITION_COLOR —— 那套在本界面里实测不显形（三个粗细白点就是这么丢的）；
     *    `context.fill` 与粗细横线同一套路径，保证能看见。
     */
    private fun drawRing(
        context: DrawContext,
        cx: Float,
        cy: Float,
        radius: Float,
        thickness: Float,
        color: Int,
    ) {
        if (radius <= 0f || thickness <= 0f) return
        // 步数随周长走：小半径少放点，避免点挤成一团把「细 / 中」的差别抹平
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

    /** 画笔 / 橡皮光标图标：图标左下角的笔尖对准鼠标（尺寸按物理像素固定，不随 GUI 缩放变粗） */
    private fun drawCursorIcon(context: DrawContext, icon: Identifier, mouseX: Int, mouseY: Int) {
        val minecraft = client ?: return
        val logicalSize = CURSOR_ICON_PHYSICAL / minecraft.window.scaleFactor.toFloat()
        val scale = logicalSize / TOOL_ICON_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            (mouseX - logicalSize * CURSOR_ICON_ANCHOR_X).toDouble(),
            (mouseY - logicalSize * CURSOR_ICON_ANCHOR_Y).toDouble(),
            300.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            icon, 0, 0, 0f, 0f,
            TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX, TOOL_ICON_TEX
        )
        context.matrices.pop()
    }

    /**
     * 画笔光标显隐：只在照片区域内、画笔/橡皮激活时藏系统箭头。
     * 只恢复自己藏过的状态（恢复成 MC 自己的锁定状态），别替引擎推断全局光标模式。
     */
    /**
     * 自定义光标是否要让位：画笔 / 橡皮悬停在照片上时，指针是界面自绘的笔尖图标
     * （系统光标已由 [updateBrushCursor] 隐藏）—— 自定义光标再画一遍就会「笔尖旁多一个鼠标」。
     * 由 [CustomCursor] 每帧读取（见 `client/CustomCursor.kt`）。
     */
    fun hidesCustomCursor(): Boolean = brushPointerActive

    private fun updateBrushCursor(shouldHide: Boolean) {
        val minecraft = client ?: MinecraftClient.getInstance()
        val handle = minecraft.window.handle
        val hovered = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_HOVERED) == GLFW.GLFW_TRUE
        if (shouldHide && hovered) {
            cursorHiddenByUs = true
            // ⚠ 每帧读实际值再决定，别只靠缓存：MC 自己会在切屏等时机改光标模式
            if (GLFW.glfwGetInputMode(handle, GLFW.GLFW_CURSOR) != GLFW.GLFW_CURSOR_HIDDEN) {
                GLFW.glfwSetInputMode(handle, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_HIDDEN)
            }
        } else if (cursorHiddenByUs) {
            cursorHiddenByUs = false
            GLFW.glfwSetInputMode(
                handle, GLFW.GLFW_CURSOR,
                if (minecraft.mouse.isCursorLocked) GLFW.GLFW_CURSOR_DISABLED else GLFW.GLFW_CURSOR_NORMAL
            )
        }
    }

    // ── 输入 ──

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0) {
            // 右键 = 取消当前操作：先关贴图选择窗口；贴图模式下切回画笔（用户 2026-11-22 要求）
            if (button == 1 && !busy) {
                if (colorPickerOpen) {
                    closeColorPicker()
                    return true
                }
                if (stickerWindowOpen) {
                    // 右键内容格 = 鼠标旁弹出收藏按钮；右键其它地方才是取消关窗
                    if (openFavoriteMenuAt(mouseX, mouseY)) return true
                    cancelStickerWindow()
                    return true
                }
                if (tool == Tool.STICKER) {
                    setTool(Tool.BRUSH)
                    playButtonClickSound()
                    return true
                }
            }
            return true
        }
        if (busy) return true

        // 收藏按钮打开时优先：点它切换收藏；点其它地方只收起按钮（不误触卡片）
        if (favoriteMenuOpen) {
            if (inRect(favoriteMenuRect, mouseX, mouseY)) {
                toggleFavoriteTarget()
            } else {
                favoriteMenuOpen = false
            }
            return true
        }

        // 贴图窗口打开时独占点击：箭头 → tab → 内容格 → 滚动条 → 窗口外关闭
        if (stickerWindowOpen) {
            // 左右箭头：翻一满页 tab
            if (tabScroll > 0 && inRect(tabPrevRect, mouseX, mouseY)) {
                tabScroll = (tabScroll - STICKER_TABS_VISIBLE).coerceAtLeast(0)
                layoutStickerWindow()
                playButtonClickSound()
                return true
            }
            if (tabScroll < maxTabScroll() && inRect(tabNextRect, mouseX, mouseY)) {
                tabScroll = (tabScroll + STICKER_TABS_VISIBLE).coerceAtMost(maxTabScroll())
                layoutStickerWindow()
                playButtonClickSound()
                return true
            }
            // 彩蛋：置灰的下一页箭头连点 3 次 → 解锁「玩家头颅」tab（每次打开贴图窗口重新计）
            if (!ClientConfig.photoSecretTabUnlocked &&
                inRect(tabNextRect, mouseX, mouseY) && tabScroll >= maxTabScroll()
            ) {
                onSecretArrowClicked()
                return true
            }
            for (slot in tabRects.indices) {
                if (inRect(tabRects[slot], mouseX, mouseY)) {
                    selectStickerTab(tabRectIndexes[slot])
                    playButtonClickSound()
                    return true
                }
            }
            for (i in stickerCells.indices) {
                if (inRect(stickerCells[i], mouseX, mouseY)) {
                    applyStickerClick(stickerCellIndexes[i])
                    return true
                }
            }
            // 滚动条放最后：命中区左右各放宽 3px，格子优先（照 ScrollBar 的规矩）
            if (maxStickerScrollRow() > 0) {
                ScrollBar.shared.mouseClicked(mouseX, mouseY, itemScrollRow)?.let {
                    itemScrollRow = it
                    layoutStickerCells()
                    return true
                }
            }
            if (!inRect(stickerWindowRect, mouseX, mouseY)) cancelStickerWindow()
            return true
        }

        // 取色窗口打开时独占点击：拖 SV 方块 / 拖色相条 / 点窗口外关闭
        if (colorPickerOpen) {
            if (inRect(pickerSvRect, mouseX, mouseY)) {
                pickerDragMode = 1
                updatePickerFromMouse(mouseX, mouseY)
            } else if (inPickerHueHit(mouseX, mouseY)) {
                pickerDragMode = 2
                updatePickerFromMouse(mouseX, mouseY)
            } else if (!inRect(colorPickerRect, mouseX, mouseY)) {
                closeColorPicker()
            }
            return true
        }

        // 粗细输入框优先：交给 Screen 处理焦点 / 光标定位（贴图模式下禁用）
        if (tool != Tool.STICKER && inRect(sizeFieldRect, mouseX, mouseY)) {
            super.mouseClicked(mouseX, mouseY, button)
            return true
        }
        // 点其它地方：先结束输入并规范化数值
        blurSizeField()

        if (handleToolbarClick(mouseX, mouseY)) return true

        if (insidePhoto(mouseX, mouseY)) {
            val c = canvas ?: return true
            when (tool) {
                Tool.BRUSH, Tool.ERASER -> {
                    if (!c.beginStroke()) return true
                    drawing = true
                    lastSrcX = sourceX(mouseX)
                    lastSrcY = sourceY(mouseY)
                    shapeMode = currentShapeMode()
                    if (shapeMode != 0) {
                        // 形状模式：按下只记起点，拖动只更新终点，松手才按形状落笔
                        shapeStartX = lastSrcX
                        shapeStartY = lastSrcY
                        shapeCurX = lastSrcX
                        shapeCurY = lastSrcY
                    } else {
                        if (tool == Tool.ERASER) {
                            c.eraseSegment(lastSrcX, lastSrcY, lastSrcX, lastSrcY, brushRadiusPx())
                        } else {
                            c.paintSegment(
                                lastSrcX, lastSrcY, lastSrcX, lastSrcY,
                                brushRadiusPx(), brushColor()
                            )
                        }
                        dirty = true
                        maybeUpload(true)
                    }
                }
                Tool.STICKER -> {
                    val image = currentStickerImage()
                    if (image == null) {
                        // 还没选过贴图：点照片直接打开选择窗口（而不是静默无反应）
                        if (openStickerWindow()) playButtonClickSound()
                        return true
                    }
                    if (!c.beginStroke()) return true
                    c.stamp(
                        image,
                        sourceX(mouseX).roundToInt(),
                        sourceY(mouseY).roundToInt(),
                        stickerSizePx(),
                        stickerAngle
                    )
                    c.endStroke()
                    modified = c.canUndo
                    dirty = true
                    maybeUpload(true)
                    playButtonClickSound()
                }
            }
        }
        // 编辑器独占：点在照片外也吞掉，避免点穿到世界
        return true
    }

    override fun mouseDragged(
        mouseX: Double,
        mouseY: Double,
        button: Int,
        deltaX: Double,
        deltaY: Double,
    ): Boolean {
        // 取色窗口打开时：拖动 = 连续取色（SV 方块 / 色相条）
        if (colorPickerOpen) {
            if (pickerDragMode != 0) updatePickerFromMouse(mouseX, mouseY)
            return true
        }
        // 贴图窗口打开时：拖动只可能是拖滚动条
        if (stickerWindowOpen) {
            if (maxStickerScrollRow() > 0) {
                ScrollBar.shared.mouseDragged(mouseY, itemScrollRow)?.let {
                    itemScrollRow = it
                    layoutStickerCells()
                }
            }
            return true
        }
        if (button != 0 || !drawing || busy) return true
        if (shapeMode != 0) {
            // 形状模式：只更新终点（画布范围外按边缘算），松手才落笔
            val cw = canvas?.width ?: return true
            val ch = canvas?.height ?: return true
            shapeCurX = sourceX(mouseX).coerceIn(0f, cw.toFloat())
            shapeCurY = sourceY(mouseY).coerceIn(0f, ch.toFloat())
            return true
        }
        val c = canvas ?: return true
        val x = sourceX(mouseX)
        val y = sourceY(mouseY)
        if (tool == Tool.ERASER) {
            c.eraseSegment(lastSrcX, lastSrcY, x, y, brushRadiusPx())
        } else {
            c.paintSegment(lastSrcX, lastSrcY, x, y, brushRadiusPx(), brushColor())
        }
        lastSrcX = x
        lastSrcY = y
        dirty = true
        maybeUpload(false)
        return true
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        // 取色窗口：松开结束取色拖动
        if (colorPickerOpen) {
            pickerDragMode = 0
            return true
        }
        // 松手先结束滚动条拖动（返回 true = 这次松开属于拖滚动条，别再走笔画逻辑）
        if (stickerWindowOpen && ScrollBar.shared.mouseReleased()) return true
        if (button == 0 && drawing) {
            drawing = false
            if (shapeMode != 0) {
                commitShape()
                shapeMode = 0
            }
            // 只有真正改了像素的笔画才会进撤销栈（空擦 / 同色涂不会）
            canvas?.endStroke()
            modified = canvas?.canUndo == true
            maybeUpload(true)
        }
        return true
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontalAmount: Double,
        verticalAmount: Double,
    ): Boolean {
        // 取色窗口打开时：滚轮不做事
        if (colorPickerOpen) return true
        // 贴图窗口打开时：窗口内的滚轮翻内容（物品分类一次几屏，滚轮比拖条快）
        if (stickerWindowOpen) {
            if (maxStickerScrollRow() > 0 && inRect(stickerWindowRect, mouseX, mouseY)) {
                itemScrollRow = (itemScrollRow - verticalAmount.toInt())
                    .coerceIn(0, maxStickerScrollRow())
                layoutStickerCells()
            }
            return true
        }
        // 贴图工具 + 已选中贴图 + 鼠标在照片上（有半透明预览跟着鼠标）：
        // 滚轮 = 缩放；**Shift + 滚轮 = 旋转**（15°/格，顺时针；2026-11-24 用户要求）。
        // 没选贴图 / 指针在照片外都不处理（用户 2026-11-23 确认的口径）
        if (tool == Tool.STICKER && currentStickerImage() != null && insidePhoto(mouseX, mouseY)) {
            if (verticalAmount != 0.0) {
                if (Screen.hasShiftDown()) {
                    val next = stickerAngle + STICKER_ROTATE_STEP * verticalAmount.toFloat()
                    stickerAngle = ((next % 360f) + 360f) % 360f
                    val deg = (stickerAngle.roundToInt() % 360 + 360) % 360
                    stickerReadout = "$deg°"
                } else {
                    val factor = STICKER_ZOOM_STEP.pow(verticalAmount)
                    stickerRatio = (stickerRatio * factor)
                        .coerceIn(MIN_STICKER_RATIO, MAX_STICKER_RATIO)
                    stickerReadout = "${stickerSizePx()}px"
                }
                stickerReadoutUntil = System.currentTimeMillis() + STICKER_READOUT_MS
            }
            return true
        }
        // 画笔 / 橡皮 + 鼠标在照片上 ⇒ 滚轮改粗细（每格 1 图片像素，输入框实时同步）
        if ((tool == Tool.BRUSH || tool == Tool.ERASER) && insidePhoto(mouseX, mouseY)) {
            if (verticalAmount != 0.0) {
                setCustomDiameter(customDiameter + if (verticalAmount > 0) 1 else -1)
            }
            return true
        }
        return true
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (busy) return true
        // ⚠ 自己处理 Esc：交给 super 会被 ScreenMixin 接管成「上滑回游戏」，编辑草稿丢失
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (colorPickerOpen) {
                closeColorPicker()
            } else if (stickerWindowOpen) {
                cancelStickerWindow()
            } else if (sizeField?.isFocused == true) {
                // 正在输入粗细：第一次 Esc 只退出输入框，不丢编辑草稿
                blurSizeField()
            } else {
                CloseAnimation.playCloseSound()
                returnToConfirm()
            }
            return true
        }
        if (sizeField?.isFocused != true && Screen.hasControlDown()) {
            when {
                keyCode == GLFW.GLFW_KEY_Z && Screen.hasShiftDown() -> {
                    redo()
                    return true
                }
                keyCode == GLFW.GLFW_KEY_Z -> {
                    undo()
                    return true
                }
                keyCode == GLFW.GLFW_KEY_Y -> {
                    redo()
                    return true
                }
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    private fun handleToolbarClick(mouseX: Double, mouseY: Double): Boolean {
        for (i in toolRects.indices) {
            if (!inRect(toolRects[i], mouseX, mouseY)) continue
            if (i == 2) {
                // 打开 tab 版贴图窗口：文件贴图 + 创造模式物品分类（首次打开时构建分类）
                if (openStickerWindow()) {
                    setTool(Tool.STICKER)
                } else {
                    showError("cobblemarket.photo.sticker_empty")
                    playFailSound()
                }
            } else {
                setTool(if (i == 0) Tool.BRUSH else Tool.ERASER)
            }
            playButtonClickSound()
            return true
        }
        for (i in swatchRects.indices) {
            if (inRect(swatchRects[i], mouseX, mouseY)) {
                // 点预设 = 回到预设色（清掉取色盘选的自定义颜色）
                customColor = null
                colorIndex = i
                playButtonClickSound()
                return true
            }
        }
        if (inRect(moreColorsRect, mouseX, mouseY)) {
            openColorPicker()
            playButtonClickSound()
            return true
        }
        for (i in sizeRects.indices) {
            if (inRect(sizeRects[i], mouseX, mouseY)) {
                // 「粗细」只服务画笔 / 橡皮：贴图模式下禁用（吞掉点击，不响、不生效）
                if (tool != Tool.STICKER) {
                    applyPreset(i)
                    playButtonClickSound()
                }
                return true
            }
        }
        if (inRect(undoRect, mouseX, mouseY)) {
            if (canvas?.canUndo == true) {
                playButtonClickSound()
                undo()
            }
            return true
        }
        if (inRect(redoRect, mouseX, mouseY)) {
            if (canvas?.canRedo == true) {
                playButtonClickSound()
                redo()
            }
            return true
        }
        if (inRect(doneRect, mouseX, mouseY)) {
            finishEditing()
            return true
        }
        if (inRect(cancelRect, mouseX, mouseY)) {
            playButtonClickSound()
            returnToConfirm()
            return true
        }
        return false
    }

    /** 应用画笔 / 橡皮的粗细预设（贴图大小不走这里，见 [stickerRatio]） */
    private fun applyPreset(index: Int) {
        setCustomDiameter(PRESET_DIAMETERS[index])
    }

    /**
     * 切工具。**「粗细」三档 + 标签 + 输入框只服务画笔 / 橡皮** —— 切到贴图工具时
     * 整组禁用置灰（贴图大小只由滚轮调，2026-11-24 用户拍板）。
     */
    private fun setTool(newTool: Tool) {
        if (tool == newTool) return
        tool = newTool
        val sizeEnabled = newTool != Tool.STICKER
        if (!sizeEnabled) blurSizeField()
        sizeField?.active = sizeEnabled
        sizeField?.setEditable(sizeEnabled)
    }

    /**
     * 改画笔 / 橡皮粗细（输入框 / 预设 / 照片上的滚轮都走这里）。
     * ⚠ 必须**同步输入框文本**：只改 [customDiameter] 的话右侧的像素数字不会跟着变
     *   （用户 2026-11-23 明确要求实时显示正确数字）。
     */
    private fun setCustomDiameter(value: Int) {
        val v = value.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)
        customDiameter = v
        val text = v.toString()
        if (sizeField?.text != text) sizeField?.text = text
    }

    private fun undo() {
        if (busy) return
        val c = canvas ?: return
        if (!c.undo()) return
        // 撤销回刚进编辑器的状态（栈空）⇒ 恢复「未修改」，完成时可以走原字节、不重压
        modified = c.canUndo
        dirty = true
        maybeUpload(true)
    }

    private fun redo() {
        if (busy) return
        val c = canvas ?: return
        if (!c.redo()) return
        modified = c.canUndo
        dirty = true
        maybeUpload(true)
    }

    // ── 完成 / 取消 ──

    private fun finishEditing() {
        if (busy) return
        val c = canvas
        val minecraft = client ?: return
        if (c == null) {
            showError("cobblemarket.photo.apply_failed")
            playFailSound()
            return
        }
        playButtonClickSound()
        if (!modified) {
            // 没改过：直接回确认界面，不重新压缩（避免无谓的画质损失）
            returnToConfirm()
            return
        }
        busy = true
        errorText = null
        val widthPx = c.width
        val heightPx = c.height
        val pixels = c.image.copyPixelsRgba()
        val aspect = widthPx.toDouble() / heightPx
        val thread = Thread({
            val result = runCatching {
                PhotoCompressor.compress(
                    PhotoImageCodec.bufferedFromAbgrPixels(pixels, widthPx, heightPx),
                    aspect
                )
            }.getOrElse {
                CobbleMarketClient.LOGGER.warn("Failed to encode edited photo", it)
                null
            }
            minecraft.execute {
                if (disposed || minecraft.currentScreen !== this) {
                    result?.second?.close()
                    return@execute
                }
                busy = false
                if (result == null) {
                    showError("cobblemarket.photo.apply_failed")
                    playFailSound()
                    return@execute
                }
                openConfirm(result.first, result.second)
            }
        }, "cobblemarket-photo-editor")
        thread.isDaemon = true
        thread.start()
    }

    /** 取消 / Esc：复制原始像素回确认界面（原字节、名字、位置开关、坐标都原样带回） */
    private fun returnToConfirm() {
        if (busy || disposed) return
        val c = canvas
        // 画布没建起来（极罕见的纹理注册失败）时回退用原始字节解码，别把玩家困在编辑器里
        val copy = c?.let { runCatching { it.copySource() }.getOrNull() }
            ?: PhotoImageCodec.decode(originalBytes)?.let { PhotoImageCodec.toNativeImage(it) }
        if (copy == null) {
            openConfirmError()
            return
        }
        openConfirm(originalBytes, copy)
    }

    private fun openConfirm(bytes: ByteArray, preview: NativeImage) {
        val minecraft = client
        if (minecraft == null) {
            preview.close()
            return
        }
        val id = PhotoTextureIds.next("photo_confirm")
        try {
            minecraft.textureManager.registerTexture(id, NativeImageBackedTexture(preview))
        } catch (e: Exception) {
            preview.close()
            CobbleMarketClient.LOGGER.warn("Failed to register edited photo preview texture", e)
            openConfirmError()
            return
        }
        minecraft.setScreen(
            PhotoConfirmScreen(
                id, preview.width, preview.height, bytes, captureLocation, capturedAt,
                initialName, initialShareLocation, albumEntryId,
                signatureUuid, signatureName, initialSignatureOn
            )
        )
    }

    private fun openConfirmError() {
        showError("cobblemarket.photo.apply_failed")
        playFailSound()
    }

    /** 其它路径（掉线等）调 close() 时也别丢草稿：回确认界面；没有玩家则照常关闭 */
    override fun close() {
        val minecraft = client
        if (minecraft?.player == null || disposed) {
            super.close()
            return
        }
        if (busy) return
        returnToConfirm()
    }

    override fun removed() {
        super.removed()
        updateBrushCursor(false)
        disposed = true
        drawing = false
        canvas?.close()
        canvas = null
        textureId?.let {
            runCatching { MinecraftClient.getInstance().textureManager.destroyTexture(it) }
        }
        textureId = null
        texture = null
        runCatching { sourceImage.close() }
        stickers.forEach { runCatching { it.image.close() } }
        stickers = emptyList()
        ScrollBar.shared.cancel()
        itemIconImage?.let { runCatching { it.close() } }
        itemIconImage = null
        pendingItemIcon = null
        stickerChoice = null
        itemStacksCache.clear()
        closeColorPicker()
    }

    override fun shouldPause() = false

    // ── 工具 ──

    /** 当前画笔颜色（0xRRGGBB）：自定义颜色优先，否则用 12 个预设里选中的 */
    private fun activeColor(): Int = customColor ?: PALETTE[colorIndex]

    private fun brushColor(): Int = PhotoImageCodec.packOpaqueAbgr(activeColor())

    private fun brushRadiusPx(): Int =
        (customDiameter / 2f).roundToInt().coerceAtLeast(1)

    /** 鼠标是否在粗细输入框或它的标签上（用于悬停提示） */
    private fun hoveringSizeInput(mouseX: Int, mouseY: Int): Boolean {
        if (inRect(sizeFieldRect, mouseX, mouseY)) return true
        val top = row1Y + (ROW1_H - textRenderer.fontHeight) / 2
        return mouseX >= sizeLabelX && mouseX < sizeLabelX + sizeLabelW &&
            mouseY >= top && mouseY < top + textRenderer.fontHeight
    }

    private fun stickerSizePx(): Int {
        val ch = canvas?.height ?: sourceImage.height
        return max(4, (ch * stickerRatio).roundToInt())
    }

    private fun sourceX(mouseX: Double): Float {
        val cw = canvas?.width ?: return 0f
        return ((mouseX - photoLeft) / photoW * cw).toFloat()
    }

    private fun sourceY(mouseY: Double): Float {
        val ch = canvas?.height ?: return 0f
        return ((mouseY - photoTop) / photoH * ch).toFloat()
    }

    private fun insidePhoto(mouseX: Double, mouseY: Double): Boolean =
        mouseX >= photoLeft && mouseX < photoLeft + photoW &&
            mouseY >= photoTop && mouseY < photoTop + photoH

    private fun inRect(rect: IntArray, mouseX: Double, mouseY: Double): Boolean =
        mouseX >= rect[0] && mouseX < rect[0] + rect[2] &&
            mouseY >= rect[1] && mouseY < rect[1] + rect[3]

    private fun inRect(rect: IntArray, mouseX: Int, mouseY: Int): Boolean =
        inRect(rect, mouseX.toDouble(), mouseY.toDouble())

    private fun insidePhoto(mouseX: Int, mouseY: Int): Boolean =
        insidePhoto(mouseX.toDouble(), mouseY.toDouble())

    /** 像素改动后节流刷新纹理（拖动中约 50ms 一次，松手/落笔强制） */
    private fun maybeUpload(force: Boolean) {
        if (!dirty) return
        val now = System.currentTimeMillis()
        if (!force && now - lastUploadAt < UPLOAD_INTERVAL_MS) return
        texture?.upload()
        dirty = false
        lastUploadAt = now
    }

    private fun showError(key: String) {
        errorText = Text.translatable(key)
        errorUntil = System.currentTimeMillis() + ERROR_SHOW_MS
    }

    /**
     * 自绘悬停提示（样式同确认界面）。
     * **默认放鼠标右侧**（2026-11-27 用户要求：本界面元素的悬停窗统一右侧，与模组其它界面一致）；
     * 右侧放不下自动回退左侧。
     */
    private fun drawTip(context: DrawContext, text: Text, mouseX: Int, mouseY: Int) {
        val padding = 4
        // 支持多行（彩蛋头颅：物品名 + 角色说明）：按 '\n' 拆行，宽取最长行
        val lines = text.string.split('\n')
        val lineH = textRenderer.fontHeight
        val w = (if (lines.size == 1) textRenderer.getWidth(text)
                 else lines.maxOf { textRenderer.getWidth(it) }) + padding * 2
        val h = lines.size * lineH + padding * 2
        var x = mouseX + 12
        if (x + w > width - 4) x = mouseX - 12 - w
        var y = mouseY + 12
        if (x < 4) x = 4
        if (y + h > height - 4) y = mouseY - 12 - h
        if (y < 4) y = 4
        context.matrices.push()
        context.matrices.translate(0.0, 0.0, 400.0)
        context.fill(x, y, x + w, y + h, 0xF0101010.toInt())
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, x, y, w, h, 1, ROW_BACKGROUND_TEX_H)
        if (lines.size == 1) {
            context.drawTextWithShadow(textRenderer, text, x + padding, y + padding, 0xFFFFFF)
        } else {
            lines.forEachIndexed { i, line ->
                context.drawTextWithShadow(
                    textRenderer, Text.literal(line),
                    x + padding, y + padding + i * lineH, 0xFFFFFF
                )
            }
        }
        context.matrices.pop()
    }

    companion object {
        /** 弹窗距屏幕边缘的留白（编辑器不再压暗全屏，四周直接露出世界画面） */
        private const val DIALOG_SCREEN_MARGIN = 12
        /** 弹窗内边距：左右 / 上 / 下 */
        private const val DIALOG_PAD_X = 20
        private const val DIALOG_PAD_TOP = 10
        private const val DIALOG_PAD_BOTTOM = 10
        /** 标题行总高：标题文字 + 与照片的间隙 */
        private const val TITLE_BLOCK_H = 20
        private const val MAX_PHOTO_W = 1024

        private const val TOOLBAR_TOP_PAD = 4
        private const val ROW1_H = 18
        private const val ROW_GAP = 6
        private const val ROW2_H = 16
        /** 按钮行下方不再单独留白 —— 留给弹窗背景的 [DIALOG_PAD_BOTTOM]（统一距边框 10px） */
        private const val TOOLBAR_BOTTOM_PAD = 0
        /** 工具栏与照片之间的空隙 */
        private const val TOOLBAR_GAP = 8
        private const val TOOL_BTN = 22
        private const val TOOL_ICON_TEX = 48
        private val TOOL_ICONS = arrayOf(
            Identifier.of("cobblemarket", "textures/gui/icon/photo_brush.png"),
            Identifier.of("cobblemarket", "textures/gui/icon/photo_eraser.png"),
            Identifier.of("cobblemarket", "textures/gui/icon/stickers.png"),
        )
        private val TOOL_KEYS = arrayOf(
            "cobblemarket.photo.brush",
            "cobblemarket.photo.eraser",
            "cobblemarket.photo.sticker_tip",
        )
        /** 撤销 / 重做图标（曲线箭头） */
        private val HISTORY_ICONS = arrayOf(
            Identifier.of("cobblemarket", "textures/gui/icon/photo_undo.png"),
            Identifier.of("cobblemarket", "textures/gui/icon/photo_redo.png"),
        )
        private const val TOOL_GAP = 4
        private const val GROUP_GAP = 8
        private const val SWATCH = 16
        private const val SWATCH_GAP = 2
        private const val SIZE_BTN_W = 28
        private const val SIZE_GAP = 4
        /** 粗细输入框（图片像素直径） */
        private const val SIZE_FIELD_W = 36
        private const val SIZE_FIELD_H = 16
        private const val SIZE_LABEL_GAP = 3
        private const val MIN_BRUSH_DIAMETER = 1
        private const val MAX_BRUSH_DIAMETER = 64
        private const val DEFAULT_BRUSH_DIAMETER = 8
        /** 三档快捷粗细（直径，图片像素） */
        private val PRESET_DIAMETERS = intArrayOf(2, 8, 20)
        private const val ACTION_W = 80
        private const val ACTION_H = 16

        // ── 贴图窗口（tab 版，2026-11-23）：tab 行 + 分割线 + 9×5 网格 + 右侧滚动条 ──
        private const val STICKER_PAD = 10
        /** tab 行高度 / 单枚 tab 边长 / tab 间距 */
        private const val STICKER_TAB_H = 24
        private const val STICKER_TAB = 24
        private const val STICKER_TAB_GAP = 2
        /** 两边箭头按钮的边长与它和 tab 区的间距 */
        private const val STICKER_ARROW = 18
        private const val STICKER_ARROW_GAP = 4
        /** 分割线与上方 tab 行 / 下方内容区的间距 */
        private const val STICKER_DIVIDER_GAP = 4
        private const val STICKER_COLS = 9
        private const val STICKER_CELL = 24
        private const val STICKER_GAP = 2
        private const val STICKER_ROWS = 5
        /** 内容右侧给滚动条留的槽宽（轨道 1px + 滑块 3px + 留白） */
        private const val STICKER_SCROLL_GUTTER = 6
        private const val STICKER_GRID_W =
            STICKER_COLS * STICKER_CELL + (STICKER_COLS - 1) * STICKER_GAP
        private const val STICKER_GRID_H =
            STICKER_ROWS * STICKER_CELL + (STICKER_ROWS - 1) * STICKER_GAP
        private const val STICKER_INNER_W = STICKER_GRID_W + STICKER_SCROLL_GUTTER
        private const val STICKER_STRIP_W =
            STICKER_INNER_W - 2 * (STICKER_ARROW + STICKER_ARROW_GAP)
        /** 一页能摆几枚 tab（中间区域宽度决定，当前 = 7） */
        private const val STICKER_TABS_VISIBLE =
            (STICKER_STRIP_W + STICKER_TAB_GAP) / (STICKER_TAB + STICKER_TAB_GAP)
        /** 贴图窗口固定 tab 下标：0 = 收藏夹，1 = 内置贴图，2.. = 创造分类（+ 解锁后的隐藏「玩家头颅」） */
        private const val TAB_FAVORITES = 0
        private const val TAB_STICKERS = 1
        /** 彩蛋：置灰的下一页箭头点几次解锁「玩家头颅」tab */
        private const val SECRET_CLICKS_TO_UNLOCK = 3
        /** 收藏夹 tab 图标（用户 2026-11-24 提供，48×48）；内置贴图 tab 继续用五角星占位 */
        private val FAVORITES_ICON =
            Identifier.of("cobblemarket", "textures/gui/icon/favorites.png")
        /** 右键收藏按钮的边长（居中放在 24px 格子内），以及收藏格右上角小星标的边长 */
        private const val FAVORITE_MENU_SIZE = 14
        private const val FAVORITE_BADGE_SIZE = 8
        private const val STICKER_CONTENT_TOP =
            STICKER_PAD + STICKER_TAB_H + STICKER_DIVIDER_GAP + 1 + STICKER_DIVIDER_GAP
        private const val STICKER_WIN_W = STICKER_INNER_W + STICKER_PAD * 2
        private const val STICKER_WIN_H = STICKER_CONTENT_TOP + STICKER_GRID_H + STICKER_PAD
        /** 左右箭头贴图（与黑名单切换同名精灵同一对） */
        private val PREV_ARROW_ICON =
            Identifier.of("cobblemarket", "textures/gui/button/previous.png")
        private val NEXT_ARROW_ICON =
            Identifier.of("cobblemarket", "textures/gui/button/next.png")

        // ── 取色窗口（2026-11-23）：色相条 + 饱和度/明度方块 ──
        private const val PICKER_PAD = 10
        private const val PICKER_SV_W = 110
        private const val PICKER_SV_H = 84
        private const val PICKER_HUE_W = 12
        /** SV 方块与色相条之间的间距：要给左侧的滑块三角留位置 */
        private const val PICKER_GAP = 10
        private const val PICKER_PREVIEW_H = 12
        private const val PICKER_W = PICKER_PAD * 2 + PICKER_SV_W + PICKER_GAP + PICKER_HUE_W
        private const val PICKER_H = PICKER_PAD * 2 + PICKER_SV_H + PICKER_GAP + PICKER_PREVIEW_H
        /** 「更多颜色」按钮图标（用户提供后放在这个路径；48×48 透明底，与其它工具图标一致） */
        private val MORE_COLORS_ICON =
            Identifier.of("cobblemarket", "textures/gui/icon/photo_palette.png")

        private const val UPLOAD_INTERVAL_MS = 50L
        private const val ERROR_SHOW_MS = 3_000L

        /** 调色板（0xRRGGBB）；默认选中红色，暗/亮照片上都能看清 */
        private val PALETTE = intArrayOf(
            0xFFFFFF, 0x1E1E1E, 0x8C8C8C, 0xFF3B30,
            0xFF9500, 0xFFE100, 0x34C759, 0x00C7BE,
            0x0A84FF, 0xA855F7, 0xFF6FA8, 0x8B5E3C,
        )
        private const val DEFAULT_COLOR_INDEX = 3

        /** 形状修饰键（2026-11-24）：Shift 直线 / Ctrl 圆 / Alt 椭圆 */
        private const val SHAPE_LINE = 1
        private const val SHAPE_CIRCLE = 2
        private const val SHAPE_ELLIPSE = 3

        /** 贴图默认大小（画布高的比例）：675 高 → 约 121 像素；之后只由滚轮调 */
        private const val DEFAULT_STICKER_RATIO = 0.18
        /** 滚轮缩放贴图：每格 ×1.1，范围 2%～90% 画布高 */
        private const val STICKER_ZOOM_STEP = 1.1
        private const val MIN_STICKER_RATIO = 0.02
        private const val MAX_STICKER_RATIO = 0.90
        /** Shift + 滚轮：每格旋转 15°（视觉上顺时针） */
        private const val STICKER_ROTATE_STEP = 15f
        /** 调大小 / 转角度后，光标旁读数显示多久（毫秒） */
        private const val STICKER_READOUT_MS = 1_200L

        /** 画笔 / 橡皮光标图标的屏幕物理尺寸（与 CustomCursor 同一口径，不随 GUI 缩放变化） */
        private const val CURSOR_ICON_PHYSICAL = 32f
        /** 图标热点：源图 48×48 里笔尖（左下角）的位置，把它对准鼠标 */
        private const val CURSOR_ICON_ANCHOR_X = 5f / 48f
        private const val CURSOR_ICON_ANCHOR_Y = 43f / 48f

        /** 粗细按钮里的横线高度（细 / 中 / 粗）与长度 */
        private val SIZE_LINE_HEIGHTS = intArrayOf(2, 5, 9)
        private const val SIZE_LINE_W = 14
        private val SIZE_KEYS = arrayOf(
            "cobblemarket.photo.size_thin",
            "cobblemarket.photo.size_medium",
            "cobblemarket.photo.size_thick",
        )
    }
}
