package org.fcitx.fcitx5.android.input.fuxi

import android.content.Context
import android.os.Build

internal class FuxiPrefs(context: Context) {
    private val prefs = (if (Build.VERSION.SDK_INT >= 24) context.createDeviceProtectedStorageContext()
        else context).getSharedPreferences("fuxi", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()
    var student: Boolean
        get() = prefs.getBoolean("student", true)
        set(value) = prefs.edit().putBoolean("student", value).apply()
    var full: Boolean
        get() = prefs.getBoolean("full", false)
        set(value) = prefs.edit().putBoolean("full", value).apply()
    var scheme: Scheme
        get() = Scheme.entries.getOrElse(prefs.getInt("scheme", 0)) { Scheme.Mixed }
        set(value) = prefs.edit().putInt("scheme", value.ordinal).apply()
}
