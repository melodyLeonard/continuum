package app.continuum.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * Google TV won't let another app be Home. Instead of an accessibility service (which flips apps like
 * Apple TV into screen-reader mode), this watches app-usage events and, whenever the Google TV launcher
 * comes to the front, brings our home screen up instead.
 */
class HomeWatchService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastHandled = System.currentTimeMillis()
    private val launcher = "com.google.android.apps.tv.launcherx"
    private var seen: String? = null

    private val poll = object : Runnable {
        override fun run() {
            check()
            handler.postDelayed(this, 350)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("home", "Home screen", NotificationManager.IMPORTANCE_MIN))
        }
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "home") else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle("Home screen active").setSmallIcon(android.R.drawable.ic_menu_view).build()
        startForeground(1, n)
        handler.post(poll)
        handler.post(keepRemote)
        // Fetch the starter screensaver videos later (gives the installer time to copy 4K originals first).
        handler.postDelayed({ Wallpapers.ensureStarter(this) }, 10 * 60_000L)
    }

    // --- Keep Google's TV-remote service (ports 6466/6467) alive so the phone/Mac remote connects instantly.
    // TCL's memory guard kills it in the background; binding to it makes it a dependency of this
    // foreground service, so it stays up, and the watchdog restarts it if it's ever killed anyway.
    private val remoteSvc = ComponentName("com.google.android.tv.remote.service", "com.google.android.tv.remote.service.RemoteService")
    private var remoteBound = false
    private val remoteConn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) { Log.i("RemoteKeeper", "bound to remote service") }
        override fun onServiceDisconnected(n: ComponentName?) { Log.w("RemoteKeeper", "remote service died; rebinding"); rebindRemote() }
        override fun onBindingDied(n: ComponentName?) { Log.w("RemoteKeeper", "binding died; rebinding"); rebindRemote() }
        override fun onNullBinding(n: ComponentName?) { Log.i("RemoteKeeper", "remote service bound (null binder)") }
    }
    private fun rebindRemote() {
        if (remoteBound) { try { unbindService(remoteConn) } catch (_: Exception) {} ; remoteBound = false }
        bindRemote()
    }
    private fun bindRemote() {
        if (remoteBound) return
        val i = Intent().setComponent(remoteSvc)
        remoteBound = try { bindService(i, remoteConn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_ABOVE_CLIENT) } catch (e: Exception) { Log.w("RemoteKeeper", "bind failed: $e"); false }
    }
    private fun remotePortOpen(): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", 6466), 300); true }
    } catch (_: Exception) { false }
    private val keepRemote = object : Runnable {
        override fun run() {
            bindRemote()
            Thread {
                if (!remotePortOpen()) {
                    Log.w("RemoteKeeper", "port 6466 closed; restarting remote service")
                    try { startForegroundService(Intent().setComponent(remoteSvc)) } catch (e: Exception) { Log.w("RemoteKeeper", "start failed: $e") }
                    handler.post { rebindRemote() }
                }
            }.start()
            handler.postDelayed(this, 5000)
        }
    }

    private fun check() {
        val usm = getSystemService(UsageStatsManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val events = try { usm.queryEvents(now - 3000, now) } catch (_: Exception) { return }
        val e = UsageEvents.Event()
        var launcherAt = 0L
        var lastPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                lastPkg = e.packageName
                if (e.packageName == launcher) launcherAt = e.timeStamp
            }
        }
        if (lastPkg != null && lastPkg != seen) { Log.i("HomeWatch", "front=$lastPkg at=$launcherAt handled=$lastHandled"); seen = lastPkg }
        if (lastPkg == launcher && launcherAt > lastHandled) {
            Log.i("HomeWatch", "redirecting to TV Home")
            lastHandled = launcherAt
            startActivity(Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onDestroy() { handler.removeCallbacks(poll); handler.removeCallbacks(keepRemote); if (remoteBound) try { unbindService(remoteConn) } catch (_: Exception) {}; super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent?) {
        val s = Intent(c, HomeWatchService::class.java)
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s) else c.startService(s)
        AirPlayService.start(c)
    }
}
