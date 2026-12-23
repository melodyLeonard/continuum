package app.continuum.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.random.Random

/** JNI entry points into the UxPlay protocol core (libairplay.so). */
object AirPlayNative {
    init { System.loadLibrary("airplay") }
    @JvmStatic external fun start(sink: Any, name: String, hw: ByteArray, keyfile: String, width: Int, height: Int, fps: Int, logLevel: Int): Int
    @JvmStatic external fun stop()
    @JvmStatic external fun txt(which: Int): Array<String>?
}

/** Shared state between the service (network threads) and the mirror screen. */
object Mirror {
    @Volatile var connected = false
    @Volatile var videoWidth = 1920
    @Volatile var videoHeight = 1080
    @Volatile var activityVisible = false   // mirror screen is resumed (in front)
    @Volatile var dismissed = false         // user pressed Back during this session
    @Volatile var lastLaunch = 0L
    var onClose: (() -> Unit)? = null
    var onSize: ((Int, Int) -> Unit)? = null
    val video = VideoPipe()
    val audio = AudioPipe()
}

/**
 * H.264 Annex-B → MediaCodec → Surface.
 * Never drops a frame silently: H.264 frames reference earlier ones, so a single lost frame smears the
 * picture until the next keyframe. If we ever fall far behind, we discard up to the next keyframe instead.
 */
class VideoPipe {
    private val queue = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
    @Volatile private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private var ptsUs = 0L

    // Everything needed to rebuild the current picture from scratch: the latest SPS/PPS, the latest IDR
    // frame and every frame after it. macOS sends IDR frames very rarely for screen content, so if the
    // decoder ever starts without these, it shows garbage (blue screen + menu-bar blocks) until the next one.
    private val lock = Object()
    private var config: ByteArray? = null
    private val gop = ArrayList<ByteArray>()
    private var gopBytes = 0L
    private var frames = 0L; private var idrs = 0L

