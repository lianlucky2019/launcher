package com.android.launcher2d

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt

/** Uniform 2D grid view and ScrollView container for desktop and folder layouts. */
internal class DesktopGridView(
    ctx: Context,
    private val labelColor: Int,
    private val showTextShadow: Boolean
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

    fun setItems(list: List<DesktopItem>?) {
        items.clear()
        if (list != null) {
            items.addAll(list)
        }
        rebuildChildren()
    }

    fun notifyFolderReordered() {
        rebuildChildren()
    }

    fun restoreChildAlphas() {
        val limit = minOf(childCount, items.size)
        for (i in 0 until limit) {
            if (items[i] !is DesktopItem.EmptySlotItem) {
                getChildAt(i).alpha = 1f
            }
        }
    }

    private fun rebuildChildren() {
        removeAllViews()
        val ctx = context
        for (item in items) {
            addView(buildCellView(ctx, item))
        }
        requestLayout()
    }

    private fun buildCellView(ctx: Context, item: DesktopItem): View {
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
            cell.alpha = 1f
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
        val totalH = paddingTop + paddingBottom + rows * rowH
        setMeasuredDimension(totalW, max(totalH, suggestedMinimumHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val availW = max(1, (r - l) - paddingLeft - paddingRight)
        val cols = max(1, spanCount)
        val colW = availW / cols
        val rowH = getMeasuredRowHeight()
        val vMargin = (6f * density).roundToInt()
        val hMargin = (2f * density).roundToInt()

        val count = childCount
        for (i in 0 until count) {
            val child = getChildAt(i)
            val row = i / cols
            val col = i % cols
            val cellLeft = paddingLeft + col * colW + hMargin
            val cellTop = paddingTop + row * rowH + vMargin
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
