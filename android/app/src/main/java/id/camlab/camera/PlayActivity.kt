package id.camlab.camera

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView

/** Plays a recording that is stored on another camera phone. */
class PlayActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val camera = Cameras.list(this).firstOrNull { it.host == intent.getStringExtra("host") } ?: return finish()
        val video = VideoView(this)
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
            addView(video, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        })
        video.setMediaController(MediaController(this).apply { setAnchorView(video) })
        video.setOnPreparedListener { video.start() }
        video.setOnErrorListener { _, _, _ -> Toast.makeText(this, "Video tidak bisa diputar", Toast.LENGTH_LONG).show(); finish(); true }
        video.setVideoURI(Uri.parse("${camera.origin}/rec/${intent.getStringExtra("id")}.mp4"), mapOf("Authorization" to "Bearer ${camera.token}"))
    }
}
