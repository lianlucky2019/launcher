package com.android.launcher2d

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import kotlin.math.max
import kotlin.math.roundToInt

/** Renders 2x2 miniature translucent folder preview icons and adaptive icon shape masks. */
internal object IconRenderer {
    private const val ICON_SIZE = 200
    private val MINI_SLOTS = arrayOf(
        intArrayOf(20, 20, 90, 90),
        intArrayOf(110, 20, 180, 90),
        intArrayOf(20, 110, 90, 180),
        intArrayOf(110, 110, 180, 180)
    )

    /** Applies the selected Launcher3 icon shape mask without requiring process restart. */
    fun applyIconShape(ctx: Context, drawable: Drawable, shapeKey: String): Drawable {
        if (shapeKey.isEmpty()) return drawable
        val density = ctx.resources.displayMetrics.density
        val size = (96f * density).roundToInt().coerceIn(144, 256)
        val maskPath = buildShapeMaskPath(shapeKey, size.toFloat()) ?: return drawable

        if (Build.VERSION.SDK_INT >= 26 && drawable is AdaptiveIconDrawable) {
            return renderAdaptiveWithMask(ctx.resources, drawable, size, maskPath)
        }
        return renderLegacyWithMask(ctx.resources, drawable, size, maskPath) ?: drawable
    }

