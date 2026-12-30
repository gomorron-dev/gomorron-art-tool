package dev.gomorron.arttool

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shown after an unexpected error. Uses plain views so it shares as little as possible with what broke. */
class RecoveryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        fun text(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, pad / 2)
            column.addView(this)
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            minHeight = pad * 2
            setOnClickListener { action() }
            column.addView(this)
        }
        text("The app ran into a problem", 24f)
        text("Your sessions are saved on this phone. Start again to carry on. If a session keeps causing this, open another one from the start screen.", 16f)
        button("Start again") { open(false) }
        button("Start on the session list") { open(true) }
        button("Close the app") { finishAndRemoveTask() }
        val details = text(intent.getStringExtra(DETAILS).orEmpty(), 11f).apply {
            visibility = View.GONE
            setTextIsSelectable(true)
        }
        button("Show technical details") { details.visibility = View.VISIBLE }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(column) })
    }

    private fun open(home: Boolean) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.RESUME_LAST, !home),
        )
        finish()
    }

    companion object { const val DETAILS = "details" }
}
