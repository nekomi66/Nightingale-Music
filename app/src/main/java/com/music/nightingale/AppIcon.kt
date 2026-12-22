package com.music.nightingale

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Nightingale Music home-screen icon configuration.
 */
enum class AppIcon(val alias: String, val iconRes: Int, val labelRes: Int, val previewRes: Int? = null) {
    Default("LauncherDefault", R.mipmap.ic_launcher, R.string.app_icon_default, R.drawable.ic_nightingale_logo);

    private fun component(context: Context) =
        ComponentName(context.packageName, "com.music.nightingale.$alias")

    companion object {
        fun current(context: Context): AppIcon = Default

        fun apply(context: Context, icon: AppIcon) {
            val pm = context.packageManager
            pm.setComponentEnabledSetting(
                icon.component(context),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
