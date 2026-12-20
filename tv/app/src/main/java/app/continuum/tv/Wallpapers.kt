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

    /** Starter set (all 3840×2160 originals): name to Pixabay CDN path. */
    val starter = listOf(
        "Cozy bedroom, fireplace and rainy forest" to "2025/03/04/262372.mp4",
        "Living room fireplace in the rain" to "2024/03/16/204344-923979966.mp4",
        "White cat watching the stars" to "2024/12/13/246535.mp4",
        "Koi pond" to "2023/10/13/184799-874271892.mp4",
        "Coral reef aquarium" to "2023/03/21/155546-810170148.mp4",
        "Chameleon close-up" to "2024/09/24/233037.mp4",
        "Pink jellyfish" to "2024/05/25/213616.mp4",
        "Alpine lake reflection" to "2024/03/12/203872-922675721.mp4",
        "Snowfall outside a living room" to "2023/07/19/172145-846731225.mp4",
        "Japanese garden in autumn" to "2024/05/21/212875.mp4",
        "Anime study by a rainy window" to "2026/09/29/379718.mp4",
        "Anime reading in a library" to "2025/03/18/265686.mp4",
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
                        conn.connectTimeout = 15_000; conn.readTimeout = 60_000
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
