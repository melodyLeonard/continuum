package app.continuum.tv

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Minimal Apple TV–style screensaver: drifting colour field + clock. Steps aside instantly when AirPlay connects. */
class AmbientDream : DreamService() {
    companion object { @Volatile var current: AmbientDream? = null }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var time: TextView
    private lateinit var date: TextView
    private var anim: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false; isFullscreen = true; isScreenBright = true
        val d = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val glow = View(this)
        val g = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF0B1A3A.toInt(), 0xFF2A0E3A.toInt(), 0xFF0A2E2A.toInt()))
        glow.background = g
        root.addView(glow, FrameLayout.LayoutParams(-1, -1))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        time = TextView(this).apply { textSize = 96f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL) }
        date = TextView(this).apply { textSize = 22f; setTextColor(0xCCFFFFFF.toInt()); gravity = Gravity.END }
        col.addView(time); col.addView(date)
        root.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, (64 * d).toInt(), (56 * d).toInt()) })
        setContentView(root)
        // slow colour drift
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 60_000; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                g.colors = intArrayOf(mix(0xFF0B1A3A.toInt(), 0xFF3A1A0B.toInt(), t), mix(0xFF2A0E3A.toInt(), 0xFF0E2A3A.toInt(), t), mix(0xFF0A2E2A.toInt(), 0xFF2E0A1E.toInt(), t))
            }
        }
    }

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

    private val tick = object : Runnable {
        override fun run() {
            time.text = SimpleDateFormat("h:mm", Locale.getDefault()).format(Date())
            date.text = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); current = this; handler.post(tick); anim?.start() }
    override fun onDreamingStopped() { current = null; handler.removeCallbacks(tick); anim?.cancel(); super.onDreamingStopped() }
    override fun onDetachedFromWindow() { current = null; super.onDetachedFromWindow() }
}