    private fun nalTypes(b: ByteArray): Set<Int> {
        val t = HashSet<Int>(); var i = 0
        while (i + 3 < b.size) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 &&
                (b[i + 2].toInt() == 1 || (b[i + 2].toInt() == 0 && i + 4 < b.size && b[i + 3].toInt() == 1))) {
                val h = if (b[i + 2].toInt() == 1) i + 3 else i + 4
                if (h < b.size) t += (b[h].toInt() and 0x1f)
                i = h
            } else i++
        }
        return t
    }

    fun push(frame: ByteArray) {
        val t = nalTypes(frame)
        frames++
        synchronized(lock) {
            if (7 in t) config = frame                     // SPS/PPS (may or may not carry the IDR too)
            if (5 in t) {                                  // new IDR: the picture can be rebuilt from here
                idrs++; gop.clear(); gopBytes = 0
                if (idrs <= 3 || idrs % 50 == 0L) Log.i("AirPlay", "IDR #$idrs after $frames frames (${frame.size} B, nals=$t)")
            }
            if ((5 in t || gop.isNotEmpty()) && gopBytes < 64L * 1024 * 1024) { gop.add(frame); gopBytes += frame.size }
        }
        // If we fall far behind (decoder stalled), start over from the last IDR — but only if that's cheap;
        // otherwise keep going: frames are decoded without being drawn until we catch up (see drain()).
        if (queue.size > 600 && gop.size < 240) {
            Log.w("AirPlay", "video far behind (${queue.size} queued) — restarting from last IDR")
            queue.clear(); replayInto(queue); return
        }
        queue.offer(frame)
    }

    private fun replayInto(q: java.util.concurrent.BlockingQueue<ByteArray>) {
        synchronized(lock) {
            val first = gop.firstOrNull()
            if (config != null && (first == null || 7 !in nalTypes(first))) q.offer(config!!)
            gop.forEach { q.offer(it) }
        }
    }

    @Synchronized fun attach(s: Surface) {
        detach()
        surface = s
        queue.clear()
        replayInto(queue)                                  // rebuild the current screen right away
        running = true
        thread = Thread({ loop() }, "airplay-video").also { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    @Synchronized fun detach() {
        running = false
        thread?.interrupt(); thread?.join(500); thread = null
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null; surface = null
    }

    fun reset() { queue.clear(); synchronized(lock) { config = null; gop.clear(); gopBytes = 0 }; frames = 0; idrs = 0 }

    private var rendered = 0L
    private fun drain(c: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val out = c.dequeueOutputBuffer(info, 0)
            if (out >= 0) { c.releaseOutputBuffer(out, queue.size < 3); rendered++;   // skip drawing stale frames while catching up
 if (rendered == 1L || rendered % 600 == 0L) Log.i("AirPlay", "rendered $rendered frames") }
            else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) Log.i("AirPlay", "decoder output ${c.outputFormat}")
            else break
        }
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        var haveConfig = false; var haveIdr = false
        try {
            while (running) {
                val frame = queue.poll(10, TimeUnit.MILLISECONDS)
                var c = codec
                if (frame == null) { if (c != null) drain(c, info); continue }
                val t = nalTypes(frame)
                if (7 in t) haveConfig = true
                if (!haveConfig) continue                  // decoder can't start without SPS/PPS
                if (5 in t) haveIdr = true
                if (!haveIdr && 7 !in t) continue          // skip P-frames until the first IDR
                if (c == null) {
                    val s = surface ?: continue
                    val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080)
                    fmt.setInteger(MediaFormat.KEY_MAX_WIDTH, 3840); fmt.setInteger(MediaFormat.KEY_MAX_HEIGHT, 2160)
                    fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)
                    // Mac screen content is SDR Rec.709 — say so, or the TV treats it as wide-gamut and over-saturates (red cast).
                    fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                    fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    if (Build.VERSION.SDK_INT >= 30) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    fmt.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    c.configure(fmt, s, null, 0)
                    c.start()
                    codec = c
                    Log.i("AirPlay", "video decoder started (${c.name})")
                }
                var idx = -1
                while (running && idx < 0) {
                    idx = c.dequeueInputBuffer(5_000)
                    if (idx < 0) drain(c, info)
                }
                if (idx < 0) break
                val buf: ByteBuffer = c.getInputBuffer(idx)!!
                buf.clear()
                if (frame.size > buf.capacity()) { c.queueInputBuffer(idx, 0, 0, ptsUs, 0); continue }
                buf.put(frame)
                ptsUs += 16_666
                c.queueInputBuffer(idx, 0, frame.size, ptsUs, 0)
                drain(c, info)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.e("AirPlay", "video decoder error", e)
        }
    }
}

/** AAC-ELD / AAC-LC via MediaCodec, ALAC (lossless music) via the built-in software decoder → AudioTrack. */
class AudioPipe {
    private val queue = ArrayBlockingQueue<ByteArray>(200)
    private var codec: MediaCodec? = null
    private var alac = 0L
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var gain = 1f

