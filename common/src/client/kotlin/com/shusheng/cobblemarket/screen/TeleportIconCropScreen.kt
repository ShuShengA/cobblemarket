package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.client.PhotoImageCodec
import com.shusheng.cobblemarket.client.PhotoTextureIds
import com.shusheng.cobblemarket.client.playButtonClickSound
import com.shusheng.cobblemarket.client.playFailSound
import com.shusheng.cobblemarket.teleport.MAX_TELEPORT_ICON_BYTES
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.texture.NativeImageBackedTexture
import net.minecraft.text.Text
import net.minecraft.util.Identifier
import org.lwjgl.glfw.GLFW
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * **传送点申请图标的裁剪界面**（2026-11-27）：从本地相册选一张照片后，用**方形取景框**裁出图标。
 *
 * - 照片按「铺满取景框」初始缩放（cover）；**左键拖动移动、滚轮缩放**（1×~4×，永远不露底）
 * - 取景框固定为正方形（图标在按钮里按等比缩放画进 112×112，方形最稳）
 * - 「确定」把取景框内的区域缩到 **256×256 PNG**；超过上传上限时依次降级 192 / 128
 * - 取消 / Esc 回 [returnScreen]（申请窗的实例，表单状态不丢）
 *
 * ⚠ 纹理注册 / 销毁都在客户端主线程；[removed] 统一销毁本界面自己的纹理。
 * ⚠ 不压暗全屏（与相册 / 编辑器同一观感），背景 = `dialog_background.png`。
 */
