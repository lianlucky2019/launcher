package com.android.launcher2d

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

/** Classifies installed apps into default English folder categories using Android metadata and package heuristics. */
internal object AppCategorizer {

    const val CAT_GOOGLE = "Google"
    const val CAT_GAMES = "Games"
    const val CAT_SOCIAL = "Social"
    const val CAT_VIDEO = "Video"
    const val CAT_MUSIC = "Music"
    const val CAT_PHOTOS = "Photos"
    const val CAT_SHOPPING = "Shopping"
    const val CAT_FINANCE = "Finance"
    const val CAT_NEWS = "News"
    const val CAT_MAPS = "Maps"
    const val CAT_PRODUCTIVITY = "Productivity"
    const val CAT_TOOLS = "Tools"
    const val CAT_OTHERS = "Others"

    val ORDERED_CATEGORIES: List<String> = listOf(
        CAT_GOOGLE,
        CAT_GAMES,
        CAT_SOCIAL,
        CAT_VIDEO,
        CAT_MUSIC,
        CAT_PHOTOS,
        CAT_SHOPPING,
        CAT_FINANCE,
        CAT_NEWS,
        CAT_MAPS,
        CAT_PRODUCTIVITY,
        CAT_TOOLS
    )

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

    private class CategoryRule(
        val category: String,
        tokens: Array<String>,
        val pkgPrefixes: Array<String>
    ) {
        val exactTokens: Set<String> = tokens.toHashSet()
    }

    private val FALLBACK_RULES = listOf(
        CategoryRule(
            CAT_GAMES,
            arrayOf(
                "game", "games", "juggle", "ibubble", "bubble", "shooter", "puzzle",
                "roblox", "minecraft", "mojang", "pubg", "mobilelegends", "mlbb",
                "freefire", "garena", "supercell", "hoyoverse", "mihoyo", "genshin",
                "honkai", "gameloft", "zynga", "rovio", "miniclip", "ketchapp",
                "voodoo", "saygames", "habby", "innersloth", "amongus", "clash",
                "brawl", "chess", "sudoku", "solitaire", "mahjong", "arcade",
                "casino", "poker", "racing", "sniper", "zombie", "tycoon",
                "subwaysurf", "templerun", "candycrush", "tetris", "ludo",
                "domino", "efootball", "fifa", "codm", "valorant"
            ),
            arrayOf("com.block.juggle", "com.linkdesks.ibubble", "com.tencent.ig", "com.dts.freefire")
        ),
        CategoryRule(
            CAT_SOCIAL,
            arrayOf(
                "whatsapp", "instagram", "facebook", "katana", "orca", "messenger",
                "threads", "barcelona", "telegram", "discord", "tiktok", "musically",
                "trill", "snapchat", "twitter", "reddit", "pinterest", "linkedin",
                "wechat", "kakaotalk", "viber", "signal", "thoughtcrime", "skype",
                "zoom", "tinder", "bumble", "bigo", "snackvideo", "zalo",
                "tumblr", "mastodon", "bsky", "social"
            ),
            arrayOf(
                "com.whatsapp", "com.instagram.", "com.facebook.", "org.telegram.",
                "com.zhiliaoapp.", "jp.naver.line.", "com.tencent.mm"
            )
        ),
        CategoryRule(
            CAT_SHOPPING,
            arrayOf(
                "shopee", "tokopedia", "lazada", "blibli", "bukalapak", "zalora",
                "amazon", "aliexpress", "alibaba", "temu", "shein", "ebay",
                "etsy", "walmart", "carousell", "olx", "alfagift", "klikindomaret",
                "sociolla", "tkpd", "shopping"
            ),
            arrayOf("com.shopee.", "com.tokopedia.", "com.lazada.", "blibli.")
        ),
        CategoryRule(
            CAT_VIDEO,
            arrayOf(
                "netflix", "disney", "viu", "vidio", "wetv", "iqiyi", "bilibili",
                "bstar", "twitch", "vlc", "mxtech", "kodi", "plex", "primevideo",
                "crunchyroll", "capcut", "inshot", "kinemaster", "video", "cinema"
            ),
            arrayOf("com.netflix.", "com.disney.", "com.mxtech.", "org.videolan.vlc")
        ),
        CategoryRule(
            CAT_MUSIC,
            arrayOf(
                "spotify", "joox", "resso", "deezer", "soundcloud", "tidal",
                "shazam", "musixmatch", "poweramp", "aimp", "bandlab", "smule",
                "starmaker", "music", "audio"
            ),
            arrayOf("com.spotify.", "com.apple.android.music")
        ),
        CategoryRule(
            CAT_PHOTOS,
            arrayOf(
                "snapseed", "lightroom", "picsart", "canva", "vsco", "photoshop",
                "remini", "b612", "camera", "gallery", "collage"
            ),
            arrayOf("com.picsart.", "com.canva.")
        ),
        CategoryRule(
            CAT_FINANCE,
            arrayOf(
                "dana", "ovo", "gopay", "linkaja", "paypal", "bca", "bri",
                "mandiri", "bni", "bankjago", "seabank", "bibit", "ajaib",
                "binance", "coinbase", "bybit", "tradingview", "wallet", "bank", "finance"
            ),
            arrayOf("id.dana", "ovo.id", "com.bca", "id.co.bri.")
        ),
        CategoryRule(
            CAT_PRODUCTIVITY,
            arrayOf(
                "office", "word", "excel", "powerpoint", "outlook", "notion",
                "evernote", "todoist", "trello", "slack", "acrobat", "wps",
                "camscanner", "dropbox", "onedrive", "chatgpt", "openai", "claude",
                "deepseek", "perplexity", "calendar", "notes"
            ),
            arrayOf("com.microsoft.office", "cn.wps.", "com.openai.chatgpt")
        ),
        CategoryRule(
            CAT_MAPS,
            arrayOf("waze", "moovit", "osmand", "maps", "navigation", "gps"),
            arrayOf("com.waze", "com.tranzmate")
        ),
        CategoryRule(
            CAT_NEWS,
            arrayOf("detik", "kompas", "tribun", "cnn", "bbc", "flipboard", "news", "feedly"),
            arrayOf("org.detikcom", "com.kompas.")
        ),
        CategoryRule(
            CAT_TOOLS,
            arrayOf(
                "calculator", "clock", "flashlight", "speedtest", "wireguard",
                "openvpn", "termux", "zarchiver", "rar", "compass", "tor",
                "documentsui", "downloads", "download", "files", "myfiles",
                "fileexplorer", "filemanager", "hidisk", "unduhan", "berkas"
            ),
            arrayOf(
                "com.wireguard.", "com.termux", "ru.zdevs.zarchiver",
                "com.android.documentsui", "com.android.providers.downloads",
                "com.android.fileexplorer", "com.sec.android.app.myfiles",
                "com.mi.android.globalfileexplorer", "com.coloros.filemanager",
                "com.oplus.filemanager", "com.oppo.filemanager", "com.oneplus.filemanager",
                "com.vivo.filemanager", "com.android.bbkfilemanager",
                "com.huawei.filemanager", "com.huawei.hidisk", "com.hihonor.filemanager",
                "com.asus.filemanager", "com.motorola.filemanager", "com.lge.filemanager",
                "com.lenovo.filebrowser", "com.mediatek.filemanager",
                "com.cyanogenmod.filemanager", "org.lineageos.filemanager",
                "com.transsion.filemanager"
            )
        )
    )

