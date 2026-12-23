package com.android.launcher2d

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Displays interactive Material-Light folder dialog with rename, drag reorder, and extract support. */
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
            .setPositiveButton("Simpan") { _, _ ->
                val next = input.text.toString().trim()
                if (next.isNotEmpty()) {
                    folder.label = next
                    DesktopManager.persistAndRefreshDesktop()
                    onRenamed?.run()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    fun showFolderMenu(ctx: Context?, folder: DesktopItem.FolderItem?) {
        if (ctx == null || folder == null) return
        val options = arrayOf("Rename Folder", "Buka Folder")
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
        }

        val dm = ctx.resources.displayMetrics
        val density = dm.density

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16f * density).roundToInt()
            setPadding(pad, (14f * density).roundToInt(), pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 42, 46, 56))
                cornerRadius = 18f * density
                setStroke((1f * density).roundToInt(), Color.argb(60, 255, 255, 255))
            }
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
        dialog.setContentView(
            card,
            ViewGroup.LayoutParams(dialogW, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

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

        attachFolderItemActions(ctx, dialog, scrollView, grid, folder)
        dialog.show()
        w?.setLayout(dialogW, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun attachFolderItemActions(
        ctx: Context,
        dialog: Dialog,
        scrollView: DesktopGridView.DesktopScrollView,
        grid: DesktopGridView,
        folder: DesktopItem.FolderItem
    ) {
        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        val handler = Handler(Looper.getMainLooper())
        val items = folder.items

        scrollView.setTouchInterceptor(object : DesktopGridView.ScrollTouchInterceptor {
            private var downChild: View? = null
            private var dragPos = -1
            private var pressing = false
            private var longActive = false
            private var movedInDrag = false
            private var downX = 0f
            private var downY = 0f

            private val trigger = Runnable {
                val child = downChild
                if (!pressing || child == null) return@Runnable
                val pos = grid.indexOfChild(child)
                if (pos < 0 || pos >= items.size) return@Runnable
                longActive = true
                movedInDrag = false
                dragPos = pos
                child.isPressed = false
                child.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                child.scaleX = 1.08f
                child.scaleY = 1.08f
                scrollView.parent?.requestDisallowInterceptTouchEvent(true)
            }

            private fun resetChildVisual() {
                downChild?.let { child ->
                    child.scaleX = 1f
                    child.scaleY = 1f
                    child.alpha = 1f
                }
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
                        pressing = false
                        longActive = false
                        movedInDrag = false
                        dragPos = -1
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
                        val out = x < -24f || y < -24f || x > sv.width + 24f || y > sv.height + 24f
                        downChild?.alpha = if (out) 0.45f else 1f
                        val over = findCell(x, y)
                        val overPos = if (over != null) grid.indexOfChild(over) else -1
                        if (!out && overPos in 0 until items.size && dragPos in 0 until items.size && overPos != dragPos) {
                            val step = if (overPos > dragPos) 1 else -1
                            var i = dragPos
                            while (i != overPos) {
                                Collections.swap(items, i, i + step)
                                i += step
                            }
                            grid.setItems(items)
                            dragPos = overPos
                            if (overPos < grid.childCount) {
                                downChild = grid.getChildAt(overPos).apply {
                                    scaleX = 1.08f
                                    scaleY = 1.08f
                                }
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(trigger)
                        resetChildVisual()
                        val draggedOut = ev.x < -24f || ev.y < -24f ||
                            ev.x > sv.width + 24f || ev.y > sv.height + 24f
                        val pos = dragPos
                        longActive = false
                        downChild = null
                        dragPos = -1

                        if (ev.actionMasked == MotionEvent.ACTION_CANCEL || pos !in 0 until items.size) {
                            return true
                        }

                        val chosen = items[pos]
                        when {
                            draggedOut -> moveOutToDesktop(dialog, folder, chosen, grid)
                            movedInDrag -> {
                                folder.refreshIcon(ctx)
                                DesktopManager.persistAndRefreshDesktop()
                            }
                            else -> showInsideItemMenu(ctx, dialog, folder, chosen, grid)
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

    private fun showInsideItemMenu(
        ctx: Context,
        dialog: Dialog,
        folder: DesktopItem.FolderItem,
        item: DesktopItem.AppItem,
        grid: DesktopGridView
    ) {
        val title = item.label.ifEmpty { "App" }
        val choices = arrayOf("Keluarkan ke Desktop", "Menu Aplikasi")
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
            grid.setItems(folder.items)
        }
    }
}
