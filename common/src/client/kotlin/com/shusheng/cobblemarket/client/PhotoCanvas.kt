package com.shusheng.cobblemarket.client

import net.minecraft.client.texture.NativeImage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * **照片编辑器的像素画布**（2026-11-21）：画笔 / 橡皮擦 / 贴图 / 撤销，纯像素逻辑，不含界面。
 *
 * - [source]：进入编辑器时的原始像素（橡皮擦从这里回源、「取消」也复制它），调用方拥有并负责 close
 * - [image]：工作图，交给 `NativeImageBackedTexture` 后由**纹理**负责 close（界面不要重复 close）
 * - 撤销快照：同样大小的 [NativeImage] 副本（`copyFrom` 走 memCopy），最多 [MAX_UNDO] 步，本类负责 close
 *
 * ⚠ 所有颜色 int 都是 NativeImage 的 **ABGR 打包**（R 在低 8 位、A 在高 8 位）——
 *   不是 BufferedImage 的 ARGB；画笔颜色用 [PhotoImageCodec.packOpaqueAbgr] 转。
 * ⚠ 只在客户端渲染线程调用（像素读写 / 纹理刷新都在这一线程）。
 */
class PhotoCanvas(
    val source: NativeImage,
    val image: NativeImage,
) {
    init {
        require(source.width == image.width && source.height == image.height) {
            "PhotoCanvas source/image size mismatch"
        }
    }

    private val undo = ArrayDeque<NativeImage>()
    private val redo = ArrayDeque<NativeImage>()

    private var strokeOpen = false
    private var strokeChanged = false

    val width: Int get() = image.width
    val height: Int get() = image.height

    /** 还有没有可撤销的步骤（为 false 时说明画布已回到刚进编辑器时的状态） */
    val canUndo: Boolean get() = undo.isNotEmpty()

    /** 还有没有可重做的步骤 */
    val canRedo: Boolean get() = redo.isNotEmpty()

    /**
     * 一笔开始：**这里不压快照** —— 只有真正改了第一个像素时才入栈。
     * 橡皮在未涂画过的区域点一下（什么都没擦掉）不产生撤销步骤，也不会清空重做。
     */
    fun beginStroke(): Boolean {
        strokeOpen = true
        strokeChanged = false
        return true
    }

    /** 一笔结束；返回这一笔是否真的改变了像素 */
    fun endStroke(): Boolean {
        val changed = strokeChanged
        strokeOpen = false
        strokeChanged = false
        return changed
    }

    /** 画笔：沿 (x0,y0)→(x1,y1) 按 [radius] 撒圆点（不透明 [abgr]） */
    fun paintSegment(x0: Float, y0: Float, x1: Float, y1: Float, radius: Int, abgr: Int) =
        strokeSegment(x0, y0, x1, y1, radius, abgr)

    /** 橡皮擦：圆内像素从 [source] 回源 */
    fun eraseSegment(x0: Float, y0: Float, x1: Float, y1: Float, radius: Int) =
        strokeSegment(x0, y0, x1, y1, radius, null)

    /**
     * 贴图盖章：以 (cx, cy) 为中心，最近邻缩放到 [size]×[size]。
     * 照片底不透明，用标准 source-over（`NativeImage.blend` 的 alpha 公式是 `f*f + k(1-f)`，不标准，不用它）。
     */
    fun stamp(sticker: NativeImage, cx: Int, cy: Int, size: Int, angleDegrees: Float = 0f) {
        if (size <= 0) return
        if (sticker.width <= 0 || sticker.height <= 0) return
        val normalized = ((angleDegrees % 360f) + 360f) % 360f
        if (normalized < 0.01f || normalized > 359.99f) {
            stampAxisAligned(sticker, cx, cy, size)
        } else {
            stampRotated(sticker, cx, cy, size, Math.toRadians(normalized.toDouble()))
        }
    }

    /** 不旋转的快速路径（原来的逻辑，逐字节不变） */
    private fun stampAxisAligned(sticker: NativeImage, cx: Int, cy: Int, size: Int) {
        val half = size / 2
        val stickerW = sticker.width
        val stickerH = sticker.height
        for (dy in 0 until size) {
            val sy = (dy.toLong() * stickerH / size).toInt().coerceIn(0, stickerH - 1)
            val y = cy - half + dy
            if (y !in 0 until height) continue
            for (dx in 0 until size) {
                val sx = (dx.toLong() * stickerW / size).toInt().coerceIn(0, stickerW - 1)
                val color = sticker.getColor(sx, sy)
                val alpha = (color ushr 24) and 0xFF
                if (alpha == 0) continue
                val x = cx - half + dx
                if (x !in 0 until width) continue
                val dst = image.getColor(x, y)
                val newColor = if (alpha == 255) color else blendOverOpaque(dst, color, alpha)
                if (newColor != dst) {
                    ensureSnapshotForChange()
                    image.setColor(x, y, newColor)
                }
            }
        }
    }

    /**
     * 旋转盖印（2026-11-24：Shift+滚轮转贴图）：贴图边长仍是 [size]，
     * 按旋转后的包围盒逐像素逆变换回贴图本地坐标，再按原来的最近邻规则采样。
     * 角度正方向与 GUI 的 `RotationAxis.POSITIVE_Z` 一致（视觉上顺时针）。
     */
    private fun stampRotated(sticker: NativeImage, cx: Int, cy: Int, size: Int, radians: Double) {
        val half = size / 2.0
        val cosA = cos(radians)
        val sinA = sin(radians)
        // 旋转后正方形的半包围盒
        val reach = ceil(half * (abs(cosA) + abs(sinA))).toInt().coerceAtLeast(1)
        val stickerW = sticker.width
        val stickerH = sticker.height
        for (dy in -reach..reach) {
            val y = cy + dy
            if (y !in 0 until height) continue
            for (dx in -reach..reach) {
                val x = cx + dx
                if (x !in 0 until width) continue
                // 逆旋转：目标相对中心 (dx,dy) → 贴图本地坐标（范围 [-half, half)）
                val lx = dx * cosA + dy * sinA
                val ly = -dx * sinA + dy * cosA
                if (lx < -half || lx >= half || ly < -half || ly >= half) continue
                val sx = (((lx + half) * stickerW) / size).toInt().coerceIn(0, stickerW - 1)
                val sy = (((ly + half) * stickerH) / size).toInt().coerceIn(0, stickerH - 1)
                val color = sticker.getColor(sx, sy)
                val alpha = (color ushr 24) and 0xFF
                if (alpha == 0) continue
                val dst = image.getColor(x, y)
                val newColor = if (alpha == 255) color else blendOverOpaque(dst, color, alpha)
                if (newColor != dst) {
                    ensureSnapshotForChange()
                    image.setColor(x, y, newColor)
                }
            }
        }
    }

    /**
     * 椭圆 / 圆**轮廓**：沿周边按笔刷半径撒圆点（[abgr] 为 null 表示橡皮）。
     * 2026-11-24 新增：Ctrl / Alt 拖动时画圆 / 椭圆（画笔走这里）。
     */
    fun strokeEllipse(cx: Float, cy: Float, rx: Float, ry: Float, radius: Int, abgr: Int?) {
        val r = radius.coerceAtLeast(1)
        val rxSafe = max(0.5f, rx)
        val rySafe = max(0.5f, ry)
        // 周长近似（拉马努金公式），步长按笔刷半径走，保证相邻圆点有重叠、轮廓不留缝
        val perimeter = Math.PI * (3 * (rxSafe + rySafe) -
            sqrt((3 * rxSafe + rySafe) * (rxSafe + 3 * rySafe)))
        val step = max(0.75f, radius * 0.5f)
        val steps = min(4096, max(24, ceil(perimeter / step).toInt()))
        for (i in 0 until steps) {
            val t = i * Math.PI * 2 / steps
            dab(
                cx + rxSafe * cos(t).toFloat(),
                cy + rySafe * sin(t).toFloat(),
                r, abgr
            )
        }
    }

    /**
     * **填满**椭圆（橡皮用）：椭圆内部的像素全部从 [source] 回源。
     * 2026-11-24：橡皮按 Ctrl / Alt 拖动时整块擦掉，比擦一个轮廓实用。
     */
    fun eraseEllipseFill(cx: Float, cy: Float, rx: Float, ry: Float) {
        val rxSafe = max(1f, rx)
        val rySafe = max(1f, ry)
        val minX = floor(cx - rxSafe).toInt().coerceAtLeast(0)
        val maxX = ceil(cx + rxSafe).toInt().coerceAtMost(width - 1)
        val minY = floor(cy - rySafe).toInt().coerceAtLeast(0)
        val maxY = ceil(cy + rySafe).toInt().coerceAtMost(height - 1)
        if (minX > maxX || minY > maxY) return
        val invX = 1.0 / (rxSafe * rxSafe)
        val invY = 1.0 / (rySafe * rySafe)
        for (y in minY..maxY) {
            val dy = (y - cy).toDouble()
            for (x in minX..maxX) {
                val dx = (x - cx).toDouble()
                if (dx * dx * invX + dy * dy * invY > 1.0) continue
                val newColor = source.getColor(x, y)
                if (image.getColor(x, y) == newColor) continue
                ensureSnapshotForChange()
                image.setColor(x, y, newColor)
            }
        }
    }

    /** 撤销一步；返回是否真的撤销了（false = 没有历史） */
    fun undo(): Boolean {
        val snapshot = undo.removeLastOrNull() ?: return false
        pushSnapshot(redo)          // 当前状态进重做栈
        image.copyFrom(snapshot)
        snapshot.close()
        return true
    }

    /** 重做一步；返回是否真的重做了（false = 没有重做历史） */
    fun redo(): Boolean {
        val snapshot = redo.removeLastOrNull() ?: return false
        pushSnapshot(undo)          // 当前状态进撤销栈
        image.copyFrom(snapshot)
        snapshot.close()
        return true
    }

    /** 「取消」用：返回 [source] 的独立副本（调用方负责注册纹理或 close） */
    fun copySource(): NativeImage =
        NativeImage(width, height, false).also { it.copyFrom(source) }

    /** 释放撤销 / 重做快照（不关闭 source / image —— 它们各有自己的所有者） */
    fun close() {
        clearStack(undo)
        clearStack(redo)
    }

    private fun pushSnapshot(stack: ArrayDeque<NativeImage>): Boolean {
        val copy = runCatching {
            NativeImage(width, height, false).also { it.copyFrom(image) }
        }.getOrNull() ?: return false
        if (stack.size >= MAX_UNDO) stack.removeFirst().close()
        stack.addLast(copy)
        return true
    }

    /**
     * 本笔第一次真正改变像素前调用：把**笔前状态**压进撤销栈，并让重做分支失效。
     * 因为是在写第一个不同像素**之前**调用，快照仍是完整的笔前画面。
     */
    private fun ensureSnapshotForChange() {
        if (strokeChanged) return
        pushSnapshot(undo)
        clearStack(redo)
        strokeChanged = true
    }

    private fun clearStack(stack: ArrayDeque<NativeImage>) {
        while (stack.isNotEmpty()) stack.removeFirst().close()
    }

    // ── 内部绘制 ──

    /** [abgr] 为 null 时表示橡皮擦（从 source 复制） */
    private fun strokeSegment(x0: Float, y0: Float, x1: Float, y1: Float, radius: Int, abgr: Int?) {
        val dx = x1 - x0
        val dy = y1 - y0
        val distance = sqrt(dx * dx + dy * dy)
        val step = max(0.75f, radius * 0.5f)
        // 上限防异常跳变（窗口 resize / 鼠标事件跳跃）时一次画出巨量像素
        val steps = min(2048, max(1, ceil(distance / step).toInt()))
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            dab(x0 + dx * t, y0 + dy * t, radius, abgr)
        }
    }

    private fun dab(cx: Float, cy: Float, radius: Int, abgr: Int?) {
        val r = radius.coerceAtLeast(1)
        val r2 = r * r
        val minX = (cx - r).toInt().coerceAtLeast(0)
        val maxX = (cx + r).toInt().coerceAtMost(width - 1)
        val minY = (cy - r).toInt().coerceAtLeast(0)
        val maxY = (cy + r).toInt().coerceAtMost(height - 1)
        if (minX > maxX || minY > maxY) return
        for (y in minY..maxY) {
            val dy = y - cy
            for (x in minX..maxX) {
                val dx = x - cx
                if (dx * dx + dy * dy > r2) continue
                val newColor = abgr ?: source.getColor(x, y)
                if (image.getColor(x, y) == newColor) continue
                ensureSnapshotForChange()
                image.setColor(x, y, newColor)
            }
        }
    }

    /** 不透明底 + 半透明源的标准 source-over（输出保持 alpha=255） */
    private fun blendOverOpaque(dst: Int, srcAbgr: Int, srcAlpha: Int): Int {
        val inv = 255 - srcAlpha
        val r = (((srcAbgr and 0xFF) * srcAlpha + (dst and 0xFF) * inv) / 255)
        val g = ((((srcAbgr ushr 8) and 0xFF) * srcAlpha + ((dst ushr 8) and 0xFF) * inv) / 255)
        val b = ((((srcAbgr ushr 16) and 0xFF) * srcAlpha + ((dst ushr 16) and 0xFF) * inv) / 255)
        return (0xFF shl 24) or (b shl 16) or (g shl 8) or r
    }

    companion object {
        /** 撤销步数上限（1280 宽每步约 3.3MB 快照） */
        const val MAX_UNDO = 8
    }
}
