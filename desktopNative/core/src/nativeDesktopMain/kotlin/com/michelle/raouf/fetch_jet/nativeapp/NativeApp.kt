package com.michelle.raouf.fetch_jet.nativeapp

import com.michelle.raouf.fetch_jet.platform.desktop.DesktopApp
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.join
import com.michelle.raouf.fetch_jet.platform.desktop.nativePath
import com.michelle.raouf.fetch_jet.core.browser.BrowserIntegration
import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.core.log.DiagnosticsLog
import com.michelle.raouf.fetch_jet.core.network.BrowserTabs
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
import com.michelle.raouf.fetch_jet.core.notification.SystemNotice
import com.michelle.raouf.fetch_jet.core.power.WhenDone
import com.michelle.raouf.fetch_jet.core.startup.StartupPreferences
import com.michelle.raouf.fetch_jet.core.update.APP_VERSION
import com.michelle.raouf.fetch_jet.core.update.browserPackageBytes
import com.michelle.raouf.fetch_jet.core.update.verifyBrowserPackage
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.feature.torrent_engine.createTorrentBackend
import com.michelle.raouf.fetch_jet.nativeapp.actions.UiAction
import com.michelle.raouf.fetch_jet.nativeapp.bridge.BRIDGE_PORT
import com.michelle.raouf.fetch_jet.nativeapp.bridge.BridgeServer
import com.michelle.raouf.fetch_jet.nativeapp.channels.UiChannel
import com.michelle.raouf.fetch_jet.nativeapp.channels.UiJson
import com.michelle.raouf.fetch_jet.nativeapp.dto.Channels
import com.michelle.raouf.fetch_jet.nativeapp.dto.EffectKind
import com.michelle.raouf.fetch_jet.nativeapp.host.HostFreeFn
import com.michelle.raouf.fetch_jet.nativeapp.host.HostServiceFn
import com.michelle.raouf.fetch_jet.core.security.DeviceAuth
import com.michelle.raouf.fetch_jet.nativeapp.host.HostServices
import com.michelle.raouf.fetch_jet.nativeapp.presenter.Presenter
import com.michelle.raouf.fetch_jet.nativeapp.presenter.dispatch
import com.michelle.raouf.fetch_jet.nativeapp.presenter.resolveDark
import com.michelle.raouf.fetch_jet.nativeapp.runtime.ChangeNotifier
import com.michelle.raouf.fetch_jet.nativeapp.runtime.CrashLog
import com.michelle.raouf.fetch_jet.nativeapp.runtime.HostMainDispatcher
import com.michelle.raouf.fetch_jet.nativeapp.runtime.HostNotifyFn
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.michelle.raouf.fetch_jet.nativeapp.runtime.HostPostFn
import com.michelle.raouf.fetch_jet.nativeapp.runtime.installMainDispatcher
import com.michelle.raouf.fetch_jet.platform.desktop.HostHooks
import com.tbib.kmp_localization.LocalizationManager
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.Volatile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.put

@Serializable
internal data class StartConfig(
    val home: String = "",
    val downloads: String = "",
    val args: List<String> = emptyList(),
    val loginStart: Boolean = false,
    val headless: Boolean = false,
    val bridge: Boolean = true,
    val debug: Boolean = false,
    val verbose: Boolean = false,
    val kind: String = "",
    val automaticDownloads: Boolean = true,
    val bridgePort: Int = 0,
    val secondInstance: Boolean = false,
)

internal object NativeApp {
    private val state = AtomicInt(0)

    @Volatile
    var config = StartConfig()
        private set

    lateinit var main: HostMainDispatcher
        private set
    lateinit var notifier: ChangeNotifier
        private set
    lateinit var presenter: Presenter
        private set

    @Volatile
    var host: HostServices? = null
        private set

    private var channels = arrayOfNulls<UiChannel>(Channels.COUNT)
    private var bridge: BridgeServer? = null
    private var overridesApplied = false

    private fun parse(configJson: String): StartConfig = try {
        UiJson.decodeFromString(StartConfig.serializer(), configJson.ifBlank { "{}" })
    } catch (_: Throwable) {
        StartConfig()
    }

