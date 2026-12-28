// ServerService.kt - the server for the head unit, kept alive by a foreground service (its notification says where
// it listens). Wi-Fi and the processor are held awake while a stream goes and AWAKE_MS after every request (the head
// unit asks each minute: as long as it is near; then the battery is saved), the video files live in the app's cache.
package boombox.phone.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import boombox.phone.HttpServer
import boombox.phone.InnerTubeYt
import boombox.phone.Server
import boombox.phone.headUnitAddresses
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

const val PORT = 8765

class ServerService : Service() {
    private var http: HttpServer? = null
    private var yt: InnerTubeYt? = null
    private var wifi: WifiManager.WifiLock? = null
    private var wake: PowerManager.WakeLock? = null
    @Volatile private var streams = 0
    private val main = Handler(Looper.getMainLooper())
    private val letWifi = Runnable { sleep() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        notifyUp()
        if (http == null) start()
        return START_STICKY
    }

    private fun start() {
        val t = InnerTubeYt(CookieStore.load(this))
        val server = Server(t, File(cacheDir, "videos"), log = { Log.i(TAG, it) }, onStreams = { streams = it; awake() },
            places = File(filesDir, "places.txt"))
        val h = HttpServer(PORT, onRequest = ::asked, handle = server::handle)
        try {
            h.start()
            requests = 0
            awake()   // (the head unit is about to come)
        } catch (e: Exception) {
            Log.w(TAG, "port $PORT: ${e.message}")
            t.close()
            stopSelf()
            return
        }
        yt = t
        http = h
        running = true
    }

    @Synchronized private fun asked() {
        lastAsk = System.currentTimeMillis()
        requests++
        awake()
    }

    // The locks held anew for AWAKE_MS (a stream's: for its hours); each runs out by itself
    @Synchronized private fun awake() {
        val ms = if (streams > 0) STREAM_MS else AWAKE_MS
        val w = wake ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BoomboxCE:server").apply { setReferenceCounted(false) }.also { wake = it }
        w.acquire(ms)
        @Suppress("DEPRECATION")
        val f = wifi ?: (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "BoomboxCE:server").apply { setReferenceCounted(false) }
            .also { wifi = it }
        if (!f.isHeld) f.acquire()
        main.removeCallbacks(letWifi)
        main.postDelayed(letWifi, ms)
    }

    @Synchronized private fun sleep() {
        main.removeCallbacks(letWifi)
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
    }

    private fun notifyUp() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Сервер для BoomboxCE", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle("BoomboxCE: сервер YouTube Music")
            .setContentText(addresses().firstOrNull()?.let { "Адрес для ГУ: $it:$PORT" } ?: "нет сети")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    override fun onDestroy() {
        http?.stop()
        yt?.close()
        sleep()
        http = null
        running = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BoomboxCE"
        private const val CHANNEL = "server"
        private const val AWAKE_MS = 10 * 60_000L
        private const val STREAM_MS = 4 * 3600_000L
        const val ACTION_STOP = "stop"

        /** The head unit's last request (0: none yet) and how many there were: the app's screen says it. */
        @Volatile var lastAsk = 0L
            private set
        @Volatile var requests = 0
            private set
        @Volatile var running = false
            private set

        /** The phone's IPv4 addresses the head unit can reach, the hotspot's (the head unit's gateway) first; the
         *  mobile network's and VPN's left out (headUnitAddresses). */
        fun addresses(): List<String> = runCatching {
            headUnitAddresses(NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { i ->
                    i.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                        .mapNotNull { a -> a.hostAddress?.let { i.name to it } }
                })
        }.getOrDefault(emptyList())
    }
}
