package com.android.launcher2d

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.util.Locale

/** Classifies installed Google and Game apps into folders, excludes Settings, and allows system file utilities. */
internal object AppCategorizer {

    const val CAT_GOOGLE = "Google"
    const val CAT_GAMES = "Games"

    val ORDERED_CATEGORIES: List<String> = listOf(CAT_GOOGLE, CAT_GAMES)

    private const val FLAG_IS_GAME = 0x02000000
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

    private val GAME_ENGINE_ACTIVITY_PREFIXES = arrayOf(
        "com.unity3d.player.",
        "org.cocos2dx.",
        "org.godotengine.",
        "com.epicgames.",
        "com.yoyogames.",
        "com.ansca.corona.",
        "com.giderosmobile.",
        "org.libsdl.app.SDLActivity"
    )

    private val GAME_PKG_PREFIXES = arrayOf(
        "com.block.juggle",
        "com.linkdesks.ibubble",
        "com.tencent.ig",
        "com.dts.freefire",
        "com.roblox.",
        "com.paradyme.roomrampage",
        "com.studio27.melonplayground",
        "com.mojang.",
        "com.supercell.",
        "com.mihoyo.",
        "com.hoyoverse.",
        "com.activision.",
        "com.ea.game",
        "com.gameloft.",
        "com.rovio.",
        "com.kiloo.",
        "com.sybo.",
        "com.imangi.",
        "com.king.",
        "com.playrix.",
        "com.miniclip.",
        "com.innersloth.",
        "com.mobile.legends",
        "jp.konami."
    )

    private val GAME_TOKENS = setOf(
        "game", "games", "juggle", "ibubble", "bubble", "shooter", "puzzle",
        "roblox", "minecraft", "mojang", "pubg", "mobilelegends", "mlbb",
        "freefire", "garena", "supercell", "hoyoverse", "mihoyo", "genshin",
        "honkai", "gameloft", "zynga", "rovio", "miniclip", "ketchapp",
        "voodoo", "saygames", "habby", "innersloth", "amongus", "clash",
        "brawl", "chess", "sudoku", "solitaire", "mahjong", "arcade",
        "casino", "poker", "racing", "sniper", "zombie", "tycoon",
        "subwaysurf", "templerun", "candycrush", "tetris", "ludo",
        "domino", "efootball", "fifa", "codm", "valorant",
        "roomrampage", "melonplayground"
    )

    private val DEFAULT_HIDDEN_DOWNLOAD_LABELS = setOf(
        "downloads",
        "download",
        "download manager",
        "unduhan"
    )

    private val DEFAULT_HIDDEN_DOWNLOAD_PKGS = setOf(
        "com.android.providers.downloads.ui"
    )

    @Volatile
    private var cachedDynamicFilePkgs: Set<String>? = null

    @Volatile
    private var cachedSettingsPkgs: Set<String>? = null

    fun invalidateCache() {
        cachedDynamicFilePkgs = null
        cachedSettingsPkgs = null
    }

    /** Returns true for Settings and Downloads apps that start hidden (restorable via Restore Apps). */
    fun isHiddenByDefault(ctx: Context?, item: DesktopItem.AppItem?): Boolean {
        if (item == null) return false
        val pkg = item.packageName.lowercase(Locale.US)
        if (pkg.isEmpty()) return false
        if (pkg == PKG_SETTINGS || (ctx != null && pkg in getSettingsPkgs(ctx))) {
            return true
        }
        if (pkg in DEFAULT_HIDDEN_DOWNLOAD_PKGS || pkg.endsWith(".downloads.ui")) {
            return true
        }
        if (item.isSystemApp) {
            val cleanLbl = item.label.trim().lowercase(Locale.US)
            if (cleanLbl in DEFAULT_HIDDEN_DOWNLOAD_LABELS) {
                return true
            }
        }
        return false
    }

    private fun getSettingsPkgs(ctx: Context): Set<String> {
        cachedSettingsPkgs?.let { return it }
        val found = HashSet<String>()
        found.add(PKG_SETTINGS)
        try {
            val pm = ctx.packageManager
            if (pm != null) {
                val ri = pm.resolveActivity(Intent(Settings.ACTION_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY)
                val actInfo = ri?.activityInfo
                val ai = actInfo?.applicationInfo
                val pkg = actInfo?.packageName?.lowercase(Locale.US).orEmpty()
                if (pkg.isNotEmpty() && pkg != "android" && ai != null && (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
                    found.add(pkg)
                }
            }
        } catch (_: Throwable) {
        }
        cachedSettingsPkgs = found
        return found
    }

    /** Allows Settings plus any device's built-in Downloads / Files / File Manager system apps. */
    fun isAllowedSystemApp(ctx: Context?, packageName: String?): Boolean {
        if (packageName.isNullOrEmpty()) return false
        val lower = packageName.lowercase(Locale.US)
        if (lower in KNOWN_ALLOWED_SYSTEM_PKGS) {
            return true
        }
        if (ctx != null && lower in getSettingsPkgs(ctx)) {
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

    /** Classifies Google apps into "Google" and games into "Games", returning null for other apps. */
    fun categorize(item: DesktopItem.AppItem?): String? {
        if (item == null) return null
        val pkg = item.packageName.lowercase(Locale.US)
        if (isGoogleApp(pkg)) return CAT_GOOGLE
        if (isGameApp(item, pkg)) return CAT_GAMES
        return null
    }

    private fun isGoogleApp(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        return pkg in GOOGLE_EXACT_PKGS ||
            pkg.startsWith("com.google.android.") ||
            pkg.startsWith("com.google.earth") ||
            pkg.startsWith("com.google.vr.") ||
            pkg.startsWith("com.google.ar.")
    }

    private fun isGameApp(item: DesktopItem.AppItem, pkg: String): Boolean {
        val ai = item.appInfo ?: return false
        if ((ai.flags and FLAG_IS_GAME) != 0) return true
        if (Build.VERSION.SDK_INT >= 26) {
            if (ai.category == ApplicationInfo.CATEGORY_GAME) return true
            val splits = ai.splitNames
            if (splits != null) {
                for (split in splits) {
                    if (split != null && split.lowercase(Locale.US).contains("game")) {
                        return true
                    }
                }
            }
        }
        val meta = ai.metaData
        if (meta != null && (meta.containsKey("com.google.android.gms.games.APP_ID") ||
                meta.containsKey("unity.build-id") ||
                meta.containsKey("unity.splash-mode"))
        ) {
            return true
        }
        val launchAct = item.launchActivityName
        if (launchAct.isNotEmpty() && GAME_ENGINE_ACTIVITY_PREFIXES.any { launchAct.startsWith(it) }) {
            return true
        }
        if (GAME_PKG_PREFIXES.any { pkg.startsWith(it) }) return true
        val tokens = extractTokens(pkg, item.label.lowercase(Locale.US))
        return tokens.any { it in GAME_TOKENS }
    }

    private fun extractTokens(pkg: String, label: String): Set<String> =
        HashSet<String>().apply {
            addSplitTokens(this, pkg)
            addSplitTokens(this, label)
        }

    private fun addSplitTokens(out: MutableSet<String>, text: String?) {
        if (text.isNullOrEmpty()) return
        var start = -1
        for (i in 0..text.length) {
            val isAlnum = i < text.length && Character.isLetterOrDigit(text[i])
            if (isAlnum) {
                if (start < 0) start = i
            } else if (start >= 0) {
                out.add(text.substring(start, i))
                start = -1
            }
        }
    }
}