    private fun applyOverrides(parsed: StartConfig) {
        if (overridesApplied) return
        overridesApplied = true
        if (parsed.home.isNotBlank()) DesktopApp.homeOverride = parsed.home
        if (parsed.kind.isNotBlank()) DesktopApp.overrideKind(parsed.kind)
        if (!parsed.automaticDownloads) DesktopApp.automaticDownloads = false
        if (parsed.downloads.isNotBlank()) DesktopOs.setEnv("FETCHJET_DOWNLOADS", DesktopOs.nativePath(parsed.downloads))
    }

    fun prepare(configJson: String): String {
        val parsed = parse(configJson)
        applyOverrides(parsed)
        return UiJson.encodeToString(LaunchResult.serializer(), Launch.prepare(parsed))
    }

    val isRunning: Boolean get() = state.value == 2

    fun start(configJson: String, post: HostPostFn, notify: HostNotifyFn, hostFn: HostServiceFn?, hostFree: HostFreeFn?): Int {
        if (!state.compareAndSet(0, 1)) return 2
        val parsed = parse(configJson)
        config = parsed
        applyOverrides(parsed)
        com.michelle.raouf.fetch_jet.feature.hidden.HiddenMedia.mediaOnly = true
        val logs = DesktopOs.join(DesktopApp.appHome, "logs")
        DesktopOs.createDirectories(logs)
        CrashLog.install(DesktopOs.join(logs, "native-crash.log"), null, terminateOnUnhandled = true, quietAbort = true)
        DiagnosticsLog.install()
        if (parsed.verbose) AppLog.verbose = true
        println("FetchJet native core $APP_VERSION (${DesktopApp.kindName}) home=${DesktopApp.appHome}")
        com.michelle.raouf.fetch_jet.nativeapp.runtime.MemoryTuning.apply()
        DesktopOs.registerHttpEngine()
        val dispatcher = HostMainDispatcher(post)
        installMainDispatcher(dispatcher)
        main = dispatcher
        notifier = ChangeNotifier(post, notify)
        LocalizationManager.start()
        StartupPreferences.launchedAtLogin = parsed.loginStart || Launch.loginStart
        val services = hostFn?.let { HostServices(it, hostFree) }
        host = services
        val created = Presenter(notifier, parsed.headless)
        presenter = created
        for (channel in created.channels) channels[channel.id] = channel
        wireHost(created, services, parsed)
        created.start()
        if (parsed.bridge) {
            val port = if (parsed.bridgePort > 0) parsed.bridgePort else BRIDGE_PORT
            val server = BridgeServer(
                created.scope,
                port,
                { ExternalDownloadBridge.showAndFocus() },
                { resolveDark(created.vm.uiState.value.themeMode, created.local.value.systemDark) },
            )
            bridge = server
            created.scope.launch { server.start() }
        }
        if (!parsed.headless) {
            created.scope.launch(Dispatchers.IO) {
                try {
                    BrowserIntegration.setUpOnFirstRun()
                } catch (_: Throwable) {
                }
            }
        }
        val startUrl = Launch.pendingUrl
        if (startUrl.isNotBlank()) {
            Launch.pendingUrl = ""
            created.scope.launch {
                delay(600)
                ExternalDownloadBridge.dispatch(startUrl, "")
                ExternalDownloadBridge.showAndFocus()
            }
        }
        state.value = 2
        return 0
    }

