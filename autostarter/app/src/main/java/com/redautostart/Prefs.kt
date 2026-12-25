package com.redautostart

import android.content.Context

/** The chosen packages (in launch order), service components to start, and the pause. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("autostart", Context.MODE_PRIVATE)

    /** Launcher packages started via startActivity(). */
    var packages: List<String>
        get() = sp.getString("packages", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        set(value) = sp.edit().putString("packages", value.joinToString("\n")).apply()

    /** Service components ("pkg/.Service") started via startForegroundService(). */
    var services: List<String>
        get() = sp.getString("services", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        set(value) = sp.edit().putString("services", value.joinToString("\n")).apply()

    var intervalSeconds: Int
        get() = sp.getInt("interval_seconds", 2)
        set(value) = sp.edit().putInt("interval_seconds", value).apply()
}
