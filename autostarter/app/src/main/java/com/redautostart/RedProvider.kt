package com.redautostart

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * Universal boot-autostart API — like a BootReceiver, through ContentProvider.
 *
 * Authority: content://com.redautostart.provider
 *
 * Any app registers itself (or another component) once, and it will be launched at every boot.
 *
 * Methods:
 *   register      args: pkg(String), type(String="activity"|"service"), component(String, for service)
 *   unregister    args: pkg(String) or component(String)
 *   isRegistered  args: pkg(String) or component(String)
 *   list          (no args)  → {packages:String[], services:String[]}
 *   autostart     (no args)  → trigger the whole chain right now
 *   getState      (no args)  → packages, services, intervalSeconds
 *
 * type="activity" → package added to the launcher list (startActivity)
 * type="service"  → component ("pkg/.Class") added to the service list (startForegroundService)
 */
class RedProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        return when (method) {
            "register"     -> callRegister(ctx, extras)
            "unregister"   -> callUnregister(ctx, extras)
            "isRegistered" -> callIsRegistered(ctx, extras)
            "list"         -> callList(ctx)
            "autostart"    -> callAutostart(ctx)
            "getState"     -> callGetState(ctx)
            else           -> Bundle().apply { putString("error", "unknown method: $method") }
        }
    }

    // -- register ----------------------------------------------------------------------

    private fun callRegister(ctx: Context, extras: Bundle?): Bundle {
        val pkg  = extras?.getString("pkg")  ?: return err("missing 'pkg'")
        val type = extras?.getString("type") ?: "activity"
        if (!isInstalled(ctx, pkg)) return err("package not installed: $pkg")

        val prefs = Prefs(ctx)
        return when (type) {
            "service" -> {
                val component = extras?.getString("component")
                    ?: return err("missing 'component' for type=service (e.g. pkg/.Service)")
                val list = prefs.services.toMutableList()
                if (component in list) return Bundle().apply { putString("result", "already_registered") }
                list.add(component)
                prefs.services = list
                Log.i(TAG, "registered service: $component")
                Bundle().apply {
                    putString("result", "registered")
                    putString("type", "service")
                    putString("component", component)
                }
            }
            else -> {
                val list = prefs.packages.toMutableList()
                if (pkg in list) return Bundle().apply { putString("result", "already_registered") }
                list.add(pkg)
                prefs.packages = list
                Log.i(TAG, "registered activity: $pkg")
                Bundle().apply {
                    putString("result", "registered")
                    putString("type", "activity")
                    putString("pkg", pkg)
                }
            }
        }
    }

    private fun callUnregister(ctx: Context, extras: Bundle?): Bundle {
        val key = extras?.getString("pkg") ?: extras?.getString("component")
            ?: return err("missing 'pkg' or 'component'")
        val prefs = Prefs(ctx)
        var removed = false

        val packages = prefs.packages.toMutableList()
        if (packages.remove(key)) { prefs.packages = packages; removed = true }

        val services = prefs.services.toMutableList()
        if (services.remove(key)) { prefs.services = services; removed = true }

        Log.i(TAG, "unregistered: $key removed=$removed")
        return Bundle().apply { putString("result", if (removed) "unregistered" else "was_not_registered") }
    }

    private fun callIsRegistered(ctx: Context, extras: Bundle?): Bundle {
        val key = extras?.getString("pkg") ?: extras?.getString("component")
            ?: return err("missing 'pkg' or 'component'")
        val prefs = Prefs(ctx)
        val ai = prefs.packages.indexOf(key)
        val si = prefs.services.indexOf(key)
        return Bundle().apply {
            putBoolean("registered", ai >= 0 || si >= 0)
            putInt("activityIndex", ai)
            putInt("serviceIndex", si)
        }
    }

    private fun callList(ctx: Context): Bundle {
        val prefs = Prefs(ctx)
        return Bundle().apply {
            putStringArray("packages", prefs.packages.toTypedArray())
            putStringArray("services", prefs.services.toTypedArray())
        }
    }

    // -- autostart (trigger the chain right now) ----------------------------------------

    private fun callAutostart(ctx: Context): Bundle {
        val intent = Intent(AUTOSTART_ACTION).setClassName(PKG, AUTOSTART_SVC)
        return runCatching {
            val pi = PendingIntent.getForegroundService(
                ctx, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val opts = ActivityOptions.makeBasic().toBundle().apply {
                putInt("android.pendingIntent.backgroundActivityAllowed", 1)
            }
            pi.send(ctx, 0, null, null, null, null, opts)
            Bundle().apply { putString("result", "autostart_sent") }
        }.getOrElse {
            Bundle().apply { putString("error", "autostart failed: ${it.message}") }
        }
    }

    // -- getState ----------------------------------------------------------------------

    private fun callGetState(ctx: Context): Bundle {
        val prefs = Prefs(ctx)
        return Bundle().apply {
            putStringArray("packages", prefs.packages.toTypedArray())
            putStringArray("services", prefs.services.toTypedArray())
            putInt("intervalSeconds", prefs.intervalSeconds)
        }
    }

    // -- helpers ------------------------------------------------------------------------

    private fun isInstalled(ctx: Context, pkg: String): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun err(msg: String) = Bundle().apply { putString("error", msg) }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int = 0

    companion object {
        private const val TAG = "RedProvider"
        private const val PKG = "com.redautostart"
        private const val AUTOSTART_ACTION = "com.redautostart.action.START"
        private const val AUTOSTART_SVC = "com.redautostart.AutostartService"
    }
}
