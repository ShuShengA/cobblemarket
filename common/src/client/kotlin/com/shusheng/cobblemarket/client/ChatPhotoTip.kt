package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.currency.CurrencyService
import com.shusheng.cobblemarket.currency.MarketCurrency
import com.shusheng.cobblemarket.network.MarketResultPayload
import com.shusheng.cobblemarket.network.TipPhotoPayload
import com.shusheng.cobblemarket.platform.sendToServer
import com.shusheng.cobblemarket.screen.BUTTON_TEX_H
import com.shusheng.cobblemarket.screen.BUTTON_TEXTURE
import com.shusheng.cobblemarket.screen.DIALOG_BACKGROUND_TEX_H
import com.shusheng.cobblemarket.screen.DIALOG_BACKGROUND_TEXTURE
import com.shusheng.cobblemarket.screen.drawNineSlice
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.DrawContext
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW

/**
 * **聊天照片打赏条**（2026-11-25）：聊天里照片大图**下方**一条长条（背景照搬监视 HUD 的按钮排）：
 * 金额输入框 → 货币切换按钮（紧贴）→ 打赏按钮。
 *
 * 交互：先把照片播报**点成常驻**（否则鼠标一离开播报，大图连同长条一起收起），
 * 再点输入框输入金额（只收数字，回车提交、Esc 退出）、点货币按钮切主货币 ↔ RP、点「打赏」发送。
 * 货币切换复用市场那套：`MarketStateCache.marketCurrency` + RP 三态图标 + `PointsStateCache` 门控
 * （玩家间 RP 交易未开时不会切到 RP）。
 *
 * ⚠ 打赏**不改变照片保留策略**：照片被清理后长条随大图一起不显示（点播报只会看到「照片已失效」）。
 * ⚠ 自己的照片由服务端拒绝（客户端拿不到照片所有者，只能服务端判）。
 */
object ChatPhotoTip {

    private const val BAR_H = 22
    private const val BAR_GAP = 4
    private const val INNER_PAD = 4
    private const val INPUT_W = 96
    private const val INPUT_H = 14
    private const val CTRL = 16
    /** 收藏按钮（打赏条**第一个**按钮，2026-11-25）：与货币按钮同尺寸 */
    private const val FAV_W = CTRL
    private const val TIP_W = 48
    private const val GAP = 4
    /**
     * 输入框与货币按钮之间的间隙：输入框有一条 1px 边框，紧贴时按钮会盖住它、看起来"粘"在一起
     * （2026-11-26 用户截图报「像是和输入框重合」）⇒ 边框外再留 1px 空。
     */
    private const val INPUT_CURRENCY_GAP = 2
    // [收藏] [金额输入框] [货币切换（贴输入框右缘，留 1px 空隙）] [打赏]
    private const val CONTENT_W = FAV_W + GAP + INPUT_W + INPUT_CURRENCY_GAP + CTRL + GAP + TIP_W

    /** 收藏按钮图标（与照片编辑器贴图收藏夹 tab 同一张图） */
    private val FAVORITES_ICON = Identifier.of("cobblemarket", "textures/gui/icon/favorites.png")
    private const val BAR_W = CONTENT_W + INNER_PAD * 2
    private const val MAX_DIGITS = 9

    /** 回包超时（掉线等情况下解锁按钮） */
    private const val REQUEST_TIMEOUT_MS = 10_000L

    /** 长条最近一次被画出来的时刻 —— 输入 / 点击只在「刚画过」时生效（预览收起后自动失效） */
    private var lastRenderedAt = 0L

    private var currentPhotoId: String? = null
    private var amount = ""
    private var focused = false
    private var pending = false
    private var pendingSince = 0L

    private var barRect = intArrayOf(0, 0, 0, 0)
    private var favoriteRect = intArrayOf(0, 0, 0, 0)
    private var inputRect = intArrayOf(0, 0, 0, 0)
    private var currencyRect = intArrayOf(0, 0, 0, 0)
    private var tipRect = intArrayOf(0, 0, 0, 0)

