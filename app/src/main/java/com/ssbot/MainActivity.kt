package com.ssbot

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup screen: permissions, start/stop capture, tips. */
class MainActivity : Activity() {

    private val reqCapture = 42
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        fun text(s: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size; setTextColor(Color.WHITE)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, pad / 2, 0, pad / 2)
        }.also { col.addView(it) }

        fun button(s: String, onClick: () -> Unit) = Button(this).apply {
            text = s; isAllCaps = false; setOnClickListener { onClick() }
        }.also { col.addView(it) }

        text("Sideswipe 1v1 bot", 22f, true)
        status = text("")
        button("1. Turn on accessibility (lets the bot press buttons)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button("2. Start screen capture") { startCapture() }
        button("Stop screen capture") { stopService(Intent(this, CaptureService::class.java)); refresh() }
        text("How to use", 18f, true)
        text(
            "• Step 1: find \"SS Bot\" under Downloaded/Installed apps and turn it on.\n" +
            "  If it's greyed out: App info → ⋮ (top right) → Allow restricted settings, then try again.\n" +
            "• Step 2: when asked, pick \"Entire screen\" (or Sideswipe only).\n" +
            "• Open Sideswipe. A small SS Bot panel floats on top.\n" +
            "• First time: press Setup on the panel during a match, drag the circles onto the stick, jump and boost buttons, and the green box onto the edges of the field. Do it once on the short stack map and once on the large map (Field: Short/Large). Press \"Learn ball\" on each map while the ball is visible.\n" +
            "• Press Test to check the taps land. Then press Start.\n" +
            "• Drag the panel by its title so it isn't over any game button."
        )
        text("Oppo / ColorOS tips", 18f, true)
        text(
            "• Settings → Battery → SS Bot → allow background activity / don't optimise.\n" +
            "• Allow Auto-launch for SS Bot.\n" +
            "• In Recents, lock the SS Bot card so it isn't killed.\n" +
            "• If the bot stops pressing buttons, turn the accessibility switch off and on again."
        )
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(24, 26, 32)); addView(col) })

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        BotHub.load(this)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        val acc = if (BotHub.service != null) "ON ✅" else "OFF ❌"
        val cap = if (BotHub.captureActive) "ON ✅" else "OFF ❌"
        status.text = "Accessibility: $acc\nScreen capture: $cap"
        status.gravity = Gravity.START
    }

    private fun startCapture() {
        if (BotHub.service == null) {
            Toast.makeText(this, "Turn on accessibility first (step 1)", Toast.LENGTH_LONG).show(); return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqCapture) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture not allowed", Toast.LENGTH_SHORT).show(); return
        }
        val i = Intent(this, CaptureService::class.java)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data)
        startForegroundService(i)
        Toast.makeText(this, "Capture on. Open Sideswipe!", Toast.LENGTH_LONG).show()
        status.postDelayed({ refresh(); BotHub.service?.refreshPanel() }, 500)
    }
}
