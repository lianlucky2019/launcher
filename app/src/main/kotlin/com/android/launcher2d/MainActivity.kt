package com.android.launcher2d

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Pure-source offline Android Home launcher activity. */
class MainActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val loaderExecutor = Executors.newSingleThreadExecutor()
    private var desktopManager: DesktopManager? = null
    @Volatile
    private var destroyed = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            AppCategorizer.invalidateCache()
            IconPackManager.invalidateCache()
            reloadInstalledApps()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DesktopManager.configureTransparentSystemBars(window)

        val density = resources.displayMetrics.density
        val root = FrameLayout(this)

        val fallbackView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.wall_fallback)
            visibility = View.GONE
        }
        root.addView(
            fallbackView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val scrollView = DesktopGridView.DesktopScrollView(this)
        val grid = DesktopGridView(this, Color.WHITE, true, alignBottomWhenShorter = true).apply {
            val pad = (8f * density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }
        scrollView.addView(
            grid,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scrollView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)

        desktopManager = DesktopManager(this, fallbackView, scrollView, grid)
        registerPackageUpdates()
        reloadInstalledApps()
    }

    override fun onResume() {
        super.onResume()
        desktopManager?.onResume()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        desktopManager?.onWindowFocusChanged(hasFocus)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        desktopManager?.onConfigurationChanged()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Keep user on Home screen when pressing Back.
    }

    override fun onDestroy() {
        destroyed = true
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Throwable) {
        }
        loaderExecutor.shutdownNow()
        desktopManager?.onDestroy()
        super.onDestroy()
    }

    private fun registerPackageUpdates() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(packageReceiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(packageReceiver, filter)
        }
    }

    fun reloadIcons() {
        IconPackManager.invalidateCache()
        reloadInstalledApps()
    }

    private fun reloadInstalledApps() {
        loaderExecutor.execute {
            if (destroyed) return@execute
            val apps = scanLaunchableApps()
            mainHandler.post {
                if (!destroyed) {
                    desktopManager?.onAppsLoaded(apps)
                }
            }
        }
    }

    private fun scanLaunchableApps(): List<DesktopItem.AppItem> {
        val out = mutableListOf<DesktopItem.AppItem>()
        val pm = packageManager
        val selfPkg = packageName
        val installed: List<ApplicationInfo> = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } catch (_: Throwable) {
            return out
        }

        val shapeKey = IconPackManager.getCurrentShape(this)
        for (ai in installed) {
            val pkg = ai.packageName ?: continue
            if (pkg == selfPkg) continue
            val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: continue
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !AppCategorizer.isAllowedSystemApp(this, pkg)) continue

            val ri = pm.resolveActivity(launchIntent, 0)
            val rawLabel = ri?.loadLabel(pm) ?: ai.loadLabel(pm)
            val label = rawLabel.toString().trim().ifEmpty { pkg }
            val launchActivity = ri?.activityInfo?.name.orEmpty()
            val rawIcon = IconPackManager.loadIconFromPack(this, pm, pkg, launchActivity)
                ?: ri?.loadIcon(pm)
                ?: ai.loadIcon(pm)
            val icon = IconRenderer.applyIconShape(this, rawIcon, shapeKey)
            out.add(DesktopItem.AppItem(label, icon, ai, launchActivity))
        }

        out.sortWith { a, b -> a.label.compareTo(b.label, ignoreCase = true) }
        return out
    }
}
