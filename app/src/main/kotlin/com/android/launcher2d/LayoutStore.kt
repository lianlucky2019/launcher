package com.android.launcher2d

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.IdentityHashMap
import kotlin.math.max

/** Persists 2D desktop grid positions (including empty slots), hidden apps, and folders locally. */
internal class LayoutStore(ctx: Context) {

    class FolderMeta(var id: String, var categoryKey: String?)

    private class SavedSlot {
        var type: String = "" // "e", "i", "f"
        var key: String = ""
        var folderId: String = ""
        var folderName: String = "Folder"
        var categoryKey: String? = null
        val appKeys = mutableListOf<String>()
    }

    private val prefs: SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val folderMetaMap = IdentityHashMap<DesktopItem.FolderItem, FolderMeta>()
    private val detachedKeys = HashSet<String>()
    private val hiddenKeys = HashSet<String>()
    private val hiddenApps = mutableListOf<DesktopItem.AppItem>()
    private var nextSeq = 1
    private var noCatMigrated = false
    private var gamesFolderMigrated = false
    private var defaultHiddenCleared = false
    var isUserCustomized = false
    var savedSpan = 0

    init {
        loadMetaFlags()
    }

    fun createUserFolder(
        ctx: Context?,
        name: String?,
        children: List<DesktopItem.AppItem>?,
        categoryKey: String?
    ): DesktopItem.FolderItem {
        val folder = DesktopItem.FolderItem(ctx, name, children)
        val id = "uf_${nextSeq++}"
        folderMetaMap[folder] = FolderMeta(id, categoryKey)
        return folder
    }

    fun markDetached(item: DesktopItem?) {
        val k = keyOf(item)
        if (k.isNotEmpty()) detachedKeys.add(k)
    }

    fun unmarkDetached(item: DesktopItem?) {
        val k = keyOf(item)
        if (k.isNotEmpty()) detachedKeys.remove(k)
    }

    fun hideApp(app: DesktopItem.AppItem?) {
        if (app == null) return
        val k = keyOf(app)
        if (k.isEmpty()) return
        hiddenKeys.add(k)
        detachedKeys.remove(k)
        if (hiddenApps.none { keyOf(it) == k }) {
            hiddenApps.add(app)
        }
    }

    fun getHiddenAppsSnapshot(): List<DesktopItem.AppItem> =
        hiddenApps.sortedWith { a, b -> a.label.compareTo(b.label, ignoreCase = true) }

    fun unhideApps(keys: Collection<String>?): List<DesktopItem.AppItem> {
        if (keys.isNullOrEmpty()) return emptyList()
        val target = keys.toHashSet()
        hiddenKeys.removeAll(target)
        val restored = mutableListOf<DesktopItem.AppItem>()
        for (i in hiddenApps.indices.reversed()) {
            val app = hiddenApps[i]
            if (keyOf(app) in target) {
                restored.add(app)
                hiddenApps.removeAt(i)
            }
        }
        restored.reverse()
        return restored
    }

    fun removeFolderMeta(folder: DesktopItem.FolderItem?) {
        if (folder != null) folderMetaMap.remove(folder)
    }

    private fun hasSavedRawLayout(): Boolean {
        val v2 = prefs.getString(KEY_LAYOUT, null)
        if (!v2.isNullOrEmpty()) return true
        val v1 = prefs.getString(KEY_LAYOUT_V1, null)
        return !v1.isNullOrEmpty()
    }

