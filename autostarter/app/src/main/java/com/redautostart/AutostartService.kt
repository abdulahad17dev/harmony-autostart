package com.redautostart

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView

/**
 * Starts the chosen apps one after another, then stops itself. A call that arrives while a
 * run is still going is ignored.
 *
 * Two checks stand in the way of starting activities from the background, and both fail
 * silently (startActivity does not throw):
 * - Android wants "display over other apps";
 * - Huawei's AwareAppStartupPolicy wants the caller to have a visible window (logcat:
 *   "AppStart: req:A,alw:0[AB]", result = 102). 1 px and fully transparent windows do not
 *   count, so a small badge is really shown while the apps are being started.
 */
class AutostartService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var badge: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        if (running) {
            Log.i(TAG, "already running, call ignored")
            return START_NOT_STICKY
        }
        running = true
        val prefs = Prefs(this)
        val queue = prefs.packages
        Log.i(TAG, "start: $queue, delay ${prefs.intervalSeconds}s")
        showBadge()
        // The system needs a moment to register the window as visible.
        handler.postDelayed({ launchNext(queue, prefs.intervalSeconds * 1000L) }, SETTLE_MS)
        return START_NOT_STICKY
    }

    private fun launchNext(queue: List<String>, delayMs: Long) {
        // Apps that are gone or fail to start are skipped without waiting.
        val index = queue.indexOfFirst(::launch)
        val rest = if (index < 0) emptyList() else queue.drop(index + 1)
        if (rest.isEmpty()) {
            Log.i(TAG, "apps done")
            launchServices(Prefs(this).services)
            handler.postDelayed(::stopSelf, SETTLE_MS)
        } else {
            handler.postDelayed({ launchNext(rest, delayMs) }, delayMs)
        }
    }

    /**
     * Starts registered service components (e.g. a foreground overlay service).
     *
     * A direct startForegroundService() from a background process is silently blocked by
     * Huawei's iaware / trustsbase ("AppStart: req:S, alw:0[SF]") without throwing. The
     * PendingIntent path with backgroundActivityAllowed=1 is the same one noticecenter uses
     * to reach this very service from CarDispCtrlSvc, and it gets through.
     */
    private fun launchServices(components: List<String>) {
        components.forEach { comp ->
            runCatching {
                val cn = ComponentName.unflattenFromString(comp)
                    ?: throw IllegalArgumentException("bad component: $comp")
                val pi = PendingIntent.getForegroundService(
                    this, comp.hashCode(), Intent().setComponent(cn),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val opts = ActivityOptions.makeBasic().toBundle().apply {
                    putInt("android.pendingIntent.backgroundActivityAllowed", 1)
                }
                pi.send(this, 0, null, null, null, null, opts)
                Log.i(TAG, "service started via PendingIntent: $comp")
            }.onFailure { Log.w(TAG, "service failed: $comp", it) }
        }
    }

    companion object {
        private const val TAG = "AutoStart"
        private const val CHANNEL = "autostart"
        private const val NOTIFICATION_ID = 1
        private const val SETTLE_MS = 700L
    }

    /** Small "starting apps" badge under the status bar; lets touches through. */
    private fun showBadge() {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "no overlay permission: launches will be blocked")
            return
        }
        val density = resources.displayMetrics.density
        val size = (40 * density).toInt()
        val padding = (9 * density).toInt()
        val view = ImageView(this).apply {
            setBackgroundResource(R.drawable.pill)
            setImageResource(R.drawable.ic_spark)
            setPadding(padding, padding, padding, padding)
        }
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = padding
            y = padding
        }
        runCatching { getSystemService(WindowManager::class.java).addView(view, params) }
            .onSuccess { badge = view }
            .onFailure { Log.w(TAG, "badge window failed", it) }
    }

    private fun launch(pkg: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Log.w(TAG, "skipped, not installed: $pkg")
            return false
        }
        return runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onSuccess { Log.i(TAG, "launched $pkg") }
            .onFailure { Log.w(TAG, "failed $pkg", it) }
            .isSuccess
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_spark)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification))
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        badge?.let { getSystemService(WindowManager::class.java).removeViewImmediate(it) }
        badge = null
        super.onDestroy()
    }


}
