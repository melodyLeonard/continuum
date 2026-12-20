package app.continuum.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * AirPlay video: when an app sends a video (Safari, QuickTime, the TV app, YouTube) instead of
 * mirroring the screen, the TV fetches and plays the stream itself, full quality on the 4K video
 * plane. The sender's controls and the TV remote both drive playback.
 */
object AirVideo {
    @Volatile var url: String? = null
    @Volatile var startAt = 0f
    @Volatile var duration = 0.0
    @Volatile var position = 0.0
    @Volatile var rate = 0f
    @Volatile var ended = false
    @Volatile var activity: VideoPlayerActivity? = null

    fun info(): DoubleArray = doubleArrayOf(duration, position, rate.toDouble(), if (ended) 1.0 else 0.0)
}

class VideoPlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var hud: LinearLayout
    private lateinit var bar: ProgressBar
    private lateinit var elapsed: TextView
    private lateinit var remaining: TextView
    private lateinit var state: TextView
    private var hideAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            player?.let { p ->
                val d = p.duration
                AirVideo.duration = if (d > 0) d / 1000.0 else 0.0
                AirVideo.position = p.currentPosition / 1000.0
                AirVideo.rate = if (p.isPlaying) 1f else 0f
                if (AirVideo.duration > 0) bar.progress = (AirVideo.position * 1000 / AirVideo.duration).toInt()
                elapsed.text = fmt(AirVideo.position)
                remaining.text = if (AirVideo.duration > 0) "-" + fmt(AirVideo.duration - AirVideo.position) else "LIVE"
            }
            if (hud.visibility == View.VISIBLE && System.currentTimeMillis() > hideAt && player?.isPlaying == true)
                hud.animate().alpha(0f).withEndAction { hud.visibility = View.GONE }.setDuration(400).start()
            ui.postDelayed(this, 250)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        AmbientDream.current?.finish()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))

        // Apple TV–style transport: a frosted pill along the bottom with elapsed / remaining time
        hud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(36), dp(22), dp(36), dp(22))
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(0xB01C1C1E.toInt()) }
        }
        state = TextView(this).apply { setTextColor(Color.WHITE); textSize = 18f; typeface = Typeface.create("sans-serif-medium", 0) }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55FFFFFF)
        }
        val times = LinearLayout(this)
        elapsed = TextView(this).apply { setTextColor(0xCCFFFFFF.toInt()); textSize = 15f }
        remaining = TextView(this).apply { setTextColor(0xCCFFFFFF.toInt()); textSize = 15f; gravity = Gravity.END }
        times.addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f)); times.addView(remaining, LinearLayout.LayoutParams(0, -2, 1f))
        hud.addView(state); hud.addView(bar, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10) })
        hud.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        root.addView(hud, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(96), 0, dp(96), dp(56)) })
        setContentView(root)

        val p = ExoPlayer.Builder(this).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000).build()
        p.setVideoSurfaceView(surface)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_ENDED) { AirVideo.ended = true; finish() }
                if (s == Player.STATE_BUFFERING) show("Loading…")
            }
            override fun onIsPlayingChanged(playing: Boolean) { show(if (playing) "▶  Playing" else "❚❚  Paused") }
            override fun onPlayerError(e: PlaybackException) { Log.e("AirPlay", "video error", e); show("Can't play this video"); }
        })
        player = p
        AirVideo.activity = this
        load(intent)
        ui.post(tick)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); load(i) }

    private fun load(i: Intent?) {
        val u = AirVideo.url ?: return finish()
        Log.i("AirPlay", "playing AirPlay video $u from ${AirVideo.startAt}s")
        AirVideo.ended = false
        player?.apply {
            setMediaItem(MediaItem.fromUri(Uri.parse(u)), (AirVideo.startAt * 1000).toLong())
            prepare(); playWhenReady = true
        }
        show("Loading…")
    }

    // ---- called by the sender (Mac / iPhone controls) ----
    fun seek(sec: Float) = ui.post { player?.seekTo((sec * 1000).toLong()); show(null) }
    fun setRate(r: Float) = ui.post { player?.playWhenReady = r > 0f }
    fun stop() = ui.post { finish() }

    // ---- TV remote ----
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val p = player ?: return super.onKeyDown(code, e)
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                p.playWhenReady = !p.playWhenReady
            KeyEvent.KEYCODE_MEDIA_PLAY -> p.playWhenReady = true
            KeyEvent.KEYCODE_MEDIA_PAUSE -> p.playWhenReady = false
            KeyEvent.KEYCODE_DPAD_RIGHT -> p.seekForward()
            KeyEvent.KEYCODE_DPAD_LEFT -> p.seekBack()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> p.seekTo(p.currentPosition + 30_000)
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> p.seekTo((p.currentPosition - 30_000).coerceAtLeast(0))
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {}
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_STOP -> { AirVideo.ended = true; finish(); return true }
            else -> return super.onKeyDown(code, e)
        }
        show(null); return true
    }

    private fun show(text: String?) {
        if (text != null) state.text = text
        hud.animate().cancel(); hud.alpha = 1f; hud.visibility = View.VISIBLE
        hideAt = System.currentTimeMillis() + 3500
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        player?.release(); player = null
        if (AirVideo.activity === this) AirVideo.activity = null
        AirVideo.rate = 0f
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(s: Double): String {
        val t = s.toLong().coerceAtLeast(0); val h = t / 3600; val m = (t % 3600) / 60; val sec = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