    fun reconcile(ctx: Context?, installedApps: List<DesktopItem.AppItem>?): MutableList<DesktopItem> {
        val safeInstalled = installedApps ?: emptyList()

        if (!hasSavedRawLayout() || ((!gamesFolderMigrated || !defaultHiddenCleared) && !isUserCustomized)) {
            if (!hasSavedRawLayout()) {
                hiddenKeys.clear()
                hiddenApps.clear()
                detachedKeys.clear()
            } else if (!defaultHiddenCleared) {
                hiddenKeys.clear()
                hiddenApps.clear()
            }
            noCatMigrated = true
            gamesFolderMigrated = true
            defaultHiddenCleared = true
            val initial = buildInitialLayout(ctx, safeInstalled)
            trimTrailingEmpties(initial)
            saveFromLiveList(initial)
            return initial
        }
        val migratingUnhideDefaults = !defaultHiddenCleared
        gamesFolderMigrated = true
        defaultHiddenCleared = true

        val pool = HashMap<String, DesktopItem.AppItem>()
        for (app in safeInstalled) {
            val k = keyOf(app)
            if (k.isNotEmpty() && !pool.containsKey(k)) {
                pool[k] = app
            }
        }

        val defaultUnhiddenKeys = if (migratingUnhideDefaults) {
            hiddenKeys.filter { hk ->
                hk == "app:com.android.settings" || hk == "app:com.android.providers.downloads.ui" || hk.endsWith(".downloads.ui")
            }
        } else {
            emptyList()
        }
        if (defaultUnhiddenKeys.isNotEmpty()) {
            hiddenKeys.removeAll(defaultUnhiddenKeys.toSet())
        }

        hiddenKeys.retainAll(pool.keys)
        hiddenApps.clear()
        for (hk in hiddenKeys) {
            pool[hk]?.let { hiddenApps.add(it) }
        }

        val savedSlots = loadSavedSlots(JSON_SLOTS)
        val legacyDockSlots = loadSavedSlots(JSON_DOCK)
        val result = mutableListOf<DesktopItem>()
        val consumed = HashSet<String>()
        folderMetaMap.clear()

        val unwrapOldCategories = !noCatMigrated
        restoreSlotsInto(ctx, savedSlots, pool, consumed, result, unwrapOldCategories)
        // Restore any items that were previously placed in the removed dock partition back to desktop.
        if (legacyDockSlots.isNotEmpty()) {
            val migratedDockItems = mutableListOf<DesktopItem>()
            restoreSlotsInto(ctx, legacyDockSlots, pool, consumed, migratedDockItems, unwrapOldCategories)
            for (item in migratedDockItems) {
                if (item !is DesktopItem.EmptySlotItem) {
                    placeNewcomerOnDesktop(result, item, savedSlots.isNotEmpty())
                }
            }
        }
        noCatMigrated = true

        val newcomers = mutableListOf<DesktopItem.AppItem>()
        for (app in safeInstalled) {
            val k = keyOf(app)
            if (k.isNotEmpty() && k !in consumed && k !in hiddenKeys) {
                newcomers.add(app)
                consumed.add(k)
            }
        }

        for (app in newcomers) {
            val k = keyOf(app)
            if (k !in detachedKeys) {
                val cat = AppCategorizer.categorize(app)
                if (cat != null) {
                    val target = findMatchingCategoryFolder(result, cat)
                    if (target != null) {
                        if (app !in target.items) {
                            target.items.add(app)
                            target.items.sortWith { a, b -> a.label.compareTo(b.label, ignoreCase = true) }
                        }
                        target.refreshIcon(ctx)
                        continue
                    }
                }
            }
            placeNewcomerOnDesktop(result, app, savedSlots.isNotEmpty())
        }

        val desktopKeys = result.filterIsInstance<DesktopItem.AppItem>().map { keyOf(it) }.toHashSet()
        detachedKeys.retainAll(desktopKeys)

        trimTrailingEmpties(result)
        saveFromLiveList(result)
        return result
    }

    private fun restoreSlotsInto(
        ctx: Context?,
        savedSlots: List<SavedSlot>,
        pool: Map<String, DesktopItem.AppItem>,
        consumed: MutableSet<String>,
        out: MutableList<DesktopItem>,
        unwrapNonGoogleCategories: Boolean
    ) {
        for (slot in savedSlots) {
            when (slot.type) {
                "e" -> out.add(DesktopItem.EmptySlotItem())
                "i" -> {
                    val live = pool[slot.key]
                    if (live != null && slot.key !in consumed && slot.key !in hiddenKeys) {
                        out.add(live)
                        consumed.add(slot.key)
                    } else {
                        out.add(DesktopItem.EmptySlotItem())
                    }
                }
                "f" -> {
                    val liveChildren = mutableListOf<DesktopItem.AppItem>()
                    for (ak in slot.appKeys) {
                        val cand = pool[ak]
                        if (cand != null && ak !in consumed && ak !in hiddenKeys) {
                            liveChildren.add(cand)
                            consumed.add(ak)
                        }
                    }
                    val shouldUnwrap = unwrapNonGoogleCategories &&
                        slot.categoryKey != null &&
                        slot.categoryKey !in AppCategorizer.ORDERED_CATEGORIES
                    if (shouldUnwrap) {
                        if (liveChildren.isEmpty()) {
                            out.add(DesktopItem.EmptySlotItem())
                        } else {
                            out.addAll(liveChildren)
                        }
                    } else {
                        when {
                            liveChildren.size == 1 -> out.add(liveChildren[0])
                            liveChildren.size >= 2 -> {
                                val title = slot.folderName.ifEmpty { "Folder" }
                                val folder = DesktopItem.FolderItem(ctx, title, liveChildren)
                                val fid = slot.folderId.ifEmpty { "uf_${nextSeq++}" }
                                folderMetaMap[folder] = FolderMeta(fid, slot.categoryKey)
                                out.add(folder)
                            }
                            else -> out.add(DesktopItem.EmptySlotItem())
                        }
                    }
                }
            }
        }
    }

