package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.client.ClientConfig
import com.shusheng.cobblemarket.client.CloseAnimation
import com.shusheng.cobblemarket.client.CobbleMarketClient
import com.shusheng.cobblemarket.client.MarketStateCache
import com.shusheng.cobblemarket.client.PhotoFrame
import com.shusheng.cobblemarket.client.PhotoGallery
import com.shusheng.cobblemarket.client.PhotoImageCodec
import com.shusheng.cobblemarket.client.PhotoTipTotals
import com.shusheng.cobblemarket.client.SignedHeadItems
import com.shusheng.cobblemarket.client.drawAmountWithUnit
import com.shusheng.cobblemarket.client.formatBalanceLong
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.client.sha256Hex
import com.shusheng.cobblemarket.network.MarketResultPayload
import com.shusheng.cobblemarket.network.UploadPhotoPayload
import com.shusheng.cobblemarket.platform.sendToServer
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.widget.TextFieldWidget
import net.minecraft.client.texture.NativeImage
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import java.util.UUID

/**
 * **拍照确认界面**（2026-11-20）：相机拍完先给玩家看一眼，点「发送到聊天」才广播全服，点取消丢弃。
 *
 * 形态：**弹窗背景 + 整体居中**，照片**装进相框**显示（相框几何与聊天悬停预览同源，见 [PhotoFrame]）；
 * 相框下方是**照片名字输入框**（可留空，2026-11-20 用户要求），再下面是项目统一样式的按钮。
 * 名字会出现在聊天播报的方括号里（`[名字]`；留空时显示 `[照片]`）。
 *
 * 2026-11-21 新增：
 * - 按钮行最右侧**编辑**按钮（与左侧位置按钮对称）→ [PhotoEditScreen]（画笔 / 橡皮擦 / 贴图 / 撤销）
 *
 * 2026-11-25：居中按钮从「保存到本地」改为**「存入相册」**（写入本地相册，见 [PhotoGallery]）。
 * **相册模式**（[albumEntryId] 非 null）：从相册点开一张照片时复用本界面 —— 标题「照片」、
 * 标题同高度右上角显示拍摄时间、居中按钮变「保存」（把改名 / 编辑 / 位置开关写回相册）、
 * 取消与发送成功后回相册。拍摄时间只进相册，不上传。
 *
 * 照片已经由 [com.shusheng.cobblemarket.client.PhotoCapture] 裁剪 / 压缩好（JPEG ≤256KB），
 * 发送的是同一份字节，所见即所得。
 *
 * ⚠ 纹理由本界面负责销毁（[removed]）。
 * ⚠ 发送后**等服务端回包**再关界面：成功绿字 + 关闭、失败红字 + 留在界面里重试
 *   （冷却 / 开关 / 大小都在服务端判，见 `PhotoNetwork`）。
 */
