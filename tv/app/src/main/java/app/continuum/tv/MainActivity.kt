package app.continuum.tv

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.TransitionDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Apple TV–style home screen: big "top shelf" backdrop, a frosted dock of favourites, and an app grid below. */
class MainActivity : Activity() {

    data class App(val label: String, val pkg: String, val launch: Intent, val banner: Drawable?, val icon: Drawable?)

    private val favourites = listOf(
        "com.netflix.ninja",
        "com.google.android.youtube.tv",
        "com.amazon.amazonvideo.livingroom",
        "com.spotify.tv.android",
        "com.apple.atve.androidtv.appletv",
    )
    private val subtitles = mapOf(
        "com.netflix.ninja" to "Movies and series",
        "com.google.android.youtube.tv" to "Videos, music and live streams",
        "com.amazon.amazonvideo.livingroom" to "Prime Video",
        "com.spotify.tv.android" to "Music and podcasts",
        "com.apple.atve.androidtv.appletv" to "Apple TV+",
        "com.tcl.tv" to "Live TV and HDMI inputs",
        "settings" to "Network, display, sound and more",
    )

    /** Official channels' long-form uploads ("UULF…" playlists = no Shorts) used as Apple TV–style previews. */
    private val previews = mapOf(
        "com.netflix.ninja" to "UULFWOA1ZGywLbqmigxE4Qlvuw",
        "com.amazon.amazonvideo.livingroom" to "UULFQJWtTnAHhEG5w4uN0udnUQ",
        "com.google.android.youtube.tv" to "UULFBR8-60-B28hp2BmDPdntcQ",
        "com.apple.atve.androidtv.appletv" to "UULF1Myj674wRVXB9I4c6Hm5zA",
        "com.spotify.tv.android" to "UULFRMqQWxCWE0VMvtUElm-rEA",
    )
    private lateinit var preview: WebView
    private var previewFor: String? = null
    private val startPreview = Runnable { loadPreview() }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var hero: ImageView
    private lateinit var rootView: FrameLayout
    private var previewHost: FrameLayout? = null
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var clock: TextView
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var heroBlock: LinearLayout
    private var firstTile: View? = null
    private var heroPkg: String? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density

    // ---------- lifecycle ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        setContentView(buildUi())
        try {
            val s = Intent(this, HomeWatchService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(s) else startService(s)
        } catch (_: Exception) {}
        AirPlayService.start(this)
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(pkgReceiver, f)
        loadApps()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        val host = previewHost ?: return
        if (host.parent != null) return
        val lp = android.view.WindowManager.LayoutParams(
            android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT,
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            android.graphics.PixelFormat.OPAQUE).apply { token = window.decorView.windowToken; title = "TrailerPreview" }
        try { windowManager.addView(host, lp) } catch (e: Exception) { android.util.Log.w("Home", "preview window", e) }
    }

