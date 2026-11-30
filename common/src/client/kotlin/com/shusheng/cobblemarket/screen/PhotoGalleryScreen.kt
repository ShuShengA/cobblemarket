package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.client.ClientConfig
import com.shusheng.cobblemarket.client.CloseAnimation
import com.shusheng.cobblemarket.client.CobbleMarketClient
import com.shusheng.cobblemarket.client.PhotoFrame
import com.shusheng.cobblemarket.client.PhotoGallery
import com.shusheng.cobblemarket.client.PhotoImageCodec
import com.shusheng.cobblemarket.client.PhotoTextureIds
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * **本地相册**（2026-11-25）：手机相册式网格 —— 4 列 16:9 缩略图、行滚动。
 *
 * - 背景 = 照片编辑器同款 `dialog_background.png`（用户 2026-11-25 指定），**不压暗全屏**（同编辑器）
 * - 数据来源 = [PhotoGallery]（只认索引、逐张校验 SHA-256；目录里塞进来的图不会显示）
 * - **左键照片 = 打开「照搬拍摄确认界面」的详情**（[PhotoConfirmScreen] 相册模式：可改名、
 *   切换位置、编辑照片、发送到聊天、保存回相册；标题「照片」、拍摄时间在标题同一行右上角）
 * - **右键照片 = 删除**：第一次右键只上膛（格子红框 + 底部提示「确认删除」），3 秒内再右键才真删
 * - 缩略图：JPEG **按块降采样**解码（见 [PhotoImageCodec.decodeThumbnail]），每帧最多补 2 张，
 *   滚动 / 打开不卡；纹理在 [removed] 统一销毁
 *
 * ⚠ E 键走统一白名单（`isMarketScreen`）⇒ 直接回游戏；Esc 走模组统一的关闭动画
 * ⚠ `shouldPause() = false`：单机打开相册不冻结世界
 *
 * ## 选择模式（2026-11-27，传送点申请图标）
 *
 * `pickMode = true` 时：标题 / 底部提示换成「选择照片」口径，**左键直接把照片原始字节交给
 * [onPick]**（不打开详情）、**右键删除禁用**，返回 / Esc 回 [returnScreen]（不传则仍回快速功能界面）。
 */
