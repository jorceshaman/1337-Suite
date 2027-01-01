package com.danielsapps.suite1337.core.automation

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings

/**
 * Publishes dynamic launcher shortcuts via [ShortcutManagerCompat] and prunes any destination
 * hidden through `AppSettings.hiddenFeatureIds`.
 */
class SuiteShortcutManager(
    private val context: Context
) {
    fun syncShortcuts(settings: AppSettings) {
        val candidates = buildList {
            if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                add(
                    buildShortcut(
                        id = SHORTCUT_EXPLORER,
                        shortLabel = context.getString(R.string.shortcut_explorer_short),
                        longLabel = context.getString(R.string.shortcut_explorer_long),
                        route = "explorer?mountId=&path=",
                        iconRes = R.mipmap.ic_launcher
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)
            ) {
                add(
                    buildShortcut(
                        id = SHORTCUT_CRYPTOMATOR,
                        shortLabel = context.getString(R.string.shortcut_cryptomator_short),
                        longLabel = context.getString(R.string.shortcut_cryptomator_long),
                        route = "cryptomator_vaults?mountId=&path=",
                        iconRes = R.mipmap.ic_launcher
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) {
                add(
                    buildShortcut(
                        id = SHORTCUT_SYNC,
                        shortLabel = context.getString(R.string.shortcut_sync_short),
                        longLabel = context.getString(R.string.shortcut_sync_long),
                        route = "folder_sync",
                        iconRes = R.drawable.ic_qs_sync_now
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
                add(
                    buildShortcut(
                        id = SHORTCUT_LOCALSEND,
                        shortLabel = context.getString(R.string.shortcut_localsend_short),
                        longLabel = context.getString(R.string.shortcut_localsend_long),
                        route = "localsend_lan_drop",
                        iconRes = R.drawable.ic_qs_localsend_receive
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.PRO_RAW_CAMERA)) {
                add(
                    buildShortcut(
                        id = SHORTCUT_PRO_CAMERA,
                        shortLabel = context.getString(R.string.shortcut_pro_camera_short),
                        longLabel = context.getString(R.string.shortcut_pro_camera_long),
                        route = "pro_raw_camera",
                        iconRes = R.drawable.ic_shortcut_pro_camera
                    )
                )
            }
        }
        val activeIds = candidates.mapTo(HashSet()) { it.id }
        val disabledIds = ALL_SHORTCUT_IDS.filterNot { it in activeIds }
        if (disabledIds.isNotEmpty()) {
            runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, disabledIds) }
        }
        runCatching {
            ShortcutManagerCompat.setDynamicShortcuts(
                context,
                candidates.take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(1))
            )
        }
    }

    private fun buildShortcut(
        id: String,
        shortLabel: String,
        longLabel: String,
        route: String,
        iconRes: Int
    ): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, route)
        }
        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(IconCompat.createWithResource(context, iconRes))
            .setIntent(intent)
            .build()
    }

    companion object {
        const val SHORTCUT_EXPLORER = "shortcut_explorer"
        const val SHORTCUT_CRYPTOMATOR = "shortcut_cryptomator"
        const val SHORTCUT_SYNC = "shortcut_folder_sync"
        const val SHORTCUT_LOCALSEND = "shortcut_localsend"
        const val SHORTCUT_PRO_CAMERA = "shortcut_pro_camera"
        private val ALL_SHORTCUT_IDS = listOf(
            SHORTCUT_EXPLORER,
            SHORTCUT_CRYPTOMATOR,
            SHORTCUT_SYNC,
            SHORTCUT_LOCALSEND,
            SHORTCUT_PRO_CAMERA
        )
    }
}
