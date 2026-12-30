package com.michelle.raouf.fetch_jet.core.notification

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.os.PowerManager
import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.core.network.AndroidDownloadNetworkMonitor
import com.michelle.raouf.fetch_jet.core.network.DownloadNetworkPolicy
import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings

class DownloadForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var timeoutStopPending = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.michelle.raouf.fetch_jet.core.filesystem.PathResolver.appContext = applicationContext
        AndroidDownloadNetworkMonitor.install(applicationContext)
        com.tbib.kmp_localization.LocalizationManager.start()
    }

    private fun acquireLocks() {
        try {
            val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
            wakeLock = powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "FetchJet::DownloadWakeLock"
            )?.apply {
                setReferenceCounted(false)
                acquire(24 * 60 * 60 * 1000L) // 24-hour safety timeout
            }
        } catch (_: Throwable) {
        }

        try {
            val wifiManager =
                applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
            // LOW_LATENCY only takes effect while the app is in the foreground with the screen
            // on, so it did nothing for background downloads; HIGH_PERF keeps Wi-Fi at full
            // throughput (no power-save mode) while the service runs.
            @Suppress("DEPRECATION")
            wifiLock = wifiManager?.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "FetchJet::WifiLock"
            )?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Throwable) {
        }
        wakeLock = null

        try {
            wifiLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Throwable) {
        }
        wifiLock = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        val notification = DownloadNotificationManager.buildLiveActivityNotification(this)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    FOREGROUND_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(FOREGROUND_NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            stopForegroundService()
            return START_NOT_STICKY
        }
        val keepRunning = lifecycle.foregroundPromoted()
        // intent == null: Android restarted the service (START_STICKY) after killing the
        // app; with nothing downloading it would keep the old card up forever.
        val networkBlocked = !DownloadNetworkPolicy.allowsTransfer(
            BehaviorSettings.wifiOnlyDownloads.value,
            AndroidDownloadNetworkMonitor.currentSnapshot()
        )
        if (networkBlocked) {
            QueueManagerRepository.getInstance().enforceNetworkPolicyNow()
        }
        if (!keepRunning || action == ACTION_STOP ||
            ((intent == null || networkBlocked) && !DownloadNotificationManager.hasActiveTasks())
        ) {
            stopForegroundService()
            return START_NOT_STICKY
        }

        if (wakeLock == null && wifiLock == null) acquireLocks()
        return START_STICKY
    }

    private fun stopForegroundService() {
        lifecycle.requestStop()
        releaseLocks()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    /**
     * Android 15+ caps a dataSync foreground service at ~6 h per day. When the budget is
     * used up the system calls this; if we do not stop within a few seconds the app is
     * killed with a ForegroundServiceDidNotStopInTimeException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        if (!lifecycle.timedOut()) return
        timeoutStopPending = true
        // Android requires stopSelf within a few seconds even if a writer takes longer to stop.
        // The process-lived job keeps trying to pause and flush after the service has stopped.
        mainHandler.postDelayed({ finishTimeout() }, 1500L)
        val repository = QueueManagerRepository.getInstance()
        repository.blockForegroundScheduling()
        timeoutScope.launch {
            try {
                repository.pauseAndFlushForForegroundTimeout()
                if (lifecycle.timeoutCleanupFinished()) repository.resumeForegroundScheduling()
            } catch (_: Exception) {
                // Leave scheduling blocked until process restart if cleanup failed.
            } finally {
                mainHandler.post { finishTimeout() }
            }
        }
    }

    private fun finishTimeout() {
        if (!timeoutStopPending) return
        timeoutStopPending = false
        stopForegroundService()
    }

    override fun onDestroy() {
        timeoutStopPending = false
        if (lifecycle.ended()) QueueManagerRepository.getInstance().resumeForegroundScheduling()
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        const val FOREGROUND_NOTIFICATION_ID =
            DownloadNotificationManager.FOREGROUND_NOTIFICATION_ID
        const val ACTION_START = "com.michelle.raouf.fetch_jet.action.START_DOWNLOAD_SERVICE"
        const val ACTION_STOP = "com.michelle.raouf.fetch_jet.action.STOP_DOWNLOAD_SERVICE"

        private val lifecycle = ForegroundServiceLifecycle()
        private val timeoutScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val isRunning: Boolean get() = lifecycle.running

        fun onAppVisible() {
            if (lifecycle.foregroundVisible()) QueueManagerRepository.getInstance().resumeForegroundScheduling()
        }

        fun start(context: Context) {
            if (!lifecycle.requestStart()) return
            try {
                val intent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
                lifecycle.ended()
            }
        }

        fun stop(context: Context) {
            if (!lifecycle.requestStop()) return
            // startService(ACTION_STOP) throws IllegalStateException when the app is in the
            // background on API 26+, so the service (and its wake/wifi locks) never stopped.
            // stopService() is allowed from the background.
            try {
                if (!context.stopService(Intent(context, DownloadForegroundService::class.java))) {
                    if (lifecycle.ended()) QueueManagerRepository.getInstance().resumeForegroundScheduling()
                }
            } catch (_: Throwable) {
            }
        }
    }
}