    private fun buildInitialLayout(
        ctx: Context?,
        apps: List<DesktopItem.AppItem>
    ): MutableList<DesktopItem> {
        val result = mutableListOf<DesktopItem>()
        val buckets = HashMap<String, MutableList<DesktopItem.AppItem>>()
        val otherApps = mutableListOf<DesktopItem.AppItem>()
        val seen = HashSet<String>()
        folderMetaMap.clear()

        for (app in apps) {
            val k = keyOf(app)
            if (k.isEmpty() || !seen.add(k)) continue
            if (k in hiddenKeys) {
                hideApp(app)
                continue
            }
            val cat = AppCategorizer.categorize(app)
            if (cat != null) {
                buckets.getOrPut(cat) { mutableListOf() }.add(app)
            } else {
                otherApps.add(app)
            }
        }

        for (cat in AppCategorizer.ORDERED_CATEGORIES) {
            val list = buckets[cat]
            if (list.isNullOrEmpty()) continue
            if (list.size >= 2) {
                result.add(createUserFolder(ctx, cat, list, cat))
            } else {
                result.addAll(list)
            }
        }
        result.addAll(otherApps)

        return result
    }

    private fun findMatchingCategoryFolder(
        items: List<DesktopItem>,
        category: String
    ): DesktopItem.FolderItem? {
        if (category.isEmpty()) return null
        for (it in items) {
            if (it !is DesktopItem.FolderItem) continue
            val meta = folderMetaMap[it]
            if (meta != null && category == meta.categoryKey) return it
        }
        for (it in items) {
            if (it !is DesktopItem.FolderItem) continue
            val meta = folderMetaMap[it]
            if ((meta == null || meta.categoryKey == null) &&
                it.label.trim().equals(category, ignoreCase = true)
            ) {
                return it
            }
        }
        return null
    }

    private fun placeNewcomerOnDesktop(
        result: MutableList<DesktopItem>,
        newcomer: DesktopItem,
        hadSaved: Boolean
    ) {
        if (!hadSaved || !isUserCustomized) {
            result.add(newcomer)
            return
        }
        val firstNonEmpty = result.indexOfFirst { it !is DesktopItem.EmptySlotItem }
        val start = max(0, firstNonEmpty)
        for (i in start until result.size) {
            if (result[i] is DesktopItem.EmptySlotItem) {
                result[i] = newcomer
                return
            }
        }
        for (i in firstNonEmpty - 1 downTo 0) {
            if (result[i] is DesktopItem.EmptySlotItem) {
                result[i] = newcomer
                return
            }
        }
        result.add(newcomer)
    }

