package com.android.launcher2d

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** Uniform 2D grid view and ScrollView container for desktop and folder layouts. */
internal class DesktopGridView(
    ctx: Context,
    private val labelColor: Int,
    private val showTextShadow: Boolean,
    private val alignBottomWhenShorter: Boolean = false
) : ViewGroup(ctx) {

    fun interface ItemClickListener {
        fun onItemClick(item: DesktopItem)
    }

    interface ScrollTouchInterceptor {
        fun onInterceptTouchEvent(sv: DesktopScrollView, ev: MotionEvent): Boolean
        fun onTouchEvent(sv: DesktopScrollView, ev: MotionEvent): Boolean
        fun wantsTouchContinuation(): Boolean
        fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean)
    }

    /** ScrollView that delegates long-press/drag interception cleanly without RecyclerView dependency. */
    class DesktopScrollView(context: Context) : ScrollView(context) {
        private var touchInterceptor: ScrollTouchInterceptor? = null

        init {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = true
        }

        fun setTouchInterceptor(interceptor: ScrollTouchInterceptor?) {
            touchInterceptor = interceptor
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (touchInterceptor?.onInterceptTouchEvent(this, ev) == true) {
                return true
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (touchInterceptor?.onTouchEvent(this, ev) == true) {
                return true
            }
            val handled = super.onTouchEvent(ev)
            if (!handled && touchInterceptor?.wantsTouchContinuation() == true) {
                return true
            }
            return handled
        }

        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            touchInterceptor?.onRequestDisallowInterceptTouchEvent(disallowIntercept)
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
    }

    private val density: Float = ctx.resources.displayMetrics.density
    private val items = mutableListOf<DesktopItem>()

    private var spanCount = 3
    private var measuredRowHeightValue = 0
    private var clickListener: ItemClickListener? = null
    private var pendingPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun setItemClickListener(listener: ItemClickListener?) {
        clickListener = listener
    }

    fun getSpanCount(): Int = spanCount

    fun setSpanCount(span: Int) {
        val next = max(1, span)
        if (spanCount != next) {
            spanCount = next
            if (isInLayout) {
                post { requestLayout() }
            } else {
                requestLayout()
            }
        }
    }

    fun getMeasuredRowHeight(): Int =
        if (measuredRowHeightValue > 0) measuredRowHeightValue else (106f * density).roundToInt()

    fun setItems(
        list: List<DesktopItem>?,
        animateChanges: Boolean = false,
        hiddenItem: DesktopItem? = null,
        skipAnimItem: DesktopItem? = null
    ) {
        val oldByIdentity = if (animateChanges) IdentityHashMap<DesktopItem, IntArray>() else null
        val oldByKey = if (animateChanges) HashMap<String, IntArray>() else null
        if (animateChanges && oldByIdentity != null && oldByKey != null) {
            val limit = minOf(childCount, items.size)
            for (i in 0 until limit) {
                val item = items[i]
                if (item is DesktopItem.EmptySlotItem) continue
                val child = getChildAt(i)
                val pos = intArrayOf(
                    (child.left + child.translationX).roundToInt(),
                    (child.top + child.translationY).roundToInt()
                )
                oldByIdentity[item] = pos
                val k = item.key()
                if (k.isNotEmpty() && item !is DesktopItem.FolderItem) {
                    oldByKey[k] = pos
                }
            }
        }

        items.clear()
        if (list != null) {
            items.addAll(list)
        }
        rebuildChildren(hiddenItem)

        if (animateChanges && oldByIdentity != null && oldByKey != null && oldByIdentity.isNotEmpty()) {
            schedulePositionAnimations(oldByIdentity, oldByKey, skipAnimItem ?: hiddenItem)
        }
    }

    private fun schedulePositionAnimations(
        oldByIdentity: IdentityHashMap<DesktopItem, IntArray>,
        oldByKey: Map<String, IntArray>,
        skipItem: DesktopItem?
    ) {
        pendingPreDrawListener?.let {
            viewTreeObserver.removeOnPreDrawListener(it)
            pendingPreDrawListener = null
        }
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                viewTreeObserver.removeOnPreDrawListener(this)
                if (pendingPreDrawListener === this) {
                    pendingPreDrawListener = null
                }
                val limit = minOf(childCount, items.size)
                for (i in 0 until limit) {
                    val item = items[i]
                    if (item is DesktopItem.EmptySlotItem || item === skipItem) continue
                    val oldPos = oldByIdentity[item] ?: oldByKey[item.key()] ?: continue
                    val child = getChildAt(i)
                    val dx = (oldPos[0] - child.left).toFloat()
                    val dy = (oldPos[1] - child.top).toFloat()
                    if (dx != 0f || dy != 0f) {
                        child.animate().cancel()
                        child.translationX = dx
                        child.translationY = dy
                        child.animate()
                            .translationX(0f)
                            .translationY(0f)
                            .setDuration(190L)
                            .setInterpolator(DecelerateInterpolator(1.6f))
                            .start()
                    }
                }
                return true
            }
        }
        pendingPreDrawListener = listener
        viewTreeObserver.addOnPreDrawListener(listener)
    }

    fun findViewForItem(target: DesktopItem?): View? {
        if (target == null) return null
        val idx = items.indexOf(target)
        if (idx in 0 until childCount) {
            return getChildAt(idx)
        }
        val key = target.key()
        if (key.isNotEmpty()) {
            val limit = minOf(childCount, items.size)
            for (i in 0 until limit) {
                if (items[i].key() == key) return getChildAt(i)
            }
        }
        return null
    }

    fun revealItem(target: DesktopItem?) {
        findViewForItem(target)?.let { view ->
            view.animate().cancel()
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
        }
    }

    fun setCellScale(target: DesktopItem?, scale: Float) {
        val view = findViewForItem(target) ?: return
        view.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(130L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun bounceItem(target: DesktopItem?) {
        val view = findViewForItem(target) ?: return
        view.animate().cancel()
        view.scaleX = 1.16f
        view.scaleY = 1.16f
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(OvershootInterpolator(1.5f))
            .start()
    }

    fun restoreChildAlphas() {
        val limit = minOf(childCount, items.size)
        for (i in 0 until limit) {
            if (items[i] !is DesktopItem.EmptySlotItem) {
                val child = getChildAt(i)
                child.alpha = 1f
                if (child.scaleX != 1f || child.scaleY != 1f) {
                    child.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(130L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
        }
    }

    private fun rebuildChildren(hiddenItem: DesktopItem?) {
        removeAllViews()
        val ctx = context
        for (item in items) {
            addView(buildCellView(ctx, item, hiddenItem))
        }
        requestLayout()
    }

    private fun buildCellView(ctx: Context, item: DesktopItem, hiddenItem: DesktopItem?): View {
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            val hPad = (4f * density).roundToInt()
            val vPad = (6f * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
        }

        val iconView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val iconSz = (60f * density).roundToInt()
        cell.addView(iconView, LinearLayout.LayoutParams(iconSz, iconSz))

        val labelView = TextView(ctx).apply {
            setTextColor(labelColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            if (showTextShadow) {
                setShadowLayer(3f, 0f, 1.5f, Color.argb(204, 0, 0, 0))
            }
        }
        val tlp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = (5f * density).roundToInt()
        }
        cell.addView(labelView, tlp)

        if (item is DesktopItem.EmptySlotItem) {
            cell.visibility = INVISIBLE
            cell.isClickable = false
            cell.isFocusable = false
        } else {
            cell.visibility = VISIBLE
            cell.alpha = if (item === hiddenItem) 0f else 1f
            iconView.setImageDrawable(item.icon)
            labelView.text = item.label
            cell.contentDescription = item.label
            cell.isClickable = true
            cell.isFocusable = true
            cell.setOnClickListener { clickListener?.onItemClick(item) }
        }
        return cell
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalW = MeasureSpec.getSize(widthMeasureSpec)
        val availW = max(1, totalW - paddingLeft - paddingRight)
        val cols = max(1, spanCount)
        val colW = availW / cols
        val cellInnerW = max((56f * density).roundToInt(), colW)

        val vMargin = (6f * density).roundToInt()
        val hMargin = (2f * density).roundToInt()
        val childWSpec = MeasureSpec.makeMeasureSpec(max(1, cellInnerW - 2 * hMargin), MeasureSpec.EXACTLY)
        val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var maxChildH = (92f * density).roundToInt()
        val count = childCount
        for (i in 0 until count) {
            val child = getChildAt(i)
            child.measure(childWSpec, childHSpec)
            if (child.measuredHeight > maxChildH) {
                maxChildH = child.measuredHeight
            }
        }

        val rowH = maxChildH + 2 * vMargin
        measuredRowHeightValue = rowH

        val fixedHSpec = MeasureSpec.makeMeasureSpec(maxChildH, MeasureSpec.EXACTLY)
        for (i in 0 until count) {
            getChildAt(i).measure(childWSpec, fixedHSpec)
        }

        val rows = if (count == 0) 0 else (count + cols - 1) / cols
        val contentH = paddingTop + paddingBottom + rows * rowH
        val minH = max(contentH, suggestedMinimumHeight)
        val measuredH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            max(minH, MeasureSpec.getSize(heightMeasureSpec))
        } else {
            minH
        }
        setMeasuredDimension(totalW, measuredH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val availW = max(1, (r - l) - paddingLeft - paddingRight)
        val cols = max(1, spanCount)
        val colW = availW / cols
        val rowH = getMeasuredRowHeight()
        val vMargin = (6f * density).roundToInt()
        val hMargin = (2f * density).roundToInt()

        val count = childCount
        val rows = if (count == 0) 0 else (count + cols - 1) / cols
        val contentH = paddingTop + paddingBottom + rows * rowH
        val extraTop = if (alignBottomWhenShorter) max(0, (b - t) - contentH) else 0

        for (i in 0 until count) {
            val child = getChildAt(i)
            val row = i / cols
            val col = i % cols
            val cellLeft = paddingLeft + col * colW + hMargin
            val cellTop = paddingTop + extraTop + row * rowH + vMargin
            child.layout(
                cellLeft,
                cellTop,
                cellLeft + child.measuredWidth,
                cellTop + child.measuredHeight
            )
        }
    }

    companion object {
        fun getIconCenterYInCell(cell: View): Float {
            if (cell is ViewGroup && cell.childCount > 0) {
                val icon = cell.getChildAt(0)
                return icon.top + icon.height * 0.5f
            }
            return cell.height * 0.38f
        }
    }
}
