package com.android.launcher2d

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.util.Locale

/** Classifies installed Google apps into the Google folder and allows core system utilities. */
internal object AppCategorizer {

    const val CAT_GOOGLE = "Google"

    val ORDERED_CATEGORIES: List<String> = listOf(CAT_GOOGLE)

    private const val PKG_SETTINGS = "com.android.settings"

    private val KNOWN_ALLOWED_SYSTEM_PKGS = setOf(
        PKG_SETTINGS,
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.providers.downloads.ui",
        "com.google.android.apps.nbu.files",
        "com.sec.android.app.myfiles",
        "com.mi.android.globalfileexplorer",
        "com.android.fileexplorer",
        "com.coloros.filemanager",
        "com.oplus.filemanager",
        "com.oppo.filemanager",
        "com.oneplus.filemanager",
        "com.vivo.filemanager",
        "com.android.bbkfilemanager",
        "com.huawei.filemanager",
        "com.huawei.hidisk",
        "com.hihonor.filemanager",
        "com.asus.filemanager",
        "com.motorola.filemanager",
        "com.lge.filemanager",
        "com.lenovo.filebrowser",
        "com.mediatek.filemanager",
        "com.cyanogenmod.filemanager",
        "org.lineageos.filemanager",
        "com.transsion.filemanager",
        "com.ztemt.filemanager",
        "cn.nubia.myfile",
        "com.meizu.filemanager",
        "com.smartisanos.fileexplorer",
        "com.sprd.fileexplorer",
        "com.ape.filemanager"
    )

    private val FILE_DOWNLOAD_LABELS = setOf(
        "files",
        "file",
        "file manager",
        "files manager",
        "my files",
        "file explorer",
        "downloads",
        "download",
        "download manager",
        "documents",
        "pengelola file",
        "pengelola berkas",
        "file saya",
        "berkas",
        "unduhan",
        "dokumen"
    )

    private val GOOGLE_EXACT_PKGS = setOf(
        "com.android.vending",
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary"
    )

    @Volatile
    private var cachedDynamicFilePkgs: Set<String>? = null

    fun invalidateCache() {
        cachedDynamicFilePkgs = null
    }

    /** Allows Settings plus any device's built-in Downloads / Files / File Manager system apps. */
    fun isAllowedSystemApp(ctx: Context?, packageName: String?): Boolean {
        if (packageName.isNullOrEmpty()) return false
        val lower = packageName.lowercase(Locale.US)
        if (lower in KNOWN_ALLOWED_SYSTEM_PKGS) {
            return true
        }
        return ctx != null && lower in getDynamicFileDownloadPkgs(ctx)
    }

    private fun getDynamicFileDownloadPkgs(ctx: Context): Set<String> {
        cachedDynamicFilePkgs?.let { return it }
        val found = HashSet<String>()
        try {
            val pm = ctx.packageManager
            if (pm != null) {
                val viewDownloads = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                val dlHandlers = pm.queryIntentActivities(viewDownloads, PackageManager.MATCH_DEFAULT_ONLY)
                for (ri in dlHandlers) {
                    val pkg = ri.activityInfo?.packageName
                    if (pkg != null) {
                        found.add(pkg.lowercase(Locale.US))
                    }
                }

                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val launcherApps = pm.queryIntentActivities(launcherIntent, 0)
                for (ri in launcherApps) {
                    val actInfo = ri.activityInfo ?: continue
                    val ai = actInfo.applicationInfo ?: continue
                    if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) == 0) continue
                    val pkg = actInfo.packageName?.lowercase(Locale.US).orEmpty()
                    if (pkg.isEmpty()) continue
                    if (pkg.endsWith(".documentsui") ||
                        pkg.endsWith(".downloads.ui") ||
                        pkg.contains("filemanager") ||
                        pkg.contains("fileexplorer") ||
                        pkg.contains("myfiles") ||
                        pkg.contains("filebrowser") ||
                        pkg.contains("hidisk")
                    ) {
                        found.add(pkg)
                        continue
                    }
                    val cleanLbl = ri.loadLabel(pm).toString().trim().lowercase(Locale.US)
                    if (cleanLbl in FILE_DOWNLOAD_LABELS) {
                        found.add(pkg)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        cachedDynamicFilePkgs = found
        return found
    }

    /** Returns true for system Settings so it always remains directly accessible on the desktop. */
    fun isPinnedOutside(item: DesktopItem?): Boolean =
        item is DesktopItem.AppItem && item.packageName == PKG_SETTINGS

    /** Classifies Google apps into "Google", returning null for all other apps. */
    fun categorize(item: DesktopItem.AppItem?): String? {
        val pkg = item?.packageName?.lowercase(Locale.US) ?: return null
        return if (isGoogleApp(pkg)) CAT_GOOGLE else null
    }

    private fun isGoogleApp(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        return pkg in GOOGLE_EXACT_PKGS ||
            pkg.startsWith("com.google.android.") ||
            pkg.startsWith("com.google.earth") ||
            pkg.startsWith("com.google.vr.")
    }
}
