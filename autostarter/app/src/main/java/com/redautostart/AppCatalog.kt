package com.redautostart

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable

data class App(val pkg: String, val label: String, val icon: Drawable)

/** Launchable apps the user installed: no system apps and no Chinese ones. */
object AppCatalog {
    /** Chinese apps whose name has no Chinese characters (MangoTV, YOUKU...). */
    private val CHINESE_PREFIXES = listOf(
        "com.huawei.", "com.hihonor.", "com.tencent.", "com.qiyi.", "com.iqiyi.", "com.youku.",
        "com.mgtv.", "com.hunantv.", "com.baidu.", "com.netease.", "com.alibaba.", "com.taobao.",
        "com.eg.android.", "com.autonavi.", "com.amap.", "com.kugou.", "cn.kuwo.", "com.ximalaya.",
        "tv.danmaku.bili", "com.bilibili.", "com.ss.android.ugc.aweme", "com.ss.android.article.",
        "com.sina.", "com.sohu.", "com.deepal.", "com.changan.",
    )

    fun load(context: Context): List<App> {
        val pm = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(query, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName && !isSystem(it) }
            .map { App(it.packageName, it.loadLabel(pm).toString().trim(), it.loadIcon(pm)) }
            .filterNot(::isChinese)
            .sortedBy { it.label.lowercase() }
    }

    private fun isSystem(info: ApplicationInfo) =
        info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

    private fun isChinese(app: App) =
        CHINESE_PREFIXES.any { app.pkg.startsWith(it) } ||
            app.label.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
}
