package com.shusheng.cobblemarket.screen

import com.mojang.blaze3d.systems.RenderSystem
import com.shusheng.cobblemarket.client.CloseAnimation
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.render.BufferRenderer
import net.minecraft.client.render.GameRenderer
import net.minecraft.client.render.Tessellator
import net.minecraft.client.render.VertexFormat.DrawMode
import net.minecraft.client.render.VertexFormats
import net.minecraft.util.Identifier
import kotlin.math.roundToInt

const val NINE_SLICE_BORDER = 6
const val NINE_SLICE_TEX_W = 40
const val NINE_SLICE_STATE_H = 40

// Minecraft 标准金色（Formatting.GOLD 色值），用于闪光按钮等特殊高亮
const val GOLD_COLOR = 0xFFAA00

val ROW_BACKGROUND_TEXTURE = Identifier.of("cobblemarket", "textures/gui/button/row_background.png")
const val ROW_BACKGROUND_TEX_H = 120

val DIALOG_BACKGROUND_TEXTURE = Identifier.of("cobblemarket", "textures/gui/background/dialog_background.png")
const val DIALOG_BACKGROUND_TEX_H = 40

/**
 * `dialog_background.png` 的**内部区遮罩**（2026-11-30）：白色 = 原图里所有内部填充色
 * `#2F2F2F` 的像素（**996 个，带圆角 / 顶部两个缺口**），透明 = 边框 / 圆角 / 红条。
 *
 * ⚠ 内部区**不是内缩 6px 的矩形** —— 原图的内部色一直延伸到边框带里（被九宫格拉伸的那部分），
 *   按矩形填色会漏染 / 误染（用户 2026-11-30 用「擦掉边框」的图指出）。这张遮罩由该图生成
 *   （内部像素置白、其余透明），必须与 `dialog_background.png` **同尺寸、同像素对齐**。
 */
val DIALOG_BACKGROUND_INNER_MASK = Identifier.of(
    "cobblemarket", "textures/gui/background/dialog_background_inner_mask.png"
)

/**
 * 内部区染色的**渐变参数**（2026-11-30 用户反馈「颜色替换后太纯」后加）：
 * 顶部偏实、底部偏透且更暗 —— 像一层带纵向渐变的薄色膜，不再是一块平涂纯色。
 * 透明让底下的深灰 `#2F2F2F` 透一点上来，颜色自然变柔。
 *
 * ⚠ 2026-11-30 晚三次调整：0.72/0.50/0.92 实机只差约 39 级（像纯色）→ 0.82/0.32/0.88
 *   约 90 级（「看出一点，还不够明显」）⇒ 现在 0.90/0.20/0.85，顶↔底约 125 级，明显可见。
 */
const val DIALOG_INNER_TINT_TOP_ALPHA = 0.90f
const val DIALOG_INNER_TINT_BOTTOM_ALPHA = 0.20f
const val DIALOG_INNER_TINT_BOTTOM_BRIGHTNESS = 0.85f

/** 弹窗底图内部区的原始填充色（预览 / 混色计算的底色） */
const val DIALOG_INNER_TINT_BASE_COLOR = 0x2F2F2F

/**
 * 用九宫格**同款几何**把 [DIALOG_BACKGROUND_INNER_MASK] 画到目标矩形，只覆盖原图内部填充色的像素，
 * 边框 / 圆角 / 红条一个像素都不碰。
 *
 * - 形状：与 [drawNineSlice] 的切块 / 拉伸完全一致（同一组 6px 切边与中心拉伸），
 *   所以染出来就是**原图内部区被九宫格渲染后的样子**
 * - 颜色：**逐顶点色 + 纵向渐变**（[DIALOG_INNER_TINT_TOP_ALPHA] → [DIALOG_INNER_TINT_BOTTOM_ALPHA]、
 *   底部亮度 ×[DIALOG_INNER_TINT_BOTTOM_BRIGHTNESS]）。用一次 `POSITION_TEXTURE_COLOR` 立即绘制，
 *   平滑无带状（不能靠 `setShaderColor` —— 那是全场一个色，做不了渐变）
 * - ⚠ **颜色在 RGB 里预混合，顶点 alpha 恒为 1**：遮罩只覆盖原图 `#2F2F2F` 的像素 ⇒ 底下的
 *   颜色（[DIALOG_INNER_TINT_BASE_COLOR]）是**已知的**，半透明混合可以提前算成不透明色。
 *   原因：立即绘制的顶点 alpha 在 GUI 里**被静默忽略**（不吃 RenderLayer 的混合状态，
 *   2026-11-30 用户实测「还是纯色、没有任何渐变」）⇒ 不依赖 GL 混合，画出来效果与真透明一致
 *
 * @param color 0xRRGGBB；0 = 不染色（直接返回）
 */
