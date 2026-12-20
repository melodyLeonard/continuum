package app.continuum.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Full-screen AirPlay mirror. The decoded video is drawn with OpenGL instead of the TV's video plane:
 * the video plane applies the TV's movie picture processing (extra contrast, saturation, noise filters)
 * and mis-reads the Mac's full-range colour. Here we control the colour conversion exactly.
 * Press OK on the remote to cycle colour modes if something looks off; the choice is remembered.
 */
class MirrorActivity : Activity() {
    private lateinit var gl: GLSurfaceView
    private lateinit var root: FrameLayout
    private lateinit var label: TextView
    private var renderer: Renderer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true); setTurnScreenOn(true)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        gl = GLSurfaceView(this)
        gl.setEGLContextClientVersion(2)
        val r = Renderer(gl, colorMode())
        renderer = r
        gl.setRenderer(r)
        gl.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        root.addView(gl, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        label = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 22f; setPadding(36, 18, 36, 18)
            setBackgroundColor(0x99000000.toInt()); visibility = View.GONE
        }
        root.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 60 })
        setContentView(root)
        Mirror.onClose = { runOnUiThread { finish() } }
        Mirror.onSize = { w, h -> runOnUiThread { fit(w, h) } }
        root.post { fit(Mirror.videoWidth, Mirror.videoHeight) }
    }

    private fun prefs() = getSharedPreferences("airplay", 0)
    private fun colorMode() = prefs().getInt("mirrorColor", 1)

    /** Letterbox to the sender's aspect ratio (Mac 16:10, iPhone portrait, etc.). */
    private fun fit(w: Int, h: Int) {
        val W = root.width.toFloat(); val H = root.height.toFloat()
        if (W <= 0 || H <= 0 || w <= 0 || h <= 0) return
        val scale = minOf(W / w, H / h)
        gl.layoutParams = FrameLayout.LayoutParams((w * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
    }

    override fun onResume() { super.onResume(); gl.onResume(); Mirror.activityVisible = true }
    override fun onPause() { Mirror.activityVisible = false; gl.onPause(); Mirror.video.detach(); super.onPause() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> { Mirror.dismissed = true; finish(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                val m = (colorMode() + 1) % MODES.size
                prefs().edit().putInt("mirrorColor", m).apply()
                renderer?.mode = m; gl.requestRender()
                label.text = "Colour: ${MODES[m]}"; label.visibility = View.VISIBLE
                label.removeCallbacks(hide); label.postDelayed(hide, 2500)
                Log.i("AirPlay", "mirror colour mode -> $m (${MODES[m]})")
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
    private val hide = Runnable { label.visibility = View.GONE }

    override fun onDestroy() {
        Mirror.onClose = null; Mirror.onSize = null
        super.onDestroy()
    }

    companion object {
        // How the GPU converted the decoder's YUV to RGB (we undo that, then apply the correct Mac conversion: BT.709, full range).
        val MODES = arrayOf("Original", "Mac colour (A)", "Mac colour (B)", "Mac colour (C)")
        // per mode: driver Kr, Kb, driver assumed limited range (1) or full (0)
        private val DRV = arrayOf(
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(0.299f, 0.114f, 1f),   // A: GPU used BT.601 limited
            floatArrayOf(0.2126f, 0.0722f, 1f), // B: GPU used BT.709 limited
            floatArrayOf(0.299f, 0.114f, 0f))   // C: GPU used BT.601 full
    }

    private class Renderer(val view: GLSurfaceView, @Volatile var mode: Int) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {
        private var tex = 0; private var prog = 0
        private var st: SurfaceTexture? = null; private var surface: Surface? = null
        private val mtx = FloatArray(16)
        private val quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0)
        }

        override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            prog = program(VS, FS)
            val s = SurfaceTexture(tex).also { it.setOnFrameAvailableListener(this) }
            st = s; surface = Surface(s)
            view.post { surface?.let { Mirror.video.attach(it) } }
        }

        override fun onSurfaceChanged(g: GL10?, w: Int, h: Int) { GLES20.glViewport(0, 0, w, h) }

        override fun onDrawFrame(g: GL10?) {
            val s = st ?: return
            s.updateTexImage(); s.getTransformMatrix(mtx)
            GLES20.glUseProgram(prog)
            val pos = GLES20.glGetAttribLocation(prog, "aPos"); val uv = GLES20.glGetAttribLocation(prog, "aUv")
            quad.position(0); GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(pos)
            quad.position(2); GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(uv)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMtx"), 1, false, mtx, 0)
            val d = DRV[mode.coerceIn(0, DRV.size - 1)]
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uOn"), if (mode == 0) 0f else 1f)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uDrv"), d[0], d[1], d[2])
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        override fun onFrameAvailable(s: SurfaceTexture?) { view.requestRender() }

        private fun program(vs: String, fs: String): Int {
            fun sh(type: Int, src: String) = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
                val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) Log.e("AirPlay", "shader: " + GLES20.glGetShaderInfoLog(it))
            }
            return GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, sh(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(it, sh(GLES20.GL_FRAGMENT_SHADER, fs))
                GLES20.glLinkProgram(it)
            }
        }

        companion object {
            const val VS = """
                attribute vec2 aPos; attribute vec2 aUv; uniform mat4 uMtx; varying vec2 vUv;
                void main() { gl_Position = vec4(aPos, 0.0, 1.0); vUv = (uMtx * vec4(aUv, 0.0, 1.0)).xy; }"""
            const val FS = """
                #extension GL_OES_EGL_image_external : require
                precision highp float;
                uniform samplerExternalOES uTex; uniform float uOn; uniform vec3 uDrv; varying vec2 vUv;
                void main() {
                    vec3 c = texture2D(uTex, vUv).rgb;
                    if (uOn > 0.5) {
                        float kr = uDrv.x, kb = uDrv.y;
                        float Y = kr * c.r + (1.0 - kr - kb) * c.g + kb * c.b;
                        float Pb = (c.b - Y) / (2.0 * (1.0 - kb));
                        float Pr = (c.r - Y) / (2.0 * (1.0 - kr));
                        if (uDrv.z > 0.5) { Y = Y * 219.0 / 255.0 + 16.0 / 255.0; Pb *= 224.0 / 255.0; Pr *= 224.0 / 255.0; }
                        float R = Y + 1.5748 * Pr;
                        float B = Y + 1.8556 * Pb;
                        float G = (Y - 0.2126 * R - 0.0722 * B) / 0.7152;
                        c = clamp(vec3(R, G, B), 0.0, 1.0);
                    }
                    gl_FragColor = vec4(c, 1.0);
                }"""
        }
    }
}