    fun saveFromLiveList(liveList: List<DesktopItem>?) {
        if (liveList == null) return
        try {
            val lastNonEmpty = liveList.indexOfLast { it !is DesktopItem.EmptySlotItem }

            val root = JSONObject()
            root.put("nextSeq", nextSeq)
            root.put("customized", isUserCustomized)
            if (savedSpan > 0) root.put("savedSpan", savedSpan)
            root.put("noCatMigrated", true)
            root.put("gamesFolderMigrated", true)
            root.put("defaultHiddenCleared", true)

            val detachedArr = JSONArray()
            for (dk in detachedKeys) detachedArr.put(dk)
            root.put("detached", detachedArr)

            val hiddenArr = JSONArray()
            for (hk in hiddenKeys) hiddenArr.put(hk)
            root.put("hidden", hiddenArr)

            val slotsArr = JSONArray()
            for (i in 0..lastNonEmpty) {
                val item = liveList[i]
                val obj = JSONObject()
                when (item) {
                    is DesktopItem.EmptySlotItem -> obj.put("t", "e")
                    is DesktopItem.FolderItem -> {
                        var meta = folderMetaMap[item]
                        if (meta == null) {
                            meta = FolderMeta("uf_${nextSeq++}", null)
                            folderMetaMap[item] = meta
                        }
                        obj.put("t", "f")
                        obj.put("id", meta.id)
                        obj.put("n", item.label.ifEmpty { "Folder" })
                        if (meta.categoryKey != null) {
                            obj.put("cg", meta.categoryKey)
                        }
                        val appsArr = JSONArray()
                        for (child in item.items) {
                            appsArr.put(keyOf(child))
                        }
                        obj.put("apps", appsArr)
                    }
                    else -> {
                        obj.put("t", "i")
                        obj.put("k", keyOf(item))
                    }
                }
                slotsArr.put(obj)
            }
            root.put(JSON_SLOTS, slotsArr)
            prefs.edit().putString(KEY_LAYOUT, root.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    private fun loadMetaFlags() {
        var raw = prefs.getString(KEY_LAYOUT, null)
        var migratedFromV1 = false
        if (raw.isNullOrEmpty()) {
            raw = prefs.getString(KEY_LAYOUT_V1, null)
            migratedFromV1 = !raw.isNullOrEmpty()
        }
        if (raw.isNullOrEmpty()) return
        try {
            val root = JSONObject(raw)
            nextSeq = max(1, root.optInt("nextSeq", 1))
            isUserCustomized = !migratedFromV1 && root.optBoolean("customized", false)
            savedSpan = if (migratedFromV1) 0 else root.optInt("savedSpan", 0)
            noCatMigrated = !migratedFromV1 && root.optBoolean("noCatMigrated", false)
            gamesFolderMigrated = !migratedFromV1 && root.optBoolean("gamesFolderMigrated", false)
            defaultHiddenCleared = !migratedFromV1 && root.optBoolean("defaultHiddenCleared", false)
            root.optJSONArray("detached")?.let { det ->
                for (i in 0 until det.length()) {
                    val s = det.optString(i, "")
                    if (s.isNotEmpty()) detachedKeys.add(s)
                }
            }
            root.optJSONArray("hidden")?.let { hid ->
                for (i in 0 until hid.length()) {
                    val s = hid.optString(i, "")
                    if (s.isNotEmpty()) hiddenKeys.add(s)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun loadSavedSlots(arrayKey: String): List<SavedSlot> {
        val out = mutableListOf<SavedSlot>()
        var raw = prefs.getString(KEY_LAYOUT, null)
        var migratingV1 = false
        if (raw.isNullOrEmpty()) {
            if (arrayKey != JSON_SLOTS) return out
            raw = prefs.getString(KEY_LAYOUT_V1, null)
            migratingV1 = !raw.isNullOrEmpty()
        }
        if (raw.isNullOrEmpty()) return out
        try {
            val root = JSONObject(raw)
            if (arrayKey == JSON_SLOTS) {
                nextSeq = max(1, root.optInt("nextSeq", 1))
                isUserCustomized = !migratingV1 && root.optBoolean("customized", false)
            }
            val arr = root.optJSONArray(arrayKey) ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                when (o.optString("t", "")) {
                    "e" -> if (!migratingV1) {
                        out.add(SavedSlot().apply { type = "e" })
                    }
                    "i" -> {
                        val k = o.optString("k", "")
                        if (k.isNotEmpty()) {
                            out.add(SavedSlot().apply {
                                type = "i"
                                key = k
                            })
                        }
                    }
                    "f" -> {
                        val slot = SavedSlot().apply {
                            type = "f"
                            folderId = o.optString("id", "")
                            folderName = o.optString("n", "Folder")
                            categoryKey = if (o.has("cg") && !o.isNull("cg")) o.optString("cg", "") else null
                        }
                        o.optJSONArray("apps")?.let { apps ->
                            for (j in 0 until apps.length()) {
                                val ak = apps.optString(j, "")
                                if (ak.isNotEmpty()) slot.appKeys.add(ak)
                            }
                        }
                        out.add(slot)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    companion object {
        private const val PREF_NAME = "android_desktop_prefs"
        private const val KEY_LAYOUT = "layout_v2"
        private const val KEY_LAYOUT_V1 = "layout_v1"
        private const val JSON_SLOTS = "slots"
        private const val JSON_DOCK = "dock"

        fun keyOf(item: DesktopItem?): String = item?.key().orEmpty()

        fun trimTrailingEmpties(list: MutableList<DesktopItem>) {
            var last = list.size - 1
            while (last >= 0 && list[last] is DesktopItem.EmptySlotItem) {
                list.removeAt(last)
                last--
            }
        }
    }
}