    private fun renderAdaptiveWithMask(
        res: Resources,
        drawable: AdaptiveIconDrawable,
        size: Int,
        maskPath: Path
    ): Drawable {
        val contentBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val outBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val contentCanvas = Canvas(contentBmp)
            val inset = (size * 0.25f).roundToInt()
            drawable.background?.let { bg ->
                val saved = bg.copyBounds()
                bg.setBounds(-inset, -inset, size + inset, size + inset)
                bg.draw(contentCanvas)
                bg.bounds = saved
            }
            drawable.foreground?.let { fg ->
                val saved = fg.copyBounds()
                fg.setBounds(-inset, -inset, size + inset, size + inset)
                fg.draw(contentCanvas)
                fg.bounds = saved
            }
            drawMaskedBitmap(contentBmp, outBmp, maskPath)
        } finally {
            if (!contentBmp.isRecycled) contentBmp.recycle()
        }
        return BitmapDrawable(res, outBmp)
    }

    /** Masks full-bleed legacy icons (e.g. square/rounded-square PNGs) cleanly into the chosen shape. */
    private fun renderLegacyWithMask(
        res: Resources,
        drawable: Drawable,
        size: Int,
        maskPath: Path
    ): Drawable? {
        val rawBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        var contentBmp: Bitmap? = null
        var outBmp: Bitmap? = null
        try {
            val rawCanvas = Canvas(rawBmp)
            val saved = drawable.copyBounds()
            drawable.setBounds(0, 0, size, size)
            drawable.draw(rawCanvas)
            drawable.bounds = saved

            val pixels = IntArray(size * size)
            rawBmp.getPixels(pixels, 0, size, 0, 0, size, size)

            var minX = size
            var minY = size
            var maxX = -1
            var maxY = -1
            for (y in 0 until size step 2) {
                val rowOff = y * size
                for (x in 0 until size step 2) {
                    if (Color.alpha(pixels[rowOff + x]) > 24) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX <= minX || maxY <= minY) return null

            val contentW = (maxX - minX + 1).toFloat()
            val contentH = (maxY - minY + 1).toFloat()
            if (contentW < size * 0.68f || contentH < size * 0.68f) return null

            val innerL = (minX + contentW * 0.18f).roundToInt().coerceIn(0, size - 1)
            val innerR = (maxX - contentW * 0.18f).roundToInt().coerceIn(innerL, size - 1)
            val innerT = (minY + contentH * 0.18f).roundToInt().coerceIn(0, size - 1)
            val innerB = (maxY - contentH * 0.18f).roundToInt().coerceIn(innerT, size - 1)
            var opaqueCount = 0
            var totalCount = 0
            for (y in innerT..innerB step 2) {
                val rowOff = y * size
                for (x in innerL..innerR step 2) {
                    totalCount++
                    if (Color.alpha(pixels[rowOff + x]) > 200) opaqueCount++
                }
            }
            if (totalCount == 0 || opaqueCount.toFloat() / totalCount < 0.85f) return null

            val bgColor = sampleEdgeColor(pixels, size, minX, minY, maxX, maxY)
            contentBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val contentCanvas = Canvas(contentBmp)
            contentCanvas.drawColor(bgColor)

            val scale = max(size / contentW, size / contentH).coerceIn(1f, 1.35f) * 1.03f
            val cx = (minX + maxX) * 0.5f
            val cy = (minY + maxY) * 0.5f
            val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            contentCanvas.save()
            contentCanvas.translate(size * 0.5f, size * 0.5f)
            contentCanvas.scale(scale, scale)
            contentCanvas.drawBitmap(rawBmp, -cx, -cy, drawPaint)
            contentCanvas.restore()

            outBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            drawMaskedBitmap(contentBmp, outBmp, maskPath)
            return BitmapDrawable(res, outBmp)
        } catch (_: Throwable) {
            outBmp?.let { if (!it.isRecycled) it.recycle() }
            return null
        } finally {
            if (!rawBmp.isRecycled) rawBmp.recycle()
            contentBmp?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun sampleEdgeColor(
        pixels: IntArray,
        size: Int,
        minX: Int,
        minY: Int,
        maxX: Int,
        maxY: Int
    ): Int {
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        val midY = (minY + maxY) / 2
        val midX = (minX + maxX) / 2
        val insetX = (w * 0.08f).roundToInt().coerceAtLeast(1)
        val insetY = (h * 0.08f).roundToInt().coerceAtLeast(1)
        val samples = listOf(
            pixels[midY * size + (minX + insetX).coerceIn(0, size - 1)],
            pixels[midY * size + (maxX - insetX).coerceIn(0, size - 1)],
            pixels[(minY + insetY).coerceIn(0, size - 1) * size + midX],
            pixels[(maxY - insetY).coerceIn(0, size - 1) * size + midX]
        )
        var r = 0
        var g = 0
        var b = 0
        var count = 0
        for (px in samples) {
            if (Color.alpha(px) > 200) {
                r += Color.red(px)
                g += Color.green(px)
                b += Color.blue(px)
                count++
            }
        }
        return if (count > 0) Color.rgb(r / count, g / count, b / count) else Color.WHITE
    }

    private fun drawMaskedBitmap(src: Bitmap, out: Bitmap, maskPath: Path) {
        val outCanvas = Canvas(out)
        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.BLACK
        }
        outCanvas.drawPath(maskPath, maskPaint)

        val xferPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        outCanvas.drawBitmap(src, 0f, 0f, xferPaint)
    }

    /** Exact geometry from amirzaidi/Launcher3 res/values/config.xml icon_shape_override_paths_values. */
    private fun buildShapeMaskPath(shapeKey: String, s: Float): Path? {
        val rect = RectF(0f, 0f, s, s)
        return when (shapeKey) {
            "square" -> Path().apply {
                addRect(rect, Path.Direction.CW)
            }
            "rounded_square" -> Path().apply {
                val r = 0.30f * s
                addRoundRect(rect, r, r, Path.Direction.CW)
            }
            "squircle" -> Path().apply {
                val u = s / 100f
                moveTo(50f * u, 0f)
                cubicTo(10f * u, 0f, 0f, 10f * u, 0f, 50f * u)
                cubicTo(0f, 90f * u, 10f * u, 100f * u, 50f * u, 100f * u)
                cubicTo(90f * u, 100f * u, 100f * u, 90f * u, 100f * u, 50f * u)
                cubicTo(100f * u, 10f * u, 90f * u, 0f, 50f * u, 0f)
                close()
            }
            "circle" -> Path().apply {
                addOval(rect, Path.Direction.CW)
            }
            "teardrop" -> Path().apply {
                val r50 = 0.50f * s
                val r15 = 0.15f * s
                addRoundRect(
                    rect,
                    floatArrayOf(r50, r50, r50, r50, r15, r15, r50, r50),
                    Path.Direction.CW
                )
            }
            "cylinder" -> Path().apply {
                addRoundRect(rect, 0.50f * s, 0.30f * s, Path.Direction.CW)
            }
            else -> null
        }
    }

    fun createFolderDrawable(ctx: Context?, children: List<DesktopItem.AppItem?>?): Drawable {
        val bmp = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(100, 102, 102, 102)
        }
        canvas.drawRoundRect(
            RectF(0f, 0f, ICON_SIZE.toFloat(), ICON_SIZE.toFloat()),
            33.3f,
            33.3f,
            bgPaint
        )

        if (children != null) {
            val count = minOf(4, children.size)
            for (i in 0 until count) {
                val childIcon = children[i]?.icon ?: continue
                val slot = MINI_SLOTS[i]
                drawMiniIcon(canvas, childIcon, slot[0], slot[1], slot[2], slot[3])
            }
        }
        val res: Resources? = ctx?.resources
        return BitmapDrawable(res, bmp)
    }

    private fun drawMiniIcon(canvas: Canvas, icon: Drawable, l: Int, t: Int, r: Int, b: Int) {
        val savedBounds = icon.copyBounds()
        canvas.save()
        canvas.clipRect(l, t, r, b)
        icon.setBounds(l, t, r, b)
        icon.draw(canvas)
        canvas.restore()
        icon.bounds = savedBounds
    }
}