    /** 当前照片是否已在本地相册里（收藏按钮选中态）；null = 还没算 / 数据没到 */
    private var favoriteState: Boolean? = null
    /** [favoriteState] 对应的是哪张照片（换照片要重算） */
    private var favoriteStateId: String? = null

    /** 相框下方要为长条让出的总高度（`ChatObjectPreview` 算相框最大高度时用） */
    fun reservedBelowFrame(): Int = BAR_H + BAR_GAP

    /**
     * 画长条（由 `ChatObjectPreview.drawPhoto` 在相框画完后调用）。
     * 命中区记录在 [barRect] / [inputRect] / [currencyRect] / [tipRect]，供鼠标 / 键盘转发使用。
     */
    fun renderBar(
        context: DrawContext,
        mouseX: Int,
        mouseY: Int,
        photoId: String,
        frameLeft: Float,
        frameTop: Float,
        frameW: Float,
        frameH: Float,
    ) {
        if (photoId != currentPhotoId) {
            currentPhotoId = photoId
            amount = ""
            focused = false
            pending = false
            favoriteState = null
            favoriteStateId = null
        }
        // 「已在相册里」按**内容哈希**算一次（字节 ≤256KB + SHA-256，不能每帧重算）；
        // 照片数据还没到（onPhotoData 之前）就等下一帧
        if (favoriteStateId != photoId) {
            favoriteStateId = photoId
            favoriteState = null
        }
        if (favoriteState == null) {
            ChatObjectPreview.photoForFavorite(photoId)?.let { fav ->
                val hash = sha256Hex(fav.bytes)
                favoriteState = PhotoGallery.all().any { it.sha256 == hash }
            }
        }
        if (pending && System.currentTimeMillis() - pendingSince > REQUEST_TIMEOUT_MS) pending = false

        val textRenderer = MinecraftClient.getInstance().textRenderer
        val screenW = context.scaledWindowWidth
        val barX = ((frameLeft + frameW / 2f) - BAR_W / 2f).toInt()
            .coerceIn(4, (screenW - BAR_W - 4).coerceAtLeast(4))
        val barY = (frameTop + frameH + BAR_GAP).toInt()
        barRect = intArrayOf(barX, barY, BAR_W, BAR_H)
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, barX, barY, BAR_W, BAR_H,
            0, DIALOG_BACKGROUND_TEX_H
        )