class TeleportIconCropScreen(
    sourceBytes: ByteArray,
    private val returnScreen: Screen,
    private val onCropped: (ByteArray) -> Unit,
) : Screen(Text.literal("")) {

    private var dialogX = 0
    private var dialogY = 0
    private var dialogW = 0
    private var dialogH = 0
    private var squareX = 0
    private var squareY = 0
    private var squareSide = 0

    /** 解码后的原图（失败 = null：界面提示 + 只能取消） */
    private val image: BufferedImage? = PhotoImageCodec.decode(sourceBytes)

    /**
     * 预览用的缩小副本（最长边 ≤ [PREVIEW_MAX_SIDE]，双线性）。
     * 原图 1280+ 直接缩小 5~6 倍会很花；先缩到 512 再显示，配合双线性采样清晰得多。
     * **裁剪仍用原图**（[image]），预览只影响显示质量。
     */
    private val previewImage: BufferedImage? = image?.let { downscaleForPreview(it) }

    private var texture: Identifier? = null
    private var textureW = 0
    private var textureH = 0

    /** 屏幕像素 / 图片像素 */
    private var scale = 1f
    private var minScale = 1f
    private var maxScale = 4f

    /** 取景框中心对应的图片坐标 */
    private var centerX = 0.0
    private var centerY = 0.0

    /** 首次 init 才重置缩放 / 位置；resize 只按新布局重新夹紧 */
    private var viewInitialized = false

    override fun init() {
        super.init()
        layout()
        registerTextureIfNeeded()
        updateScaleBounds()
        if (!viewInitialized) {
            viewInitialized = true
            val img = image
            if (img != null) {
                scale = minScale
                centerX = img.width / 2.0
                centerY = img.height / 2.0
            }
        }
        clampCenter()
        rebuildButtons()
    }

    private fun layout() {
        dialogW = min(DIALOG_W, width - 8).coerceAtLeast(260)
        dialogH = min(DIALOG_H, height - 8).coerceAtLeast(200)
        dialogX = (width - dialogW) / 2
        dialogY = (height - dialogH) / 2
        val areaTop = dialogY + AREA_TOP
        val areaBottom = dialogY + dialogH - AREA_BOTTOM
        // 弹窗宽度按取景框定制：两侧只留一点呼吸位，不再是一大片空白
        val side = min(
            min(SQUARE_MAX, dialogW - 2 * PAD - 24),
            max(40, areaBottom - areaTop)
        ).coerceAtLeast(40)
        squareSide = side
        squareX = dialogX + (dialogW - side) / 2
        squareY = areaTop + max(0, (areaBottom - areaTop - side) / 2)
    }

    private fun registerTextureIfNeeded() {
        if (texture != null) return
        val img = previewImage ?: return
        val minecraft = client ?: return
        val native = PhotoImageCodec.toNativeImage(img)
        val id = PhotoTextureIds.next("teleport_crop")
        val tex = NativeImageBackedTexture(native)
        // 双线性采样：照片缩小显示时平滑（默认最近邻会有明显锯齿/花屏感）
        runCatching { tex.setFilter(true, false) }
        val ok = runCatching { minecraft.textureManager.registerTexture(id, tex) }.isSuccess
        if (ok) {
            texture = id
            textureW = native.width
            textureH = native.height
        } else {
            runCatching { tex.close() }
        }
    }

    /** 预览副本：最长边缩到 [PREVIEW_MAX_SIDE]，双线性；原图本身不大就原样用 */
    private fun downscaleForPreview(src: BufferedImage): BufferedImage {
        val maxSide = max(src.width, src.height)
        if (maxSide <= PREVIEW_MAX_SIDE) return src
        val ratio = PREVIEW_MAX_SIDE.toFloat() / maxSide
        val w = max(1, (src.width * ratio).roundToInt())
        val h = max(1, (src.height * ratio).roundToInt())
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR
            )
            g.drawImage(src, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return out
    }

    private fun updateScaleBounds() {
        val img = image ?: return
        if (squareSide <= 0) return
        minScale = squareSide.toFloat() / min(img.width, img.height)
        maxScale = minScale * 4f
        scale = scale.coerceIn(minScale, maxScale)
    }

    private fun clampCenter() {
        val img = image ?: return
        val half = (squareSide / 2.0) / scale
        centerX = centerX.coerceIn(half, max(half, img.width - half))
        centerY = centerY.coerceIn(half, max(half, img.height - half))
    }

    private fun rebuildButtons() {
        clearChildren()
        val gap = 4
        val btnW = 60
        val totalW = btnW * 2 + gap
        val bx = dialogX + (dialogW - totalW) / 2
        val by = dialogY + dialogH - 30
        // 与项目其余弹窗一致：**确认在左、取消在右**
        // ⚠ clickSound = null：confirm() 里自己会播一声（回车确认也走那里），
        //   按钮默认再播一声就是「两声几乎重叠的点击音」（2026-11-27 用户报出）
        addDrawableChild(
            NineSliceButton(
                bx, by, btnW, 20,
                Text.translatable("cobblemarket.teleport.crop_ok"),
                { confirm() },
                clickSound = null
            ).also { it.active = image != null }
        )
        addDrawableChild(
            NineSliceButton(
                bx + btnW + gap, by, btnW, 20,
                Text.translatable("cobblemarket.teleport.cancel"),
                { cancel() }
            )
        )
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        drawNineSlice(
            context, DIALOG_BACKGROUND_TEXTURE, dialogX, dialogY, dialogW, dialogH,
            0, DIALOG_BACKGROUND_TEX_H
        )
        context.fill(
            dialogX + PAD, dialogY + TITLE_DIVIDER_Y,
            dialogX + dialogW - PAD, dialogY + TITLE_DIVIDER_Y + 1,
            0xFF888888.toInt()
        )
        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.crop_title").formatted(net.minecraft.util.Formatting.GOLD),
            dialogX + dialogW / 2, dialogY + 10, 0xFFFFFF
        )

        val img = image
        val tex = texture
        if (img == null || tex == null) {
            context.drawCenteredTextWithShadow(
                textRenderer,
                Text.translatable("cobblemarket.photo.load_failed"),
                dialogX + dialogW / 2, squareY + squareSide / 2, 0xFFFF5555.toInt()
            )
            super.render(context, mouseX, mouseY, delta)
            return
        }

        // 取景框里画图（超出取景框的部分裁掉）；取景框外保持弹窗底色
        context.enableScissor(squareX, squareY, squareX + squareSide, squareY + squareSide)
        val drawX = squareX + squareSide / 2.0 - centerX * scale
        val drawY = squareY + squareSide / 2.0 - centerY * scale
        // 预览纹理是原图的等比缩小副本：像素材质坐标要按「原图尺寸 / 预览尺寸」放大回到源坐标
        val texScaleX = scale * img.width / textureW
        val texScaleY = scale * img.height / textureH
        context.matrices.push()
        context.matrices.translate(drawX, drawY, 0.0)
        context.matrices.scale(texScaleX, texScaleY, 1f)
        context.drawTexture(tex, 0, 0, 0f, 0f, textureW, textureH, textureW, textureH)
        context.matrices.pop()
        context.disableScissor()
        context.drawBorder(squareX - 1, squareY - 1, squareSide + 2, squareSide + 2, 0xFFFFFFFF.toInt())

        context.drawCenteredTextWithShadow(
            textRenderer,
            Text.translatable("cobblemarket.teleport.crop_hint"),
            dialogX + dialogW / 2, dialogY + dialogH - HINT_Y_FROM_BOTTOM, 0xAAAAAA
        )
        super.render(context, mouseX, mouseY, delta)
    }

    // ── 交互 ──

    override fun mouseDragged(
        mouseX: Double,
        mouseY: Double,
        button: Int,
        deltaX: Double,
        deltaY: Double,
    ): Boolean {
        if (button == 0 && image != null) {
            centerX -= deltaX / scale
            centerY -= deltaY / scale
            clampCenter()
            return true
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY)
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontalAmount: Double,
        verticalAmount: Double,
    ): Boolean {
        if (image == null || verticalAmount == 0.0) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
        }
        if (!inRect(dialogX, dialogY, dialogW, dialogH, mouseX, mouseY)) return false

        // 以鼠标所指的位置为锚点缩放（鼠标不在取景框里就锚在取景框中心）
        val inSquare = inRect(squareX, squareY, squareSide, squareSide, mouseX, mouseY)
        val anchorX = if (inSquare) mouseX else squareX + squareSide / 2.0
        val anchorY = if (inSquare) mouseY else squareY + squareSide / 2.0
        val squareCenterX = squareX + squareSide / 2.0
        val squareCenterY = squareY + squareSide / 2.0
        val imgX = centerX + (anchorX - squareCenterX) / scale
        val imgY = centerY + (anchorY - squareCenterY) / scale

        val factor = if (verticalAmount > 0) 1.15f else 1f / 1.15f
        scale = (scale * factor).coerceIn(minScale, maxScale)
        centerX = imgX - (anchorX - squareCenterX) / scale
        centerY = imgY - (anchorY - squareCenterY) / scale
        clampCenter()
        return true
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            playButtonClickSound()
            cancel()
            return true
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            confirm()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    private fun cancel() {
        client?.setScreen(returnScreen)
    }

    private fun confirm() {
        val img = image ?: return
        val side = (squareSide / scale).roundToInt().coerceIn(1, min(img.width, img.height))
        val sx = (centerX - side / 2.0).roundToInt().coerceIn(0, img.width - side)
        val sy = (centerY - side / 2.0).roundToInt().coerceIn(0, img.height - side)
        val square = img.getSubimage(sx, sy, side, side)
        val png = encodeCapped(square)
        if (png == null) {
            playFailSound()
            return
        }
        playButtonClickSound()
        onCropped(png)
        client?.setScreen(returnScreen)
    }

    /** 依次尝试 256 / 192 / 128，取第一个不超过上传上限的 PNG */
    private fun encodeCapped(square: BufferedImage): ByteArray? {
        for (size in ENCODE_SIZES) {
            val bytes = encodePng(scaleSquare(square, size)) ?: continue
            if (bytes.size <= MAX_TELEPORT_ICON_BYTES) return bytes
        }
        return null
    }

    private fun scaleSquare(src: BufferedImage, size: Int): BufferedImage {
        // ⚠ 用 ARGB：边缘要做 alpha 渐隐（见 [applyEdgeFade]），叠到按钮九宫格底上才自然过渡
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR
            )
            g.drawImage(src, 0, 0, size, size, null)
        } finally {
            g.dispose()
        }
        applyEdgeFade(out)
        return out
    }

    /**
     * 四边 alpha 渐隐（2026-11-27 用户要求）：上传图原来是硬边贴在按钮里，看着"没塞满"；
     * 外圈 [EDGE_FADE_RATIO] 的像素按距离做平方曲线淡出，露出底下的按钮底色 ⇒ 过渡自然。
     * 中心区域保持完全不透明；PNG 带 alpha，服务端/客户端链路不变。
     */
    private fun applyEdgeFade(image: BufferedImage) {
        val w = image.width
        val h = image.height
        val fade = max(1, (min(w, h) * EDGE_FADE_RATIO).roundToInt())
        for (y in 0 until h) {
            val dy = min(y, h - 1 - y)
            for (x in 0 until w) {
                val d = min(min(x, w - 1 - x), dy)
                if (d >= fade) continue
                val t = d.toFloat() / fade
                val alpha = (t * t * 255f).roundToInt().coerceIn(0, 255)
                val argb = image.getRGB(x, y)
                image.setRGB(x, y, (alpha shl 24) or (argb and 0xFFFFFF))
            }
        }
    }

    private fun encodePng(image: BufferedImage): ByteArray? = runCatching {
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        out.toByteArray()
    }.getOrNull()

    override fun removed() {
        super.removed()
        val id = texture
        if (id != null) {
            val minecraft = net.minecraft.client.MinecraftClient.getInstance()
            runCatching { minecraft.textureManager.destroyTexture(id) }
        }
        texture = null
    }

    override fun shouldPause() = false

    /**
     * 不画原版背景：不关的话原版会给**整个世界**加菜单背景模糊 + 暗色渐变，
     * 和照片编辑器 / 确认界面 / 位置传送界面不一致（2026-11-27 用户报「整个界面都是糊的」）。
     */
    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) = Unit

    private fun inRect(x: Int, y: Int, w: Int, h: Int, mx: Double, my: Double): Boolean =
        mx >= x && mx < x + w && my >= y && my < y + h

    private companion object {
        /** 宽度按取景框定制（260 ≈ 200 取景框 + 两侧留白），别再做成整屏宽 */
        // 裁剪窗尺寸（2026-11-29 用户要求取景框再大一点：原 260×300 / 框 200）
        private const val DIALOG_W = 320
        private const val DIALOG_H = 360
        private const val PAD = 14
        private const val TITLE_DIVIDER_Y = 32
        private const val AREA_TOP = 38
        private const val AREA_BOTTOM = 56
        private const val SQUARE_MAX = 290
        private const val HINT_Y_FROM_BOTTOM = 40

        /** 预览副本的最长边（显示最长约 200~800 逻辑像素，512 足够且不会缩小得太狠） */
        private const val PREVIEW_MAX_SIDE = 512

        /** 输出尺寸档位：256 通常 < 200KB；超过上传上限就依次降级 */
        private val ENCODE_SIZES = intArrayOf(256, 192, 128)

        /** 外圈渐隐比例（按短边算；0.10 × 256 ≈ 26px，显示到按钮上约 11 逻辑像素） */
        private const val EDGE_FADE_RATIO = 0.10f
    }
}