fun drawDialogInnerTint(
    context: DrawContext,
    x: Int, y: Int, width: Int, height: Int,
    color: Int,
) {
    if (color == 0 || width <= 0 || height <= 0) return
    val b = NINE_SLICE_BORDER
    val right = NINE_SLICE_TEX_W - b
    val srcEdgeW = NINE_SLICE_TEX_W - 2 * b
    val srcEdgeH = NINE_SLICE_STATE_H - 2 * b
    val edgeW = (width - 2 * b).coerceAtLeast(0)
    val edgeH = (height - 2 * b).coerceAtLeast(0)
    val matrices = context.matrices

    /** 格子坐标系里 [cellY] 处的**不透明**顶点色：预混合后的颜色随纵向渐变 */
    fun colorAt(cellY: Int): Int {
        val t = ((cellY - y).toFloat() / height.toFloat()).coerceIn(0f, 1f)
        return innerTintColorAt(color, t)
    }

    val builder = Tessellator.getInstance().begin(DrawMode.QUADS, VertexFormats.POSITION_TEXTURE_COLOR)

    /**
     * 一块切片：顶点用当前矩阵（含切边拉伸）定位；[cellY1]/[cellY2] 是它在**格子坐标系**里的
     * 上下端，只用来算渐变颜色（缩放是线性的，所以插值结果与全局渐变一致）。
     */
    fun quad(
        x1: Int, y1: Int, x2: Int, y2: Int,
        u1: Int, v1: Int, u2: Int, v2: Int,
        cellY1: Int, cellY2: Int,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        val m = matrices.peek().getPositionMatrix()
        val top = colorAt(cellY1)
        val bottom = colorAt(cellY2)
        val tu1 = u1.toFloat() / NINE_SLICE_TEX_W
        val tv1 = v1.toFloat() / NINE_SLICE_STATE_H
        val tu2 = u2.toFloat() / NINE_SLICE_TEX_W
        val tv2 = v2.toFloat() / NINE_SLICE_STATE_H
        builder.vertex(m, x1.toFloat(), y1.toFloat(), 0f).texture(tu1, tv1).color(top)
        builder.vertex(m, x1.toFloat(), y2.toFloat(), 0f).texture(tu1, tv2).color(bottom)
        builder.vertex(m, x2.toFloat(), y2.toFloat(), 0f).texture(tu2, tv2).color(bottom)
        builder.vertex(m, x2.toFloat(), y1.toFloat(), 0f).texture(tu2, tv1).color(top)
    }

    // corners
    quad(x, y, x + b, y + b, 0, 0, b, b, y, y + b)
    quad(x + width - b, y, x + width, y + b, right, 0, right + b, b, y, y + b)
    quad(x, y + height - b, x + b, y + height, 0, right, b, right + b, y + height - b, y + height)
    quad(
        x + width - b, y + height - b, x + width, y + height,
        right, right, right + b, right + b, y + height - b, y + height
    )
    // top edge
    matrices.push()
    matrices.translate((x + b).toDouble(), y.toDouble(), 0.0)
    matrices.scale(edgeW.toFloat() / srcEdgeW.toFloat(), 1f, 1f)
    quad(0, 0, srcEdgeW, b, b, 0, b + srcEdgeW, b, y, y + b)
    matrices.pop()
    // bottom edge
    matrices.push()
    matrices.translate((x + b).toDouble(), (y + height - b).toDouble(), 0.0)
    matrices.scale(edgeW.toFloat() / srcEdgeW.toFloat(), 1f, 1f)
    quad(0, 0, srcEdgeW, b, b, right, b + srcEdgeW, right + b, y + height - b, y + height)
    matrices.pop()
    // left edge
    matrices.push()
    matrices.translate(x.toDouble(), (y + b).toDouble(), 0.0)
    matrices.scale(1f, edgeH.toFloat() / srcEdgeH.toFloat(), 1f)
    quad(0, 0, b, srcEdgeH, 0, b, b, b + srcEdgeH, y + b, y + height - b)
    matrices.pop()
    // right edge
    matrices.push()
    matrices.translate((x + width - b).toDouble(), (y + b).toDouble(), 0.0)
    matrices.scale(1f, edgeH.toFloat() / srcEdgeH.toFloat(), 1f)
    quad(0, 0, b, srcEdgeH, right, b, right + b, b + srcEdgeH, y + b, y + height - b)
    matrices.pop()
    // center
    matrices.push()
    matrices.translate((x + b).toDouble(), (y + b).toDouble(), 0.0)
    matrices.scale(edgeW.toFloat() / srcEdgeW.toFloat(), edgeH.toFloat() / srcEdgeH.toFloat(), 1f)
    quad(0, 0, srcEdgeW, srcEdgeH, b, b, b + srcEdgeW, b + srcEdgeH, y + b, y + height - b)
    matrices.pop()

    RenderSystem.setShaderTexture(0, DIALOG_BACKGROUND_INNER_MASK)
    RenderSystem.setShader(GameRenderer::getPositionTexColorProgram)
    BufferRenderer.drawWithGlobalProgram(builder.end())
}

