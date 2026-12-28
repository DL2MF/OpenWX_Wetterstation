package de.wetterstation.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.wetterstation.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps Wetterstation receiving with the screen off (from PhoenixSDR): a foreground service
 * (connected device: the SDR on USB) with a partial wake lock while the receiver runs.
 */
class RxService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Receiver running", NotificationManager.IMPORTANCE_LOW))
        val ok = runCatching {
            ServiceCompat.startForeground(this, ID, build("Starting"),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        }.isSuccess
        if (!ok) {
            stopSelf()
            return
        }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Wetterstation:rx").apply {
            setReferenceCounted(false)
            acquire()
        }
        val engine = (application as WxApp).engine
        scope.launch {
            var last = ""
            while (true) {
                val st = engine.state.value
                val text = "${st.status} · ${engine.registry.sensors.value.size} sensors"
                if (text != last) {
                    nm.notify(ID, build(text))
                    last = text
                }
                delay(5000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.release() }
        super.onDestroy()
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Wetterstation")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "rx"
        private const val ID = 1

        fun keep(context: Context, on: Boolean) {
            val i = Intent(context, RxService::class.java)
            runCatching { if (on) ContextCompat.startForegroundService(context, i) else context.stopService(i) }
        }
    }
}