class PhotoGalleryScreen(
    private val pickMode: Boolean = false,
    private val returnScreen: Screen? = null,
    private val onPick: ((ByteArray) -> Unit)? = null,
) : Screen(Text.literal("")) {

    private var dialogX = 0
    private var dialogY = 0
    private var dialogW = 0
    private var dialogH = 0
    private var cols = 4
    private var rowsVisible = 3
    private var gridX = 0
    private var gridY = 0
    private var scrollRow = 0

    private var entries: List<PhotoGallery.Entry> = emptyList()

    /** 缩略图纹理：条目 id → 纹理 id（销毁时逐个 destroyTexture） */
    private val thumbs = HashMap<UUID, Identifier>()

    /** 本次界面里解码失败（非哈希问题）的条目：不再重试，留空位 */
    private val thumbFailed = HashSet<UUID>()

    /** 右键删除的上膛状态（3 秒内再右键同一张才删） */
    private var deleteArmedId: UUID? = null
    private var deleteArmedUntil = 0L

    /** 需要重读索引（有条目在显示时被发现损坏） */
    private var needsReload = false

    override fun init() {
        super.init()
        entries = PhotoGallery.all()
        layout()
    }

    private fun layout() {
        dialogW = min(DIALOG_W, width - 8).coerceAtLeast(80)
        dialogH = min(DIALOG_H, height - 8).coerceAtLeast(60)
        dialogX = (width - dialogW) / 2
        dialogY = (height - dialogH) / 2
        val innerW = dialogW - PAD * 2
        val innerH = dialogH - TITLE_H - HINT_ROW_H
        cols = ((innerW + GAP) / (CELL_W + GAP)).coerceAtLeast(1)
        rowsVisible = ((innerH + GAP) / (CELL_H + GAP)).coerceAtLeast(1)
        val gridW = cols * CELL_W + (cols - 1) * GAP
        gridX = dialogX + (dialogW - gridW) / 2
        val gridH = rowsVisible * CELL_H + (rowsVisible - 1) * GAP
        gridY = dialogY + TITLE_H + (innerH - gridH) / 2
        scrollRow = scrollRow.coerceIn(0, maxScrollRow())
    }

    private fun totalRows(): Int = (entries.size + cols - 1) / cols

    private fun maxScrollRow(): Int = max(0, totalRows() - rowsVisible)

    private fun cellRect(slot: Int): IntArray {
        val col = slot % cols
        val row = slot / cols
        return intArrayOf(
            gridX + col * (CELL_W + GAP),
            gridY + row * (CELL_H + GAP),
            CELL_W, CELL_H
        )
    }

    // ── 渲染 ──

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        if (needsReload) {
            needsReload = false
            entries = PhotoGallery.all()
            layout()
        }
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, dialogX, dialogY, dialogW, dialogH,
            0, DIALOG_BACKGROUND_TEX_H
        )
        // 标题下方分割线（颜色与贴图窗口相同）
        val dividerY = dialogY + TITLE_DIVIDER_Y
        context.fill(
            dialogX + PAD, dividerY, dialogX + dialogW - PAD, dividerY + 1,
            0xFF888888.toInt()
        )

        // 标题（金色居中）；数量放**左侧**、返回按钮（图标）放**右侧**（用户 2026-11-25 要求）
        // 标题行整体比原来下移 2px（2026-11-27 用户：按钮与「x 张」都往下一点点）
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable(
                if (pickMode) "cobblemarket.teleport.pick_photo_title"
                else "cobblemarket.photo.gallery_title"
            ).formatted(Formatting.GOLD),
            dialogX + dialogW / 2, dialogY + 10, 0xFFFFFF
        )
        val count = Text.translatable("cobblemarket.photo.gallery_count", entries.size)
        // 给左上角的 info 按钮（16×16）让出位置
        context.drawTextWithShadow(textRenderer, count, dialogX + PAD + 20, dialogY + 10, 0xAAAAAA)
        drawInfoButton(context, mouseX, mouseY)
        drawBackButton(context, mouseX, mouseY)

        if (entries.isEmpty()) {
            context.drawCenteredTextWithShadow(
                textRenderer, Text.translatable("cobblemarket.photo.gallery_empty"),
                dialogX + dialogW / 2, gridY + 40, 0xAAAAAA
            )
            return
        }

        drawGrid(context, mouseX, mouseY)

        // 底部提示：平时说明操作；右键上膛后变成红色的「确认删除」
        val armed = !pickMode && deleteArmedId != null &&
            System.currentTimeMillis() < deleteArmedUntil
        val hint = when {
            armed -> Text.translatable("cobblemarket.photo.delete_confirm").formatted(Formatting.RED)
            pickMode -> Text.translatable("cobblemarket.teleport.pick_photo_hint")
            else -> Text.translatable("cobblemarket.photo.gallery_hint")
        }
        context.drawCenteredTextWithShadow(
            textRenderer, hint,
            dialogX + dialogW / 2, dialogY + dialogH - HINT_ROW_H + 3,
            if (armed) 0xFFFFFF else 0xAAAAAA
        )
    }

    /**
     * 存放路径提示（照「全部交易历史」的 info 按钮模板，2026-11-27 用户要求）：
     * 相册在**玩家本机**的 config 目录里，让玩家自己找得到存放位置。
     *
     * ⚠ 相册是**全自绘界面**（`render` 不调 `super.render`、`mouseClicked` 不调 super）——
     *   信息按钮**不能**用 `addDrawableChild` 加控件（加了也不会画、也点不到，2026-11-27 实测报出）。
     */
    private fun infoButtonRect(): IntArray =
        intArrayOf(dialogX + PAD, dialogY + 6, 16, 16)

    private fun drawInfoButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = infoButtonRect()
        val hovered = inRect(rect, mouseX, mouseY)
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        val iconSize = rect[2] - 4
        val scale = iconSize / INFO_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            (rect[0] + (rect[2] - iconSize) / 2).toDouble(),
            (rect[1] + (rect[3] - iconSize) / 2).toDouble(),
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(INFO_ICON, 0, 0, 0f, 0f, INFO_TEX, INFO_TEX, INFO_TEX, INFO_TEX)
        context.matrices.pop()
        if (hovered) {
            drawTip(
                context,
                Text.translatable(
                    "cobblemarket.photo.gallery_folder_path",
                    "config/cobblemarket/gallery"
                ),
                mouseX, mouseY
            )
        }
    }

    /**
     * 返回按钮（标题行右端）：**与精灵市场 / 位置传送同款 50×16**（图标 48→12），
     * 右缘与 PAD 对齐 —— 不再用相册早期那颗 16×16 小方钮（2026-11-27 用户指出位置大小随意）。
     */
    private fun backButtonRect(): IntArray =
        intArrayOf(dialogX + dialogW - PAD - BACK_W, dialogY + 6, BACK_W, BACK_H)

    private fun drawBackButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val rect = backButtonRect()
        val hovered = inRect(rect, mouseX, mouseY)
        drawNineSlice(
            context, BUTTON_TEXTURE, rect[0], rect[1], rect[2], rect[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        val iconSize = BACK_ICON_SIZE
        val scale = iconSize / BACK_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            (rect[0] + (rect[2] - iconSize) / 2).toDouble(),
            (rect[1] + (rect[3] - iconSize) / 2).toDouble(),
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            BACK_ICON, 0, 0, 0f, 0f,
            BACK_TEX, BACK_TEX, BACK_TEX, BACK_TEX
        )
        context.matrices.pop()
        if (hovered) drawTip(context, Text.translatable("cobblemarket.gui.back"), mouseX, mouseY)
    }

    /**
     * 自绘悬停提示：**优先放在鼠标右侧**（信息按钮在左缘，往左放会顶到屏幕边，
     * 2026-11-27 用户报「为什么顶着屏幕左侧」）；右边放不下再翻到左边。上下不够时翻到上方。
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

    /** 返回上一界面：选择模式回 [returnScreen]，否则回快速功能界面（与拍照取消同一口径） */
    private fun goBack() {
        val target = if (pickMode) returnScreen else null
        if (target != null) {
            client?.setScreen(target)
            return
        }
        returnToQuickShowcase()
    }

    /** 返回上一界面：重新打开快速功能界面（与 `PhotoConfirmScreen.returnToQuickShowcase` 同一口径） */
    private fun returnToQuickShowcase() {
        val minecraft = client ?: return
        val quick = QuickShowcaseScreen(instantDrop = true)
        minecraft.setScreen(quick)
        if (!ClientConfig.quickShowcasePressOnce && !CobbleMarketClient.isQuickShowcaseKeyHeld()) {
            quick.requestClose()
        }
    }

    private fun drawGrid(context: DrawContext, mouseX: Int, mouseY: Int) {
        ensureVisibleThumbs()
        val first = scrollRow * cols
        val slots = cols * rowsVisible
        val armed = deleteArmedId != null && System.currentTimeMillis() < deleteArmedUntil

        // 悬停的格子最后单独画：放大后浮在邻居之上 —— 逻辑照搬 RP 商城 `drawShopCell` 的 grow
        var hoveredSlot = -1
        for (slot in 0 until slots) {
            val index = first + slot
            if (index >= entries.size) break
            if (inRect(cellRect(slot), mouseX, mouseY)) {
                hoveredSlot = slot
                break
            }
        }
        for (slot in 0 until slots) {
            val index = first + slot
            if (index >= entries.size) break
            if (slot == hoveredSlot) continue
            drawCell(context, entries[index], slot, hovered = false, armed = armed)
        }
        if (hoveredSlot >= 0) {
            val index = first + hoveredSlot
            if (index < entries.size) {
                drawCell(context, entries[index], hoveredSlot, hovered = true, armed = armed)
            }
        }

        if (maxScrollRow() > 0) {
            ScrollBar.shared.draw(
                context,
                gridX + cols * (CELL_W + GAP) - GAP + 4,
                gridY,
                rowsVisible * (CELL_H + GAP) - GAP,
                totalRows(),
                rowsVisible,
                scrollRow
            )
        }
    }

    /**
     * 画一格缩略图：**装进现成的相框**（与确认界面 / 聊天预览同一张 `photo_frame.png`）；
     * 悬停时按 [HOVER_SCALE] 放大（仍然以原格子为中心）。
     */
    private fun drawCell(
        context: DrawContext,
        entry: PhotoGallery.Entry,
        slot: Int,
        hovered: Boolean,
        armed: Boolean,
    ) {
        val cell = cellRect(slot)
        val growX = if (hovered) (((CELL_W * HOVER_SCALE) - CELL_W).roundToInt() / 2) else 0
        val frameW = CELL_W + growX * 2
        val frameH = (frameW * PhotoFrame.FRAME_H.toFloat() / PhotoFrame.FRAME_W).roundToInt()
        val x = cell[0] - growX
        val y = cell[1] + (CELL_H - frameH) / 2
        if (armed && deleteArmedId == entry.id) {
            // 删除上膛：红框提示「再点一次就删」
            context.drawBorder(x - 1, y - 1, frameW + 2, frameH + 2, 0xFFFF5555.toInt())
        }
        val texture = thumbs[entry.id]
        if (texture != null) {
            PhotoFrame.draw(context, x.toFloat(), y.toFloat(), frameW.toFloat(), texture, THUMB_W, THUMB_H)
        } else {
            // 缩略图还没解码出来（刚滚进视野）：空相框 + 中央「加载中…」
            PhotoFrame.draw(context, x.toFloat(), y.toFloat(), frameW.toFloat(), null, 0, 0)
            // 解码失败的不提示等待（它永远等不到，画空框即可）
            if (entry.id !in thumbFailed) {
                context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("cobblemarket.gui.loading"),
                    x + frameW / 2, y + (frameH - 8) / 2, 0xAAAAAA
                )
            }
        }
        // 从聊天里**收藏来的**照片：照片**内框**右上角一枚小收藏标记（与贴图窗口收藏过的贴图同款；
        // 自己拍的 / 从确认界面存入的不显示。用户 2026-11-26 要求）
        // ⚠ 不能贴相框角：相框本身有约 4~5px 的边框，贴角会压住边框（2026-11-26 用户截图报出）
        //   ⇒ 按内框（照片区）的右上角定位。
        if (entry.imported) {
            val size = FAVORITE_BADGE_SIZE
            // ⚠ 必须 `toFloat()`：`frameW / FRAME_W` 是 Int/Int = 0（122/640），
            //   缩放系数一归零，徽标就被画到 (x-8, y) = 相框外的左上角（2026-11-27 用户截图报出）
            val badgeScale = frameW / PhotoFrame.FRAME_W.toFloat()
            val badgeX = x + (PhotoFrame.INNER_X + PhotoFrame.INNER_W) * badgeScale - size
            val badgeY = y + PhotoFrame.INNER_Y * badgeScale
            context.matrices.push()
            context.matrices.translate(badgeX.toDouble(), badgeY.toDouble(), 0.0)
            val scale = size / FAVORITES_ICON_TEX.toFloat()
            context.matrices.scale(scale, scale, 1f)
            context.drawTexture(
                FAVORITES_ICON, 0, 0, 0f, 0f,
                FAVORITES_ICON_TEX, FAVORITES_ICON_TEX, FAVORITES_ICON_TEX, FAVORITES_ICON_TEX
            )
            context.matrices.pop()
        }
    }

    // ── 缩略图（只保留当前窗口，滚出即释放；每帧最多补 2 张） ──

    /**
     * **可见即加载、滚出即卸载**（2026-11-25 用户要求）：纹理只保留「可见行 + 上下各 1 行」，
     * 滚出窗口的立即 `destroyTexture` —— 显存恒定（约 5 行 × 4 列 ≈ 20 张 ≈ 3MB），
     * **与相册总张数无关**，相册额度因此可以放宽 / 取消。
     *
     * ⚠ 留上下各 1 行预加载是为了**滚动不闪**：严格只留可见行的话，滚一行要等 4 张重新解码
     *   （每帧只补 2 张），画面会空 1~2 帧；留一行缓冲后单行滚动是现成的。
     * ⚠ 解码失败的记在 [thumbFailed] —— 滚出再滚回来不会反复重试，画空框 + 不提示加载。
     */
    private fun ensureVisibleThumbs() {
        val minecraft = client ?: return
        // 保留窗口：可见行上下各多一行
        val keepFirst = ((scrollRow - 1) * cols).coerceAtLeast(0)
        val keepLast = min(entries.size, (scrollRow + rowsVisible + 1) * cols)
        val keepIds = HashSet<UUID>(keepLast - keepFirst)
        for (i in keepFirst until keepLast) keepIds.add(entries[i].id)
        // 1) 释放滚出窗口的纹理（先释放再加载：滚动时本帧的显存不会再涨一圈）
        for (id in thumbs.keys.filter { it !in keepIds }) {
            thumbs.remove(id)?.let { runCatching { minecraft.textureManager.destroyTexture(it) } }
        }
        // 2) 补可见行（每帧最多 2 张，打开 / 滚动不卡）
        var budget = 2
        val first = scrollRow * cols
        val last = min(entries.size, first + cols * rowsVisible)
        for (i in first until last) {
            val entry = entries[i]
            if (thumbs.containsKey(entry.id) || thumbFailed.contains(entry.id)) continue
            if (budget-- <= 0) return
            val bytes = PhotoGallery.readVerified(entry)
            if (bytes == null) {
                // 被替换 / 损坏：PhotoGallery 已记入 broken，下一帧按新列表重排
                needsReload = true
                continue
            }
            val image = PhotoImageCodec.decodeThumbnail(bytes, THUMB_W, THUMB_H)
            if (image == null) {
                thumbFailed.add(entry.id)
                continue
            }
            val native = PhotoImageCodec.toNativeImage(image)
            val id = PhotoTextureIds.next("photo_thumb")
            val texture = NativeImageBackedTexture(native)
            val registered = runCatching { minecraft.textureManager.registerTexture(id, texture) }.isSuccess
            if (!registered) {
                runCatching { texture.close() }
                thumbFailed.add(entry.id)
                continue
            }
            thumbs[entry.id] = id
        }
    }

    // ── 选择模式：把照片原始字节交给回调（传送点申请图标） ──

    private fun pickEntry(entry: PhotoGallery.Entry) {
        val bytes = PhotoGallery.readVerified(entry)
        if (bytes == null) {
            reportInvalid()
            return
        }
        val callback = onPick
        if (callback == null) {
            reportInvalid()
            return
        }
        playButtonClickSound()
        callback(bytes)
    }

    // ── 打开详情（照搬拍摄确认界面，相册模式） ──

    private fun openEntry(entry: PhotoGallery.Entry) {
        val minecraft = client ?: return
        val bytes = PhotoGallery.readVerified(entry)
        if (bytes == null) {
            reportInvalid()
            return
        }
        val buffered = PhotoImageCodec.decode(bytes)
        if (buffered == null) {
            chat("cobblemarket.photo.load_failed", false)
            playFailSound()
            return
        }
        val native = PhotoImageCodec.toNativeImage(buffered)
        val id = PhotoTextureIds.next("photo_confirm")
        val texture = NativeImageBackedTexture(native)
        val registered = runCatching { minecraft.textureManager.registerTexture(id, texture) }.isSuccess
        if (!registered) {
            runCatching { texture.close() }
            chat("cobblemarket.photo.load_failed", false)
            playFailSound()
            return
        }
        playButtonClickSound()
        minecraft.setScreen(
            PhotoConfirmScreen(
                id, native.width, native.height, bytes,
                if (entry.hasCoords) Triple(entry.x, entry.y, entry.z) else null,
                entry.capturedAt,
                entry.name,
                entry.shareLocation,
                entry.id,
                // 署名随相册条目走（收藏来的照片保留原拍摄者，收藏者不能改）
                entry.signatureUuid,
                entry.signatureName,
                entry.signatureOn
            )
        )
    }

    /** 校验失败：已经不可用（被替换 / 文件坏了），重读索引、从相册里消失 */
    private fun reportInvalid() {
        chat("cobblemarket.photo.expired", false)
        playFailSound()
        needsReload = true
    }

    private fun chat(key: String, success: Boolean) {
        client?.player?.sendMessage(
            Text.translatable(key).formatted(if (success) Formatting.GREEN else Formatting.RED),
            false
        )
    }

    // ── 右键删除（两次确认） ──

    private fun deleteStep(entry: PhotoGallery.Entry) {
        val now = System.currentTimeMillis()
        if (deleteArmedId != entry.id || now > deleteArmedUntil) {
            deleteArmedId = entry.id
            deleteArmedUntil = now + DELETE_ARM_MS
            playButtonClickSound()
            return
        }
        deleteArmedId = null
        deleteArmedUntil = 0
        if (PhotoGallery.delete(entry)) {
            chat("cobblemarket.photo.deleted", true)
            playButtonClickSound()
            entries = PhotoGallery.all()
            scrollRow = scrollRow.coerceIn(0, maxScrollRow())
        } else {
            chat("cobblemarket.photo.delete_failed", false)
            playFailSound()
        }
    }

    // ── 输入 ──

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0 && button != 1) return true
        // 左上角信息按钮：左键打开本机相册目录（右链由 [PhotoGallery.openFolder] 交给系统文件管理器）
        if (inRect(infoButtonRect(), mouseX, mouseY)) {
            if (button == 0) {
                playButtonClickSound()
                PhotoGallery.openFolder()
            }
            return true
        }
        // 右上角返回（图标按钮）
        if (button == 0 && inRect(backButtonRect(), mouseX, mouseY)) {
            playButtonClickSound()
            goBack()
            return true
        }
        val first = scrollRow * cols
        val slots = cols * rowsVisible
        for (slot in 0 until slots) {
            val index = first + slot
            if (index >= entries.size) break
            if (inRect(cellRect(slot), mouseX, mouseY)) {
                val entry = entries[index]
                if (button == 0) {
                    if (pickMode) pickEntry(entry) else openEntry(entry)
                } else if (!pickMode) {
                    deleteStep(entry)
                }
                return true
            }
        }
        // 点空白处：清掉删除上膛
        deleteArmedId = null
        deleteArmedUntil = 0
        if (button == 1) return true
        if (maxScrollRow() > 0) {
            ScrollBar.shared.mouseClicked(mouseX, mouseY, scrollRow)?.let {
                scrollRow = it
                return true
            }
        }
        return true
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontalAmount: Double,
        verticalAmount: Double,
    ): Boolean {
        if (!inRect(dialogX, dialogY, dialogW, dialogH, mouseX, mouseY)) return false
        if (maxScrollRow() <= 0) return true
        scrollRow = (scrollRow - verticalAmount.toInt()).coerceIn(0, maxScrollRow())
        return true
    }

    override fun mouseDragged(
        mouseX: Double,
        mouseY: Double,
        button: Int,
        deltaX: Double,
        deltaY: Double,
    ): Boolean {
        if (maxScrollRow() > 0) {
            ScrollBar.shared.mouseDragged(mouseY, scrollRow)?.let {
                scrollRow = it
                return true
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (ScrollBar.shared.mouseReleased()) return true
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        // ⚠ Esc 自己处理：回**快速功能界面**（与返回按钮 / 拍照取消同一路径）；
        //   交给 super 会被 ScreenMixin 接管成「回游戏」，两个入口的口径就不一致了
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            CloseAnimation.playCloseSound()
            goBack()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun removed() {
        super.removed()
        thumbs.values.forEach { id ->
            runCatching { MinecraftClient.getInstance().textureManager.destroyTexture(id) }
        }
        thumbs.clear()
        ScrollBar.shared.cancel()
    }

    override fun shouldPause() = false

    /**
     * 不画原版背景（与照片编辑器 / 确认界面 / 位置传送界面一致）：
     * 不关的话原版会给整个世界加菜单背景模糊 + 暗色渐变，和相册自身的观感冲突
     * （2026-11-27 用户报「整个界面都是糊的」）。
     */
    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) = Unit

    // ── 小工具 ──

    private fun inRect(rect: IntArray, mouseX: Double, mouseY: Double): Boolean =
        mouseX >= rect[0] && mouseX < rect[0] + rect[2] &&
            mouseY >= rect[1] && mouseY < rect[1] + rect[3]

    private fun inRect(rect: IntArray, mouseX: Int, mouseY: Int): Boolean =
        mouseX >= rect[0] && mouseX < rect[0] + rect[2] &&
            mouseY >= rect[1] && mouseY < rect[1] + rect[3]

    private fun inRect(x: Int, y: Int, w: Int, h: Int, mouseX: Double, mouseY: Double): Boolean =
        mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h

    companion object {
        /** 弹窗设计尺寸（按屏幕钳制，见 [layout]） */
        private const val DIALOG_W = 540
        private const val DIALOG_H = 280

        private const val PAD = 14
        private const val TITLE_H = 32
        /** 标题下方分割线距弹窗顶部的距离（标题文字结束于约 17，内容区从 [TITLE_H] 开始） */
        private const val TITLE_DIVIDER_Y = 24
        /** 底部操作提示行高（左键查看 / 右键删除） */
        private const val HINT_ROW_H = 16
        private const val GAP = 6

        /**
         * 缩略图格：宽高按**相框图**的比例（640×360）⇒ 每格都是一个完整相框；
         * 照片纹理按内框比例（592×312）生成，套框后不变形。纹理 2 倍尺寸，GUI 缩放后也清晰。
         */
        private const val CELL_W = 122
        private const val CELL_H = 69
        private const val THUMB_W = CELL_W * 2
        private const val THUMB_H = 129

        /** 右键删除的「确认」窗口（3 秒内再右键才真删） */
        /** 收藏标记图标（与贴图窗口收藏夹 tab / 右键收藏按钮同一张 48×48 图）与角标边长 */
        private val FAVORITES_ICON =
            Identifier.of("cobblemarket", "textures/gui/icon/favorites.png")
        private const val FAVORITES_ICON_TEX = 48
        private const val FAVORITE_BADGE_SIZE = 8

        private const val DELETE_ARM_MS = 3000L

        /**
         * 悬停放大倍率（逻辑照搬 RP 商城 `drawShopCell`，倍率按相册格子调小 —— 照片占满整格，
         * 1.15 在 122px 宽的格子上显得过大；悬停的格子最后画、浮在邻居之上）
         */
        private const val HOVER_SCALE = 1.08f

        /** 信息按钮（本机相册目录提示）：图标源图 = 项目通用 info 图标 */
        private val INFO_ICON = Identifier.of("cobblemarket", "textures/gui/icon/info.png")
        private const val INFO_TEX = 48

        /** 右上角返回按钮：精灵市场同款 50×16（图标 48→12；图标源图 = 项目通用返回箭头） */
        private const val BACK_W = 50
        private const val BACK_H = 16
        private const val BACK_ICON_SIZE = 12
        private const val BACK_TEX = 48
        private val BACK_ICON =
            Identifier.of("cobblemarket", "textures/gui/button/back.png")
    }
}
