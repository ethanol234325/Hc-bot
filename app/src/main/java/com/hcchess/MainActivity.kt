package com.hcchess

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup screen: permissions, start/stop capture, how-to. */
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

        text("HC Chess Bot", 22f, true)
        status = text("")
        button("1. Turn on accessibility (lets the bot tap moves)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button("2. Start screen capture") { startCapture() }
        button("Stop screen capture") { stopService(Intent(this, CaptureService::class.java)); refresh() }
        text("How to use", 18f, true)
        text(
            "• Step 1: find \"HC Chess Bot\" under Downloaded apps and turn it on.\n" +
            "  Greyed out? Tap it once, then Settings → Apps → HC Chess Bot → ⋮ → Allow restricted settings.\n" +
            "• Step 2: pick \"Entire screen\" when asked.\n" +
            "• Open the chess app and start a NEW game. Drag the panel (by \"✥ HC Chess\") OFF the board.\n" +
            "• ⚙ Calibrate: fit the blue grid on the board, press Learn pieces. You only do this once per board style.\n" +
            "• The bot plays the side at the BOTTOM of the screen.\n" +
            "• Press ▶ Start. The panel shows what it's thinking: depth, eval and its planned line.\n" +
            "• Elo: 1200 / 1600 / 2000 / Max. Style: Solid / Aggressive / Berserk.\n" +
            "• If moves don't register, switch Tap mode to Drag.\n" +
            "• If it loses track (e.g. you took a move back), press Sync: my move / Sync: theirs."
        )
        text("Oppo / ColorOS tips", 18f, true)
        text(
            "• Settings → Battery → HC Chess Bot → allow background activity.\n" +
            "• Allow Auto-launch. Lock the HC Chess Bot card in Recents.\n" +
            "• If it stops tapping, turn its accessibility switch off and on again."
        )
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(24, 26, 32)); addView(col) })

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        Hub.load(this)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        val acc = if (Hub.service != null) "ON ✅" else "OFF ❌"
        val cap = if (Hub.captureActive) "ON ✅" else "OFF ❌"
        val cal = if (Hub.bot.reader.calibrated) "done ✅" else "not yet"
        status.text = "Accessibility: $acc\nScreen capture: $cap\nCalibration: $cal"
    }

    private fun startCapture() {
        if (Hub.service == null) {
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
        Toast.makeText(this, "Capture on. Open the chess app!", Toast.LENGTH_LONG).show()
        status.postDelayed({ refresh(); Hub.service?.refreshPanel() }, 500)
    }
}
