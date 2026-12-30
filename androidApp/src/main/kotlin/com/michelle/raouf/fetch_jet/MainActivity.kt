package com.michelle.raouf.fetch_jet

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.app.KeyguardManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.core.network.BrowserRequests
import com.michelle.raouf.fetch_jet.core.network.BrowserRecapture
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
import com.michelle.raouf.fetch_jet.core.notification.DownloadNotificationManager

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        com.michelle.raouf.fetch_jet.core.notification.DownloadForegroundService.onAppVisible()
    }


    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    // "Open .torrent file" in the Add dialog: the system document picker.
    private var torrentPickCallback: ((Uri?) -> Unit)? = null
    private val torrentPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val cb = torrentPickCallback
        torrentPickCallback = null
        cb?.invoke(uri)
    }

    private var textPickCallback: ((Uri?) -> Unit)? = null
    private val textPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val cb = textPickCallback
        textPickCallback = null
        cb?.invoke(uri)
    }

    private var authResult: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
    private val authLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        authResult?.complete(result.resultCode == RESULT_OK)
        authResult = null
    }

    private suspend fun confirmDeviceCredential(reason: String): Boolean {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguard.isDeviceSecure) throw IllegalStateException("no screen lock")
        @Suppress("DEPRECATION")
        val intent = keyguard.createConfirmDeviceCredentialIntent(reason, null)
            ?: throw IllegalStateException("no screen lock")
        authResult?.complete(false)
        val pending = kotlinx.coroutines.CompletableDeferred<Boolean>()
        authResult = pending
        authLauncher.launch(intent)
        return pending.await()
    }

    private val deviceAuthHandler: suspend (String) -> Boolean = { reason -> confirmDeviceCredential(reason) }

    override fun onDestroy() {
        if (com.michelle.raouf.fetch_jet.core.security.DeviceAuth.handler === deviceAuthHandler) {
            com.michelle.raouf.fetch_jet.core.security.DeviceAuth.handler = null
        }
        authResult?.complete(false)
        authResult = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        PathResolver.appContext = applicationContext
        com.michelle.raouf.fetch_jet.core.network.AndroidDownloadNetworkMonitor.install(applicationContext)
        val app = applicationContext
        ExternalDownloadBridge.openRefreshPage = { url, _ ->
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                BrowserRequests.open(url)
            }
        }
        com.tbib.kmp_localization.LocalizationManager.start()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        super.onCreate(savedInstanceState)

        com.michelle.raouf.fetch_jet.core.more.MoreLinks.systemShare = { text ->
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(send, null))
            true
        }
        DownloadNotificationManager.setContext(applicationContext)
        com.michelle.raouf.fetch_jet.core.security.DeviceAuth.handler = deviceAuthHandler
        com.michelle.raouf.fetch_jet.core.log.AppLog.verbose = BuildConfig.VERBOSE_LOGS
        if (BuildConfig.DEBUG) com.michelle.raouf.fetch_jet.feature.device_sync.DeviceSyncPorts.use(28471, 28472)
        // Debug / verbose builds only: a log file and the "Save log" button. Release builds
        // have neither.
        if (BuildConfig.DEBUG || BuildConfig.VERBOSE_LOGS) com.michelle.raouf.fetch_jet.core.log.DiagnosticsLog.install()
        // Lets the FetchJet extension in Firefox for Android send links to this app.
        ExtensionBridgeServer.start(applicationContext)
        // "Keep ready for the browser" (Settings > Browser): restart its service if it is on.
        com.michelle.raouf.fetch_jet.core.browser.BrowserIntegration.restoreKeepReady()
        com.michelle.raouf.fetch_jet.core.filesystem.TorrentFilePicker.launcher = { onResult ->
            torrentPickCallback = onResult
            try {
                torrentPicker.launch(
                    arrayOf(
                        "application/x-bittorrent",
                        "application/octet-stream",
                        "*/*"
                    )
                )
            } catch (_: Throwable) {
                torrentPickCallback = null
                onResult(null)
            }
        }
        com.michelle.raouf.fetch_jet.core.filesystem.TextFilePicker.launcher = { onResult ->
            textPickCallback = onResult
            try {
                textPicker.launch(arrayOf("application/octet-stream", "application/json", "text/*"))
            } catch (_: Throwable) {
                textPickCallback = null
                onResult(null)
            }
        }
        handleIncomingIntent(intent)
        com.michelle.raouf.fetch_jet.feature.media_extractor.triggerBackgroundYtDlpUpdate(
            applicationContext
        )

        requestPermissionsIfNeeded()

        setContent {
            var isDark by remember { mutableStateOf<Boolean?>(null) }

            DisposableEffect(isDark) {
                val dark = isDark ?: false
                val statusBarStyle = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    )
                }
                val navigationBarStyle = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    )
                }
                enableEdgeToEdge(
                    statusBarStyle = statusBarStyle,
                    navigationBarStyle = navigationBarStyle
                )
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
                onDispose {}
            }

            App(
                onDarkModeChanged = { isDark = it }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    /** A .torrent file, a magnet link or a file link opened with FetchJet, or a shared link. */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val shared = if (intent.type.equals("application/x-bittorrent", true))
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) else null
            intent.action = null
            if (shared != null && shared.scheme.equals("content", true)) {
                val path = com.michelle.raouf.fetch_jet.core.filesystem.TorrentFilePicker.copyTorrentToCache(applicationContext, shared) ?: return
                com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.dispatch(
                    com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest(url = path, direct = false)
                )
                return
            }
            val link = Regex("""(?i)\b(?:https?://|ftp(?:e?s)?://|magnet:\?)\S+""").find(text)?.value?.trimEnd('.', ',', ')', ']', '"') ?: return
            if (!BrowserRecapture.offerFromBrowser(link, "") {}) {
                ExternalDownloadBridge.dispatch(link)
            }
            return
        }
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        // Consume it: a rotation must not add the same torrent again.
        intent.data = null
        intent.action = null
        if (uri.scheme.equals("fetchjet", true) && uri.host.equals("browse", true)) {
            uri.getQueryParameter("url")?.let { com.michelle.raouf.fetch_jet.core.network.BrowserRequests.open(it) }
            return
        }
        val target = when (uri.scheme?.lowercase()) {
            "magnet" -> uri.toString()
            // Any web page can open fetchjet://download?url=<link>: only the link is taken, so it
            // always opens the Add dialog (no "direct", no pre-chosen format, no cookie).
            "fetchjet" -> uri.takeIf { it.host.equals("download", true) }?.getQueryParameter("url")?.trim()?.takeIf {
                it.length <= 8192 && it.none { c -> c < ' ' } &&
                        (it.startsWith("http://", true) || it.startsWith("https://", true) ||
                                it.startsWith("magnet:", true) ||
                                com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(it))
            }
            "content" ->
                com.michelle.raouf.fetch_jet.core.filesystem.TorrentFilePicker.copyTorrentToCache(
                    applicationContext, uri
                )

            "http", "https" -> uri.toString()
            else -> null
        } ?: return
        com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.dispatch(
            com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest(url = target, direct = false)
        )
    }

    private fun requestPermissionsIfNeeded() {
        val permissionsToRequest = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    permissionsToRequest.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }

        // Android 17 (API 37) Local Network Protection: device sync (UDP discovery + TCP) is
        // blocked on the LAN until the user grants this. Needed only when targeting SDK 37+.
        if (Build.VERSION.SDK_INT >= 37) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    "android.permission.ACCESS_LOCAL_NETWORK"
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add("android.permission.ACCESS_LOCAL_NETWORK")
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            permissionLauncher.launch(permissionsToRequest.toTypedArray())
        }
        requestBatteryOptimizationExemptionIfNeeded()
    }

    private fun requestBatteryOptimizationExemptionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val prefs = getSharedPreferences("fetchjet_prompts", MODE_PRIVATE)
                if (prefs.getBoolean("askedBatteryOptimization", false)) return
                val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
                if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(packageName)) {
                    prefs.edit().putBoolean("askedBatteryOptimization", true).apply()
                    val intent =
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    startActivity(intent)
                }
            } catch (_: Throwable) {
            }
        }
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    App()
}
