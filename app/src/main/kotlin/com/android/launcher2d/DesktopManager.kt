package com.android.launcher2d

import android.app.Activity
import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.Collections
import kotlin.math.max
import kotlin.math.roundToInt

/** Coordinates desktop grid layout, drag & drop, folder management, wallpaper sync, and app menus. */
internal class DesktopManager(
    private val activity: Activity,
    private val fallbackWallpaper: ImageView?,
    private val scrollView: DesktopGridView.DesktopScrollView,
    private val grid: DesktopGridView
) {
    private val store = LayoutStore(activity)
    private val touchController: DesktopTouchController
    private var liveItems = mutableListOf<DesktopItem>()
    private var savedPortraitItems: MutableList<DesktopItem>? = null
    private var landscapeLayoutActive = false
    private var landscapeLayoutEdited = false
    private var currentSpanCount = 3
    private var scrolledToBottomInitially = false
    private var pendingScrollToBottom = false
    private var scrollPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var sysInsetLeft = 0
    private var sysInsetTop = 0
    private var sysInsetRight = 0
    private var sysInsetBottom = 0
    private var insetsApplied = false

    init {
        activeRef = WeakReference(this)

        applyHybridWallpaper()
        configureTransparentSystemBars(activity.window)
        setupGrid()

        touchController = DesktopTouchController(activity, scrollView, grid, this)
        scrollView.setTouchInterceptor(touchController)
        grid.setItemClickListener { item ->
            when (item) {
                is DesktopItem.FolderItem -> FolderDialogHelper.open(activity, item)
                is DesktopItem.AppItem -> launchApp(activity, item)
                else -> {}
            }
        }
        setupSystemBarsListener()
        applySystemBarsAlways()
    }

    fun onResume() {
        applyHybridWallpaper()
        applySystemBarsAlways()
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus) {
            applySystemBarsAlways()
        }
    }

    fun onDestroy() {
        scrollPreDrawListener?.let {
            scrollView.viewTreeObserver.removeOnPreDrawListener(it)
            scrollPreDrawListener = null
        }
        if (activeRef.get() === this) {
            activeRef.clear()
        }
    }

    fun onConfigurationChanged() {
        val density = activity.resources.displayMetrics.density
        val maxScroll = max(0, grid.height - scrollView.height)
        val wasAtBottom = maxScroll <= 0 || scrollView.scrollY >= maxScroll - (12f * density).roundToInt()
        val nowPortrait = isPortraitOrientation()
        val w = getRealDisplaySize().first
        val prevSpan = currentSpanCount
        updateSpanCount(w, density)
        if (liveItems.isNotEmpty()) {
            var restoredPortrait = false
            var reflowedPortrait = false
            if (!nowPortrait && !landscapeLayoutActive) {
                savedPortraitItems = liveItems.toMutableList()
                landscapeLayoutActive = true
                landscapeLayoutEdited = false
            } else if (nowPortrait && landscapeLayoutActive) {
                landscapeLayoutActive = false
                if (!landscapeLayoutEdited && savedPortraitItems != null) {
                    liveItems = savedPortraitItems!!
                    restoredPortrait = true
                } else if (landscapeLayoutEdited || (prevSpan != currentSpanCount && store.savedSpan > 0 && store.savedSpan != currentSpanCount)) {
                    reflowedPortrait = true
                }
                savedPortraitItems = null
                landscapeLayoutEdited = false
            }
            val shouldAnchorBottom = !store.isUserCustomized ||
                (landscapeLayoutActive && !landscapeLayoutEdited) ||
                reflowedPortrait ||
                wasAtBottom ||
                hasEmptyTopRow()
            if (shouldAnchorBottom) {
                pendingScrollToBottom = true
            }
            if (reflowedPortrait) {
                arrangeDefaultBottomCenter(true, persist = true)
            } else {
                syncGridLayout(true)
            }
            if (restoredPortrait) {
                grid.post {
                    grid.setItems(liveItems)
                    if (shouldAnchorBottom) scheduleScrollToBottom()
                }
            } else if (shouldAnchorBottom) {
                scheduleScrollToBottom()
            }
        }
    }

    fun onAppsLoaded(installedApps: List<DesktopItem.AppItem>) {
        applyHybridWallpaper()
        liveItems = store.reconcile(activity, installedApps)
        if (!isPortraitOrientation()) {
            savedPortraitItems = liveItems.toMutableList()
            landscapeLayoutActive = true
            landscapeLayoutEdited = false
            syncGridLayout(false)
        } else {
            landscapeLayoutActive = false
            savedPortraitItems = null
            landscapeLayoutEdited = false
            if (store.savedSpan > 0 && store.savedSpan != currentSpanCount) {
                arrangeDefaultBottomCenter(false, persist = true)
            } else {
                syncGridLayout(false)
            }
        }
        grid.setItems(liveItems)
        if (!scrolledToBottomInitially) {
            scrolledToBottomInitially = true
            if (!store.isUserCustomized || landscapeLayoutActive || hasEmptyTopRow()) {
                scheduleScrollToBottom()
            }
        }
    }

    private fun markLayoutEdited() {
        store.savedSpan = currentSpanCount
        if (landscapeLayoutActive) {
            landscapeLayoutEdited = true
            savedPortraitItems = null
        }
    }

    fun showAppMenu(item: DesktopItem.AppItem) {
        showAppMenuDialog(activity, item)
    }

    private fun setupSystemBarsListener() {
        val decor = activity.window?.decorView ?: return
        decor.setOnApplyWindowInsetsListener { v, insets ->
            captureSystemInsets(insets)
            val padChanged = updateGridPaddingForBars()
            val density = activity.resources.displayMetrics.density
            val dm = activity.resources.displayMetrics
            val svMatchesOrientation = scrollView.width > 0 &&
                scrollView.height > 0 &&
                (scrollView.height >= scrollView.width) == (dm.heightPixels >= dm.widthPixels)
            val wPx = if (svMatchesOrientation) scrollView.width else dm.widthPixels
            updateSpanCount(wPx, density)
            if (padChanged && liveItems.isNotEmpty()) {
                syncGridLayout(true)
            }
            v.onApplyWindowInsets(insets)
        }
    }

    @Suppress("DEPRECATION")
    private fun captureSystemInsets(insets: WindowInsets?) {
        if (insets == null) return
        insetsApplied = true
        if (Build.VERSION.SDK_INT >= 30) {
            val sys = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            sysInsetLeft = sys.left
            sysInsetTop = sys.top
            sysInsetRight = sys.right
            sysInsetBottom = sys.bottom
            return
        }
        var left = insets.systemWindowInsetLeft
        var top = insets.systemWindowInsetTop
        var right = insets.systemWindowInsetRight
        var bot = insets.systemWindowInsetBottom
        if (Build.VERSION.SDK_INT >= 28) {
            insets.displayCutout?.let { dc ->
                left = max(left, dc.safeInsetLeft)
                top = max(top, dc.safeInsetTop)
                right = max(right, dc.safeInsetRight)
                bot = max(bot, dc.safeInsetBottom)
            }
        }
        sysInsetLeft = left
        sysInsetTop = top
        sysInsetRight = right
        sysInsetBottom = bot
    }

    private fun applySystemBarsAlways() {
        val w = activity.window
        configureTransparentSystemBars(w)
        updateGridPaddingForBars()
        showSystemBarsNow()
        w?.decorView?.requestApplyInsets()
    }

    private fun updateGridPaddingForBars(): Boolean {
        val density = activity.resources.displayMetrics.density
        val hPad = (8f * density).roundToInt()
        val leftPad = hPad + sysInsetLeft
        val rightPad = hPad + sysInsetRight
        val topInset = if (insetsApplied) sysInsetTop else (24f * density).roundToInt()
        val botInset = if (insetsApplied) sysInsetBottom else (48f * density).roundToInt()
        val topPad = hPad + topInset
        val botPad = hPad + botInset

        touchController.setInsets(topInset, botInset)
        if (grid.paddingLeft != leftPad ||
            grid.paddingTop != topPad ||
            grid.paddingRight != rightPad ||
            grid.paddingBottom != botPad
        ) {
            grid.setPadding(leftPad, topPad, rightPad, botPad)
            return true
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun showSystemBarsNow() {
        val w = activity.window ?: return
        configureTransparentSystemBars(w)
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false)
            w.insetsController?.let { ctrl ->
                ctrl.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
                ctrl.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        } else {
            w.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    private fun placeExtractedAppNear(item: DesktopItem, anchorIdx: Int): Boolean {
        val n = liveItems.size
        val span = max(1, currentSpanCount)
        val firstOccupied = liveItems.indexOfFirst { it !is DesktopItem.EmptySlotItem }
        val lastOccupied = liveItems.indexOfLast { it !is DesktopItem.EmptySlotItem }

        val searchStart = if (anchorIdx >= 0) anchorIdx + 1 else max(0, firstOccupied)
        for (i in searchStart until n) {
            if (liveItems[i] is DesktopItem.EmptySlotItem) {
                liveItems[i] = item
                return false
            }
        }

        if (anchorIdx >= 0 && firstOccupied >= 0) {
            val rowStart = max(firstOccupied, (anchorIdx / span) * span)
            for (i in anchorIdx - 1 downTo rowStart) {
                if (liveItems[i] is DesktopItem.EmptySlotItem) {
                    liveItems[i] = item
                    return false
                }
            }
        }

        val topRowIdx = when {
            anchorIdx >= 0 -> anchorIdx / span
            firstOccupied >= 0 -> firstOccupied / span
            else -> 0
        }
        for (r in topRowIdx - 1 downTo 0) {
            val rStart = r * span
            val rEnd = minOf(n, rStart + span)
            for (i in rStart until rEnd) {
                if (liveItems[i] is DesktopItem.EmptySlotItem) {
                    liveItems[i] = item
                    return false
                }
            }
        }

        val appendIdx = if (lastOccupied >= 0) lastOccupied + 1 else 0
        if (appendIdx < n && liveItems[appendIdx] is DesktopItem.EmptySlotItem) {
            liveItems[appendIdx] = item
            return false
        }
        liveItems.add(appendIdx.coerceIn(0, n), item)
        return true
    }

    fun hideAppFromDesktop(app: DesktopItem.AppItem?) {
        if (app == null) return
        val idx = liveItems.indexOf(app)
        if (idx >= 0) {
            liveItems[idx] = DesktopItem.EmptySlotItem()
        }
        markLayoutEdited()
        store.isUserCustomized = true
        store.hideApp(app)
        syncGridLayout(false)
        store.saveFromLiveList(liveItems)
        grid.setItems(liveItems, animateChanges = true)
    }

    private fun restoreHiddenApps(keys: List<String>) {
        val restored = store.unhideApps(keys)
        if (restored.isEmpty()) return
        markLayoutEdited()
        for (app in restored) {
            store.markDetached(app)
            if (app !in liveItems) {
                placeInPreferredDesktopSlot(app)
            }
        }
        syncGridLayout(false)
        store.saveFromLiveList(liveItems)
        grid.setItems(liveItems, animateChanges = true)
    }

    private fun placeInPreferredDesktopSlot(item: DesktopItem) {
        if (!store.isUserCustomized) {
            liveItems.add(item)
            return
        }
        val firstNonEmpty = liveItems.indexOfFirst { it !is DesktopItem.EmptySlotItem }
        val start = max(0, firstNonEmpty)
        for (i in start until liveItems.size) {
            if (liveItems[i] is DesktopItem.EmptySlotItem) {
                liveItems[i] = item
                return
            }
        }
        val span = max(1, currentSpanCount)
        if (firstNonEmpty > 0) {
            val topRow = firstNonEmpty / span
            for (r in topRow - 1 downTo 0) {
                val rStart = r * span
                val rEnd = minOf(firstNonEmpty, rStart + span)
                for (i in rStart until rEnd) {
                    if (liveItems[i] is DesktopItem.EmptySlotItem) {
                        liveItems[i] = item
                        return
                    }
                }
            }
            for (i in firstNonEmpty - 1 downTo 0) {
                if (liveItems[i] is DesktopItem.EmptySlotItem) {
                    liveItems[i] = item
                    return
                }
            }
        }
        liveItems.add(item)
    }

    fun getLiveItems(): List<DesktopItem> = liveItems

    fun swapSlots(
        fromPos: Int,
        toPos: Int,
        animateChanges: Boolean = true,
        hiddenDropItem: DesktopItem? = null
    ) {
        if (fromPos !in 0 until liveItems.size || toPos !in 0 until liveItems.size) return
        if (fromPos == toPos) return
        markLayoutEdited()
        store.isUserCustomized = true
        Collections.swap(liveItems, fromPos, toPos)
        syncGridLayout(false)
        store.saveFromLiveList(liveItems)
        grid.setItems(liveItems, animateChanges = animateChanges, hiddenItem = hiddenDropItem)
    }

    fun mergeIntoFolder(dragged: DesktopItem.AppItem, target: DesktopItem): DesktopItem.FolderItem? {
        val dragIdx = liveItems.indexOf(dragged)
        val targetIdx = liveItems.indexOf(target)
        if (dragIdx < 0 || targetIdx < 0 || dragIdx == targetIdx) return null

        markLayoutEdited()
        store.isUserCustomized = true
        store.unmarkDetached(dragged)
        val resultFolder: DesktopItem.FolderItem
        if (target is DesktopItem.FolderItem) {
            if (dragged !in target.items) {
                target.items.add(dragged)
            }
            target.refreshIcon(activity)
            liveItems[dragIdx] = DesktopItem.EmptySlotItem()
            resultFolder = target
        } else if (target is DesktopItem.AppItem) {
            store.unmarkDetached(target)
            resultFolder = store.createUserFolder(activity, "Folder", listOf(target, dragged), null)
            liveItems[targetIdx] = resultFolder
            liveItems[dragIdx] = DesktopItem.EmptySlotItem()
        } else {
            return null
        }

        syncGridLayout(false)
        store.saveFromLiveList(liveItems)
        grid.setItems(liveItems, animateChanges = true)
        return resultFolder
    }

    private fun syncGridLayout(notifyView: Boolean) {
        if (landscapeLayoutActive && !landscapeLayoutEdited) {
            arrangeDefaultBottomCenter(notifyView, persist = false)
        } else if (!store.isUserCustomized) {
            arrangeDefaultBottomCenter(notifyView, persist = true)
        } else {
            padGridToCapacity(notifyView)
        }
    }

    private fun getRealDisplaySize(): Pair<Int, Int> {
        val wm = activity.windowManager
        if (Build.VERSION.SDK_INT >= 30 && wm != null) {
            val bounds = wm.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm = activity.resources.displayMetrics
        if (wm != null) {
            return try {
                val pt = android.graphics.Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealSize(pt)
                pt.x to pt.y
            } catch (_: Throwable) {
                dm.widthPixels to dm.heightPixels
            }
        }
        return dm.widthPixels to dm.heightPixels
    }

    private fun computeVisibleRows(): Int {
        val (realW, realH) = getRealDisplaySize()
        val svMatchesOrientation = scrollView.width > 0 &&
            scrollView.height > 0 &&
            (scrollView.height >= scrollView.width) == (realH >= realW)
        val svH = if (svMatchesOrientation) scrollView.height else realH
        val availH = max(1, svH - grid.paddingTop - grid.paddingBottom)
        val rowH = grid.getMeasuredRowHeight()
        return max(3, availH / max(1, rowH))
    }

    private fun hasEmptyTopRow(): Boolean {
        val firstOccupied = liveItems.indexOfFirst { it !is DesktopItem.EmptySlotItem }
        return firstOccupied >= currentSpanCount
    }

    private fun scheduleScrollToBottom() {
        pendingScrollToBottom = true
        if (scrollPreDrawListener != null) return
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                scrollView.viewTreeObserver.removeOnPreDrawListener(this)
                if (scrollPreDrawListener === this) {
                    scrollPreDrawListener = null
                }
                if (pendingScrollToBottom && scrollView.height > 0 && grid.height > 0) {
                    pendingScrollToBottom = false
                    val maxScroll = max(0, grid.height - scrollView.height)
                    if (scrollView.scrollY != maxScroll) {
                        scrollView.scrollTo(0, maxScroll)
                    }
                }
                return true
            }
        }
        scrollPreDrawListener = listener
        scrollView.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun arrangeDefaultBottomCenter(notifyView: Boolean, persist: Boolean = true) {
        val span = max(3, currentSpanCount)
        val visibleRows = computeVisibleRows()

        val realItems = liveItems.filter { it !is DesktopItem.EmptySlotItem }
        val n = realItems.size
        val neededRows = if (n == 0) 0 else (n + span - 1) / span
        val totalRows = max(visibleRows, neededRows)
        val totalSize = totalRows * span

        val arranged = MutableList<DesktopItem>(totalSize) { DesktopItem.EmptySlotItem() }
        if (n > 0) {
            val startRow = max(0, totalRows - neededRows)
            var topPartialCount = n % span
            if (topPartialCount == 0) topPartialCount = span

            var cursor = 0
            var r = startRow
            while (r < startRow + neededRows && cursor < n) {
                val countInRow = if (r == startRow) topPartialCount else minOf(span, n - cursor)
                val startCol = max(0, (span - countInRow) / 2)
                val base = r * span + startCol
                var c = 0
                while (c < countInRow && cursor < n) {
                    arranged[base + c] = realItems[cursor++]
                    c++
                }
                r++
            }
        }

        if (sameSlotArrangement(liveItems, arranged)) return
        liveItems = arranged
        if (persist) {
            store.savedSpan = span
            store.saveFromLiveList(liveItems)
        }
        if (notifyView) {
            val keepBottom = pendingScrollToBottom || !store.isUserCustomized || (landscapeLayoutActive && !landscapeLayoutEdited)
            grid.post {
                grid.setItems(liveItems)
                if (keepBottom) scheduleScrollToBottom()
            }
        }
    }

    private fun padGridToCapacity(notifyView: Boolean) {
        val span = max(3, currentSpanCount)
        val visibleRows = computeVisibleRows()
        val lastOccupied = liveItems.indexOfLast { it !is DesktopItem.EmptySlotItem }
        val minRowsForItems = if (lastOccupied < 0) 1 else (lastOccupied / span) + 1
        val targetRows = max(visibleRows, minRowsForItems)
        val targetSize = targetRows * span

        var changed = false
        while (liveItems.size < targetSize) {
            liveItems.add(DesktopItem.EmptySlotItem())
            changed = true
        }
        while (liveItems.size > targetSize && liveItems.last() is DesktopItem.EmptySlotItem) {
            liveItems.removeAt(liveItems.lastIndex)
            changed = true
        }

        if (changed && notifyView) {
            val keepBottom = pendingScrollToBottom
            grid.post {
                grid.setItems(liveItems)
                if (keepBottom) scheduleScrollToBottom()
            }
        }
    }

    private fun applyHybridWallpaper() {
        val useSystemWallpaper = hasSystemWallpaper()
        val w = activity.window
        if (useSystemWallpaper) {
            w?.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            w?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            fallbackWallpaper?.visibility = View.GONE
        } else {
            w?.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            w?.setBackgroundDrawable(ColorDrawable(Color.BLACK))
            fallbackWallpaper?.visibility = View.VISIBLE
        }
    }

    @Suppress("DEPRECATION")
    private fun hasSystemWallpaper(): Boolean {
        return try {
            val wm = WallpaperManager.getInstance(activity) ?: return false
            if (!wm.isWallpaperSupported) return false
            if (wm.wallpaperInfo != null) return true
            if (wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) > 0) {
                try {
                    val fast = wm.peekFastDrawable()
                    if (fast != null && isDrawableBlankBlack(fast)) return false
                } catch (_: Throwable) {
                }
                return true
            }
            val builtIn = wm.getBuiltInDrawable()
            builtIn != null && !isDrawableBlankBlack(builtIn)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isDrawableBlankBlack(d: Drawable): Boolean {
        var bmp: Bitmap? = null
        return try {
            bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            d.setBounds(0, 0, 16, 16)
            d.draw(c)
            for (y in 0 until 16 step 2) {
                for (x in 0 until 16 step 2) {
                    val px = bmp.getPixel(x, y)
                    if (Color.alpha(px) > 16 &&
                        (Color.red(px) > 12 || Color.green(px) > 12 || Color.blue(px) > 12)
                    ) {
                        return false
                    }
                }
            }
            true
        } catch (_: Throwable) {
            true
        } finally {
            if (bmp != null && !bmp.isRecycled) {
                bmp.recycle()
            }
        }
    }

    private fun setupGrid() {
        val density = activity.resources.displayMetrics.density
        scrollView.addOnLayoutChangeListener { _, l, _, r, t, _, b, _, _ ->
            val dm = activity.resources.displayMetrics
            val w = r - l
            val h = b - t
            if (w > 0 && h > 0 && (h >= w) == (dm.heightPixels >= dm.widthPixels)) {
                updateSpanCount(w, density)
                if (liveItems.isNotEmpty()) {
                    syncGridLayout(true)
                }
            }
        }
        grid.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (liveItems.isNotEmpty()) {
                syncGridLayout(true)
            }
        }

        val initialW = activity.resources.displayMetrics.widthPixels
        updateSpanCount(initialW, density)
    }

    private fun isPortraitOrientation(): Boolean {
        val cfg = activity.resources.configuration
        if (cfg.orientation == Configuration.ORIENTATION_PORTRAIT) return true
        if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) return false
        val dm = activity.resources.displayMetrics
        return dm.heightPixels >= dm.widthPixels
    }

    private fun updateSpanCount(widthPx: Int, density: Float) {
        if (widthPx <= 0 || density <= 0f) return
        val usablePx = max(1, widthPx - (sysInsetLeft + sysInsetRight))
        val widthDp = usablePx / density
        val maxSpan = if (isPortraitOrientation()) 4 else 10
        val span = max(3, minOf(maxSpan, (widthDp / 108f).roundToInt()))
        currentSpanCount = span
        grid.setSpanCount(span)
    }

    companion object {
        private var activeRef: WeakReference<DesktopManager> = WeakReference(null)

        fun launchApp(ctx: Context?, item: DesktopItem.AppItem?) {
            if (ctx == null || item == null || item.packageName.isEmpty()) return
            try {
                val intent = ctx.packageManager.getLaunchIntentForPackage(item.packageName) ?: return
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
            } catch (_: Throwable) {
            }
        }

        fun showAppMenuDialog(ctx: Context?, item: DesktopItem.AppItem?) {
            if (ctx == null || item == null || item.packageName.isEmpty()) return
            val labels = mutableListOf("App Info", "Hide from Home")
            val actions = mutableListOf(0, 1)
            if (!item.isSystemApp) {
                labels.add("Uninstall")
                actions.add(2)
            }

            AlertDialog.Builder(ctx, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(item.label.ifEmpty { "App" })
                .setItems(labels.toTypedArray()) { _, which ->
                    when (actions[which]) {
                        0 -> openAppInfo(ctx, item.packageName)
                        1 -> activeRef.get()?.hideAppFromDesktop(item)
                        2 -> uninstallApp(ctx, item.packageName)
                    }
                }
                .show()
        }

        private fun openAppInfo(ctx: Context, packageName: String) {
            try {
                val i = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (_: Throwable) {
            }
        }

        private fun uninstallApp(ctx: Context, packageName: String) {
            try {
                val i = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (_: Throwable) {
            }
        }

        /** Shows Wallpaper, Icon Pack, Change icon, and (when apps are hidden) Unhide Apps menu. */
        fun showWallpaperMenu(activity: Activity?) {
            if (activity == null || activity.isFinishing) return
            val hasHidden = activeRef.get()?.store?.getHiddenAppsSnapshot()?.isNotEmpty() == true
            val choices = if (hasHidden) {
                arrayOf("Wallpaper", "Icon Pack", "Change icon", "Unhide Apps")
            } else {
                arrayOf("Wallpaper", "Icon Pack", "Change icon")
            }
            AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Settings")
                .setItems(choices) { _, which ->
                    when (which) {
                        0 -> launchWallpaperPicker(activity)
                        1 -> showIconPackDialog(activity)
                        2 -> showIconShapeDialog(activity)
                        else -> showUnhideAppsDialog(activity)
                    }
                }
                .show()
        }

        private fun showIconPackDialog(activity: Activity) {
            val packs = IconPackManager.getInstalledIconPacks(activity)
            val labels = Array(packs.size + 2) { i ->
                when (i) {
                    0 -> "Google Icons (Built-in)"
                    1 -> "System Default"
                    else -> packs[i - 2].label
                }
            }
            val pkgValues = Array(packs.size + 2) { i ->
                when (i) {
                    0 -> IconPackManager.BUILTIN_PACK
                    1 -> IconPackManager.SYSTEM_PACK
                    else -> packs[i - 2].packageName
                }
            }
            val currentPkg = IconPackManager.getCurrentPack(activity)
            val checkedIdx = pkgValues.indexOf(currentPkg).let { if (it >= 0) it else 0 }

            AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Icon Pack")
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = pkgValues[which]
                    if (chosen != currentPkg) {
                        IconPackManager.setCurrentPack(activity, chosen)
                        (activity as? MainActivity)?.reloadIcons()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun showIconShapeDialog(activity: Activity) {
            val shapes = IconPackManager.ICON_SHAPES
            val labels = Array(shapes.size) { i -> shapes[i].label }
            val currentShape = IconPackManager.getCurrentShape(activity)
            val checkedIdx = shapes.indexOfFirst { it.key == currentShape }.let { if (it >= 0) it else 0 }

            AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Change icon")
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = shapes[which].key
                    if (chosen != currentShape) {
                        IconPackManager.setCurrentShape(activity, chosen)
                        (activity as? MainActivity)?.reloadIcons()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        @Suppress("DEPRECATION")
        fun configureTransparentSystemBars(w: Window?) {
            if (w == null) return
            w.clearFlags(
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                    WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
            )
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            w.statusBarColor = Color.TRANSPARENT
            w.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                w.isStatusBarContrastEnforced = false
                w.isNavigationBarContrastEnforced = false
            }
            if (Build.VERSION.SDK_INT >= 28) {
                val lp = w.attributes
                val desiredCutout = if (Build.VERSION.SDK_INT >= 30) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                if (lp.layoutInDisplayCutoutMode != desiredCutout) {
                    lp.layoutInDisplayCutoutMode = desiredCutout
                    w.attributes = lp
                }
            }
        }

        private fun showUnhideAppsDialog(activity: Activity) {
            val mgr = activeRef.get()
            val hidden = mgr?.store?.getHiddenAppsSnapshot() ?: emptyList()
            if (hidden.isEmpty()) {
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("Unhide Apps")
                    .setMessage("No hidden apps to unhide.")
                    .setPositiveButton("OK", null)
                    .show()
                return
            }

            val labels = Array(hidden.size) { i -> hidden[i].label.ifEmpty { "App" } }
            val keys = Array(hidden.size) { i -> LayoutStore.keyOf(hidden[i]) }
            val checked = BooleanArray(hidden.size)

            AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Unhide Apps")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton("Unhide") { _, _ ->
                    val selected = keys.filterIndexed { i, _ -> checked[i] }
                    if (selected.isEmpty()) {
                        Toast.makeText(activity, "Select apps to unhide", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    mgr?.restoreHiddenApps(selected)
                }
                .setNeutralButton("Unhide All") { _, _ ->
                    mgr?.restoreHiddenApps(keys.toList())
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun launchWallpaperPicker(activity: Activity) {
            try {
                val pick = Intent(Intent.ACTION_SET_WALLPAPER)
                activity.startActivity(Intent.createChooser(pick, "Wallpaper"))
            } catch (_: Throwable) {
                Toast.makeText(activity, "Wallpaper picker not available", Toast.LENGTH_SHORT).show()
            }
        }

        fun persistAndRefreshDesktop() {
            val mgr = activeRef.get() ?: return
            mgr.markLayoutEdited()
            mgr.store.isUserCustomized = true
            mgr.store.saveFromLiveList(mgr.liveItems)
            mgr.grid.setItems(mgr.liveItems)
        }

        fun removeAppFromFolderToDesktop(
            folder: DesktopItem.FolderItem?,
            app: DesktopItem.AppItem?
        ) {
            val mgr = activeRef.get()
            if (mgr == null || folder == null || app == null) return
            if (!folder.items.remove(app)) return
            mgr.store.markDetached(app)

            val savedScrollY = mgr.scrollView.scrollY
            val folderIdx = mgr.liveItems.indexOf(folder)
            var appendedBeyondEnd = false
            if (folder.items.isEmpty()) {
                mgr.store.removeFolderMeta(folder)
                if (folderIdx >= 0) {
                    mgr.liveItems[folderIdx] = app
                } else {
                    appendedBeyondEnd = mgr.placeExtractedAppNear(app, -1)
                }
            } else if (folder.items.size == 1) {
                val last = folder.items[0]
                mgr.store.removeFolderMeta(folder)
                if (folderIdx >= 0) {
                    mgr.liveItems[folderIdx] = last
                    appendedBeyondEnd = mgr.placeExtractedAppNear(app, folderIdx)
                } else {
                    appendedBeyondEnd = mgr.placeExtractedAppNear(last, -1) || appendedBeyondEnd
                    appendedBeyondEnd = mgr.placeExtractedAppNear(app, -1) || appendedBeyondEnd
                }
            } else {
                folder.refreshIcon(mgr.activity)
                appendedBeyondEnd = mgr.placeExtractedAppNear(app, folderIdx)
            }

            mgr.markLayoutEdited()
            mgr.store.isUserCustomized = true
            mgr.syncGridLayout(false)
            mgr.store.saveFromLiveList(mgr.liveItems)
            mgr.grid.setItems(mgr.liveItems, animateChanges = true)
            if (appendedBeyondEnd) {
                mgr.scheduleScrollToBottom()
            } else {
                mgr.scrollView.post {
                    if (mgr.scrollView.scrollY != savedScrollY) {
                        mgr.scrollView.scrollTo(0, savedScrollY)
                    }
                }
            }
        }

        private fun sameSlotArrangement(a: List<DesktopItem>, b: List<DesktopItem>): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) {
                val x = a[i]
                val y = b[i]
                val xe = x is DesktopItem.EmptySlotItem
                val ye = y is DesktopItem.EmptySlotItem
                if (xe != ye) return false
                if (!xe && x !== y) return false
            }
            return true
        }
    }
}