    @Volatile
    private var cachedDynamicFilePkgs: Set<String>? = null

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

    /** Classifies an installed AppItem into a default English category folder name. */
    fun categorize(item: DesktopItem.AppItem?): String {
        val ai = item?.appInfo ?: return CAT_OTHERS
        val pkg = item.packageName.lowercase(Locale.US)
        val label = item.label.lowercase(Locale.US)

        if (isGoogleApp(pkg)) return CAT_GOOGLE
        if ((ai.flags and FLAG_IS_GAME) != 0) return CAT_GAMES

        if (Build.VERSION.SDK_INT >= 26) {
            mapAndroidCategory(ai.category)?.let { return it }
            val splits = ai.splitNames
            if (splits != null) {
                for (split in splits) {
                    if (split != null && split.lowercase(Locale.US).contains("game")) {
                        return CAT_GAMES
                    }
                }
            }
        }

        val tokens = extractTokens(pkg, label)
        for (rule in FALLBACK_RULES) {
            if (rule.pkgPrefixes.any { pkg.startsWith(it) }) {
                return rule.category
            }
            if (tokens.any { it in rule.exactTokens }) {
                return rule.category
            }
        }
        return CAT_OTHERS
    }

    private fun isGoogleApp(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        return pkg in GOOGLE_EXACT_PKGS ||
            pkg.startsWith("com.google.android.") ||
            pkg.startsWith("com.google.earth") ||
            pkg.startsWith("com.google.vr.")
    }

    private fun mapAndroidCategory(category: Int): String? = when (category) {
        ApplicationInfo.CATEGORY_GAME -> CAT_GAMES
        ApplicationInfo.CATEGORY_AUDIO -> CAT_MUSIC
        ApplicationInfo.CATEGORY_VIDEO -> CAT_VIDEO
        ApplicationInfo.CATEGORY_IMAGE -> CAT_PHOTOS
        ApplicationInfo.CATEGORY_SOCIAL -> CAT_SOCIAL
        ApplicationInfo.CATEGORY_NEWS -> CAT_NEWS
        ApplicationInfo.CATEGORY_MAPS -> CAT_MAPS
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> CAT_PRODUCTIVITY
        ApplicationInfo.CATEGORY_ACCESSIBILITY -> CAT_TOOLS
        else -> null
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
