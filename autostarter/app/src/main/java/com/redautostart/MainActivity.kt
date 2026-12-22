package com.redautostart

import android.animation.AnimatorInflater
import android.animation.StateListAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** Shrinks a view while it is pressed. */
fun pressAnimator(context: Context): StateListAnimator =
    AnimatorInflater.loadStateListAnimator(context, R.animator.press)

/** One list of apps, the chosen ones first, and the interval card behind a long press. */
class MainActivity : Activity() {
    private val prefs by lazy { Prefs(this) }
    private val board by lazy { findViewById<AppBoard>(R.id.board) }
    private val intervalCard by lazy { findViewById<View>(R.id.interval_card) }
    private val permissionCard by lazy { findViewById<View>(R.id.permission_card) }
    private var apps = listOf<App>()
    private var cards = mapOf<String, View>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.app_title).setOnLongClickListener {
            showInterval(intervalCard.visibility != View.VISIBLE)
            true
        }
        permissionCard.setOnClickListener {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { startActivity(intent) }.onFailure { toast(R.string.permission_failed) }
        }
        board.onReorder = { queue ->
            prefs.packages = queue.map { it.tag as String }
            updateSummaries()
        }
        buildIntervals()
    }

    override fun onResume() {
        super.onResume()
        permissionCard.visibility = if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
        thread {
            val loaded = AppCatalog.load(applicationContext)
            runOnUiThread { showApps(loaded) }
        }
    }

    internal fun showApps(loaded: List<App>) {
        // Same apps as before: keep the cards, a drag may be going on.
        if (loaded.map { it.pkg to it.label } == apps.map { it.pkg to it.label }) return
        apps = loaded
        cards = loaded.associate { it.pkg to createCard(it) }
        // Forget apps that were uninstalled.
        prefs.packages = prefs.packages.filter { it in cards }
        arrange()
    }

    private fun createCard(app: App): View {
        val card = layoutInflater.inflate(R.layout.card_app, board, false)
        card.tag = app.pkg
        card.findViewById<ImageView>(R.id.icon).apply {
            setImageDrawable(app.icon)
            clipToOutline = true
        }
        card.findViewById<TextView>(R.id.title).text = app.label
        card.setOnClickListener {
            val chosen = prefs.packages
            prefs.packages = if (app.pkg in chosen) chosen - app.pkg else chosen + app.pkg
            arrange()
        }
        card.setOnLongClickListener { board.startDrag(card) }
        return card
    }

    /** Chosen apps come first, in launch order; the rest follow. */
    private fun arrange() {
        val chosen = prefs.packages
        board.setCards(
            chosen.mapNotNull { cards[it] },
            apps.filter { it.pkg !in chosen }.mapNotNull { cards[it.pkg] },
        )
        updateSummaries()
    }

    private fun updateSummaries() {
        val chosen = prefs.packages
        cards.forEach { (pkg, card) ->
            val place = chosen.indexOf(pkg)
            card.findViewById<Switch>(R.id.toggle).isChecked = place >= 0
            card.findViewById<TextView>(R.id.summary).text = when {
                place < 0 -> getString(R.string.app_off)
                place == 0 -> getString(R.string.first)
                else -> getString(R.string.after, place + 1, place * prefs.intervalSeconds)
            }
        }
    }

    // --- Interval (hidden card) ------------------------------------------------------------

    private fun showInterval(show: Boolean) {
        intervalCard.animate().cancel()
        if (show) {
            intervalCard.visibility = View.VISIBLE
            intervalCard.alpha = 0f
            intervalCard.animate().alpha(1f).setDuration(200).withEndAction(null).start()
        } else {
            intervalCard.animate().alpha(0f).setDuration(150)
                .withEndAction { intervalCard.visibility = View.GONE }.start()
        }
    }

    private fun buildIntervals() {
        val row = findViewById<ViewGroup>(R.id.intervals)
        INTERVALS.forEach { seconds ->
            val item = layoutInflater.inflate(R.layout.segment, row, false) as TextView
            item.text = getString(R.string.seconds, seconds)
            item.isSelected = seconds == prefs.intervalSeconds
            item.setOnClickListener {
                prefs.intervalSeconds = seconds
                for (i in 0 until row.childCount) row.getChildAt(i).isSelected = row.getChildAt(i) === item
                updateSummaries()
            }
            row.addView(item)
        }
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        val INTERVALS = listOf(1, 2, 3, 5, 10, 15)
    }
}
