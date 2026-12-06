package com.velvet.app.core.security

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** Switches the launcher icon/name between activity-aliases declared in the manifest. */
object DecoyIcon {
    val options = linkedMapOf("default" to "Velvet", "notes" to "Notes", "calculator" to "Calculator")

    fun apply(context: Context, key: String) {
        val pm = context.packageManager
        options.keys.forEach { k ->
            val cn = ComponentName(context.packageName, "com.velvet.app.alias.${k.replaceFirstChar(Char::uppercase)}")
            pm.setComponentEnabledSetting(
                cn,
                if (k == key) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
