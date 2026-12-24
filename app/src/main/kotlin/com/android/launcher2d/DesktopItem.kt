package com.android.launcher2d

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable

/** Unified model items displayed on the desktop and inside folders. */
internal sealed class DesktopItem(
    var label: String,
    var icon: Drawable?
) {
    abstract fun key(): String

    class AppItem(
        label: String?,
        icon: Drawable?,
        val appInfo: ApplicationInfo?,
        val launchActivityName: String = ""
    ) : DesktopItem(label.orEmpty(), icon) {
        val packageName: String = appInfo?.packageName.orEmpty()
        val isSystemApp: Boolean =
            appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

        override fun key(): String = if (packageName.isEmpty()) "" else "app:$packageName"
    }

    class FolderItem(
        ctx: Context?,
        name: String?,
        children: List<AppItem>?
    ) : DesktopItem(if (!name.isNullOrEmpty()) name else "Folder", null) {
        val items: MutableList<AppItem> = children?.toMutableList() ?: mutableListOf()

        init {
            refreshIcon(ctx)
        }

        fun refreshIcon(ctx: Context?) {
            icon = IconRenderer.createFolderDrawable(ctx, items)
        }

        override fun key(): String = "folder:$label"
    }

    class EmptySlotItem : DesktopItem("", TRANSPARENT_ICON) {
        override fun key(): String = ""

        companion object {
            private val TRANSPARENT_ICON: Drawable = ColorDrawable(Color.TRANSPARENT)
        }
    }
}
