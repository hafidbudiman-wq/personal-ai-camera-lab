package id.camlab.camera

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.text.format.Formatter
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small helpers shared by the camera screen and the watch screen. */
internal fun Activity.text(id: Int): TextView = findViewById(id)
internal fun Activity.view(id: Int): View = findViewById(id)
internal fun Activity.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
internal fun View.showIf(visible: Boolean) { visibility = if (visible) View.VISIBLE else View.GONE }

internal fun Activity.tap(id: Int, action: () -> Unit) = view(id).tap(action)
internal fun View.tap(action: () -> Unit) {
    setOnClickListener { action() }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    }
}

/** A pill with a coloured dot. */
internal fun Activity.status(id: Int, label: String, color: Int) = text(id).run {
    text = label
    compoundDrawableTintList = ColorStateList.valueOf(getColor(color))
}

/** The frame keeps its real shape; a tiny blurred copy fills the space beside it. */
internal fun Activity.showPicture(b: Bitmap?) {
    findViewById<ImageView>(R.id.preview).setImageBitmap(b)
    findViewById<ImageView>(R.id.backdrop).setImageBitmap(b?.let { Bitmap.createScaledBitmap(it, 9, 9 * it.height / it.width, true) })
}

internal fun Activity.recordingRow(box: android.view.ViewGroup, timeMs: Long, durationMs: Long, size: Long, open: () -> Unit) {
    val row = layoutInflater.inflate(R.layout.recording, box, false)
    row.findViewById<TextView>(R.id.time).text = SimpleDateFormat("d MMM, HH.mm", Locale.forLanguageTag("id-ID")).format(Date(timeMs))
    row.findViewById<TextView>(R.id.size).text = listOfNotNull(durationMs.takeIf { it > 0 }?.let { clock(it / 1000) }, Formatter.formatShortFileSize(this, size)).joinToString(" · ")
    row.tap(open)
    box.addView(row)
}

internal fun clock(seconds: Long) = "${seconds / 60}:%02d".format(seconds % 60)