        var x = barX + (BAR_W - CONTENT_W) / 2
        val rowY = barY + (BAR_H - CTRL) / 2
        // 第一个按钮：收藏到本地相册（选中态 = 已在相册里）
        favoriteRect = intArrayOf(x, rowY, FAV_W, CTRL)
        drawFavoriteButton(context, mouseX, mouseY)
        x += FAV_W + GAP
        inputRect = intArrayOf(x, barY + (BAR_H - INPUT_H) / 2, INPUT_W, INPUT_H)
        drawInput(context, textRenderer)
        x += INPUT_W + INPUT_CURRENCY_GAP
        currencyRect = intArrayOf(x, rowY, CTRL, CTRL)
        drawCurrencyButton(context, textRenderer, mouseX, mouseY)
        x += CTRL + GAP
        tipRect = intArrayOf(x, rowY, TIP_W, CTRL)
        drawTipButton(context, textRenderer, mouseX, mouseY)
        lastRenderedAt = System.currentTimeMillis()
    }

    private fun drawInput(context: DrawContext, textRenderer: net.minecraft.client.font.TextRenderer) {
        val r = inputRect
        context.fill(r[0], r[1], r[0] + r[2], r[1] + r[3], 0xFF000000.toInt())
        context.drawBorder(
            r[0] - 1, r[1] - 1, r[2] + 2, r[3] + 2,
            if (focused) 0xFFFFFFFF.toInt() else 0xFF888888.toInt()
        )
        val text = if (amount.isEmpty()) Text.translatable("cobblemarket.tip.amount_hint")
        else Text.literal(amount)
        context.drawTextWithShadow(
            textRenderer, text, r[0] + 4, r[1] + (r[3] - 8) / 2,
            if (amount.isEmpty()) 0x777777 else 0xFFFFFF
        )
        if (focused && System.currentTimeMillis() / 500L % 2L == 0L) {
            val caretX = if (amount.isEmpty()) r[0] + 4 else r[0] + 4 + textRenderer.getWidth(amount)
            context.fill(caretX, r[1] + 3, caretX + 1, r[1] + r[3] - 3, 0xFFFFFFFF.toInt())
        }
    }

    /** 打赏条第一个按钮：**收藏到本地相册**（选中态 = 这张照片已在相册里）。 */
    private fun drawFavoriteButton(context: DrawContext, mouseX: Int, mouseY: Int) {
        val r = favoriteRect
        val active = favoriteState == true
        val hovered = inRect(r, mouseX, mouseY)
        drawNineSlice(
            context, BUTTON_TEXTURE, r[0], r[1], r[2], r[3],
            if (active) 2 else if (hovered) 1 else 0, BUTTON_TEX_H
        )
        // 图标：与贴图窗口收藏夹 tab 同一张 48×48 图，缩到按钮内
        val iconSize = r[2] - 4
        val scale = iconSize / 48f
        context.matrices.push()
        context.matrices.translate(
            (r[0] + (r[2] - iconSize) / 2).toDouble(),
            (r[1] + (r[3] - iconSize) / 2).toDouble(),
            0.0
        )
        context.matrices.scale(scale, scale, 1f)
        context.drawTexture(FAVORITES_ICON, 0, 0, 0f, 0f, 48, 48, 48, 48)
        context.matrices.pop()
    }

    /**
     * 收藏到本地相册（**只添加、不删除** —— 已收藏时点击只提示，避免误删自己拍的原图）。
     *
     * 字节是聊天里拿到的**原始 JPEG**，原样写进相册：内容哈希与服务端一致，
     * 署名归属 / 累计打赏都能对上。收藏来的照片没有本地拍摄时间（详情显示「—」）。
     */
    private fun toggleFavorite() {
        val id = currentPhotoId ?: return
        val fav = ChatObjectPreview.photoForFavorite(id) ?: return
        val client = MinecraftClient.getInstance()
        // 自己的照片不用收藏（署名者就是自己；无主照片无法判断上传者，走下面的哈希去重）
        if (fav.signatureUuid.isNotBlank() && fav.signatureUuid == client.player?.uuid?.toString()) {
            playFailSound()
            client.player?.sendMessage(
                Text.translatable("cobblemarket.photo.favorite_own").formatted(Formatting.RED),
                false
            )
            return
        }
        if (favoriteState == true) {
            playFailSound()
            client.player?.sendMessage(
                Text.translatable("cobblemarket.photo.favorite_exists").formatted(Formatting.RED),
                false
            )
            return
        }
        val entry = PhotoGallery.save(
            fav.bytes, fav.name, fav.width, fav.height,
            capturedAt = 0L,                          // 别人的照片没有本地拍摄时间
            coords = fav.location,
            shareLocation = fav.location != null,     // 播报带坐标就默认显示
            signatureOn = fav.signatureUuid.isNotBlank(),
            signatureUuid = fav.signatureUuid,
            signatureName = fav.signatureName,
            imported = true,   // 收藏来的照片：相册缩略图右上角显示收藏星标
        )
        if (entry == null) {
            playFailSound()
            client.player?.sendMessage(
                Text.translatable("cobblemarket.photo.save_failed").formatted(Formatting.RED), false
            )
            return
        }
        // 成功音效：与相册里「保存」成功同一档（点击音太轻，玩家感知不到收藏成功）
        CobbleMarketClient.playResultSound(true)
        favoriteState = true
        ChatObjectPreview.refreshPin()
        client.player?.sendMessage(
            Text.translatable("cobblemarket.photo.favorite_added").formatted(Formatting.GREEN), false
        )
    }

    private fun drawCurrencyButton(
        context: DrawContext,
        textRenderer: net.minecraft.client.font.TextRenderer,
        mouseX: Int,
        mouseY: Int,
    ) {
        val r = currencyRect
        val hovered = inRect(r, mouseX, mouseY)
        drawNineSlice(
            context, BUTTON_TEXTURE, r[0], r[1], r[2], r[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        if (effectiveCurrency() == MarketCurrency.POINTS) {
            val size = r[2] - 6
            drawPointsSymbol(context, r[0] + (r[2] - size) / 2, r[1] + (r[3] - size) / 2, size)
        } else {
            val stack = currencyUnitStack()
            val size = r[2] - 6
            if (stack != null) {
                val scale = size / 16f
                context.matrices.push()
                context.matrices.translate(
                    (r[0] + (r[2] - size) / 2).toDouble(),
                    (r[1] + (r[3] - size) / 2).toDouble(),
                    0.0
                )
                context.matrices.scale(scale, scale, 1f)
                context.drawItem(stack, 0, 0)
                context.matrices.pop()
            } else {
                // 金色（0xFFAA00 = Formatting.GOLD，与余额 HUD 同一字面量），
                // 与所有金额显示的货币符号同一口径
                context.drawCenteredTextWithShadow(
                    textRenderer, Text.literal("₽"), r[0] + r[2] / 2, r[1] + (r[3] - 8) / 2, 0xFFAA00
                )
            }
        }
        // 置灰遮罩（RP 不可用）—— **保留可点击性**，点了给失败音 + 提示
        // （与上架界面货币按钮的 `NineSliceButton.dimmed` 同一观感与口径）
        if (!pointsAllowed()) {
            context.fill(r[0], r[1], r[0] + r[2], r[1] + r[3], 0x66000000)
        }
    }

    private fun drawTipButton(
        context: DrawContext,
        textRenderer: net.minecraft.client.font.TextRenderer,
        mouseX: Int,
        mouseY: Int,
    ) {
        val r = tipRect
        val enabled = !pending && validAmount() != null
        val hovered = enabled && inRect(r, mouseX, mouseY)
        drawNineSlice(
            context, BUTTON_TEXTURE, r[0], r[1], r[2], r[3],
            if (hovered) 1 else 0, BUTTON_TEX_H
        )
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable(if (pending) "cobblemarket.tip.sending" else "cobblemarket.tip.button"),
            r[0] + r[2] / 2, r[1] + 4,
            if (enabled) 0xFFFFFF else 0xAAAAAA
        )
    }

    // ── 输入（由 ChatScreenMixin / MouseMixin 转发） ──

    /** 左键：命中长条返回 true（吞掉这次点击，别让聊天输入框抢焦点）；点在别处则退出输入 */
    fun handleMouseClick(mouseX: Double, mouseY: Double): Boolean {
        if (!visibleNow()) return false
        if (inRect(barRect, mouseX, mouseY)) {
            ChatObjectPreview.refreshPin()
            when {
                inRect(favoriteRect, mouseX, mouseY) -> toggleFavorite()
                inRect(inputRect, mouseX, mouseY) -> {
                    focused = true
                    playButtonClickSound()
                }
                inRect(currencyRect, mouseX, mouseY) -> {
                    // 失败时 toggleCurrency 自己播失败音 —— 别叠一层点击音
                    if (toggleCurrency()) playButtonClickSound()
                }
                inRect(tipRect, mouseX, mouseY) -> submit()
                else -> focused = false
            }
            return true
        }
        focused = false
        return false
    }

    /** 输入框聚焦时吃字符（只收数字）；返回 true = 已消费，聊天输入框不该再收到 */
    fun handleChar(chr: Char): Boolean {
        if (!focusedNow()) return false
        if (chr.isDigit() && amount.length < MAX_DIGITS && !(amount.isEmpty() && chr == '0')) {
            amount += chr
            ChatObjectPreview.refreshPin()
        }
        return true
    }

    /** 输入框聚焦时吃按键（退格 / 回车 / Esc） */
    fun handleKey(keyCode: Int): Boolean {
        if (!focusedNow()) return false
        when (keyCode) {
            GLFW.GLFW_KEY_BACKSPACE -> {
                if (amount.isNotEmpty()) amount = amount.dropLast(1)
                ChatObjectPreview.refreshPin()
                return true
            }
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                submit()
                return true
            }
            GLFW.GLFW_KEY_ESCAPE -> {
                focused = false
                return true
            }
        }
        return false
    }

    /** 大图收起 / 离开聊天：退出输入态（未提交的金额保留，方便回来接着打赏） */
    fun onPreviewHidden() {
        focused = false
    }

    fun isPending(): Boolean = pending

    /** 服务端回包（`CobbleMarketClient` 分发）：结果显示在聊天栏，与确认界面同一口径 */
    fun onResult(payload: MarketResultPayload) {
        pending = false
        if (payload.success) amount = ""
        MinecraftClient.getInstance().player?.sendMessage(
            payload.message.copy().formatted(if (payload.success) Formatting.GREEN else Formatting.RED),
            false
        )
    }

    // ── 内部 ──

    private fun submit() {
        if (pending) return
        val value = validAmount() ?: return
        val id = currentPhotoId ?: return
        playButtonClickSound()
        focused = false
        pending = true
        pendingSince = System.currentTimeMillis()
        sendToServer(TipPhotoPayload(id, value, effectiveCurrency().name))
    }

    private fun validAmount(): Long? {
        val value = amount.toLongOrNull() ?: return null
        return if (value >= 1) value else null
    }

    /**
     * 切主货币 ↔ RP。
     *
     * 要切到 RP 而 RP 不可用时**不切**，改为失败音 + 红字提示 —— 与上架界面的货币按钮同一口径
     * （按钮置灰但保留可点击性，两种情况用不同词条，别混用）。
     *
     * @return true = 切换成功（由调用方播放点击音）
     */
    private fun toggleCurrency(): Boolean {
        val next = if (effectiveCurrency() == MarketCurrency.POINTS) {
            MarketCurrency.PRIMARY
        } else {
            MarketCurrency.POINTS
        }
        if (next == MarketCurrency.POINTS) {
            val blockedKey = when {
                !PointsStateCache.enabled -> "cobblemarket.network.points_disabled"
                !PointsStateCache.marketEnabled -> "cobblemarket.network.points_market_disabled"
                else -> null
            }
            if (blockedKey != null) {
                playFailSound()
                MinecraftClient.getInstance().player?.sendMessage(
                    Text.translatable(blockedKey, CurrencyService.pointsIcon()).formatted(Formatting.RED),
                    false
                )
                return false
            }
        }
        MarketStateCache.marketCurrency = next
        return true
    }

    private fun pointsAllowed(): Boolean = PointsStateCache.enabled && PointsStateCache.marketEnabled

    private fun effectiveCurrency(): MarketCurrency =
        if (MarketStateCache.marketCurrency == MarketCurrency.POINTS && !pointsAllowed()) {
            MarketCurrency.PRIMARY
        } else {
            MarketStateCache.marketCurrency
        }

    /** 长条这一帧刚被画过 = 大图还开着 */
    private fun visibleNow(): Boolean = System.currentTimeMillis() - lastRenderedAt < 200L

    private fun focusedNow(): Boolean = focused && visibleNow()

    private fun inRect(rect: IntArray, mouseX: Double, mouseY: Double): Boolean =
        mouseX >= rect[0] && mouseX < rect[0] + rect[2] &&
            mouseY >= rect[1] && mouseY < rect[1] + rect[3]

    private fun inRect(rect: IntArray, mouseX: Int, mouseY: Int): Boolean =
        mouseX >= rect[0] && mouseX < rect[0] + rect[2] &&
            mouseY >= rect[1] && mouseY < rect[1] + rect[3]
}