class PhotoConfirmScreen(
    private val texture: Identifier,
    private val texW: Int,
    private val texH: Int,
    private val photoBytes: ByteArray,
    /** 截图那一刻的玩家位置（「分享拍摄位置」用；不在拍摄时点则不会被记录） */
    private val captureLocation: Triple<Int, Int, Int>?,
    /** 拍摄时间（epoch 毫秒；**只存本地相册**，不上传、不进聊天播报） */
    private val capturedAt: Long,
    /** 从照片编辑器返回时恢复已输入的名字 */
    private val initialName: String = "",
    /** 从照片编辑器返回时恢复「分享拍摄位置」开关 */
    private val initialShareLocation: Boolean = false,
    /**
     * **相册模式**（2026-11-25）：非 null = 本界面是从相册打开的一条已有照片。
     * 标题换成「照片」、标题同高度右上角显示拍摄时间；居中按钮变成「保存」（把改名 / 编辑 /
     * 位置开关写回这条相册条目）；取消 / 发送成功后回相册，而不是快速功能界面。
     */
    private val albumEntryId: UUID? = null,
    /**
     * **署名者 uuid**（空 = 这张照片无主；2026-11-25）：
     * 新拍的照片传**当前玩家**；相册里传条目记下的（收藏来的照片是原拍摄者，可能为空）。
     * 打赏归属/锁定都由服务端按它记（见 `PhotoSignatureLedger`）。
     */
    private val signatureUuid: String = "",
    /** 署名者名字快照（照片左上角显示；改名不改归属） */
    private val signatureName: String = "",
    /** 署名开关的初始状态：新照片默认开；旧相册条目没有署名数据 → 关 */
    private val initialSignatureOn: Boolean = true,
) : Screen(Text.literal("")) {

    /**
     * 相册模式下当前照片的**内容哈希**（累计打赏的查询键）；非相册模式 null。
     *
     * ⚠ 现算当前 `photoBytes` 而不是抄相册索引：从编辑器改完图返回时字节已经变了 ——
     *   改图 = 新照片（打赏从 0 累计，用户 2026-11-25 拍板的语义），要按新字节查。
     */
    private val albumTipsHash: String? = if (albumEntryId != null) sha256Hex(photoBytes) else null

    private var sending = false
    private var sendStartedAt = 0L
    /** 本次界面里已经**手动**存入过相册（按钮置灰，避免同一张重复入库） */
    private var savedToGallery = false

    /**
     * 发送时**自动**存入过相册（2026-11-30）：只用于内部去重（失败重发 / 失败后点「保存」
     * 不再写第二份），**不置灰按钮** —— 发送成功界面会直接关闭，没必要改按钮观感
     * （用户 2026-11-30 指出）。
     */
    private var autoSavedToGallery = false

    /** 是否把拍摄位置叠加到照片右下角（默认关；2026-11-20 用户要求） */
    private var shareLocation = initialShareLocation

    /**
     * 是否启用**署名**（默认开，用户 2026-11-25 要求）：照片左上角显示署名者头像 + 名字，
     * 展示后打赏归署名者。锁定后不能改（见 [signatureLocked]）。
     */
    private var signatureOn = initialSignatureOn && signatureUuid.isNotBlank()

    /** 照片名字输入框（名字会显示在聊天播报的方括号里） */
    private var nameField: TextFieldWidget? = null

    // 布局（init 时按屏幕算一次；resize 会重新 init）
    private var frameW = 0f
    private var frameH = 0f
    private var dialogW = 0
    private var dialogH = 0
    private var dialogX = 0
    private var dialogY = 0
    /** 相框左缘（照片 / 名字框 / 编辑按钮都以它为基准） */
    private var photoLeft = 0

    override fun init() {
        super.init()
        // 相框显示宽：不超过 420，同时整块弹窗（标题 + 相框 + 名字框 + 按钮 + 边距）要放得下屏幕
        val maxByWidth = minOf(420, width - 80)
        val maxByHeight = (height - 130) * PhotoFrame.FRAME_W / PhotoFrame.FRAME_H
        frameW = minOf(maxByWidth, maxByHeight).coerceAtLeast(160).toFloat()
        frameH = PhotoFrame.heightForWidth(frameW)

        // 弹窗宽度至少要放得下底部按钮行（署名 + 位置 + 发送 + 保存 + 取消 + 编辑），窄窗口也不会戳出背景
        val buttonRowW = LOCATION_BTN * 3 + BUTTON_W * 3 + BUTTON_GAP_X * 5
        dialogW = maxOf(frameW.toInt() + DIALOG_SIDE_PAD * 2, buttonRowW + DIALOG_SIDE_PAD * 2)
        dialogH = (TITLE_BLOCK_H + frameH + NAME_GAP + NAME_H + BUTTON_GAP + BUTTON_H +
            DIALOG_BOTTOM_PAD).toInt()
        dialogX = (width - dialogW) / 2
        dialogY = (height - dialogH) / 2
        // 相框在弹窗内水平居中（正常尺寸下就等于 dialogX + 20）
        photoLeft = dialogX + (dialogW - frameW.toInt()) / 2

        // 名字输入框（resize 重建时保留已输入内容；从编辑器回来时用 initialName）
        val fieldY = (dialogY + TITLE_BLOCK_H + frameH + NAME_GAP).toInt()
        val field = TextFieldWidget(
            textRenderer, photoLeft, fieldY, frameW.toInt(), NAME_H,
            Text.literal("")
        )
        field.setMaxLength(MAX_NAME_LENGTH)
        field.text = nameField?.text ?: initialName
        field.setPlaceholder(Text.translatable("cobblemarket.photo.name_hint"))
        field.setEditable(!sending)
        nameField = field
        addDrawableChild(field)
        // 与绑定弹窗一致：打开时不默认聚焦，点了哪个框才开始输入
        setFocused(null)

        // 相册模式：按内容哈希问一次服务端「这张照片累计收到多少打赏」——
        // 回包前左上角不显示，到点自然出现（见 PhotoTipTotals）
        albumTipsHash?.let { PhotoTipTotals.request(it) }
    }

    /**
     * ⚠ **这里必须置空、暗罩在 [render] 开头自己画**（与快速功能界面的标记 / 绑定弹窗同一做法）：
     * `render` 中间的 `super.render`（画名字输入框）会**再次调用 `renderBackground`**，
     * 若在那里画暗罩，第二层暗罩会盖在照片与相框之上 —— 2026-11-20 用户实测
     * 「只有标题、输入框、按钮是高亮，其余都是暗的」就是这个原因。
     */
    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) = Unit

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        // 暗罩（只画一次，在弹窗内容之前）
        drawScreenDimMask(context, width, height)

        // 弹窗背景（与标记 / 绑定弹窗同一张）
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, dialogX, dialogY, dialogW, dialogH,
            0, DIALOG_BACKGROUND_TEX_H
        )
        // 标题：金色、居中、贴在弹窗顶部（项目弹窗统一写法）；相册模式换成「照片」
        val titleKey = if (albumEntryId != null) {
            "cobblemarket.chat.photo_link"
        } else {
            "cobblemarket.photo.confirm_title"
        }
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable(titleKey).formatted(Formatting.GOLD),
            width / 2, dialogY + 8, 0xFFFFFF
        )
        // 相册模式：拍摄时间放在标题同一高度、背景内右上角（用户 2026-11-25 要求）
        if (albumEntryId != null) {
            val time = Text.translatable(
                "cobblemarket.photo.captured_at", PhotoGallery.formatCapturedAt(capturedAt)
            )
            context.drawTextWithShadow(
                textRenderer, time,
                dialogX + dialogW - DIALOG_SIDE_PAD - textRenderer.getWidth(time),
                dialogY + 8, 0xAAAAAA
            )
            // 标题同一高度的**左上角**（拍摄时间的另一边）：这张照片的累计打赏。
            // 主货币在前、RP 在后；从没收到过 / 回包还没到都不画
            albumTipsHash?.let { PhotoTipTotals.get(it) }
                ?.takeIf { !it.isEmpty }
                ?.let { drawTipTotals(context, it) }
        }

        // 照片装进相框（与聊天悬停预览同一套几何）
        val photoX = photoLeft.toFloat()
        val photoTop = dialogY + TITLE_BLOCK_H.toFloat()
        PhotoFrame.draw(context, photoX, photoTop, frameW, texture, texW, texH)
        // 开启署名时，照片**左上角**叠加署名者名字（所见即所得；与坐标同字号；不带头颅）
        if (signatureOn) {
            PhotoFrame.drawSignature(context, photoX, photoTop, frameW, signatureName)
        }
        // 选中「分享拍摄位置」时，照片右下角叠加坐标（所见即所得）
        if (shareLocation) {
            captureLocation?.let {
                PhotoFrame.drawLocation(
                    context, photoX, photoTop, frameW,
                    it.first, it.second, it.third
                )
            }
        }
        // 名字输入框（由 super.render 画）
        super.render(context, mouseX, mouseY, delta)

        // 底部按钮：位置（开关）/ 发送 / 保存到本地 / 取消 / 编辑，整组居中，距弹窗底 10px。
        // 「发送到聊天」受服主照片开关控制：关闭时置灰（拍照 / 预览 / 保存不受影响）
        val (confirmX, confirmY) = confirmButtonOrigin()
        val (saveX, saveY) = saveButtonOrigin()
        val (cancelX, cancelY) = cancelButtonOrigin()
        drawSignatureButton(context, mouseX, mouseY)
        drawLocationButton(context, mouseX, mouseY)
        drawDialogButton(
            context, confirmX, confirmY,
            Text.translatable("cobblemarket.photo.send"), mouseX, mouseY,
            // 拍照总开关关闭时也不能发（入口本来已隐藏，这里是「关之前已经在拍照」的兜底）
            enabled = !sending && MarketStateCache.photoEnabled && MarketStateCache.photoCaptureEnabled
        )
        drawDialogButton(
            context, saveX, saveY,
            Text.translatable(
                if (albumEntryId != null) "cobblemarket.photo.save_changes"
                else "cobblemarket.photo.save_gallery"
            ),
            mouseX, mouseY,
            enabled = !sending && (albumEntryId != null || !savedToGallery)
        )
        drawDialogButton(
            context, cancelX, cancelY,
            Text.translatable("cobblemarket.photo.cancel"), mouseX, mouseY,
            enabled = !sending
        )
        // 编辑按钮在取消右侧，与左侧的位置按钮对称（同为 22×22 方形）
        drawEditButton(context, mouseX, mouseY)

        // 发送按钮被服主关闭时的悬停提示（点击还会有红字 + 失败音）
        if (!sending && (!MarketStateCache.photoEnabled || !MarketStateCache.photoCaptureEnabled) &&
            mouseX in confirmX until confirmX + BUTTON_W &&
            mouseY in confirmY until confirmY + BUTTON_H
        ) {
            drawTip(
                context,
                Text.translatable(
                    if (!MarketStateCache.photoCaptureEnabled) "cobblemarket.photo.capture_disabled"
                    else "cobblemarket.photo.disabled"
                ),
                mouseX, mouseY
            )
        }

        // 发送中提示：输入框与按钮之间那条 10px 的空隙
        if (sending) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.photo.sending"),
                width / 2, nameFieldBottom() + 1, 0xAAAAAA
            )
        }
    }

    private fun nameFieldBottom(): Int =
        (dialogY + TITLE_BLOCK_H + frameH + NAME_GAP).toInt() + NAME_H

    /**
     * 相册详情左上角的**累计打赏**（标题同一高度，与右上角的拍摄时间对称）：
     * `收到打赏 1,200 ₽ 50 Ⓟ` —— **主货币在前、RP 在后**（用户 2026-11-25 要求），
     * 某一侧为 0 就跳过（省宽度）。金额 / 单位走 [drawAmountWithUnit]：主货币是物品本位时
     * 自动画那件物品的图标，RP 画图标，虚拟货币画金色 ₽（与所有金额显示同一口径）。
     */
    private fun drawTipTotals(context: DrawContext, totals: PhotoTipTotals.Totals) {
        var x = dialogX + DIALOG_SIDE_PAD
        val y = dialogY + 8
        val prefix = Text.translatable("cobblemarket.photo.tips_total")
        context.drawTextWithShadow(textRenderer, prefix, x, y, 0xAAAAAA)
        x += textRenderer.getWidth(prefix) + TIPS_GAP
        if (totals.primary > 0) {
            x += drawAmountWithUnit(
                context, textRenderer, formatBalanceLong(totals.primary), false, x, y, 0xFFAA00
            ) + TIPS_GAP
        }
        if (totals.points > 0) {
            drawAmountWithUnit(
                context, textRenderer, formatBalanceLong(totals.points), true, x, y, 0xFFAA00
            )
        }
    }

    /** 弹窗底部按钮（与标记 / 绑定弹窗同款九宫格按钮；[enabled] = false 时变灰、不响应悬停） */
    private fun drawDialogButton(
        context: DrawContext, x: Int, y: Int, text: Text, mouseX: Int, mouseY: Int,
        enabled: Boolean,
    ) {
        val hovered = enabled && mouseX in x until x + BUTTON_W && mouseY in y until y + BUTTON_H
        drawNineSlice(
            context, BUTTON_TEXTURE, x, y, BUTTON_W, BUTTON_H,
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        context.drawCenteredTextWithShadow(
            textRenderer, text, x + BUTTON_W / 2, y + 4,
            if (enabled) 0xFFFFFF else 0xAAAAAA
        )
    }

    /** 按钮行 y（整行共用；位置按钮更高，垂直居中于这一行） */
    private fun buttonRowY(): Int = dialogY + dialogH - DIALOG_BOTTOM_PAD - BUTTON_H

    /** 整组按钮的左缘（署名 22 + 位置 22 + 发送 / 保存 / 取消各 80 + 编辑 22，横向各隔 4） */
    private fun buttonRowStartX(): Int {
        val totalW = LOCATION_BTN * 3 + BUTTON_W * 3 + BUTTON_GAP_X * 5
        return width / 2 - totalW / 2
    }

    /** 位置按钮**左侧**的「署名」开关（2026-11-25） */
    private fun signatureButtonOrigin(): Pair<Int, Int> =
        buttonRowStartX() to (buttonRowY() - (LOCATION_BTN - BUTTON_H) / 2)

    private fun locationButtonOrigin(): Pair<Int, Int> =
        (buttonRowStartX() + LOCATION_BTN + BUTTON_GAP_X) to
            (buttonRowY() - (LOCATION_BTN - BUTTON_H) / 2)

    private fun confirmButtonOrigin(): Pair<Int, Int> =
        (buttonRowStartX() + (LOCATION_BTN + BUTTON_GAP_X) * 2) to buttonRowY()

    private fun saveButtonOrigin(): Pair<Int, Int> =
        (buttonRowStartX() + (LOCATION_BTN + BUTTON_GAP_X) * 2 + BUTTON_W + BUTTON_GAP_X) to buttonRowY()

    private fun cancelButtonOrigin(): Pair<Int, Int> =
        (buttonRowStartX() + (LOCATION_BTN + BUTTON_GAP_X) * 2 + (BUTTON_W + BUTTON_GAP_X) * 2) to buttonRowY()

    /** 取消右侧的「编辑」按钮（22×22，与左侧的署名 / 位置按钮对称，垂直居中于按钮行） */
    private fun editButtonOrigin(): Pair<Int, Int> =
        (buttonRowStartX() + (LOCATION_BTN + BUTTON_GAP_X) * 2 + (BUTTON_W + BUTTON_GAP_X) * 3) to
            (buttonRowY() - (LOCATION_BTN - BUTTON_H) / 2)

    private fun drawEditButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val (x, y) = editButtonOrigin()
        val lockedReason = editLockedReason()
        val hovered = !sending && mouseX in x until x + EDIT_BTN && mouseY in y until y + EDIT_BTN
        drawNineSlice(
            context, BUTTON_TEXTURE, x, y, EDIT_BTN, EDIT_BTN,
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        val iconSize = EDIT_BTN - 4
        val scale = iconSize / EDIT_ICON_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            x + (EDIT_BTN - iconSize) / 2.0,
            y + (EDIT_BTN - iconSize) / 2.0,
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            EDIT_ICON, 0, 0, 0f, 0f,
            EDIT_ICON_TEX, EDIT_ICON_TEX, EDIT_ICON_TEX, EDIT_ICON_TEX
        )
        context.matrices.pop()
        // 他人署名的照片：置灰（与署名按钮同一观感），点击给失败音 + 提示
        if (lockedReason != null) {
            context.fill(x, y, x + EDIT_BTN, y + EDIT_BTN, 0x66000000)
        }
        if (hovered) {
            drawTip(
                context, Text.translatable(lockedReason ?: "cobblemarket.photo.edit_tip"),
                mouseX, mouseY, preferRight = true
            )
        }
    }

    /**
     * 编辑按钮被锁定的原因（null = 可编辑）：**他人署名的照片不能编辑**。
     *
     * ⚠ 2026-11-26 用户发现的绕过：B 收藏 A 的照片后用画笔点一个非常小的点 → 内容哈希变了
     * → 服务端视为全新照片（无署名登记）→ 打赏归 B。禁止编辑是唯一能挡住正常客户端操作的办法。
     * 无主照片（原作者已放弃署名）和自己的照片仍可编辑。
     */
    private fun editLockedReason(): String? {
        if (signatureUuid.isBlank()) return null
        val me = client?.player?.uuid?.toString()
        return if (signatureUuid != me) "cobblemarket.photo.edit_locked" else null
    }

    /**
     * 署名按钮**被锁定的原因**（null = 可以切换）。三种原因对应三句不同的提示词条：
     * - **无主照片**（旧照片 / 别人取消署名后的副本）→ 不能署名
     * - **他人的署名**（收藏来的照片）→ 不能取消别人的署名
     * - **本人署名但已收到过打赏**（用户 2026-11-25 拍板）→ 不能再取消
     *
     * ⚠ 别只返回 boolean：2026-11-26 用户实测「收藏别人的照片，点击后提示成『已收到过打赏』」——
     * 就是因为点击处只分了「无主 / 其他」，把「他人署名」和「本人已打赏」混在一句里。
     *
     * 锁定判定复用相册详情已在查的累计打赏（[PhotoTipTotals]）；拍照模式永远不会锁定。
     */
    private fun signatureLockedReason(): String? {
        if (signatureUuid.isBlank()) return "cobblemarket.photo.signature_none"
        val me = client?.player?.uuid?.toString()
        if (signatureUuid != me) return "cobblemarket.photo.signature_locked_hint"
        val hash = albumTipsHash ?: return null
        return if (PhotoTipTotals.get(hash)?.let { !it.isEmpty } == true) {
            "cobblemarket.photo.signature_locked"
        } else {
            null
        }
    }

    private fun signatureLocked(): Boolean = signatureLockedReason() != null

    /**
     * **署名**开关按钮（位置按钮**左侧**，22×22，普通 / 悬停 / 选中三段，2026-11-25）：
     * 图标 = 署名者的玩家头颅（按 uuid 实时解析皮肤 —— 与贴图彩蛋同一来源，换皮肤立即生效）。
     * 未选中 / 锁定时压暗（与九宫格按钮的 `dimmed` 同一观感）；锁定仍可点，点给失败音 + 提示。
     */
    private fun drawSignatureButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val (x, y) = signatureButtonOrigin()
        val lockedReason = signatureLockedReason()
        val hovered = !sending && mouseX in x until x + LOCATION_BTN &&
            mouseY in y until y + LOCATION_BTN
        val state = when {
            signatureOn -> 2
            hovered -> 1
            else -> 0
        }
        drawNineSlice(context, BUTTON_TEXTURE, x, y, LOCATION_BTN, LOCATION_BTN, state, BUTTON_TEX_H)
        // 图标：**署名者**的头颅。
        // ⚠ 无主照片（signatureUuid 为空）**不画任何头颅** —— 之前退回「当前玩家自己的头」，
        //   玩家看到的是自己的皮肤（默认 Alex 等），会误以为那张照片署了别人/自己
        //   （2026-11-26 用户实测报出）。空按钮 + 置灰 + 悬停提示即可。
        val uuid = runCatching { UUID.fromString(signatureUuid) }.getOrNull()
        if (uuid != null) {
            // 走 SignedHeadItems：异步解析真实皮肤并缓存（直接 GameProfile(uuid, name) 会显示默认皮肤）
            val stack = SignedHeadItems.get(uuid, signatureName)
            val iconSize = LOCATION_BTN - 4
            context.matrices.push()
            context.matrices.translate(
                (x + (LOCATION_BTN - iconSize) / 2).toDouble(),
                (y + (LOCATION_BTN - iconSize) / 2).toDouble(),
                0.0
            )
            context.matrices.scale(iconSize / 16f, iconSize / 16f, 1f)
            context.drawItem(stack, 0, 0)
            context.matrices.pop()
        }
        if (!signatureOn || lockedReason != null) {
            context.fill(x, y, x + LOCATION_BTN, y + LOCATION_BTN, 0x66000000)
        }
        if (hovered) {
            // 锁定 / 无主时的原因走悬停提示（点击另有失败音 + 红字，见 mouseClicked）；
            // 三种锁定原因各有一句词条，别再按 boolean 合并
            drawTip(
                context,
                Text.translatable(lockedReason ?: "cobblemarket.photo.signature_hint"),
                mouseX, mouseY
            )
        }
    }

    /**
     * **分享拍摄位置**开关按钮（发送按钮左侧，22×22，普通 / 悬停 / 选中三段）。
     * 选中后照片右下角叠加 X / Y / Z；图标 48→18 居中。
     */
    private fun drawLocationButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val (x, y) = locationButtonOrigin()
        val hovered = !sending && mouseX in x until x + LOCATION_BTN &&
            mouseY in y until y + LOCATION_BTN
        val state = when {
            shareLocation -> 2
            hovered -> 1
            else -> 0
        }
        drawNineSlice(context, BUTTON_TEXTURE, x, y, LOCATION_BTN, LOCATION_BTN, state, BUTTON_TEX_H)
        val iconSize = LOCATION_BTN - 4
        val scale = iconSize / LOCATION_ICON_TEX.toFloat()
        context.matrices.push()
        context.matrices.translate(
            x + (LOCATION_BTN - iconSize) / 2.0,
            y + (LOCATION_BTN - iconSize) / 2.0,
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(
            LOCATION_ICON, 0, 0, 0f, 0f,
            LOCATION_ICON_TEX, LOCATION_ICON_TEX, LOCATION_ICON_TEX, LOCATION_ICON_TEX
        )
        context.matrices.pop()

        if (hovered) {
            // 悬停窗只显示坐标（用户 2026-11-25 要求）；没记坐标时显示占位
            val coords = captureLocation
            val text = if (coords == null) {
                Text.literal("—")
            } else {
                Text.literal("X: ${coords.first}  Y: ${coords.second}  Z: ${coords.third}")
            }
            drawTip(context, text, mouseX, mouseY)
        }
    }

    /**
     * 自绘悬停提示（鼠标左下，样式同项目其余自绘悬停窗）。
     * [preferRight] = true 时放**鼠标右侧**（编辑按钮在按钮行最右，左下提示会压住相邻按钮，
     * 2026-11-27 用户要求）；右侧放不下自动回退左侧。
     */
    private fun drawTip(context: DrawContext, text: Text, mouseX: Int, mouseY: Int, preferRight: Boolean = false) {
        val padding = 4
        val w = textRenderer.getWidth(text) + padding * 2
        val h = textRenderer.fontHeight + padding * 2
        var x = if (preferRight) mouseX + 12 else mouseX - w
        if (preferRight && x + w > width - 4) x = mouseX - 12 - w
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

    /**
     * 发送入口（按钮 / Enter）：服主关闭照片展示时 → **红字 + 失败音**，不发包
     * （置灰只是视觉，点击必须给反馈；项目惯例）。服务端上传处还会再兜一层。
     */
    private fun trySend() {
        if (sending) return
        if (!MarketStateCache.photoEnabled) {
            client?.player?.sendMessage(
                Text.translatable("cobblemarket.photo.disabled").formatted(Formatting.RED),
                false
            )
            playFailSound()
            return
        }
        send()
    }

    private fun send() {
        if (sending) return
        // **发送 = 自动存入本地相册**（2026-11-30 用户报告）：原来直接发到聊天时照片只存在
        // 服务器（7 天后清理），玩家本机相册里没有。相册模式（本来就在相册）/
        // 本次界面已手动存过 → 不重复入库。
        autoSaveToGallery()
        playButtonClickSound()
        sending = true
        sendStartedAt = System.currentTimeMillis()
        nameField?.setEditable(false)
        // 位置只在选中且有坐标时启用；名字原样发上去，服务端会清洗控制字符并截到 32 字符
        val locationEnabled = shareLocation && captureLocation != null
        sendToServer(
            UploadPhotoPayload(
                photoBytes,
                nameField?.text.orEmpty(),
                locationEnabled,
                captureLocation?.first ?: 0,
                captureLocation?.second ?: 0,
                captureLocation?.third ?: 0,
                // 署名：**服务端按内容哈希登记为准**，这里只是"我这张照片要署名给谁"的声明
                signatureUuid = if (signatureOn) signatureUuid else ""
            )
        )
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button == 0 && !sending) {
            // 编辑（相框右上角悬浮按钮）
            val (editX, editY) = editButtonOrigin()
            if (mouseX >= editX && mouseX < editX + EDIT_BTN &&
                mouseY >= editY && mouseY < editY + EDIT_BTN
            ) {
                val lockedReason = editLockedReason()
                if (lockedReason != null) {
                    // 他人署名的照片：置灰但保留可点击性，点了给失败音 + 提示
                    playFailSound()
                    client?.player?.sendMessage(
                        Text.translatable(lockedReason).formatted(Formatting.RED), false
                    )
                } else {
                    openEditor()
                }
                return true
            }

            // 署名开关（位置按钮左侧）
            val (sigX, sigY) = signatureButtonOrigin()
            if (mouseX >= sigX && mouseX < sigX + LOCATION_BTN &&
                mouseY >= sigY && mouseY < sigY + LOCATION_BTN
            ) {
                // 锁定（无主 / 他人署名 / 已收到打赏）：置灰但保留可点击性，点了给失败音 + **对应原因**的提示
                val lockedReason = signatureLockedReason()
                when {
                    lockedReason != null -> {
                        playFailSound()
                        client?.player?.sendMessage(
                            Text.translatable(lockedReason).formatted(Formatting.RED), false
                        )
                    }
                    else -> {
                        signatureOn = !signatureOn
                        playButtonClickSound()
                    }
                }
                return true
            }

            // 位置开关（发送按钮左侧）
            val (locationX, locationY) = locationButtonOrigin()
            if (mouseX >= locationX && mouseX < locationX + LOCATION_BTN &&
                mouseY >= locationY && mouseY < locationY + LOCATION_BTN
            ) {
                shareLocation = !shareLocation
                playButtonClickSound()
                return true
            }

            val (confirmX, confirmY) = confirmButtonOrigin()
            if (mouseX >= confirmX && mouseX < confirmX + BUTTON_W &&
                mouseY >= confirmY && mouseY < confirmY + BUTTON_H
            ) {
                trySend()
                return true
            }
            val (saveX, saveY) = saveButtonOrigin()
            if (mouseX >= saveX && mouseX < saveX + BUTTON_W &&
                mouseY >= saveY && mouseY < saveY + BUTTON_H
            ) {
                if (albumEntryId != null) saveAlbumChanges() else saveToGallery()
                return true
            }
            val (cancelX, cancelY) = cancelButtonOrigin()
            if (mouseX >= cancelX && mouseX < cancelX + BUTTON_W &&
                mouseY >= cancelY && mouseY < cancelY + BUTTON_H
            ) {
                playButtonClickSound()
                close()
                return true
            }
        }
        // 点输入框交给 super 切焦点；点弹窗内空白则显式失焦（与绑定弹窗同口径）
        val onField = nameField?.isMouseOver(mouseX, mouseY) == true
        super.mouseClicked(mouseX, mouseY, button)
        if (!onField) {
            nameField?.setFocused(false)
            setFocused(null)
        }
        // 弹窗独占：点在别处也吞掉，避免点穿到世界
        return true
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        // ⚠ Esc 必须自己处理：交给 super 会被 ScreenMixin 接管成「上滑回游戏」动画，
        //   与取消按钮「回快速功能界面」的口径不一致（1.3.9 遗留，2026-11-21 修）
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (!sending) {
                CloseAnimation.playCloseSound()
                close()
            }
            return true
        }
        // Enter = 发送（同样受照片开关约束）
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            trySend()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    /**
     * 打开照片编辑器：**必须在 `setScreen` 之前**把当前纹理的像素复制出来 ——
     * `setScreen` 会先触发本界面 `removed()` 销毁纹理。
     * 纹理取不到时回退用 JPEG 字节解码；两者都失败就红字 + 失败音，留在确认界面。
     */
    private fun openEditor() {
        if (sending) return
        // 防御：他人署名的照片任何路径都不该进编辑器（按钮已拦，这里再兜一道）
        if (editLockedReason() != null) return
        val minecraft = client ?: return
        val source = (minecraft.textureManager.getTexture(texture) as? NativeImageBackedTexture)?.getImage()
        val copy = source?.let {
            runCatching {
                NativeImage(it.width, it.height, false).also { image -> image.copyFrom(it) }
            }.getOrNull()
        } ?: PhotoImageCodec.decode(photoBytes)?.let { PhotoImageCodec.toNativeImage(it) }
        if (copy == null) {
            minecraft.player?.sendMessage(
                Text.translatable("cobblemarket.photo.load_failed").formatted(Formatting.RED), false
            )
            playFailSound()
            return
        }
        playButtonClickSound()
        minecraft.setScreen(
            PhotoEditScreen(
                copy, photoBytes, captureLocation, capturedAt,
                nameField?.text.orEmpty(), shareLocation, albumEntryId,
                signatureUuid, signatureName, signatureOn
            )
        )
    }

    /**
     * **发送时自动存入相册**（2026-11-30 用户报告「拍完直接展示到聊天，不应该自动保存到图库吗」）：
     * 与「存入相册」同一份数据 / 同一套字段；相册模式（照片本来就在相册）或本次界面已存过则跳过。
     * 静默执行（不播额外的点击音、不刷屏）：入库成功后相册里直接能看到；写盘失败才红字提示。
     */
    private fun autoSaveToGallery() {
        if (albumEntryId != null || savedToGallery || autoSavedToGallery) return
        val locationEnabled = shareLocation && captureLocation != null
        val entry = PhotoGallery.save(
            photoBytes,
            nameField?.text.orEmpty(),
            texW,
            texH,
            capturedAt,
            captureLocation,
            locationEnabled,
            signatureOn,
            signatureUuid,
            signatureName
        )
        if (entry != null) {
            autoSavedToGallery = true
        } else {
            client?.player?.sendMessage(
                Text.translatable("cobblemarket.photo.save_failed").formatted(Formatting.RED), false
            )
        }
    }

    /**
     * 存入相册（`config/cobblemarket/gallery/`）：内容 = 当前 `photoBytes` 原样
     * （与「发送到聊天」完全一致），同时记下名字 / 拍摄时间 / 坐标。
     * 只是本地操作，不受服主照片开关约束；入库后本界面把按钮置灰，避免同一张重复入库。
     * ⚠ 不再提供「导出到 screenshots」——相册本身就是本地保存（用户 2026-11-25 确认）。
     */
    private fun saveToGallery() {
        if (sending || savedToGallery) return
        val minecraft = client ?: return
        // 发送时已经自动存过（例如发送失败留在界面里）⇒ 不再写第二份，只给「已存入相册」反馈
        if (autoSavedToGallery) {
            playButtonClickSound()
            savedToGallery = true
            minecraft.player?.sendMessage(
                Text.translatable("cobblemarket.photo.stored").formatted(Formatting.GREEN), false
            )
            CobbleMarketClient.playResultSound(true)
            return
        }
        playButtonClickSound()
        val locationEnabled = shareLocation && captureLocation != null
        val entry = PhotoGallery.save(
            photoBytes,
            nameField?.text.orEmpty(),
            texW,
            texH,
            capturedAt,
            captureLocation,   // 坐标总是记下（本地元数据，相册里可以再开关）
            locationEnabled,   // 「分享拍摄位置」的初始状态
            signatureOn,       // 署名开关（新照片默认开）
            signatureUuid,     // 署名者 uuid（新照片 = 当前玩家）
            signatureName
        )
        if (entry == null) {
            minecraft.player?.sendMessage(
                Text.translatable("cobblemarket.photo.save_failed").formatted(Formatting.RED), false
            )
            playFailSound()
            return
        }
        savedToGallery = true
        minecraft.player?.sendMessage(
            Text.translatable("cobblemarket.photo.stored").formatted(Formatting.GREEN), false
        )
        CobbleMarketClient.playResultSound(true)
    }

    /**
     * 相册模式：把当前（可能编辑过的）照片、名字与位置开关写回相册条目。
     *
     * **未修改时是空操作**（2026-12-01 用户报告）：先和相册索引比对，完全一致就只保留
     * 按钮本身的点击音 —— 不写盘、不弹「已保存」、不播成功音，避免连点反复同步写盘（掉帧）
     * 与非原子覆盖风险。比对对象是**索引**而不是"打开时的快照"：从编辑器改完图返回时
     * 初始字节已变、索引里还是旧图，必须能判断出"确实改了"。
     */
    private fun saveAlbumChanges() {
        if (sending) return
        val id = albumEntryId ?: return
        val minecraft = client ?: return
        val name = nameField?.text.orEmpty()
        val locationEnabled = shareLocation && captureLocation != null
        playButtonClickSound()
        if (PhotoGallery.isUnchanged(id, photoBytes, name, locationEnabled, texW, texH, signatureOn)) {
            return
        }
        val ok = PhotoGallery.update(
            id,
            photoBytes,
            name,
            locationEnabled,
            texW,
            texH,
            // 署名开关写回相册（署名者身份不在这里改 —— 拍照时定下的）
            signatureOn
        )
        if (!ok) {
            minecraft.player?.sendMessage(
                Text.translatable("cobblemarket.photo.save_failed").formatted(Formatting.RED), false
            )
            playFailSound()
            return
        }
        minecraft.player?.sendMessage(
            Text.translatable("cobblemarket.photo.saved_changes").formatted(Formatting.GREEN), false
        )
        CobbleMarketClient.playResultSound(true)
    }

    /** 服务端回包（`CobbleMarketClient` 分发）：成功关闭、失败留在界面里重试 */
    fun onMarketResult(payload: MarketResultPayload) {
        client?.player?.sendMessage(
            payload.message.copy().formatted(if (payload.success) Formatting.GREEN else Formatting.RED),
            false
        )
        if (payload.success) {
            // 展示完成：三框上收的关闭动画回游戏（与精灵 / 物品 / ID 卡展示一致）
            closeAfterSuccessfulShare()
        } else {
            sending = false
            nameField?.setEditable(true)
        }
    }

    override fun tick() {
        super.tick()
        // 回包一直没来（掉线等）也要解锁，别让界面永久卡在「发送中」
        if (sending && System.currentTimeMillis() - sendStartedAt > SEND_TIMEOUT_MS) {
            sending = false
            nameField?.setEditable(true)
        }
    }

    /**
     * **取消**（取消按钮 / Esc）：回到快速功能界面，与标记 / 绑定弹窗的取消逻辑一致
     * （2026-11-20 用户要求）。三框**直接原地出现**（不重播下落）；按住模式且快速键已松开时
     * 与「弹窗会话结束」同一口径立即收起，按一下模式则停留在快速功能界面。
     */
    private fun returnToQuickShowcase() {
        val minecraft = client ?: return
        val quick = QuickShowcaseScreen(instantDrop = true)
        minecraft.setScreen(quick)
        if (!ClientConfig.quickShowcasePressOnce && !CobbleMarketClient.isQuickShowcaseKeyHeld()) {
            quick.requestClose()
        }
    }

    /**
     * **发送成功**（回包到达后）：播放**关闭动画**回游戏 —— 与展示精灵 / 物品 / ID 卡完全一致：
     * 三框原地出现后向上收起（[QuickShowcaseScreen.requestClose]），而不是回快速功能界面停留。
     * （2026-11-20 用户纠正：只有取消才回快速界面，发送成功是"展示完成"的收尾。）
     */
    private fun closeAfterSuccessfulShare() {
        val minecraft = client ?: return
        // 相册模式：发送成功回相册（重新进相册会重读索引）
        if (albumEntryId != null) {
            minecraft.setScreen(PhotoGalleryScreen())
            return
        }
        val quick = QuickShowcaseScreen(instantDrop = true)
        minecraft.setScreen(quick)
        quick.requestClose()
    }

    /** 只有取消（按钮 / Esc）走这里；发送成功走 [closeAfterSuccessfulShare] */
    override fun close() {
        // 相册模式：取消回相册
        if (albumEntryId != null) {
            client?.setScreen(PhotoGalleryScreen())
            return
        }
        returnToQuickShowcase()
    }

    override fun removed() {
        super.removed()
        runCatching { MinecraftClient.getInstance().textureManager.destroyTexture(texture) }
    }

    override fun shouldPause() = false

    companion object {
        /** 弹窗左右内边距（相框 / 名字框与弹窗边缘之间） */
        private const val DIALOG_SIDE_PAD = 20

        /** 累计打赏行里「标签 / 主货币 / RP」之间的间隙（像素，不用空格） */
        private const val TIPS_GAP = 4

        /** 标题区总高：顶部 8 + 标题 8 + 与相框的间隙 10 */
        private const val TITLE_BLOCK_H = 26

        /** 相框与名字输入框之间的空隙 */
        private const val NAME_GAP = 10

        /** 名字输入框高度 */
        private const val NAME_H = 18

        /** 名字输入框与按钮行之间的空隙（发送中提示画在这里） */
        private const val BUTTON_GAP = 10

        private const val BUTTON_W = 80
        private const val BUTTON_H = 16

        /** 位置开关按钮（方形，比文字按钮高，视觉上垂直居中于按钮行） */
        private const val LOCATION_BTN = 22
        private const val LOCATION_ICON_TEX = 48
        private val LOCATION_ICON =
            Identifier.of("cobblemarket", "textures/gui/icon/location.png")

        /** 「编辑」按钮（取消右侧，与左侧位置按钮对称） */
        private const val EDIT_BTN = 22
        private const val EDIT_ICON_TEX = 48
        private val EDIT_ICON =
            Identifier.of("cobblemarket", "textures/gui/icon/photo_edit.png")

        /** 按钮之间的横向间距 */
        private const val BUTTON_GAP_X = 4

        /** 按钮距弹窗底（与其余弹窗统一 10px） */
        private const val DIALOG_BOTTOM_PAD = 10

        /** 名字长度上限（与服务端截断长度一致） */
        private const val MAX_NAME_LENGTH = 32

        /** 发送等待回包的超时（超过解锁按钮；服务端冷却仍会兜底拒绝重复发送） */
        private const val SEND_TIMEOUT_MS = 5_000L
    }
}
