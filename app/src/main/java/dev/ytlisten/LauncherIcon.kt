package dev.ytlisten

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import android.content.pm.PackageManager.DONT_KILL_APP
import android.os.Build

internal enum class LauncherIcon(val label: String, private val alias: String) {
    DEFAULT("Default", "dev.ytlisten.MainActivity"),
    ARCTICONS("Arcticons", "dev.ytlisten.ArcticonsLauncher");

    private fun component(context: Context) = ComponentName(context.packageName, alias)

    fun select(context: Context) {
        val pm = context.packageManager
        val previous = current(context)
        if (this == previous) return

        val enable = component(context)
        val disable = previous.component(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.setComponentEnabledSettings(
                listOf(
                    PackageManager.ComponentEnabledSetting(enable, COMPONENT_ENABLED_STATE_ENABLED, DONT_KILL_APP),
                    PackageManager.ComponentEnabledSetting(disable, COMPONENT_ENABLED_STATE_DISABLED, DONT_KILL_APP),
                ),
            )
        } else {
            // Make the new icon available before removing the old one on Android 8–12.
            val originalState = pm.getComponentEnabledSetting(enable)
            pm.setComponentEnabledSetting(enable, COMPONENT_ENABLED_STATE_ENABLED, DONT_KILL_APP)
            try {
                pm.setComponentEnabledSetting(disable, COMPONENT_ENABLED_STATE_DISABLED, DONT_KILL_APP)
            } catch (failure: RuntimeException) {
                pm.setComponentEnabledSetting(enable, originalState, DONT_KILL_APP)
                throw failure
            }
        }
    }

    companion object {
        fun current(context: Context): LauncherIcon =
            if (context.packageManager.getComponentEnabledSetting(ARCTICONS.component(context)) == COMPONENT_ENABLED_STATE_ENABLED) {
                ARCTICONS
            } else {
                DEFAULT
            }
    }
}
