package com.android.launcher2d

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.XmlResourceParser
import android.graphics.drawable.Drawable
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.util.Calendar

/** Discovers external icon packs (appfilter.xml) and persists selected pack and icon shape. */
internal object IconPackManager {

    data class IconPackInfo(val packageName: String, val label: String)

    data class IconShapeOption(val key: String, val label: String)

    private const val PREF_NAME = "android_desktop_prefs"
    private const val KEY_ICON_PACK = "icon_pack_pkg"
    private const val KEY_ICON_SHAPE = "icon_shape"

    private const val COMP_PREFIX = "ComponentInfo{"
    private const val COMP_SUFFIX = "}"

    private val ICON_INTENTS = arrayOf(
        "com.fede.launcher.THEME_ICONPACK",
        "com.anddoes.launcher.THEME",
        "com.novalauncher.THEME",
        "com.teslacoilsw.launcher.THEME",
        "com.gau.go.launcherex.theme",
        "org.adw.launcher.THEMES",
        "org.adw.launcher.icons.ACTION_PICK_ICON",
        "com.lineageos.trebuchet.THEME"
    )

    val ICON_SHAPES: List<IconShapeOption> = listOf(
        IconShapeOption("", "Use system default"),
        IconShapeOption("square", "Square"),
        IconShapeOption("rounded_square", "Rounded square"),
        IconShapeOption("squircle", "Squircle"),
        IconShapeOption("circle", "Circle"),
        IconShapeOption("teardrop", "Teardrop"),
        IconShapeOption("cylinder", "Cylinder")
    )

    @Volatile
    private var loadedPackPkg: String? = null
    @Volatile
    private var packComponents: Map<ComponentName, Int> = emptyMap()
    @Volatile
    private var packCalendars: Map<ComponentName, String> = emptyMap()

    fun invalidateCache() {
        loadedPackPkg = null
        packComponents = emptyMap()
        packCalendars = emptyMap()
    }

    fun getCurrentPack(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ICON_PACK, "")
            .orEmpty()

    fun setCurrentPack(ctx: Context, packageName: String) {
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ICON_PACK, packageName)
            .apply()
        invalidateCache()
    }

    fun getCurrentShape(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ICON_SHAPE, "")
            .orEmpty()

    fun setCurrentShape(ctx: Context, shapeKey: String) {
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ICON_SHAPE, shapeKey)
            .apply()
    }

    fun getInstalledIconPacks(ctx: Context): List<IconPackInfo> {
        val pm = ctx.packageManager ?: return emptyList()
        val found = LinkedHashMap<String, String>()
        for (action in ICON_INTENTS) {
            val matches = try {
                pm.queryIntentActivities(Intent(action), PackageManager.GET_META_DATA)
            } catch (_: Throwable) {
                continue
            }
            for (ri in matches) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == ctx.packageName || found.containsKey(pkg)) continue
                val label = try {
                    ri.loadLabel(pm).toString().trim().ifEmpty { pkg }
                } catch (_: Throwable) {
                    pkg
                }
                found[pkg] = label
            }
        }
        return found.entries
            .map { IconPackInfo(it.key, it.value) }
            .sortedWith { a, b -> a.label.compareTo(b.label, ignoreCase = true) }
    }

    fun isPackProvider(ctx: Context, packageName: String): Boolean {
        if (packageName.isEmpty()) return false
        val pm = ctx.packageManager ?: return false
        for (action in ICON_INTENTS) {
            val list = try {
                pm.queryIntentActivities(
                    Intent(action).setPackage(packageName),
                    PackageManager.GET_META_DATA
                )
            } catch (_: Throwable) {
                continue
            }
            if (list.isNotEmpty()) return true
        }
        return false
    }

    /** Loads the app icon from the active icon pack if available, otherwise returns null. */
    fun loadIconFromPack(
        ctx: Context,
        pm: PackageManager,
        packageName: String,
        activityName: String
    ): Drawable? {
        val packPkg = getCurrentPack(ctx)
        if (packPkg.isEmpty()) return null
        if (!isPackProvider(ctx, packPkg)) {
            setCurrentPack(ctx, "")
            return null
        }

        ensurePackLoaded(pm, packPkg)
        if (packageName.isEmpty() || activityName.isEmpty()) return null
        val component = ComponentName(packageName, activityName)

        packCalendars[component]?.let { prefix ->
            try {
                val res = pm.getResourcesForApplication(packPkg)
                val day = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
                val drawableId = res.getIdentifier("$prefix$day", "drawable", packPkg)
                if (drawableId != 0) {
                    return pm.getDrawable(packPkg, drawableId, null)?.mutate()
                }
            } catch (_: Throwable) {
            }
        }

        val drawableId = packComponents[component] ?: return null
        return try {
            pm.getDrawable(packPkg, drawableId, null)?.mutate()
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    private fun ensurePackLoaded(pm: PackageManager, packPkg: String) {
        if (loadedPackPkg == packPkg) return
        val components = HashMap<ComponentName, Int>()
        val calendars = HashMap<ComponentName, String>()

        try {
            val res = pm.getResourcesForApplication(packPkg)
            val resId = res.getIdentifier("appfilter", "xml", packPkg)
            if (resId != 0) {
                val parser: XmlResourceParser? = pm.getXml(packPkg, resId, null)
                if (parser != null) {
                    try {
                        parseAppFilter(parser, res, packPkg, components, calendars)
                    } finally {
                        parser.close()
                    }
                }
            } else {
                res.assets.open("appfilter.xml").use { stream ->
                    val parser = Xml.newPullParser()
                    parser.setInput(stream, "UTF-8")
                    parseAppFilter(parser, res, packPkg, components, calendars)
                }
            }
        } catch (_: Throwable) {
        }

        packComponents = components
        packCalendars = calendars
        loadedPackPkg = packPkg
    }

    private fun parseAppFilter(
        parser: XmlPullParser,
        res: android.content.res.Resources,
        packPkg: String,
        components: MutableMap<ComponentName, Int>,
        calendars: MutableMap<ComponentName, String>
    ) {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                val tag = parser.name
                val isCalendar = tag == "calendar"
                if (isCalendar || tag == "item") {
                    val compAttr = parser.getAttributeValue(null, "component")
                    val drawableAttr = parser.getAttributeValue(null, if (isCalendar) "prefix" else "drawable")
                    if (!compAttr.isNullOrEmpty() &&
                        !drawableAttr.isNullOrEmpty() &&
                        compAttr.startsWith(COMP_PREFIX) &&
                        compAttr.endsWith(COMP_SUFFIX)
                    ) {
                        val rawComp = compAttr.substring(COMP_PREFIX.length, compAttr.length - COMP_SUFFIX.length)
                        val parsed = ComponentName.unflattenFromString(rawComp)
                        if (parsed != null) {
                            if (isCalendar) {
                                calendars[parsed] = drawableAttr
                            } else {
                                val drawableId = res.getIdentifier(drawableAttr, "drawable", packPkg)
                                if (drawableId != 0) {
                                    components[parsed] = drawableId
                                }
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
    }
}
