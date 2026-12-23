package com.android.launcher2d

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Displays interactive folder dialog with unclipped full-screen drag overlay, rename, reorder, and extract. */
internal object FolderDialogHelper {

    fun showRenameDialog(
        ctx: Context?,
        folder: DesktopItem.FolderItem?,
        onRenamed: Runnable?
    ) {
        if (ctx == null || folder == null) return
        val current = folder.label.ifEmpty { "Folder" }
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            isSingleLine = true
            setText(current)
            setSelection(current.length)
        }

        val pad = (18f * ctx.resources.displayMetrics.density).roundToInt()
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }

        AlertDialog.Builder(ctx, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Rename Folder")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                val next = input.text.toString().trim()
                if (next.isNotEmpty()) {
                    folder.label = next
                    DesktopManager.persistAndRefreshDesktop()
                    onRenamed?.run()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showFolderMenu(ctx: Context?, folder: DesktopItem.FolderItem?) {
        if (ctx == null || folder == null) return
        val options = arrayOf("Rename Folder", "Open Folder")
        AlertDialog.Builder(ctx, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(folder.label.ifEmpty { "Folder" })
            .setItems(options) { _, which ->
                if (which == 0) {
                    showRenameDialog(ctx, folder, null)
                } else {
                    open(ctx, folder)
                }
            }
            .show()
    }

    fun open(ctx: Context?, folder: DesktopItem.FolderItem?) {
        if (ctx == null || folder == null) return

        val dialog = Dialog(ctx)
        val w = dialog.window
        if (w != null) {
            w.requestFeature(Window.FEATURE_NO_TITLE)
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setDimAmount(0.45f)
            DesktopManager.configureTransparentSystemBars(w)
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false)
            } else {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    )
            }
        }

        val dm = ctx.resources.displayMetrics
        val density = dm.density

        lateinit var dragOverlay: FolderDragOverlayView
        val dialogRoot = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
            isClickable = true
            setOnClickListener {
                if (dragOverlay.visibility != View.VISIBLE) {
                    dialog.dismiss()
                }
            }
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16f * density).roundToInt()
            setPadding(pad, (14f * density).roundToInt(), pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 42, 46, 56))
                cornerRadius = 18f * density
                setStroke((1f * density).roundToInt(), Color.argb(60, 255, 255, 255))
            }
            isClickable = true
            clipChildren = false
            clipToPadding = false
        }

        val padHalf = ((16f * density).roundToInt()) / 2
        val titleView = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(padHalf, (4f * density).roundToInt(), padHalf, (10f * density).roundToInt())
        }
        card.addView(
            titleView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val syncTitle = Runnable {
            val n = folder.label.ifEmpty { "Folder" }
            titleView.text = "$n \u270E"
        }
        syncTitle.run()
        titleView.isClickable = true
        titleView.setOnClickListener { showRenameDialog(ctx, folder, syncTitle) }

        val divider = View(ctx).apply {
            setBackgroundColor(Color.argb(45, 255, 255, 255))
        }
        val dlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            max(1, density.roundToInt())
        ).apply {
            bottomMargin = (8f * density).roundToInt()
        }
        card.addView(divider, dlp)

        val screenDp = (dm.widthPixels / density).roundToInt()
        val maxCols = max(2, minOf(4, (screenDp * 0.72f / 108f).toInt()))
        val spanCount = max(2, minOf(maxCols, if (folder.items.size <= 4) 2 else maxCols))

        val scrollView = DesktopGridView.DesktopScrollView(ctx).apply {
            isFillViewport = false
            clipChildren = false
            clipToPadding = false
        }
        val grid = DesktopGridView(ctx, Color.WHITE, true).apply {
            setSpanCount(spanCount)
            setItems(folder.items)
            setItemClickListener { item ->
                if (item is DesktopItem.AppItem) {
                    dialog.dismiss()
                    DesktopManager.launchApp(ctx, item)
                }
            }
        }
        scrollView.addView(
            grid,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val maxGridH = (dm.heightPixels * 0.56f).roundToInt()
        card.addView(
            scrollView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        scrollView.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT

        val dialogW = minOf(
            (dm.widthPixels * 0.86f).roundToInt(),
            ((spanCount * 116f + 36f) * density).roundToInt()
        )
        dialogRoot.addView(
            card,
            FrameLayout.LayoutParams(dialogW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        dragOverlay = FolderDragOverlayView(ctx, density)
        dialogRoot.addView(
            dragOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        dialog.setContentView(
            dialogRoot,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        dialog.setOnDismissListener { dragOverlay.stopDrag() }

        grid.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val contentH = b - t
            val desiredH = if (contentH > maxGridH) maxGridH else ViewGroup.LayoutParams.WRAP_CONTENT
            val lp = scrollView.layoutParams
            if (lp.height != desiredH) {
                scrollView.post {
                    lp.height = desiredH
                    scrollView.layoutParams = lp
                }
            }
        }

        attachFolderItemActions(ctx, dialog, dialogRoot, card, dragOverlay, scrollView, grid, folder)

        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.alpha = 0f
        dialog.show()
        w?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        card.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(170L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()
    }

    private fun attachFolderItemActions(
        ctx: Context,
        dialog: Dialog,
        dialogRoot: FrameLayout,
        card: LinearLayout,
        dragOverlay: FolderDragOverlayView,
        scrollView: DesktopGridView.DesktopScrollView,
        grid: DesktopGridView,
        folder: DesktopItem.FolderItem
    ) {
        val density = ctx.resources.displayMetrics.density
        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        val handler = Handler(Looper.getMainLooper())
        val items = folder.items
        val svLoc = IntArray(2)
        val rootLoc = IntArray(2)
        val childLoc = IntArray(2)
        val cardRect = Rect()

        scrollView.setTouchInterceptor(object : DesktopGridView.ScrollTouchInterceptor {
            private var downChild: View? = null
            private var draggedItem: DesktopItem.AppItem? = null
            private var dragPos = -1
            private var pressing = false
            private var longActive = false
            private var movedInDrag = false
            private var downX = 0f
            private var downY = 0f
            private var dragOffsetX = 0f
            private var dragOffsetY = 0f
            private var settleAnim: ValueAnimator? = null

            private val trigger = Runnable {
                val child = downChild
                if (!pressing || child == null) return@Runnable
                val pos = grid.indexOfChild(child)
                if (pos < 0 || pos >= items.size) return@Runnable
                val item = items[pos]
                pressing = false
                longActive = true
                movedInDrag = false
                dragPos = pos
                draggedItem = item
                child.isPressed = false
                child.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

                scrollView.getLocationOnScreen(svLoc)
                dialogRoot.getLocationOnScreen(rootLoc)
                child.getLocationOnScreen(childLoc)

                val bmp = captureBitmap(child)
                val startX = (childLoc[0] - rootLoc[0]).toFloat()
                val startY = (childLoc[1] - rootLoc[1]).toFloat()
                dragOffsetX = child.width * 0.5f
                dragOffsetY = child.height * 0.45f
                child.alpha = 0f

                dragOverlay.startDrag(bmp, startX, startY)
                dragOverlay.bringToFront()
                updateOverlay(downX, downY)
                scrollView.parent?.requestDisallowInterceptTouchEvent(true)
            }

            private fun updateOverlay(svX: Float, svY: Float) {
                val rx = svLoc[0] - rootLoc[0] + svX
                val ry = svLoc[1] - rootLoc[1] + svY
                dragOverlay.setDragPosition(rx - dragOffsetX, ry - dragOffsetY)
            }

            private fun isOutsideCard(svX: Float, svY: Float): Boolean {
                val rx = (svLoc[0] - rootLoc[0] + svX).roundToInt()
                val ry = (svLoc[1] - rootLoc[1] + svY).roundToInt()
                card.getHitRect(cardRect)
                val pad = (6f * density).roundToInt()
                cardRect.inset(-pad, -pad)
                return !cardRect.contains(rx, ry)
            }

            private fun findCell(svX: Float, svY: Float): View? {
                val gx = svX - grid.left + scrollView.scrollX
                val gy = svY - grid.top + scrollView.scrollY
                val r = Rect()
                for (i in grid.childCount - 1 downTo 0) {
                    val c = grid.getChildAt(i)
                    c.getHitRect(r)
                    if (r.contains(gx.roundToInt(), gy.roundToInt())) {
                        return c
                    }
                }
                return null
            }

            override fun onInterceptTouchEvent(sv: DesktopGridView.DesktopScrollView, ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        settleAnim?.end()
                        pressing = false
                        longActive = false
                        movedInDrag = false
                        dragPos = -1
                        draggedItem = null
                        downX = ev.x
                        downY = ev.y
                        downChild = findCell(downX, downY)
                        if (downChild != null) {
                            pressing = true
                            handler.postDelayed(trigger, longPressMs)
                        }
                        return false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (longActive) return true
                        if (pressing && hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop) {
                            pressing = false
                            handler.removeCallbacks(trigger)
                        }
                        return false
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pressing = false
                        handler.removeCallbacks(trigger)
                        if (longActive) {
                            onTouchEvent(sv, ev)
                            return true
                        }
                    }
                }
                return false
            }

            override fun onTouchEvent(sv: DesktopGridView.DesktopScrollView, ev: MotionEvent): Boolean {
                if (!longActive) return false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val x = ev.x
                        val y = ev.y
                        if (hypot((x - downX).toDouble(), (y - downY).toDouble()) > touchSlop) {
                            movedInDrag = true
                        }
                        updateOverlay(x, y)

                        val out = isOutsideCard(x, y)
                        dragOverlay.setOutsideHint(out, card.top.toFloat())

                        val over = if (out) null else findCell(x, y)
                        val overPos = if (over != null) grid.indexOfChild(over) else -1
                        val item = draggedItem
                        if (!out && item != null &&
                            overPos in 0 until items.size && dragPos in 0 until items.size && overPos != dragPos
                        ) {
                            val step = if (overPos > dragPos) 1 else -1
                            var i = dragPos
                            while (i != overPos) {
                                Collections.swap(items, i, i + step)
                                i += step
                            }
                            grid.setItems(items, animateChanges = true, hiddenItem = item, skipAnimItem = item)
                            dragPos = overPos
                            if (overPos < grid.childCount) {
                                downChild = grid.getChildAt(overPos)
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(trigger)
                        val draggedOut = isOutsideCard(ev.x, ev.y)
                        val pos = dragPos
                        val chosen = draggedItem
                        val wasMoved = movedInDrag
                        longActive = false
                        downChild = null
                        draggedItem = null
                        dragPos = -1

                        if (ev.actionMasked == MotionEvent.ACTION_CANCEL || chosen == null || pos !in 0 until items.size) {
                            dragOverlay.stopDrag()
                            grid.restoreChildAlphas()
                            return true
                        }

                        if (draggedOut) {
                            settleAnim = dragOverlay.animateFadeOut {
                                settleAnim = null
                                dragOverlay.stopDrag()
                                moveOutToDesktop(dialog, folder, chosen, grid)
                            }
                        } else if (wasMoved) {
                            val destCell = grid.findViewForItem(chosen)
                            if (destCell != null) {
                                destCell.getLocationOnScreen(childLoc)
                                val destX = (childLoc[0] - rootLoc[0]).toFloat()
                                val destY = (childLoc[1] - rootLoc[1]).toFloat()
                                settleAnim = dragOverlay.animateSettleTo(destX, destY) {
                                    settleAnim = null
                                    dragOverlay.stopDrag()
                                    grid.revealItem(chosen)
                                    folder.refreshIcon(ctx)
                                    DesktopManager.persistAndRefreshDesktop()
                                }
                            } else {
                                dragOverlay.stopDrag()
                                grid.revealItem(chosen)
                                folder.refreshIcon(ctx)
                                DesktopManager.persistAndRefreshDesktop()
                            }
                        } else {
                            dragOverlay.stopDrag()
                            grid.revealItem(chosen)
                            showInsideItemMenu(ctx, dialog, folder, chosen, grid)
                        }
                    }
                }
                return true
            }

            override fun wantsTouchContinuation(): Boolean = pressing || longActive

            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                if (disallowIntercept && !longActive) {
                    pressing = false
                    handler.removeCallbacks(trigger)
                }
            }
        })
    }

    private fun captureBitmap(view: View): Bitmap {
        val w = max(1, view.width)
        val h = max(1, view.height)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        view.draw(canvas)
        return bmp
    }

    /** Full-screen dialog overlay so dragged folder icons move smoothly across the screen without clipping. */
    private class FolderDragOverlayView(ctx: Context, private val density: Float) : View(ctx) {
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val hintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(195, 20, 24, 34)
            style = Paint.Style.FILL
        }
        private val hintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * density
            textAlign = Paint.Align.CENTER
        }
        private val hintRect = RectF()

        private var dragBitmap: Bitmap? = null
        private var dragX = 0f
        private var dragY = 0f
        private var dragScale = 1f
        private var dragAlpha = 242
        private var showOutsideHint = false
        private var cardTopY = 0f
        private var pickupAnim: ValueAnimator? = null

        init {
            visibility = GONE
        }

        fun startDrag(bmp: Bitmap, startX: Float, startY: Float) {
            pickupAnim?.cancel()
            dragBitmap = bmp
            dragX = startX
            dragY = startY
            dragScale = 1f
            dragAlpha = 245
            showOutsideHint = false
            visibility = VISIBLE
            pickupAnim = ValueAnimator.ofFloat(1f, 1.12f).apply {
                duration = 120L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    dragScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            invalidate()
        }

        fun setDragPosition(x: Float, y: Float) {
            dragX = x
            dragY = y
            invalidate()
        }

        fun setOutsideHint(outside: Boolean, cardTop: Float) {
            val nextAlpha = if (outside) 215 else 245
            if (showOutsideHint != outside || dragAlpha != nextAlpha || cardTopY != cardTop) {
                showOutsideHint = outside
                dragAlpha = nextAlpha
                cardTopY = cardTop
                invalidate()
            }
        }

        fun animateSettleTo(destX: Float, destY: Float, onComplete: () -> Unit): ValueAnimator {
            pickupAnim?.cancel()
            showOutsideHint = false
            val startX = dragX
            val startY = dragY
            val startScale = dragScale
            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 160L
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener {
                    val t = it.animatedValue as Float
                    dragX = startX + (destX - startX) * t
                    dragY = startY + (destY - startY) * t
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

        fun animateFadeOut(onComplete: () -> Unit): ValueAnimator {
            pickupAnim?.cancel()
            showOutsideHint = false
            val startScale = dragScale
            val startAlpha = dragAlpha
            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 150L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    dragScale = startScale + (0.65f - startScale) * t
                    dragAlpha = (startAlpha * (1f - t)).roundToInt().coerceIn(0, 255)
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

        fun stopDrag() {
            pickupAnim?.cancel()
            pickupAnim = null
            dragBitmap?.let { if (!it.isRecycled) it.recycle() }
            dragBitmap = null
            showOutsideHint = false
            visibility = GONE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (showOutsideHint) {
                val txt = "Drop to move to Home"
                val tw = hintText.measureText(txt)
                val padX = 16f * density
                val cx = width * 0.5f
                val cy = max(40f * density, cardTopY - 28f * density)
                hintRect.set(
                    cx - tw * 0.5f - padX, cy - 16f * density,
                    cx + tw * 0.5f + padX, cy + 16f * density
                )
                canvas.drawRoundRect(hintRect, 16f * density, 16f * density, hintBg)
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

    private fun showInsideItemMenu(
        ctx: Context,
        dialog: Dialog,
        folder: DesktopItem.FolderItem,
        item: DesktopItem.AppItem,
        grid: DesktopGridView
    ) {
        val title = item.label.ifEmpty { "App" }
        val choices = arrayOf("Move to Home", "App Options")
        AlertDialog.Builder(ctx, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title)
            .setItems(choices) { _, which ->
                if (which == 0) {
                    moveOutToDesktop(dialog, folder, item, grid)
                } else {
                    dialog.dismiss()
                    DesktopManager.showAppMenuDialog(ctx, item)
                }
            }
            .show()
    }

    private fun moveOutToDesktop(
        dialog: Dialog,
        folder: DesktopItem.FolderItem,
        item: DesktopItem.AppItem,
        grid: DesktopGridView
    ) {
        DesktopManager.removeAppFromFolderToDesktop(folder, item)
        if (folder.items.size <= 1) {
            dialog.dismiss()
        } else {
            grid.setItems(folder.items, animateChanges = true)
        }
    }
}