    private fun wireHost(presenter: Presenter, services: HostServices?, config: StartConfig) {
        ExternalDownloadBridge.onShowAndFocus = {
            presenter.effect(EffectKind.SHOW_WINDOW)
        }
        HostHooks.showWindow = { presenter.effect(EffectKind.SHOW_WINDOW) }
        ExternalDownloadBridge.openInBrowserFallback = { url ->
            println("opening the browser fallback link")
            if (!config.headless) DesktopOs.openExternal(url)
        }
        ExternalDownloadBridge.openRefreshPage = { url, browser ->
            if (!config.headless &&
                !com.michelle.raouf.fetch_jet.core.browser.openDownloadSourcePage(browser, url)) {
                DesktopOs.openExternal(url)
            }
        }
        HostHooks.requestExit = { presenter.effect(EffectKind.EXIT) }
        WhenDone.onExitApp = { presenter.effect(EffectKind.EXIT) }
        com.michelle.raouf.fetch_jet.core.power.WakeForSchedule.dryRun = config.headless
        com.michelle.raouf.fetch_jet.core.power.WakeForSchedule.start(presenter.scope)
        presenter.scope.launch {
            SystemNotice.notices.collect { (title, text) ->
                presenter.effect(EffectKind.NOTIFY, text = text, title = title)
            }
        }
        if (config.debug) DesktopOs.getEnv("FJ_TEST_INSTALL_UPDATE")?.takeIf { it.isNotBlank() }?.let { path ->
            presenter.scope.launch {
                delay(4000)
                println("test: installing the update $path")
                com.michelle.raouf.fetch_jet.core.update.PlatformUpdater.launchInstallerAndExit(path)
                    .onFailure { println("test: the update failed: ${it.message}") }
            }
        }
        if (services != null) HostHooks.storeUpdates = { services.call("storeUpdates") }
        if (services != null) {
            presenter.scope.launch(Dispatchers.IO) {
                if (services.call("authAvailable") == "1") {
                    DeviceAuth.handler = { reason ->
                        withContext(Dispatchers.IO) {
                            services.call("authVerify") { put("reason", reason) } == "1"
                        }
                    }
                }
            }
            HostHooks.pickFile = { title, filterName, pattern ->
                services.call("pickFile") {
                    put("title", title)
                    put("filterName", filterName)
                    put("pattern", pattern)
                }.takeIf { it.isNotEmpty() }
            }
            HostHooks.pickFolder = { title, initialPath ->
                services.call("pickFolder") {
                    put("title", title)
                    put("initialPath", initialPath.orEmpty())
                }.takeIf { it.isNotEmpty() }
            }
        }
    }

    fun snapshot(channelAndFlags: Int): String {
        if (!isRunning) return "{}"
        val id = channelAndFlags and 0xFF
        val full = channelAndFlags and Channels.FULL_FLAG != 0
        val channel = channels.getOrNull(id) ?: return "{}"
        return channel.snapshot(full)
    }

    fun action(json: String) {
        if (!isRunning) return
        val action = try {
            UiJson.decodeFromString(UiAction.serializer(), json)
        } catch (e: Throwable) {
            AppLog.e("fj_action: cannot read ${json.take(200)}: ${e.message}")
            return
        }
        if (main.isUiThread()) {
            presenter.dispatch(action)
        } else {
            main.dispatch(main, Runnable { if (isRunning) presenter.dispatch(action) })
        }
    }

    fun call(name: String, args: String): String {
        if (!isRunning) return ""
        return when {
            name == "ping" -> "pong"
            name == "version" -> APP_VERSION
            name == "home" -> DesktopApp.appHome
            name == "browser.bytes.v1" -> browserPackageBytes()
            name == "browser.home.v1" -> BrowserTabs().enter("")
            name == "browser.verify.v1" -> if (verifyBrowserPackage(args)) "verified" else ""
            name == "openUrl" -> openExternal(args)
            name.startsWith("player.") -> com.michelle.raouf.fetch_jet.nativeapp.presenter.playerCall(name.removePrefix("player."), args)
            name.startsWith("pdf.") -> com.michelle.raouf.fetch_jet.nativeapp.presenter.pdfCall(name.removePrefix("pdf."), args)
            name.startsWith("debug.") && config.debug -> DebugCalls.call(name.removePrefix("debug."), args)
            else -> ""
        }
    }

    private fun openExternal(args: String): String {
        val raw = try {
            UiJson.parseToJsonElement(args).jsonObject["url"]?.jsonPrimitive?.content.orEmpty()
        } catch (_: Throwable) {
            ""
        }
        val url = Launch.parseUrlFromArg(raw)
        if (url.isBlank()) return ""
        ExternalDownloadBridge.dispatch(url, "")
        ExternalDownloadBridge.showAndFocus()
        return "ok"
    }

    fun shutdown() {
        if (!state.compareAndSet(2, 3)) return
        bridge?.stop()
        bridge = null
        notifier.stop()
        com.michelle.raouf.fetch_jet.core.power.WakeForSchedule.stop()
        presenter.stop()
        runBlocking(Dispatchers.IO) { QueueManagerRepository.getInstance().prepareForDesktopExit() }
        runCatching { createTorrentBackend().shutdown() }
        main.close()
        HostHooks.afterShutdown?.let { action ->
            HostHooks.afterShutdown = null
            runCatching { action() }.onFailure { println("afterShutdown failed: ${it.message}") }
        }
    }
}
