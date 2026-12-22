package com.redautostart

import android.content.Context

/** The chosen packages (in launch order) and the pause between them. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("autostart", Context.MODE_PRIVATE)

    var packages: List<String>
        get() = sp.getString("packages", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        set(value) = sp.edit().putString("packages", value.joinToString("\n")).apply()

    var intervalSeconds: Int
        get() = sp.getInt("interval_seconds", 2)
        set(value) = sp.edit().putInt("interval_seconds", value).apply()
}
