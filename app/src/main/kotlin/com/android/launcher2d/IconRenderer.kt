package com.android.launcher2d

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/** Renders 2x2 miniature translucent folder preview icons. */
internal object IconRenderer {
    private const val ICON_SIZE = 200
    private val MINI_SLOTS = arrayOf(
        intArrayOf(20, 20, 90, 90),
        intArrayOf(110, 20, 180, 90),
        intArrayOf(20, 110, 90, 180),
        intArrayOf(110, 110, 180, 180)
    )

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
