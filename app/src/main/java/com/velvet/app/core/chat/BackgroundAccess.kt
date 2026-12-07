package com.velvet.app.core.chat

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Phone settings that decide whether replies can finish while the app is closed.
 * Xiaomi/Redmi/POCO (and Oppo, Vivo, Realme…) kill background apps unless the user allows
 * "Autostart" and sets battery use to "No restrictions".
 */
object BackgroundAccess {
    private const val PREFS = "background_access"

    fun isUnrestricted(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)

    val isXiaomi: Boolean get() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

    /** System dialog: "Let app always run in background?" */
    @SuppressLint("BatteryLife")
    fun batteryIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    /** Xiaomi's Autostart screen (falls back to the app's info page). */
    fun autostartIntent(context: Context): Intent {
        val miui = Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        return if (miui.resolveActivity(context.packageManager) != null) miui else appSettings(context)
    }

    fun appSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    fun open(context: Context, intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { runCatching { context.startActivity(appSettings(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    fun asked(context: Context) = context.getSharedPreferences(PREFS, 0).getBoolean("asked", false)
    fun markAsked(context: Context) = context.getSharedPreferences(PREFS, 0).edit().putBoolean("asked", true).apply()
}
