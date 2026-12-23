package com.android.launcher2d

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Stock-Android style 2D free-grid drag placement, swap, folder merge, Remove hide, and long-press handler. */
internal class DesktopTouchController(
    private val activity: Activity,
    private val scrollView: DesktopGridView.DesktopScrollView,
    private val grid: DesktopGridView,
    private val manager: DesktopManager
) : DesktopGridView.ScrollTouchInterceptor {

    private val density: Float = activity.resources.displayMetrics.density
    private val touchSlop: Float = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private val longPressMs: Long = ViewConfiguration.getLongPressTimeout().toLong()
    private val handler = Handler(Looper.getMainLooper())
    private val overlay: DragOverlayView = attachOverlay(activity)
    private val svLoc = IntArray(2)
    private val gridLoc = IntArray(2)
    private val overLoc = IntArray(2)

    private var pressing = false
    private var pressingEmpty = false
    private var dragging = false
    private var movedDuringDrag = false
    private var pressedChild: View? = null
    private var draggedItem: DesktopItem? = null
    private var dragPos = -1
    private var downX = 0f
    private var downY = 0f
    private var curSvX = 0f
    private var curSvY = 0f
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    private var mergeTargetItem: DesktopItem? = null
    private var dropSlotPos = -1
    private var removeZoneHover = false
    private var autoScrollDir = 0
    private var topInsetPx = 0
    private var botInsetPx = 0

    private val longPressRunnable = Runnable { beginDragSession() }

    private val emptyLongPressRunnable = Runnable {
        if (!pressingEmpty || dragging) return@Runnable
        pressingEmpty = false
        scrollView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        DesktopManager.showWallpaperMenu(activity)
    }

    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!dragging || autoScrollDir == 0) return
            val step = (8f * density * autoScrollDir).roundToInt()
            scrollView.scrollBy(0, step)
            evaluateHoverTarget()
            handler.postDelayed(this, 16L)
        }
    }

    fun setInsets(topPx: Int, botPx: Int) {
        topInsetPx = max(0, topPx)
        botInsetPx = max(0, botPx)
        overlay.setTopInset(topInsetPx)
    }

    private fun attachOverlay(act: Activity): DragOverlayView {
        val content = act.findViewById<View>(android.R.id.content)
        if (content is ViewGroup) {
            for (i in 0 until content.childCount) {
                val child = content.getChildAt(i)
                if (child is DragOverlayView) return child
            }
            return DragOverlayView(act, density).also { view ->
                content.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }
        return DragOverlayView(act, density)
    }

    override fun onInterceptTouchEvent(sv: DesktopGridView.DesktopScrollView, ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetSessionState()
                downX = ev.x
                downY = ev.y
                curSvX = downX
                curSvY = downY

                val gx = toGridX(downX)
                val gy = toGridY(downY)
                val hit = findChildAt(grid, gx, gy)
                var hitOccupied = false
                if (hit != null) {
                    val pos = grid.indexOfChild(hit)
                    val list = manager.getLiveItems()
                    if (pos in 0 until list.size) {
                        val cand = list[pos]
                        if (cand !is DesktopItem.EmptySlotItem) {
                            hitOccupied = true
                            pressedChild = hit
                            draggedItem = cand
                            dragPos = pos
                            pressing = true
                            handler.postDelayed(longPressRunnable, longPressMs)
                        }
                    }
                }
                if (!hitOccupied) {
                    val topGuard = max(20f * density, topInsetPx.toFloat())
                    val botGuard = max(20f * density, botInsetPx.toFloat())
                    if (downY > topGuard && downY < sv.height - botGuard) {
                        pressingEmpty = true
                        handler.postDelayed(emptyLongPressRunnable, EMPTY_LONG_PRESS_MS)
                    }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    onTouchEvent(sv, ev)
                    return true
                }
                if ((pressing || pressingEmpty) &&
                    hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop
                ) {
                    pressing = false
                    pressingEmpty = false
                    handler.removeCallbacks(longPressRunnable)
                    handler.removeCallbacks(emptyLongPressRunnable)
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressing = false
                pressingEmpty = false
                handler.removeCallbacks(longPressRunnable)
                handler.removeCallbacks(emptyLongPressRunnable)
                if (dragging) {
                    onTouchEvent(sv, ev)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(sv: DesktopGridView.DesktopScrollView, ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (!dragging) {
            if (action == MotionEvent.ACTION_MOVE) {
                if ((pressing || pressingEmpty) &&
                    hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop
                ) {
                    pressing = false
                    pressingEmpty = false
                    handler.removeCallbacks(longPressRunnable)
                    handler.removeCallbacks(emptyLongPressRunnable)
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pressing = false
                pressingEmpty = false
                handler.removeCallbacks(longPressRunnable)
                handler.removeCallbacks(emptyLongPressRunnable)
            }
            return false
        }
        when (action) {
            MotionEvent.ACTION_MOVE -> {
                curSvX = ev.x
                curSvY = ev.y
                if (hypot((curSvX - downX).toDouble(), (curSvY - downY).toDouble()) > touchSlop) {
                    movedDuringDrag = true
                }
                updateOverlayPosition()
                evaluateHoverTarget()
                updateAutoScroll()
            }
            MotionEvent.ACTION_UP -> finishDragSession(false)
            MotionEvent.ACTION_CANCEL -> finishDragSession(true)
        }
        return true
    }

    override fun wantsTouchContinuation(): Boolean = pressing || pressingEmpty || dragging

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept && !dragging) {
            pressing = false
            pressingEmpty = false
            handler.removeCallbacks(longPressRunnable)
            handler.removeCallbacks(emptyLongPressRunnable)
        }
    }

    private fun toGridX(svX: Float): Float = svX - grid.left + scrollView.scrollX

    private fun toGridY(svY: Float): Float = svY - grid.top + scrollView.scrollY

    private fun beginDragSession() {
        val child = pressedChild
        val item = draggedItem
        if (!pressing || child == null || item == null) return
        val live = manager.getLiveItems()
        val idx = live.indexOf(item)
        if (idx < 0) return

        dragPos = idx
        pressing = false
        dragging = true
        movedDuringDrag = false
        child.isPressed = false
        scrollView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        scrollView.parent?.requestDisallowInterceptTouchEvent(true)

        val bmp = captureBitmap(child)
        dragOffsetX = child.width * 0.5f
        dragOffsetY = child.height * 0.45f
        child.alpha = 0.18f

        overlay.startDrag(bmp, item is DesktopItem.AppItem)
        overlay.bringToFront()
        updateOverlayPosition()
    }

    private fun isInRemoveZone(): Boolean {
        scrollView.getLocationOnScreen(svLoc)
        overlay.getLocationOnScreen(overLoc)
        val ox = svLoc[0] - overLoc[0] + curSvX
        val oy = svLoc[1] - overLoc[1] + curSvY
        return overlay.isInsideRemoveZone(ox, oy)
    }

    private fun updateOverlayPosition() {
        scrollView.getLocationOnScreen(svLoc)
        overlay.getLocationOnScreen(overLoc)
        val ox = svLoc[0] - overLoc[0] + curSvX - dragOffsetX
        val oy = svLoc[1] - overLoc[1] + curSvY - dragOffsetY
        overlay.setDragPosition(ox, oy)
    }

    private fun evaluateHoverTarget() {
        if (draggedItem is DesktopItem.AppItem && isInRemoveZone()) {
            removeZoneHover = true
            mergeTargetItem = null
            dropSlotPos = -1
            overlay.setRemoveHover(true)
            return
        }
        removeZoneHover = false
        overlay.setRemoveHover(false)

        val gx = toGridX(curSvX)
        val gy = toGridY(curSvY)

        val live = manager.getLiveItems()
        val targetChild = findChildAt(grid, gx, gy)
            ?: if (live.isNotEmpty()) findClosestEdgeChild(grid, gx, gy) else null
        if (targetChild == null) {
            clearHoverFeedback()
            return
        }

        val targetPos = grid.indexOfChild(targetChild)
        if (targetPos !in 0 until live.size) {
            clearHoverFeedback()
            return
        }

        val targetItem = live[targetPos]
        if (targetItem === draggedItem) {
            clearHoverFeedback()
            return
        }

        if (targetItem is DesktopItem.EmptySlotItem) {
            mergeTargetItem = null
            dropSlotPos = targetPos
            showSlotHighlight(targetChild, null)
            return
        }

        val canMerge = draggedItem is DesktopItem.AppItem &&
            (targetItem is DesktopItem.AppItem || targetItem is DesktopItem.FolderItem)

        val icX = targetChild.left + targetChild.width * 0.5f
        val icY = targetChild.top + DesktopGridView.getIconCenterYInCell(targetChild)
        val rx = targetChild.width * MERGE_ZONE_RATIO_X
        val ry = targetChild.height * MERGE_ZONE_RATIO_Y
        val inMergeCore = canMerge && abs(gx - icX) <= rx && abs(gy - icY) <= ry

        if (inMergeCore) {
            dropSlotPos = -1
            setMergeTarget(targetItem, icX, icY)
        } else {
            mergeTargetItem = null
            dropSlotPos = targetPos
            showSlotHighlight(targetChild, "Lepas untuk tukar posisi")
        }
    }

    private fun showSlotHighlight(targetChild: View, label: String?) {
        grid.getLocationOnScreen(gridLoc)
        overlay.getLocationOnScreen(overLoc)
        val dx = (gridLoc[0] - overLoc[0]).toFloat()
        val dy = (gridLoc[1] - overLoc[1]).toFloat()
        val pad = 4f * density
        overlay.setSlotBox(
            true,
            dx + targetChild.left + pad,
            dy + targetChild.top + pad,
            dx + targetChild.right - pad,
            dy + targetChild.bottom - pad,
            label
        )
    }

    private fun setMergeTarget(item: DesktopItem, icX: Float, icY: Float) {
        mergeTargetItem = item
        grid.getLocationOnScreen(gridLoc)
        overlay.getLocationOnScreen(overLoc)
        val haloX = gridLoc[0] - overLoc[0] + icX
        val haloY = gridLoc[1] - overLoc[1] + icY
        val label = if (item is DesktopItem.FolderItem) {
            "Lepas untuk masukkan ke folder"
        } else {
            "Lepas untuk buat folder"
        }
        overlay.setMergeHalo(true, haloX, haloY, label)
    }

    private fun clearHoverFeedback() {
        mergeTargetItem = null
        dropSlotPos = -1
        removeZoneHover = false
        overlay.clearHover()
    }

    private fun updateAutoScroll() {
        if (removeZoneHover) {
            if (autoScrollDir != 0) {
                autoScrollDir = 0
                handler.removeCallbacks(autoScrollRunnable)
            }
            return
        }
        val topEdge = (44f * density).roundToInt() + topInsetPx
        val botEdge = (44f * density).roundToInt() + botInsetPx
        val nextDir = when {
            curSvY < topEdge -> -1
            curSvY > scrollView.height - botEdge -> 1
            else -> 0
        }
        if (nextDir != autoScrollDir) {
            autoScrollDir = nextDir
            handler.removeCallbacks(autoScrollRunnable)
            if (autoScrollDir != 0) {
                handler.post(autoScrollRunnable)
            }
        }
    }

    private fun finishDragSession(cancelled: Boolean) {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(autoScrollRunnable)
        autoScrollDir = 0

        val dragItem = draggedItem
        val fromPos = dragPos
        val targetMerge = mergeTargetItem
        val targetDrop = dropSlotPos
        val dropRemove = removeZoneHover
        val wasMoved = movedDuringDrag

        overlay.stopDrag()
        grid.restoreChildAlphas()
        clearHoverFeedback()
        resetSessionState()

        if (cancelled || dragItem == null) return

        if (!wasMoved) {
            when (dragItem) {
                is DesktopItem.FolderItem -> FolderDialogHelper.showFolderMenu(activity, dragItem)
                is DesktopItem.AppItem -> manager.showAppMenu(dragItem)
                else -> {}
            }
            return
        }

        if (dropRemove && dragItem is DesktopItem.AppItem) {
            manager.hideAppFromDesktop(dragItem)
            return
        }

        if (targetMerge != null && dragItem is DesktopItem.AppItem) {
            manager.mergeIntoFolder(dragItem, targetMerge)
            return
        }

        if (targetDrop >= 0 && targetDrop != fromPos) {
            manager.swapSlots(fromPos, targetDrop)
        }
    }

    private fun resetSessionState() {
        pressing = false
        pressingEmpty = false
        handler.removeCallbacks(emptyLongPressRunnable)
        dragging = false
        movedDuringDrag = false
        pressedChild = null
        draggedItem = null
        dragPos = -1
        dropSlotPos = -1
        removeZoneHover = false
        mergeTargetItem = null
    }

    private fun findChildAt(parent: ViewGroup, x: Float, y: Float): View? {
        val r = Rect()
        for (i in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(i)
            child.getHitRect(r)
            if (r.contains(x.roundToInt(), y.roundToInt())) {
                return child
            }
        }
        return null
    }

    private fun findClosestEdgeChild(parent: ViewGroup, x: Float, y: Float): View? {
        val count = parent.childCount
        if (count == 0) return null
        var best: View? = null
        var bestDistSq = Float.MAX_VALUE
        for (i in 0 until count) {
            val child = parent.getChildAt(i)
            val cx = (child.left + child.right) * 0.5f
            val cy = (child.top + child.bottom) * 0.5f
            val dx = x - cx
            val dy = y - cy
            val d2 = dx * dx + dy * dy
            if (d2 < bestDistSq) {
                bestDistSq = d2
                best = child
            }
        }
        return best
    }

    private fun captureBitmap(view: View): Bitmap {
        val w = max(1, view.width)
        val h = max(1, view.height)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        view.draw(canvas)
        return bmp
    }

    /** Transparent full-screen overlay drawing lifted icon, Remove pill, slot preview, and folder halo. */
    private class DragOverlayView(ctx: Context, private val density: Float) : View(ctx) {
        private val haloFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 255, 255, 255)
            style = Paint.Style.FILL
        }
        private val haloStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
        }
        private val slotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(42, 255, 255, 255)
            style = Paint.Style.FILL
        }
        private val slotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }
        private val hintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 20, 24, 34)
            style = Paint.Style.FILL
        }
        private val hintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * density
            textAlign = Paint.Align.CENTER
        }
        private val removeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val removeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val removeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * density
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val slotRect = RectF()
        private val removeRect = RectF()

        private var dragBitmap: Bitmap? = null
        private var dragX = 0f
        private var dragY = 0f
        private var showHalo = false
        private var haloX = 0f
        private var haloY = 0f
        private var showSlotBox = false
        private var showRemoveZone = false
        private var removeHovered = false
        private var hint: String? = null
        private var topInsetPx = 0

        init {
            visibility = GONE
        }

        fun setTopInset(topPx: Int) {
            if (topInsetPx != topPx) {
                topInsetPx = max(0, topPx)
                if (showRemoveZone || hint != null) {
                    invalidate()
                }
            }
        }

        fun startDrag(bmp: Bitmap, allowRemove: Boolean) {
            dragBitmap = bmp
            showHalo = false
            showSlotBox = false
            showRemoveZone = allowRemove
            removeHovered = false
            hint = null
            visibility = VISIBLE
            invalidate()
        }

        fun setRemoveHover(hovered: Boolean) {
            if (removeHovered == hovered && !hovered) return
            removeHovered = hovered
            if (hovered) {
                showHalo = false
                showSlotBox = false
                hint = null
            }
            invalidate()
        }

        fun isInsideRemoveZone(ox: Float, oy: Float): Boolean {
            if (!showRemoveZone || width <= 0) return false
            val cx = width * 0.5f
            return oy <= (topInsetPx + 76f * density) && abs(ox - cx) <= 98f * density
        }

        fun setDragPosition(x: Float, y: Float) {
            dragX = x
            dragY = y
            invalidate()
        }

        fun setSlotBox(active: Boolean, l: Float, t: Float, r: Float, b: Float, label: String?) {
            showHalo = false
            showSlotBox = active
            slotRect.set(l, t, r, b)
            hint = label
            invalidate()
        }

        fun setMergeHalo(active: Boolean, x: Float, y: Float, label: String?) {
            showSlotBox = false
            showHalo = active
            haloX = x
            haloY = y
            hint = label
            invalidate()
        }

        fun clearHover() {
            showHalo = false
            showSlotBox = false
            removeHovered = false
            hint = null
            invalidate()
        }

        fun stopDrag() {
            dragBitmap?.let { if (!it.isRecycled) it.recycle() }
            dragBitmap = null
            showHalo = false
            showSlotBox = false
            showRemoveZone = false
            removeHovered = false
            hint = null
            visibility = GONE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (showRemoveZone) {
                val cx = width * 0.5f
                val cy = topInsetPx + 38f * density
                val halfW = (if (removeHovered) 78f else 68f) * density
                val halfH = (if (removeHovered) 20f else 18f) * density
                removeRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                removeBg.color = if (removeHovered) {
                    Color.argb(232, 211, 47, 47)
                } else {
                    Color.argb(185, 24, 28, 38)
                }
                removeStroke.color = if (removeHovered) Color.WHITE else Color.argb(150, 255, 255, 255)
                canvas.drawRoundRect(removeRect, halfH, halfH, removeBg)
                canvas.drawRoundRect(removeRect, halfH, halfH, removeStroke)
                val pillText = if (removeHovered) "\u2715  Drop to Remove" else "\u2715  Remove"
                canvas.drawText(pillText, cx, cy + 5f * density, removeText)
            }
            if (showSlotBox) {
                val r = 16f * density
                canvas.drawRoundRect(slotRect, r, r, slotFill)
                canvas.drawRoundRect(slotRect, r, r, slotStroke)
            }
            if (showHalo) {
                canvas.drawCircle(haloX, haloY, 40f * density, haloFill)
                canvas.drawCircle(haloX, haloY, 40f * density, haloStroke)
            }
            hint?.let { txt ->
                val tw = hintText.measureText(txt)
                val padX = 16f * density
                val cx = width * 0.5f
                val cy = topInsetPx + (if (showRemoveZone) 82f else 34f) * density
                val pill = RectF(
                    cx - tw * 0.5f - padX, cy - 16f * density,
                    cx + tw * 0.5f + padX, cy + 16f * density
                )
                canvas.drawRoundRect(pill, 16f * density, 16f * density, hintBg)
                canvas.drawText(txt, cx, cy + 4.5f * density, hintText)
            }
            val bmp = dragBitmap
            if (bmp != null && !bmp.isRecycled) {
                canvas.save()
                val cx = dragX + bmp.width * 0.5f
                val cy = dragY + bmp.height * 0.5f
                canvas.scale(1.08f, 1.08f, cx, cy)
                bmpPaint.alpha = 235
                canvas.drawBitmap(bmp, dragX, dragY, bmpPaint)
                canvas.restore()
            }
        }
    }

    companion object {
        private const val MERGE_ZONE_RATIO_X = 0.28f
        private const val MERGE_ZONE_RATIO_Y = 0.30f
        private const val EMPTY_LONG_PRESS_MS = 1500L
    }
}
