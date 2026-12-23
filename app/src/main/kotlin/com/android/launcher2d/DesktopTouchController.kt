package com.android.launcher2d

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Stock-Android style 2D free-grid drag placement, swap, folder merge transitions, Remove hide, and long-press handler. */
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
    private val choreographer = Choreographer.getInstance()
    private val overlay: DragOverlayView = attachOverlay(activity)
    private val svLoc = IntArray(2)
    private val gridLoc = IntArray(2)
    private val overLoc = IntArray(2)
    private val tmpLoc = IntArray(2)

    private var pressing = false
    private var pressingEmpty = false
    private var dragging = false
    private var movedDuringDrag = false
    private var pressedChild: View? = null
    private var draggedItem: DesktopItem? = null
    private var dragPos = -1
    private var originOverX = 0f
    private var originOverY = 0f

    private var downX = 0f
    private var downY = 0f
    private var curSvX = 0f
    private var curSvY = 0f
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    private var mergeTargetItem: DesktopItem? = null
    private var hoveredMergeItem: DesktopItem? = null
    private var dropSlotPos = -1
    private var dropDestBoundsOver: RectF? = null
    private var removeZoneHover = false
    private var autoScrollDir = 0
    private var autoScrollStrength = 0f
    private var lastFrameNanos = 0L
    private var topInsetPx = 0
    private var botInsetPx = 0
    private var activeDropAnimator: ValueAnimator? = null

    private val longPressRunnable = Runnable { beginDragSession() }

    private val emptyLongPressRunnable = Runnable {
        if (!pressingEmpty || dragging) return@Runnable
        pressingEmpty = false
        scrollView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        DesktopManager.showWallpaperMenu(activity)
    }

    private val autoScrollFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!dragging || autoScrollDir == 0) {
                lastFrameNanos = 0L
                return
            }
            val dtSec = if (lastFrameNanos == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            }
            lastFrameNanos = frameTimeNanos
            val pxPerSec = 380f * density * autoScrollStrength.coerceIn(0.25f, 1f)
            val step = (pxPerSec * dtSec * autoScrollDir).roundToInt()
            if (step != 0) {
                val prevY = scrollView.scrollY
                scrollView.scrollBy(0, step)
                if (scrollView.scrollY != prevY) {
                    evaluateHoverTarget()
                }
            }
            choreographer.postFrameCallback(this)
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
                activeDropAnimator?.end()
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
                    cancelPendingPress()
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelPendingPress()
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
                    cancelPendingPress()
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancelPendingPress()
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
            cancelPendingPress()
        }
    }

    private fun cancelPendingPress() {
        pressing = false
        pressingEmpty = false
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(emptyLongPressRunnable)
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

        scrollView.getLocationOnScreen(svLoc)
        overlay.getLocationOnScreen(overLoc)
        dragPos = idx
        pressing = false
        dragging = true
        movedDuringDrag = false
        child.isPressed = false
        scrollView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        scrollView.parent?.requestDisallowInterceptTouchEvent(true)

        val bmp = captureBitmap(child)
        child.getLocationOnScreen(tmpLoc)
        originOverX = (tmpLoc[0] - overLoc[0]).toFloat()
        originOverY = (tmpLoc[1] - overLoc[1]).toFloat()
        dragOffsetX = child.width * 0.5f
        dragOffsetY = child.height * 0.45f
        child.alpha = 0f

        overlay.startDrag(bmp, originOverX, originOverY, item is DesktopItem.AppItem)
        overlay.bringToFront()
        updateOverlayPosition()
    }

    private fun isInRemoveZone(): Boolean {
        val ox = svLoc[0] - overLoc[0] + curSvX
        val oy = svLoc[1] - overLoc[1] + curSvY
        return overlay.isInsideRemoveZone(ox, oy)
    }

    private fun updateOverlayPosition() {
        val ox = svLoc[0] - overLoc[0] + curSvX - dragOffsetX
        val oy = svLoc[1] - overLoc[1] + curSvY - dragOffsetY
        overlay.setDragPosition(ox, oy)
    }

    private fun viewBoundsInOverlay(view: View): RectF {
        view.getLocationOnScreen(tmpLoc)
        val l = (tmpLoc[0] - overLoc[0]).toFloat()
        val t = (tmpLoc[1] - overLoc[1]).toFloat()
        return RectF(l, t, l + view.width, t + view.height)
    }

    private fun evaluateHoverTarget() {
        if (draggedItem is DesktopItem.AppItem && isInRemoveZone()) {
            restoreMergeHoverView()
            removeZoneHover = true
            mergeTargetItem = null
            dropSlotPos = -1
            dropDestBoundsOver = null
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
            restoreMergeHoverView()
            mergeTargetItem = null
            dropSlotPos = targetPos
            dropDestBoundsOver = viewBoundsInOverlay(targetChild)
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
            dropDestBoundsOver = null
            setMergeTarget(targetItem, icX, icY)
        } else {
            restoreMergeHoverView()
            mergeTargetItem = null
            dropSlotPos = targetPos
            dropDestBoundsOver = viewBoundsInOverlay(targetChild)
            showSlotHighlight(targetChild, "Drop to swap")
        }
    }

    private fun showSlotHighlight(targetChild: View, label: String?) {
        grid.getLocationOnScreen(gridLoc)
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
        if (hoveredMergeItem !== item) {
            restoreMergeHoverView()
            hoveredMergeItem = item
            grid.setCellScale(item, 1.14f)
        }
        mergeTargetItem = item
        grid.getLocationOnScreen(gridLoc)
        val haloX = gridLoc[0] - overLoc[0] + icX
        val haloY = gridLoc[1] - overLoc[1] + icY
        val label = if (item is DesktopItem.FolderItem) {
            "Drop to add to folder"
        } else {
            "Drop to create folder"
        }
        overlay.setMergeHalo(true, haloX, haloY, label)
    }

    private fun restoreMergeHoverView() {
        hoveredMergeItem?.let { grid.setCellScale(it, 1f) }
        hoveredMergeItem = null
    }

    private fun clearHoverFeedback() {
        restoreMergeHoverView()
        mergeTargetItem = null
        dropSlotPos = -1
        dropDestBoundsOver = null
        removeZoneHover = false
        overlay.clearHover()
    }

    private fun updateAutoScroll() {
        if (removeZoneHover) {
            stopAutoScroll()
            return
        }
        val topEdge = (44f * density).roundToInt() + topInsetPx
        val botEdge = (44f * density).roundToInt() + botInsetPx
        val nextDir: Int
        val strength: Float
        when {
            curSvY < topEdge -> {
                nextDir = -1
                strength = ((topEdge - curSvY) / max(1f, topEdge.toFloat())).coerceIn(0.25f, 1f)
            }
            curSvY > scrollView.height - botEdge -> {
                nextDir = 1
                strength = ((curSvY - (scrollView.height - botEdge)) / max(1f, botEdge.toFloat())).coerceIn(0.25f, 1f)
            }
            else -> {
                nextDir = 0
                strength = 0f
            }
        }
        autoScrollStrength = strength
        if (nextDir != autoScrollDir) {
            autoScrollDir = nextDir
            choreographer.removeFrameCallback(autoScrollFrameCallback)
            lastFrameNanos = 0L
            if (autoScrollDir != 0) {
                choreographer.postFrameCallback(autoScrollFrameCallback)
            }
        }
    }

    private fun stopAutoScroll() {
        if (autoScrollDir != 0) {
            autoScrollDir = 0
            lastFrameNanos = 0L
            choreographer.removeFrameCallback(autoScrollFrameCallback)
        }
    }

    private fun finishDragSession(cancelled: Boolean) {
        handler.removeCallbacks(longPressRunnable)
        stopAutoScroll()

        val dragItem = draggedItem
        val fromPos = dragPos
        val targetMerge = mergeTargetItem
        val targetDrop = dropSlotPos
        val destBounds = dropDestBoundsOver
        val dropRemove = removeZoneHover
        val wasMoved = movedDuringDrag
        val originX = originOverX
        val originY = originOverY

        restoreMergeHoverView()
        resetSessionState()

        if (dragItem == null) {
            overlay.stopDrag()
            grid.restoreChildAlphas()
            return
        }

        if (cancelled) {
            animateReturnToOrigin(dragItem, originX, originY)
            return
        }

        if (!wasMoved) {
            overlay.stopDrag()
            grid.restoreChildAlphas()
            when (dragItem) {
                is DesktopItem.FolderItem -> FolderDialogHelper.showFolderMenu(activity, dragItem)
                is DesktopItem.AppItem -> manager.showAppMenu(dragItem)
                else -> {}
            }
            return
        }

        if (dropRemove && dragItem is DesktopItem.AppItem) {
            activeDropAnimator = overlay.animateDropToRemove {
                activeDropAnimator = null
                overlay.stopDrag()
                manager.hideAppFromDesktop(dragItem)
                grid.restoreChildAlphas()
            }
            return
        }

        if (targetMerge != null && dragItem is DesktopItem.AppItem) {
            val targetView = grid.findViewForItem(targetMerge)
            if (targetView != null) {
                targetView.getLocationOnScreen(tmpLoc)
                val cx = (tmpLoc[0] - overLoc[0]) + targetView.width * 0.5f
                val cy = (tmpLoc[1] - overLoc[1]) + DesktopGridView.getIconCenterYInCell(targetView)
                activeDropAnimator = overlay.animateDropIntoFolder(cx, cy) {
                    activeDropAnimator = null
                    val folder = manager.mergeIntoFolder(dragItem, targetMerge)
                    overlay.stopDrag()
                    grid.restoreChildAlphas()
                    if (folder != null) {
                        grid.bounceItem(folder)
                    }
                }
                return
            }
        }

        if (targetDrop >= 0 && targetDrop != fromPos && destBounds != null) {
            manager.swapSlots(fromPos, targetDrop, animateChanges = true, hiddenDropItem = dragItem)
            activeDropAnimator = overlay.animateDropToBounds(destBounds) {
                activeDropAnimator = null
                overlay.stopDrag()
                grid.revealItem(dragItem)
                grid.restoreChildAlphas()
            }
            return
        }

        animateReturnToOrigin(dragItem, originX, originY)
    }

    private fun animateReturnToOrigin(dragItem: DesktopItem, originX: Float, originY: Float) {
        activeDropAnimator = overlay.animateReturnTo(originX, originY) {
            activeDropAnimator = null
            overlay.stopDrag()
            grid.revealItem(dragItem)
            grid.restoreChildAlphas()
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
        dropDestBoundsOver = null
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

    /** Transparent full-screen overlay drawing lifted icon, Remove pill, slot preview, and folder halo transitions. */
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
        private var dragScale = 1f
        private var dragAlpha = 235
        private var showHalo = false
        private var haloX = 0f
        private var haloY = 0f
        private var haloScale = 1f
        private var haloAlpha = 1f
        private var showSlotBox = false
        private var showRemoveZone = false
        private var removeHovered = false
        private var hint: String? = null
        private var topInsetPx = 0

        private var pickupAnim: ValueAnimator? = null
        private var haloAnim: ValueAnimator? = null
        private var scaleAnim: ValueAnimator? = null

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

        fun startDrag(bmp: Bitmap, startX: Float, startY: Float, allowRemove: Boolean) {
            cancelInternalAnims()
            dragBitmap = bmp
            dragX = startX
            dragY = startY
            dragScale = 1f
            dragAlpha = 240
            showHalo = false
            haloScale = 0f
            haloAlpha = 0f
            showSlotBox = false
            showRemoveZone = allowRemove
            removeHovered = false
            hint = null
            visibility = VISIBLE

            pickupAnim = ValueAnimator.ofFloat(1f, 1.12f).apply {
                duration = 130L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    dragScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            invalidate()
        }

        fun setRemoveHover(hovered: Boolean) {
            if (removeHovered == hovered && !hovered) return
            val changed = removeHovered != hovered
            removeHovered = hovered
            if (hovered) {
                showHalo = false
                showSlotBox = false
                hint = null
                if (changed) animateDragScale(0.92f)
            } else if (changed) {
                animateDragScale(1.12f)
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
            if (showHalo) {
                showHalo = false
                animateDragScale(1.12f)
            }
            showSlotBox = active
            slotRect.set(l, t, r, b)
            hint = label
            invalidate()
        }

        fun setMergeHalo(active: Boolean, x: Float, y: Float, label: String?) {
            val newlyActive = !showHalo && active
            showSlotBox = false
            showHalo = active
            haloX = x
            haloY = y
            hint = label
            if (newlyActive) {
                animateDragScale(0.92f)
                haloAnim?.cancel()
                haloAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 160L
                    interpolator = OvershootInterpolator(1.3f)
                    addUpdateListener {
                        val t = it.animatedValue as Float
                        haloScale = 0.6f + 0.4f * t
                        haloAlpha = t.coerceIn(0f, 1f)
                        invalidate()
                    }
                    start()
                }
            } else {
                haloScale = 1f
                haloAlpha = 1f
                invalidate()
            }
        }

        fun clearHover() {
            if (showHalo) {
                animateDragScale(1.12f)
            }
            showHalo = false
            showSlotBox = false
            removeHovered = false
            hint = null
            invalidate()
        }

        fun animateDropIntoFolder(targetCenterX: Float, targetCenterY: Float, onComplete: () -> Unit): ValueAnimator {
            cancelInternalAnims()
            showSlotBox = false
            showRemoveZone = false
            hint = null
            val bmp = dragBitmap
            val startX = dragX
            val startY = dragY
            val endX = targetCenterX - (bmp?.width ?: 0) * 0.5f
            val endY = targetCenterY - (bmp?.height ?: 0) * 0.5f
            val startScale = dragScale
            val startHaloScale = haloScale

            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 210L
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener {
                    val t = it.animatedValue as Float
                    dragX = startX + (endX - startX) * t
                    dragY = startY + (endY - startY) * t
                    dragScale = startScale + (0.30f - startScale) * t
                    dragAlpha = (240 * (1f - t)).roundToInt().coerceIn(0, 255)
                    haloScale = startHaloScale + 0.35f * t
                    haloAlpha = (1f - t).coerceIn(0f, 1f)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var finished = false
                    override fun onAnimationEnd(animation: Animator) {
                        if (!finished) {
                            finished = true
                            onComplete()
                        }
                    }
                })
                start()
            }
        }

        fun animateDropToRemove(onComplete: () -> Unit): ValueAnimator {
            cancelInternalAnims()
            showHalo = false
            showSlotBox = false
            hint = null
            val bmp = dragBitmap
            val startX = dragX
            val startY = dragY
            val endX = width * 0.5f - (bmp?.width ?: 0) * 0.5f
            val endY = (topInsetPx + 38f * density) - (bmp?.height ?: 0) * 0.5f
            val startScale = dragScale

            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 170L
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener {
                    val t = it.animatedValue as Float
                    dragX = startX + (endX - startX) * t
                    dragY = startY + (endY - startY) * t
                    dragScale = startScale + (0.25f - startScale) * t
                    dragAlpha = (240 * (1f - t)).roundToInt().coerceIn(0, 255)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var finished = false
                    override fun onAnimationEnd(animation: Animator) {
                        if (!finished) {
                            finished = true
                            onComplete()
                        }
                    }
                })
                start()
            }
        }

        fun animateDropToBounds(dest: RectF, onComplete: () -> Unit): ValueAnimator {
            cancelInternalAnims()
            showHalo = false
            showSlotBox = false
            showRemoveZone = false
            hint = null
            val startX = dragX
            val startY = dragY
            val endX = dest.left
            val endY = dest.top
            val startScale = dragScale

            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 185L
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener {
                    val t = it.animatedValue as Float
                    dragX = startX + (endX - startX) * t
                    dragY = startY + (endY - startY) * t
                    dragScale = startScale + (1f - startScale) * t
                    dragAlpha = 255
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var finished = false
                    override fun onAnimationEnd(animation: Animator) {
                        if (!finished) {
                            finished = true
                            onComplete()
                        }
                    }
                })
                start()
            }
        }

        fun animateReturnTo(originX: Float, originY: Float, onComplete: () -> Unit): ValueAnimator {
            cancelInternalAnims()
            showHalo = false
            showSlotBox = false
            showRemoveZone = false
            hint = null
            val startX = dragX
            val startY = dragY
            val startScale = dragScale

            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 175L
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener {
                    val t = it.animatedValue as Float
                    dragX = startX + (originX - startX) * t
                    dragY = startY + (originY - startY) * t
                    dragScale = startScale + (1f - startScale) * t
                    dragAlpha = 255
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var finished = false
                    override fun onAnimationEnd(animation: Animator) {
                        if (!finished) {
                            finished = true
                            onComplete()
                        }
                    }
                })
                start()
            }
        }

        private fun animateDragScale(target: Float) {
            scaleAnim?.cancel()
            scaleAnim = ValueAnimator.ofFloat(dragScale, target).apply {
                duration = 120L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    dragScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        private fun cancelInternalAnims() {
            pickupAnim?.cancel()
            haloAnim?.cancel()
            scaleAnim?.cancel()
            pickupAnim = null
            haloAnim = null
            scaleAnim = null
        }

        fun stopDrag() {
            cancelInternalAnims()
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
            if (showHalo && haloAlpha > 0f) {
                val radius = 42f * density * haloScale
                haloFill.alpha = (95 * haloAlpha).roundToInt().coerceIn(0, 255)
                haloStroke.alpha = (220 * haloAlpha).roundToInt().coerceIn(0, 255)
                canvas.drawCircle(haloX, haloY, radius, haloFill)
                canvas.drawCircle(haloX, haloY, radius, haloStroke)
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
            if (bmp != null && !bmp.isRecycled && dragAlpha > 0) {
                canvas.save()
                val cx = dragX + bmp.width * 0.5f
                val cy = dragY + bmp.height * 0.5f
                canvas.scale(dragScale, dragScale, cx, cy)
                bmpPaint.alpha = dragAlpha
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