    override fun onDestroy() {
        previewHost?.let { if (it.parent != null) try { windowManager.removeViewImmediate(it) } catch (_: Exception) {} }
        super.onDestroy()
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
    }

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { handler.post { loadApps() } }
    }

    override fun onResume() {
        super.onResume(); tick()
        heroPkg?.let { if (previews.containsKey(it)) { handler.removeCallbacks(startPreview); handler.postDelayed(startPreview, 2500) } }
    }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tickRunnable); stopPreview() }

    // ---------- Apple TV–style trailer previews ----------

    inner class PreviewBridge {
        @JavascriptInterface fun playing() { runOnUiThread {
            // once the trailer covers the screen, stop drawing the still image underneath (less GPU work per frame)
            if (previewFor == null) return@runOnUiThread
            rootView.setBackgroundColor(Color.TRANSPARENT)
            hero.animate().alpha(0f).setDuration(700).withEndAction { if (previewFor != null) hero.visibility = View.INVISIBLE }.start()
        } }
        @JavascriptInterface fun failed(code: Int) { runOnUiThread { stopPreview() } }
    }

    private fun stopPreview() {
        handler.removeCallbacks(startPreview)
        previewFor = null
        hero.animate().cancel(); hero.alpha = 1f
        hero.visibility = View.VISIBLE
        rootView.setBackgroundColor(Color.BLACK)
        preview.loadUrl("about:blank")
    }

    private fun loadPreview() {
        val pkg = heroPkg ?: return
        val list = previews[pkg] ?: return
        if (previewFor == pkg) return
        previewFor = pkg
        val start = (0..7).random()
        val html = """
            <html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>html,body{margin:0;background:transparent;overflow:hidden}
            #p,iframe{position:fixed;top:-12vh;left:-12vw;width:124vw;height:124vh;border:0;pointer-events:none}</style></head>
            <body><div id="p"></div>
            <script src="https://www.youtube.com/iframe_api"></script>
            <script>
            function onYouTubeIframeAPIReady(){
              new YT.Player('p',{playerVars:{listType:'playlist',list:'$list',index:$start,autoplay:1,mute:1,controls:0,
                disablekb:1,fs:0,iv_load_policy:3,modestbranding:1,playsinline:1,rel:0,cc_load_policy:0},
                events:{
                  onReady:function(e){e.target.mute();e.target.setLoop(true);e.target.playVideoAt($start);},
                  onStateChange:function(e){if(e.data==1)Android.playing();},
                  onError:function(e){Android.failed(e.data);}
                }});
            }
            </script></body></html>
        """.trimIndent()
        preview.loadDataWithBaseURL("https://continuum.local/", html, "text/html", "utf-8", null)
    }

    private val tickRunnable = Runnable { tick() }
    private fun tick() {
        clock.text = SimpleDateFormat("h:mm", Locale.getDefault()).format(Date())
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 10_000)
    }

    /** Pressing Home while already home: jump back to the top shelf. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        scroll.smoothScrollTo(0, 0)
        firstTile?.requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Home screen never exits; Back returns to the dock.
        scroll.smoothScrollTo(0, 0)
        firstTile?.requestFocus()
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        rootView = root

        hero = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY }
        root.addView(hero, FrameLayout.LayoutParams(-1, -1))
        preview = WebView(this).apply {
            isFocusable = false; isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(PreviewBridge(), "Android")
        }
        // Composite the trailer separately to avoid redrawing the launcher.
        previewHost = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(preview, FrameLayout.LayoutParams(1280, 720).apply { gravity = Gravity.TOP or Gravity.START })
            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                preview.pivotX = 0f; preview.pivotY = 0f
                preview.scaleX = (r - l) / 1280f; preview.scaleY = (b - t) / 720f
            }
        }
        // one combined dimming layer (top/bottom + left edge) instead of two full-screen layers
        root.addView(View(this).apply {
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x55000000, 0x00000000, 0xB0000000.toInt(), 0xF0000000.toInt())),
                GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x99000000.toInt(), 0x00000000))))
        }, FrameLayout.LayoutParams(-1, -1))

        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isSmoothScrollingEnabled = true
            clipChildren = false; clipToPadding = false
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), 0, dp(48), dp(80))
            clipChildren = false; clipToPadding = false
        }
        heroBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM
            setPadding(dp(14), 0, 0, dp(24))
        }
        title = TextView(this).apply {
            textSize = 52f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setShadowLayer(dpf(14f), 0f, dpf(2f), 0x99000000.toInt())
        }
        subtitle = TextView(this).apply {
            textSize = 17f; setTextColor(0xD9FFFFFF.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setShadowLayer(dpf(8f), 0f, dpf(1f), 0x99000000.toInt())
        }
        heroBlock.addView(title); heroBlock.addView(subtitle)
        content.addView(heroBlock, LinearLayout.LayoutParams(-1, dp(310)))
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        scroll.viewTreeObserver.addOnScrollChangedListener {
            val y = scroll.scrollY.toFloat()
            hero.alpha = 1f - (y / dpf(300f)).coerceIn(0f, 0.7f)
            heroBlock.alpha = 1f - (y / dpf(120f)).coerceIn(0f, 1f)
        }

        clock = TextView(this).apply {
            textSize = 24f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setShadowLayer(dpf(8f), 0f, dpf(1f), 0x99000000.toInt())
        }
        root.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(26), dp(52), 0) })
        root.addView(TextView(this).apply {
            text = AirPlayService.tvName(this@MainActivity)
            textSize = 13f; setTextColor(0x99FFFFFF.toInt())
            setShadowLayer(dpf(6f), 0f, dpf(1f), 0x99000000.toInt())
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(62), dp(52), 0) })
        return root
    }

    private fun loadApps() {
        val pm = packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val apps = pm.queryIntentActivities(query, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { ri ->
                val cn = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
                val banner = try { pm.getActivityBanner(cn) ?: pm.getApplicationBanner(cn.packageName) } catch (_: Exception) { null }
                App(
                    ri.loadLabel(pm).toString(), cn.packageName,
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setComponent(cn)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                    banner, ri.loadIcon(pm)
                )
            }
            .distinctBy { it.pkg }

        val dock = favourites.mapNotNull { f -> apps.find { it.pkg == f } }.ifEmpty { apps.take(5) }
        val rest = apps.filter { a -> dock.none { it.pkg == a.pkg } }.sortedBy { it.label.lowercase() } + settingsApp()

        while (content.childCount > 1) content.removeViewAt(1)

        val tray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply { cornerRadius = dpf(28f); setColor(0x38FFFFFF) }
            clipChildren = false; clipToPadding = false
        }
        dock.forEach { tray.addView(tile(it, inDock = true)) }
        content.addView(tray, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })

        rest.chunked(5).forEach { rowApps ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(30), dp(16), 0)
                clipChildren = false; clipToPadding = false
            }
            rowApps.forEach { row.addView(tile(it, inDock = false)) }
            content.addView(row, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }

        firstTile = tray.getChildAt(0)
        val focused = currentFocus
        if (focused == null || !focused.isAttachedToWindow) firstTile?.post { firstTile?.requestFocus() }
        if (heroPkg == null) dock.firstOrNull()?.let { showHero(it) }
    }

    private fun settingsApp() = App(
        "Settings", "settings",
        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        null, getDrawable(R.drawable.ic_settings_gear)
    )

    private fun tile(a: App, inDock: Boolean): View {
        val radius = dpf(14f)
        val f = FrameLayout(this).apply {
            isFocusable = true; isClickable = true
            background = GradientDrawable().apply { cornerRadius = radius; setColor(0xFF2A2A30.toInt()) }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, radius) }
            }
            clipToOutline = true
        }
        if (a.banner != null) {
            f.addView(ImageView(this).apply { setImageDrawable(a.banner); scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1))
        } else {
            val isSettings = a.pkg == "settings"
            if (isSettings) f.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF8E8E96.toInt(), 0xFF5B5B63.toInt())).apply { cornerRadius = radius }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            col.addView(ImageView(this).apply {
                setImageDrawable(a.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (isSettings) { elevation = dpf(2f) }
            }, LinearLayout.LayoutParams(dp(if (isSettings) 34 else 40), dp(if (isSettings) 34 else 40)))
            col.addView(TextView(this).apply {
                text = a.label; textSize = 12f; setTextColor(Color.WHITE)
                if (isSettings) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER; maxLines = 1; setPadding(dp(6), dp(4), dp(6), 0)
            })
            f.addView(col, FrameLayout.LayoutParams(-1, -1))
        }
        f.setOnClickListener { open(a.launch) }
        f.setOnFocusChangeListener { v, has ->
            v.animate().scaleX(if (has) 1.12f else 1f).scaleY(if (has) 1.12f else 1f)
                .translationZ(if (has) dpf(18f) else 0f).setDuration(170).start()
            if (has) {
                showHero(a)
                if (inDock) scroll.smoothScrollTo(0, 0)
                else (v.parent as? View)?.let { row -> scroll.post { scroll.smoothScrollTo(0, row.top - dp(60)) } }
            }
        }
        f.layoutParams = LinearLayout.LayoutParams(dp(144), dp(81)).apply { setMargins(dp(10), 0, dp(10), 0) }
        return f
    }

    /** Top shelf: a deep, colour-rich backdrop built from the focused app's brand colour. */
    private fun showHero(a: App) {
        if (heroPkg == a.pkg) return
        heroPkg = a.pkg
        stopPreview()
        if (previews.containsKey(a.pkg)) handler.postDelayed(startPreview, 2500)
        title.text = a.label
        subtitle.text = subtitles[a.pkg] ?: "Press OK to open"
        val accent = accentColor(a)
        val w = resources.displayMetrics.widthPixels; val h = resources.displayMetrics.heightPixels
        val bmp = Bitmap.createBitmap(w / 2, h / 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val dark = blend(accent, Color.BLACK, 0.78f)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(),
            intArrayOf(0xFF07070A.toInt(), 0xFF0B0B0F.toInt(), dark), floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), paint)
        // big soft glow, top-right — like the light behind Apple TV artwork
        val gx = bmp.width * 0.78f; val gy = bmp.height * 0.12f; val gr = bmp.width * 0.62f
        paint.shader = android.graphics.RadialGradient(gx, gy, gr,
            intArrayOf(withAlpha(accent, 0.85f), withAlpha(accent, 0.35f), 0x00000000), floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(gx, gy, gr, paint)
        // second, subtler glow lower-left for depth
        val hx = bmp.width * 0.18f; val hy = bmp.height * 0.95f; val hr = bmp.width * 0.45f
        paint.shader = android.graphics.RadialGradient(hx, hy, hr,
            intArrayOf(withAlpha(accent, 0.22f), 0x00000000), null, android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(hx, hy, hr, paint)
        val next = BitmapDrawable(resources, bmp)
        val prev = hero.drawable?.let { (it as? TransitionDrawable)?.getDrawable(1) ?: it }
        if (prev != null) {
            val t = TransitionDrawable(arrayOf(prev, next)).apply { isCrossFadeEnabled = true }
            hero.setImageDrawable(t); t.startTransition(420)
        } else hero.setImageDrawable(next)
    }

    private val knownAccents = mapOf(
        "com.netflix.ninja" to 0xFFE50914.toInt(),
        "com.google.android.youtube.tv" to 0xFFFF2A2A.toInt(),
        "com.amazon.amazonvideo.livingroom" to 0xFF1A98FF.toInt(),
        "com.spotify.tv.android" to 0xFF1ED760.toInt(),
        "com.apple.atve.androidtv.appletv" to 0xFF8E8E9A.toInt(),
        "settings" to 0xFF6E7BFF.toInt(),
    )

    /** Most saturated common colour in the app's banner/icon (ignores white/black/grey). */
    private fun accentColor(a: App): Int {
        knownAccents[a.pkg]?.let { return it }
        val d = (a.banner ?: a.icon)?.constantState?.newDrawable()?.mutate() ?: return 0xFF5A5A70.toInt()
        val b = Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 48, 27); d.draw(Canvas(b))
        val buckets = HashMap<Int, IntArray>()
        val hsv = FloatArray(3)
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val p = b.getPixel(x, y)
            if (Color.alpha(p) < 200) continue
            Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.35f || hsv[2] < 0.25f) continue
            val key = (hsv[0] / 20f).toInt()
            val acc = buckets.getOrPut(key) { IntArray(4) }
            acc[0]++; acc[1] += Color.red(p); acc[2] += Color.green(p); acc[3] += Color.blue(p)
        }
        val best = buckets.values.maxByOrNull { it[0] } ?: return 0xFF5A5A70.toInt()
        return Color.rgb(best[1] / best[0], best[2] / best[0], best[3] / best[0])
    }

    private fun blend(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
        (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
        (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt())

    private fun withAlpha(c: Int, a: Float) = Color.argb((a * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun open(i: Intent) {
        try { startActivity(i) } catch (e: Exception) { Toast.makeText(this, "Can't open that app", Toast.LENGTH_SHORT).show() }
    }
}
