package app.continuum.tv

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Live screensaver. Plays the 4K wallpaper videos on the TV's video plane (the only layer that shows true 4K
 * on most Android TVs — the UI layer is 1080p), one after another, with a clock and date on top.
 * Falls back to a drifting colour field until videos are available. Steps aside instantly when AirPlay connects.
 */
class AmbientDream : DreamService(), SurfaceHolder.Callback {
    companion object {
        @Volatile var current: AmbientDream? = null
        const val CLIP_MS = 3 * 60_000L          // how long each wallpaper stays before moving to the next
    }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var time: TextView
    private lateinit var date: TextView
    private lateinit var veil: View
    private var anim: ValueAnimator? = null
    private var player: MediaPlayer? = null
    private var surface: SurfaceHolder? = null
    private var clips: List<File> = emptyList()
    private var index = 0
    private var clipStarted = 0L

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false; isFullscreen = true; isScreenBright = true
        val d = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        clips = Wallpapers.local(this).shuffled()
        if (clips.isNotEmpty()) {
            val sv = SurfaceView(this)
            sv.holder.addCallback(this)
            root.addView(sv, FrameLayout.LayoutParams(-1, -1))
        } else {
            val glow = View(this)
            val g = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF0B1A3A.toInt(), 0xFF2A0E3A.toInt(), 0xFF0A2E2A.toInt()))
            glow.background = g
            root.addView(glow, FrameLayout.LayoutParams(-1, -1))
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 60_000; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    g.colors = intArrayOf(mix(0xFF0B1A3A.toInt(), 0xFF3A1A0B.toInt(), t), mix(0xFF2A0E3A.toInt(), 0xFF0E2A3A.toInt(), t), mix(0xFF0A2E2A.toInt(), 0xFF2E0A1E.toInt(), t))
                }
            }
        }

        // Black veil used to fade between clips.
        veil = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 1f }
        root.addView(veil, FrameLayout.LayoutParams(-1, -1))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        time = TextView(this).apply {
            textSize = 96f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setShadowLayer(18f, 0f, 2f, 0x99000000.toInt())
        }
        date = TextView(this).apply {
            textSize = 22f; setTextColor(0xE6FFFFFF.toInt()); gravity = Gravity.END
            setShadowLayer(12f, 0f, 1f, 0x99000000.toInt())
        }
        col.addView(time); col.addView(date)
        root.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, (64 * d).toInt(), (56 * d).toInt()) })
        setContentView(root)
        if (clips.isEmpty()) veil.alpha = 0f
    }

    // --- video playback ---
    override fun surfaceCreated(h: SurfaceHolder) { surface = h; play(index) }
    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) { surface = null; release() }

    private fun play(i: Int) {
        val h = surface ?: return
        if (clips.isEmpty()) return
        release()
        val f = clips[i % clips.size]
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                setDataSource(f.absolutePath)
                setDisplay(h)
                setVolume(0f, 0f)
                isLooping = true
                setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                setOnPreparedListener {
                    it.start(); clipStarted = System.currentTimeMillis()
                    veil.animate().alpha(0f).setDuration(900).start()
                    Log.i("Wallpaper", "playing ${f.name} ${it.videoWidth}x${it.videoHeight}")
                }
                setOnErrorListener { _, what, extra ->
                    Log.w("Wallpaper", "can't play ${f.name} ($what/$extra), skipping"); next(); true
                }
                prepareAsync()
            }
        } catch (e: Exception) { Log.w("Wallpaper", "can't open ${f.name}: $e"); handler.postDelayed({ next() }, 500) }
    }

    private fun next() {
        veil.animate().alpha(1f).setDuration(700).withEndAction { index++; play(index) }.start()
    }

    private fun release() { try { player?.release() } catch (_: Exception) {}; player = null }

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

    private val tick = object : Runnable {
        override fun run() {
            time.text = SimpleDateFormat("h:mm", Locale.getDefault()).format(Date())
            date.text = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())
            if (clips.size > 1 && player != null && System.currentTimeMillis() - clipStarted > CLIP_MS) next()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); current = this; handler.post(tick); anim?.start() }
    override fun onDreamingStopped() { current = null; handler.removeCallbacks(tick); anim?.cancel(); release(); super.onDreamingStopped() }
    override fun onDetachedFromWindow() { current = null; release(); super.onDetachedFromWindow() }
}
