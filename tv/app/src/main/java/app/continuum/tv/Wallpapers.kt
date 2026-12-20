package app.continuum.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Screensaver videos.
 *
 * Any .mp4 in the app's external files folder `wallpapers/` is used (that's where the installer puts
 * 4K originals: /sdcard/Android/data/app.continuum.tv/files/wallpapers). If there are none, the app
 * downloads a starter set once, on unmetered Wi-Fi, from Pixabay (free-to-use licence).
 */
object Wallpapers {
    private const val CDN = "https://cdn.pixabay.com/video/"

    /** Starter set: name to Pixabay CDN path. */
    val starter = listOf(
        "Rainy night, anime room" to "2025/10/15/310025_large.mp4",
        "Cabin fireplace in the rain" to "2025/12/30/324976_large.mp4",
        "Lo-fi cat asleep" to "2025/10/27/312345_large.mp4",
        "Koi pond" to "2024/10/27/238415_large.mp4",
        "Coral reef aquarium" to "2023/03/21/155546-810170148_large.mp4",
        "Chameleon close-up" to "2024/09/24/233037_large.mp4",
        "Glowing jellyfish" to "2024/05/25/213616_large.mp4",
        "Mountain lake reflection" to "2024/03/12/203872-922675721_large.mp4",
        "Snowy night by the fire" to "2025/10/20/310985_large.mp4",
        "Japanese garden in the rain" to "2024/03/22/205231-926528113_large.mp4",
        "Lo-fi study desk" to "2026/09/29/379718_large.mp4",
        "Library desk lamp" to "2026/07/13/363706_large.mp4",
    )

    fun dir(c: Context): File = File(c.getExternalFilesDir(null) ?: c.filesDir, "wallpapers").apply { mkdirs() }

    fun local(c: Context): List<File> =
        dir(c).listFiles { f -> f.isFile && f.name.endsWith(".mp4", true) && f.length() > 100_000 }?.sortedBy { it.name } ?: emptyList()

    @Volatile private var running = false

    /** Download the starter set in the background if no wallpapers are installed yet. */
    fun ensureStarter(c: Context) {
        if (running || local(c).isNotEmpty()) return
        running = true
        Thread({
            try {
                for ((name, path) in starter) {
                    if (!unmetered(c)) { Log.i("Wallpaper", "waiting for Wi-Fi"); break }
                    val out = File(dir(c), path.substringAfterLast('/'))
                    if (out.exists()) continue
                    val part = File(out.path + ".part")
                    try {
                        val conn = URL(CDN + path).openConnection() as HttpURLConnection
                        conn.connectTimeout = 15_000; conn.readTimeout = 30_000
                        conn.inputStream.use { inp -> part.outputStream().use { inp.copyTo(it, 1 shl 16) } }
                        part.renameTo(out)
                        Log.i("Wallpaper", "downloaded $name (${out.length() / 1_000_000} MB)")
                    } catch (e: Exception) { part.delete(); Log.w("Wallpaper", "download failed for $name: $e") }
                }
            } finally { running = false }
        }, "wallpaper-download").start()
    }

    private fun unmetered(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