/**
 * 把档位色按渐变参数 [t]（0 = 顶 / 1 = 底）**预混合**到 [base] 上，返回不透明 ARGB。
 *
 * 遮罩覆盖的每个像素底下都正好是 [DIALOG_INNER_TINT_BASE_COLOR]（这是遮罩的定义），
 * 所以「半透明混色」可以直接在 RGB 里算死 —— 画出来与真透明混合一致，且**不依赖 GL 混合状态**。
 */
private fun innerTintColorAt(color: Int, t: Float, base: Int = DIALOG_INNER_TINT_BASE_COLOR): Int {
    val alpha = DIALOG_INNER_TINT_TOP_ALPHA +
        (DIALOG_INNER_TINT_BOTTOM_ALPHA - DIALOG_INNER_TINT_TOP_ALPHA) * t
    val bright = 1f + (DIALOG_INNER_TINT_BOTTOM_BRIGHTNESS - 1f) * t
    val r = (((color shr 16) and 0xFF) * bright * alpha + ((base shr 16) and 0xFF) * (1f - alpha))
        .roundToInt().coerceIn(0, 255)
    val g = (((color shr 8) and 0xFF) * bright * alpha + ((base shr 8) and 0xFF) * (1f - alpha))
        .roundToInt().coerceIn(0, 255)
    val b = ((color and 0xFF) * bright * alpha + (base and 0xFF) * (1f - alpha))
        .roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/**
 * 预览用：把档位色按内部区渐变参数混到 [base] 上，返回 (顶部, 底部) 两个**不透明** ARGB ——
 * 给色盘预览条 / 颜色按钮的色块画 `fillGradient`（所见即所得：透明混深灰后的柔化效果）。
 */
fun dialogInnerTintPreviewColors(color: Int, base: Int = DIALOG_INNER_TINT_BASE_COLOR): Pair<Int, Int> =
    innerTintColorAt(color, 0f, base) to innerTintColorAt(color, 1f, base)

val BUTTON_TEXTURE = Identifier.of("cobblemarket", "textures/gui/button/button_9slice.png")
/** 按钮贴图总高（三段：普通 / 悬停 / 选中）—— 手动 drawNineSlice 画按钮时要与它一致 */
const val BUTTON_TEX_H = 120

/**
 * **入口 / 菜单类按钮**的专用贴图：与 [BUTTON_TEXTURE] 同款，但**只有「默认 + 悬停」两段**
 * （比它少一段 40px 的选中态 —— 这类按钮也不需要选中态）。
 * `NineSliceButton` 按 `texH / NINE_SLICE_STATE_H - 1` 算出最大态，两段贴图会自动把选中态退回悬停态。
 *
 * 用途（2026-09-24 用户定）：市场入口的**求购单 / 喵喵银行 / 设置**，管理面板的**权限管理 / 市场开关 /
 * 服务器配置**，以及分享按钮 —— 让这类"入口型"按钮与列表行里的操作按钮在视觉上分开。
 */
val BUTTON_TEXTURE_S = Identifier.of("cobblemarket", "textures/gui/button/button_9slice_s.png")
/** [BUTTON_TEXTURE_S] 的总高（两段） */
const val BUTTON_TEX_H_S = 80

/** 弹窗全屏半透明遮罩：关闭动画进行中跳过绘制——按 E/Esc 后游戏画面立刻变亮，遮罩不随界面上缩 */
fun drawScreenDimMask(context: DrawContext, width: Int, height: Int) {
    if (CloseAnimation.isActive()) return
    // ⚠ **遮罩一画，下层的货币图标就要停**（2026-09-29）：
    //   货币图标是 3D 模型，**不响应这层半透明黑**（遮罩压暗文字/贴图，压不住 3D）——
    //   于是下层图标比周围压暗的文字亮一截，看着像"高亮浮在弹窗上"。
    //   遮罩在 `renderBackground` 里画、早于 `render` 的下层内容，所以在这里置位**同一帧就生效**；
    //   复位由 `ScreenMixin` 每帧 HEAD 负责（`CurrencyDisplayKt.setSuppressCurrencyIcons(false)`），
    //   界面自己不用管 —— 这样全项目「只要有弹窗遮罩」的地方都自动覆盖，不必逐个界面接。
    com.shusheng.cobblemarket.client.suppressCurrencyIcons = true
    context.fill(0, 0, width, height, 0xC0000000.toInt())
}

val POKEMON_SLOT_TEXTURE = Identifier.of("cobblemarket", "textures/gui/pokemon/pokemon_slot.png")

/** 槽位贴图是 **86×86** 的方图（⚠ 与文件真实尺寸对齐，别按印象写） */
const val POKEMON_SLOT_TEX_SIZE = 86

/**
 * 槽位贴图的**大分辨率版**（256×256）—— 只给 RP 商城的「添加 / 购买精灵」两个弹窗用。
 *
 * ⚠ **为什么单独一张**：那两个弹窗的预览槽比列表图标大得多（`editPreviewSize()` 量级），
 *   86×86 那张放大会糊。⚠ **别铺到全项目** —— 256 的图加载与显存都是小图的十倍上下，
 *   列表行 / 格子那些小尺寸位置用不着。
 */
val POKEMON_SLOT_BIG_TEXTURE = Identifier.of("cobblemarket", "textures/gui/pokemon/pokemon_slot_big.png")

/** 大图是 256×256 */
const val POKEMON_SLOT_BIG_TEX_SIZE = 256

/**
 * 精灵图标的**槽背景**（方图缩放到 [size]，左上角对齐）。
 *
 * 列表行 / 弹窗预览 / 商城格子里的精灵图标都该垫这一张 —— 模型直接浮在格子上会显得没有底座。
 *
 * ⚠ 缩放必须走 matrices：`drawTexture` 的 width/height 是**采样区域**，直接传缩放后的尺寸
 * 只会把原图左上角那一块抽出来放大（项目里踩过的 `reference-gui-drawtexture-scale`）。
 */
fun drawPokemonSlot(context: DrawContext, x: Int, y: Int, size: Int) =
    drawSlotTexture(context, POKEMON_SLOT_TEXTURE, POKEMON_SLOT_TEX_SIZE, x, y, size)

/** [drawPokemonSlot] 的**大图版**（256×256 那张）—— 只给 RP 商城的两个精灵弹窗，见 [POKEMON_SLOT_BIG_TEXTURE] */
fun drawPokemonSlotBig(context: DrawContext, x: Int, y: Int, size: Int) =
    drawSlotTexture(context, POKEMON_SLOT_BIG_TEXTURE, POKEMON_SLOT_BIG_TEX_SIZE, x, y, size)

private fun drawSlotTexture(
    context: DrawContext, texture: Identifier, texSize: Int,
    x: Int, y: Int, size: Int,
) {
    val scale = size / texSize.toFloat()
    context.matrices.push()
    context.matrices.translate(x.toDouble(), y.toDouble(), 0.0)
    context.matrices.scale(scale, scale, 1f)
    context.drawTexture(texture, 0, 0, 0f, 0f, texSize, texSize, texSize, texSize)
    context.matrices.pop()
}

fun drawNineSlice(
    context: DrawContext,
    texture: Identifier,
    x: Int, y: Int, width: Int, height: Int,
    state: Int,
    texH: Int
) {
    val b = NINE_SLICE_BORDER
    val vOffset = state * NINE_SLICE_STATE_H
    val right = NINE_SLICE_TEX_W - b
    val srcEdgeW = NINE_SLICE_TEX_W - 2 * b
    val srcEdgeH = NINE_SLICE_STATE_H - 2 * b
    val edgeW = (width - 2 * b).coerceAtLeast(0)
    val edgeH = (height - 2 * b).coerceAtLeast(0)
    val matrices = context.matrices

    fun blit(dstX: Int, dstY: Int, u: Int, v: Int, sw: Int, sh: Int) {
        context.drawTexture(texture, dstX, dstY, u.toFloat(), (v + vOffset).toFloat(), sw, sh, NINE_SLICE_TEX_W, texH)
    }

    // corners
    blit(x, y, 0, 0, b, b)
    blit(x + width - b, y, right, 0, b, b)
    blit(x, y + height - b, 0, right, b, b)
    blit(x + width - b, y + height - b, right, right, b, b)

    // top edge
    matrices.push()
    matrices.translate((x + b).toDouble(), y.toDouble(), 0.0)
    matrices.scale(edgeW.toFloat() / srcEdgeW.toFloat(), 1f, 1f)
    blit(0, 0, b, 0, srcEdgeW, b)
    matrices.pop()

    // bottom edge
    matrices.push()
    matrices.translate((x + b).toDouble(), (y + height - b).toDouble(), 0.0)
    matrices.scale(edgeW.toFloat() / srcEdgeW.toFloat(), 1f, 1f)
    blit(0, 0, b, right, srcEdgeW, b)
    matrices.pop()

    // left edge
    matrices.push()
    matrices.translate(x.toDouble(), (y + b).toDouble(), 0.0)
    matrices.scale(1f, edgeH.toFloat() / srcEdgeH.toFloat(), 1f)
    blit(0, 0, 0, b, b, srcEdgeH)
    matrices.pop()

    // right edge
    matrices.push()
    matrices.translate((x + width - b).toDouble(), (y + b).toDouble(), 0.0)
    matrices.scale(1f, edgeH.toFloat() / srcEdgeH.toFloat(), 1f)
    blit(0, 0, right, b, b, srcEdgeH)
    matrices.pop()

    // center
    matrices.push()
    matrices.translate((x + b).toDouble(), (y + b).toDouble(), 0.0)
    matrices.scale(edgeW.toFloat() / srcEdgeW.toFloat(), edgeH.toFloat() / srcEdgeH.toFloat(), 1f)
    blit(0, 0, b, b, srcEdgeW, srcEdgeH)
    matrices.pop()
}