    @Synchronized fun configure(ct: Int) {
        stop()
        if (ct == 2) {
            // ALAC: 44.1 kHz / 16-bit / stereo, 352 samples per packet (AirPlay's fixed music format)
            alac = Alac.open(hex("00000024616c616300000000000001600010280a0e0200ff00000000000000000000ac44"))
            if (alac == 0L) return
        } else {
            val fmt: MediaFormat = when (ct) {
                8 -> aac(39, byteArrayOf(0xF8.toByte(), 0xE8.toByte(), 0x50, 0x00))   // AAC-ELD 44.1k stereo, 480 spf
                4 -> aac(2, byteArrayOf(0x12, 0x10))                                   // AAC-LC 44.1k stereo
                else -> return
            }
            val name = MediaCodecList(MediaCodecList.ALL_CODECS).findDecoderForFormat(fmt)
            if (name == null) { Log.w("AirPlay", "no decoder for audio type $ct"); return }
            val c = MediaCodec.createByCodecName(name)
            c.configure(fmt, null, null, 0); c.start()
            codec = c
        }
        val min = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(44100).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(min * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().also { it.setVolume(gain); it.play() }
        running = true
        thread = Thread({ if (alac != 0L) alacLoop() else loop() }, "airplay-audio").also { it.start() }
    }

    private fun aac(profile: Int, csd: ByteArray) =
        MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, profile)
            setByteBuffer("csd-0", ByteBuffer.wrap(csd))
        }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun push(data: ByteArray) { if (running && !queue.offer(data)) queue.clear() }

    /** AirPlay volume: -30..0 dB, -144 = mute. */
    fun volume(db: Float) {
        gain = if (db <= -144f) 0f else 10f.pow((db.coerceIn(-30f, 0f)) / 20f)
        track?.setVolume(gain)
    }

    @Synchronized fun stop() {
        running = false
        thread?.interrupt(); thread?.join(300); thread = null
        try { codec?.stop(); codec?.release() } catch (_: Exception) {}
        if (alac != 0L) { Alac.close(alac); alac = 0L }
        try { track?.stop(); track?.release() } catch (_: Exception) {}
        codec = null; track = null; queue.clear()
    }

    private fun alacLoop() {
        val t = track ?: return; val h = alac
        val pcm = ShortArray(4096 * 2)
        try {
            while (running) {
                val data = queue.poll(20, TimeUnit.MILLISECONDS) ?: continue
                val n = Alac.decode(h, data, data.size, pcm)
                if (n > 0) t.write(pcm, 0, n)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) { Log.e("AirPlay", "ALAC decoder error", e) }
    }

    private fun loop() {
        val c = codec ?: return; val t = track ?: return
        val info = MediaCodec.BufferInfo()
        var pcm = ByteArray(8192)
        try {
            while (running) {
                val data = queue.poll(20, TimeUnit.MILLISECONDS)
                if (data != null) {
                    val idx = c.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val b = c.getInputBuffer(idx)!!; b.clear(); b.put(data)
                        c.queueInputBuffer(idx, 0, data.size, System.nanoTime() / 1000, 0)
                    }
                }
                while (true) {
                    val out = c.dequeueOutputBuffer(info, 0)
                    if (out < 0) break
                    val ob = c.getOutputBuffer(out)!!
                    if (pcm.size < info.size) pcm = ByteArray(info.size)
                    ob.position(info.offset); ob.get(pcm, 0, info.size)
                    t.write(pcm, 0, info.size)
                    c.releaseOutputBuffer(out, false)
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) { Log.e("AirPlay", "audio decoder error", e) }
    }
}

/** Foreground service that keeps the TV discoverable in AirPlay / Screen Mirroring at all times. */
class AirPlayService : Service() {
    private var multicast: WifiManager.MulticastLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var port = -1
    private val nsdListeners = mutableListOf<NsdManager.RegistrationListener>()

    companion object {
        fun start(c: Context) {
            val i = Intent(c, AirPlayService::class.java)
            try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) } catch (_: Exception) {}
        }
        fun tvName(c: Context): String = c.getSharedPreferences("airplay", 0).getString("name", null)
            ?: android.provider.Settings.Global.getString(c.contentResolver, "device_name")?.takeIf { it.isNotBlank() }
            ?: "Living Room TV"
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("airplay", "AirPlay", NotificationManager.IMPORTANCE_MIN))
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "airplay") else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle("AirPlay ready").setSmallIcon(android.R.drawable.ic_menu_slideshow).build()
        startForeground(2, n)

        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicast = wm.createMulticastLock("airplay-mdns").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "airplay").apply { setReferenceCounted(false); acquire() }

        val prefs = getSharedPreferences("airplay", 0)
        val hwHex = prefs.getString("hw", null) ?: Random.nextBytes(6).also { it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() }
            .joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("hw", it).apply() }
        val hw = ByteArray(6) { hwHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        Thread {
            // "Retina" option: advertise a 4K display so Macs offer HiDPI modes (text rendered at 2x, then scaled
            // down: noticeably crisper). Turn on with:  adb shell settings put global continuum_display 4k
            val uhd = android.provider.Settings.Global.getString(contentResolver, "continuum_display") == "4k"
            val (w, h) = if (uhd) 3840 to 2160 else 1920 to 1080
            port = AirPlayNative.start(this, tvName(this), hw, "${filesDir}/airplay.pem", w, h, if (uhd) 30 else 60,
                // detailed protocol log for troubleshooting:  adb shell settings put global continuum_debug 1
                if (android.provider.Settings.Global.getString(contentResolver, "continuum_debug") == "1") 7 else 6)
            Log.i("AirPlay", "receiver started on port $port")
            if (port > 0) {
                val hex = hw.joinToString("") { "%02X".format(it) }
                advertise("_raop._tcp", "$hex@${tvName(this)}", 0)
                advertise("_airplay._tcp", tvName(this), 1)
            }
        }.start()
    }

    /** Publish via Android's system mDNS so Macs, iPhones and iPads see the TV in Screen Mirroring / AirPlay. */
    private fun advertise(type: String, name: String, which: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = name; serviceType = type; setPort(this@AirPlayService.port)
            AirPlayNative.txt(which)?.forEach { kv ->
                val eq = kv.indexOf('=')
                if (eq > 0) setAttribute(kv.substring(0, eq), kv.substring(eq + 1)) else if (kv.isNotEmpty()) setAttribute(kv, "")
            }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) { Log.i("AirPlay", "advertised ${s.serviceName} $type") }
            override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) { Log.e("AirPlay", "advertise $type failed $e") }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
        }
        nsdListeners += l
        getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    // ---- callbacks from native (called on UxPlay's network threads) ----
    fun onConnectionOpen() {
        Log.i("AirPlay", "client connected"); Mirror.connected = true; Mirror.dismissed = false
        android.os.Handler(mainLooper).post { AmbientDream.current?.finish() }   // wake from screensaver like Apple TV
    }
    fun onConnectionClosed() {
        Log.i("AirPlay", "client disconnected")
        Mirror.connected = false
        Mirror.audio.stop(); Mirror.video.reset()
        Mirror.onClose?.invoke()
    }
    fun onVideoSize(w: Int, h: Int) { if (w > 0 && h > 0) { Mirror.videoWidth = w; Mirror.videoHeight = h; Mirror.onSize?.invoke(w, h) } }
    fun onVideo(data: ByteArray, pts: Long, h265: Boolean) {
        Mirror.video.push(data)
        val now = System.currentTimeMillis()
        if (!Mirror.activityVisible && !Mirror.dismissed && now - Mirror.lastLaunch > 1500) {
            Mirror.lastLaunch = now
            android.os.Handler(mainLooper).post { AmbientDream.current?.finish() }
            startActivity(Intent(this, MirrorActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }
    fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) { Log.i("AirPlay", "audio ct=$ct spf=$spf"); Mirror.audio.configure(ct) }
    fun onAudio(data: ByteArray, ct: Int) { Mirror.audio.push(data) }
    fun onVolume(db: Float) { Mirror.audio.volume(db) }

    // ---- AirPlay video (an app sends a stream URL; the TV plays it itself) ----
    fun onVideoPlay(url: String, startSec: Float) {
        AirVideo.url = url; AirVideo.startAt = startSec; AirVideo.ended = false
        AirVideo.duration = 0.0; AirVideo.position = startSec.toDouble(); AirVideo.rate = 1f
        android.os.Handler(mainLooper).post {
            AmbientDream.current?.finish()
            startActivity(Intent(this, VideoPlayerActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
    fun onVideoScrub(sec: Float) { AirVideo.activity?.seek(sec) }
    fun onVideoRate(rate: Float) { AirVideo.activity?.setRate(rate) }
    fun onVideoStop() { AirVideo.activity?.stop() }
    fun playbackInfo(): DoubleArray = AirVideo.info()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onDestroy() {
        val nsd = getSystemService(NsdManager::class.java)
        nsdListeners.forEach { try { nsd.unregisterService(it) } catch (_: Exception) {} }
        AirPlayNative.stop(); Mirror.audio.stop()
        multicast?.release(); wifi?.release()
        super.onDestroy()
    }
    override fun onBind(i: Intent?): IBinder? = null
}
