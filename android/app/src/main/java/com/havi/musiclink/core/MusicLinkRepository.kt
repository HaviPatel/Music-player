package com.havi.musiclink.core

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.havi.musiclink.BuildConfig
import com.havi.musiclink.MusicLinkApp
import com.havi.musiclink.core.art.ArtEncoder
import com.havi.musiclink.core.art.LiveCoverService
import com.havi.musiclink.core.art.LyricLinePainter
import com.havi.musiclink.core.art.coverColorsOf
import com.havi.musiclink.core.ble.BleScanner
import com.havi.musiclink.core.ble.BluetoothEnvironment
import com.havi.musiclink.core.ble.ConnectionManager
import com.havi.musiclink.core.library.LibraryManager
import com.havi.musiclink.core.link.AutoMode
import com.havi.musiclink.core.link.BulkPacing
import com.havi.musiclink.core.link.LinkEngine
import com.havi.musiclink.core.lyrics.LyricsAi
import com.havi.musiclink.core.lyrics.LyricsAiService
import com.havi.musiclink.core.lyrics.LyricsService
import com.havi.musiclink.core.media.APPLE_MUSIC_PACKAGE
import com.havi.musiclink.core.media.AudioRoute
import com.havi.musiclink.core.media.MediaSessionMonitor
import com.havi.musiclink.core.media.PlayerNotificationTracker
import com.havi.musiclink.core.model.AiLyricsFailure
import com.havi.musiclink.core.model.AiLyricsState
import com.havi.musiclink.core.model.AiLyricsStatus
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.AppUpdateState
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMemory
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplayProgram
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.InstallState
import com.havi.musiclink.core.model.PictureState
import com.havi.musiclink.core.pictures.PictureManager
import com.havi.musiclink.core.model.LibraryState
import com.havi.musiclink.core.model.LinkStats
import com.havi.musiclink.core.model.LiveCoverState
import com.havi.musiclink.core.model.LogEntry
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PermissionStatus
import com.havi.musiclink.core.model.ScanState
import com.havi.musiclink.core.protocol.DeviceCommand
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.service.MusicLinkService
import com.havi.musiclink.core.settings.AiKeyStore
import com.havi.musiclink.core.settings.RetiredData
import com.havi.musiclink.core.settings.SettingsStore
import com.havi.musiclink.core.tempo.TempoService
import com.havi.musiclink.core.update.AppUpdater
import com.havi.musiclink.core.watch.WatchBridge
import com.havi.musiclink.core.watch.WatchDisplay
import com.havi.musiclink.core.web.WebBridge
import com.havi.musiclink.core.web.WebPlayerStatus
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The process-wide core: owns settings, the media-session monitor, the BLE scanner, the
 * connection manager and the link engine, and implements [MusicLinkFacade] for the UI.
 *
 * Threads: UI-facing calls and media work run on the main thread; the BLE link runs on one
 * dedicated background thread (a single-threaded view of [Dispatchers.Default]).
 */
class MusicLinkRepository(private val app: Application) : MusicLinkFacade {

    private val log = CoreLog()
    private val errorHandler = CoroutineExceptionHandler { _, error -> log.e(TAG, "Unexpected error", error) }
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errorHandler)
    private val linkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1) + errorHandler)

    private val settingsStore = SettingsStore(app, mainScope, log)
    private val bluetooth = BluetoothEnvironment(app, log)

    /** Media notifications' large icons, fed by the notification listener (artwork fallback). */
    internal val playerNotifications = PlayerNotificationTracker()

    private val media = MediaSessionMonitor(app, mainScope, log, settingsStore.settings, playerNotifications)
    private val aiKeys = AiKeyStore(app)
    private val lyricsAi = LyricsAiService(app, log)
    private val lyricsService = LyricsService(app, mainScope, log, media.nowPlaying, settingsStore.settings, lyricsAi, aiKeys.key, upNext = media.upNext)

    /** A display with eyes (INFO bit6) is connected: song tempos are looked up then... */
    private val eyesConnected = MutableStateFlow(false)

    /** ...and while the phone's 3D cover is on screen (its beat pulse): set by the Now Playing screen. */
    private val liveCoverOnScreen = MutableStateFlow(false)

    /** ...and while a browser watches the Web Player (the lyrics pulse with the beat): set by WebBridge. */
    private val webPlayerWatched = MutableStateFlow(false)
    private val tempoWanted = combine(eyesConnected, liveCoverOnScreen, webPlayerWatched, settingsStore.settings) { eyes, shown, web, s ->
        eyes || web || (shown && s.liveCovers && LiveCoverService.SUPPORTED)
    }.stateIn(mainScope, SharingStarted.Eagerly, false)
    private val tempoService = TempoService(app, mainScope, log, media.nowPlaying, tempoWanted)
    private val liveCovers = LiveCoverService(
        app,
        mainScope,
        log,
        media.nowPlaying,
        settingsStore.settings,
        liveCoverOnScreen,
        tempoService.current,
    )
    private val audioRoute = AudioRoute(app)
    private val engine = LinkEngine(
        log = log,
        nowPlaying = media.nowPlaying,
        settings = settingsStore.settings,
        artEncoder = ArtEncoder(),
        lyrics = lyricsService.current,
        tempo = tempoService.current,
        coverColors = ::coverColorsOf,
        lineArtPainter = LyricLinePainter.create(app),
        pacing = BulkPacing(), // (leaves the headphones room while music plays)
        bluetoothAudio = { audioRoute.bluetooth },
        musicActive = audioRoute::musicActive,
        onCommand = ::onDeviceCommand,
    )
    private val connectionManager = ConnectionManager(
        context = app,
        scope = linkScope,
        log = log,
        bluetooth = bluetooth,
        settings = settingsStore.settings,
        engine = engine,
        initialDevice = settingsStore.settings.value.savedDevice,
    )
    private val scanner = BleScanner(mainScope, log, bluetooth, settingsStore.settings) {
        connectionManager.state.value is ConnectionState.Connected
    }
    private val _permissions = MutableStateFlow(PermissionStatus())

    /** Bumped by the user's connect / disconnect / forget (LibraryManager doesn't override those). */
    @Volatile
    private var linkChoice = 0L
    private val libraryManager = LibraryManager(
        context = app,
        scope = mainScope,
        log = log,
        engine = engine,
        connection = connectionManager.state,
        reconnect = { device -> startLink(device) },
        linkChoice = { linkChoice },
    )
    private val appUpdater = AppUpdater(app, mainScope, log)
    private val pictureManager = PictureManager(
        app = app,
        scope = mainScope,
        log = log,
        engine = engine,
        connection = connectionManager.state,
        nowPlaying = media.nowPlaying,
        lyrics = lyricsService.current,
        tempo = tempoService.current,
        aiKey = aiKeys.key,
        aiFree = { settingsStore.settings.value.aiFree },
        libraryBusy = { libraryManager.install.value is InstallState.Running },
    )

    override val nowPlaying: StateFlow<NowPlaying?> = media.nowPlaying
    override val connection: StateFlow<ConnectionState> = connectionManager.state
    override val scan: StateFlow<ScanState> = scanner.state
    override val settings: StateFlow<AppSettings> = settingsStore.settings
    override val stats: StateFlow<LinkStats> = engine.stats
    override val artProgress: StateFlow<Float?> = engine.artProgress
    override val logs: StateFlow<List<LogEntry>> = log.entries
    override val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()
    override val lyrics: StateFlow<LyricsStatus> = lyricsService.status
    override val lyricsNudge: StateFlow<Int?> = lyricsService.nudge
    override fun nudgeLyrics(deltaMs: Int) = lyricsService.nudgeLyrics(deltaMs)
    override fun resetLyricsNudge() = lyricsService.resetLyricsNudge()
    override val library: StateFlow<LibraryState> = libraryManager.state
    override val install: StateFlow<InstallState> = libraryManager.install
    override val displayPrograms: StateFlow<Map<String, DisplayProgram>> = libraryManager.seen
    override val deviceShows: StateFlow<DeviceShows?> = engine.shows
    override val displayMemory: StateFlow<DisplayMemory?> = engine.memory
    override val appUpdate: StateFlow<AppUpdateState> = appUpdater.state
    override val aiLyrics: StateFlow<AiLyricsState> = combine(aiKeys.key, lyricsAi.status, ::aiLyricsState)
        .stateIn(mainScope, SharingStarted.Eagerly, aiLyricsState(aiKeys.key.value, lyricsAi.status.value))

    override val liveCover: StateFlow<LiveCoverState> = liveCovers.state

    override fun setLiveCoverVisible(visible: Boolean) {
        liveCoverOnScreen.value = visible
    }

    private fun aiLyricsState(key: String, status: AiLyricsStatus) = AiLyricsState(
        maskedKey = key.takeIf { it.isNotEmpty() }?.let(LyricsAi::maskKey),
        provider = LyricsAi.providerFor(key)?.label,
        status = status,
    )

    /**
     * Live DISPLAY_STATE while connected to a device that supports it; while (re)connecting, the
     * settings that device last reported, so the screen settings don't flash empty.
     */
    override val display: StateFlow<DisplaySettings?> =
        combine(connection, engine.display, settingsStore.displayCache) { state, live, cache ->
            when (state) {
                is ConnectionState.Connected ->
                    if (state.info.supportsDisplaySettings) live ?: cache[state.device.address] else null
                is ConnectionState.Connecting -> cache[state.device.address]
                else -> null
            }
        }.stateIn(mainScope, SharingStarted.Eagerly, null)

    /** The Pixel Watch app (docs/WATCH-APP.md): what's playing goes out, the watch's buttons come in. */
    private val watchBridge = WatchBridge(
        app = app,
        scope = mainScope,
        log = log,
        nowPlaying = media.nowPlaying,
        lyrics = lyricsService.current,
        nudge = lyricsService.nudge,
        tempo = tempoService.current,
        queue = media.queue,
        playerActions = media.playerActions,
        display = combine(connection, display) { state, settings ->
            val info = (state as? ConnectionState.Connected)?.info
            if (info == null) {
                WatchDisplay.NONE
            } else {
                WatchDisplay(
                    connected = true,
                    mode = settings?.mode,
                    modes = if (info.supportsDisplaySettings) info.displayModes else emptyList(),
                    canTurnOff = info.supportsPowerOff,
                )
            }
        }.stateIn(mainScope, SharingStarted.Eagerly, WatchDisplay.NONE),
        bluetoothAudio = { audioRoute.bluetooth },
        controls = object : WatchBridge.Controls {
            override fun media(command: MediaCommand) {
                sendMediaCommand(command)
            }

            override fun seekTo(positionMs: Long) {
                this@MusicLinkRepository.seekTo(positionMs)
            }

            override fun playQueueItem(id: Long) {
                this@MusicLinkRepository.media.skipToQueueItem(id)
            }

            override fun runPlayerAction(action: String) {
                this@MusicLinkRepository.media.runPlayerAction(action)
            }

            override fun selectDisplayMode(mode: DisplayMode) {
                this@MusicLinkRepository.selectDisplayMode(mode)
            }

            override fun nudgeLyrics(deltaMs: Int) {
                this@MusicLinkRepository.nudgeLyrics(deltaMs)
            }

            override fun resetLyricsNudge() {
                this@MusicLinkRepository.resetLyricsNudge()
            }

            override fun turnOffDisplay() {
                this@MusicLinkRepository.turnOffDisplay()
            }
        },
    )

    /** The Web Player (docs/WEB-PLAYER.md): a browser shows what's playing, with lyrics, and controls it. */
    private val webBridge = WebBridge(
        app = app,
        scope = mainScope,
        log = log,
        settings = settingsStore.settings,
        nowPlaying = media.nowPlaying,
        lyrics = lyricsService.current,
        lyricsStatus = lyricsService.status,
        nudge = lyricsService.nudge,
        tempo = tempoService.current,
        queue = media.queue,
        queueArt = media.queueArt,
        watching = webPlayerWatched,
        controls = object : WebBridge.Controls {
            override fun media(command: MediaCommand) = sendMediaCommand(command)
            override fun seekTo(positionMs: Long) = this@MusicLinkRepository.seekTo(positionMs)
            override fun nudgeLyrics(deltaMs: Int) = this@MusicLinkRepository.nudgeLyrics(deltaMs)
            override fun playQueueItem(id: Long) = this@MusicLinkRepository.media.skipToQueueItem(id)
        },
    )

    override val webPlayer: StateFlow<WebPlayerStatus> = webBridge.status

    override fun webPlayerPhoneLink(): String? = webBridge.phoneLink()

    override fun webPlayerNewCode() = webBridge.newCode()

    override fun webPlayerForgetBrowsers() = webBridge.forgetBrowsers()

    /** A button press from the Pixel Watch app (WatchListenerService). */
    internal fun onWatchMessage(path: String, payload: ByteArray) = watchBridge.onMessage(path, payload)

    /** True while the link is wanted (connected or reconnecting); the foreground service follows it. */
    internal val linkActive: StateFlow<Boolean> = connectionManager.active

    /** Maintained by [MusicLinkService] so we don't re-start it needlessly. */
    @Volatile
    internal var serviceRunning: Boolean = false

    init {
        log.i(
            TAG,
            "Music Link ${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})",
        )
        bluetooth.register()
        watchBridge.start()
        webBridge.start()
        // Moving covers were taken out: drop what they left on the phone (saved answers, counts, the Google key).
        mainScope.launch(Dispatchers.IO) { RetiredData.clear(app) }
        // AI lyrics switched on, or free / paid changed: ask again right away (no pause from before)
        mainScope.launch {
            settingsStore.settings.map { it.aiLyrics to it.aiFree }.distinctUntilChanged().drop(1).collect { lyricsAi.reset() }
        }
        val initial = recomputePermissions()
        if (initial.notificationAccess) media.start()

        mainScope.launch { bluetooth.adapterOn.drop(1).collect { recomputePermissions() } }
        mainScope.launch {
            connection.collect { state -> eyesConnected.value = (state as? ConnectionState.Connected)?.info?.supportsEyes == true }
        }
        mainScope.launch {
            engine.devicePicks.collect { mode ->
                log.i(TAG, "Picked ${mode.name.lowercase()} on the display")
                notePick(mode)
            }
        }
        mainScope.launch {
            // Lyrics / Album by themselves (AutoMode): no lyrics for this song shows the cover,
            // lyrics again show them, while the user's last pick was Lyrics.
            combine(settingsStore.settings, media.nowPlaying, lyricsService.current, engine.display, connection) {
                    s, np, found, shown, state ->
                // (v1.9 two-mode displays offer no Lyrics mode to switch to.)
                val info = (state as? ConnectionState.Connected)?.info
                val lyricsDisplay = info?.supportsLyrics == true && !info.twoModes
                if (!lyricsDisplay || shown == null) {
                    null
                } else {
                    AutoMode.decide(
                        auto = s.autoMode,
                        mode = shown.mode,
                        trackId = np?.let { TrackIds.of(it.title, it.artist, it.album) },
                        lyrics = found,
                        sendLyrics = s.sendLyrics,
                        pickedLyricsFor = pickedLyricsFor,
                        albumWasAuto = s.autoAlbum,
                    )
                }
            }.collect { target ->
                if (target != null) {
                    log.i(TAG, "Auto: switching the display to ${target.name.lowercase()}")
                    val autoAlbum = target == DisplayMode.NOW_PLAYING
                    if (settingsStore.settings.value.autoAlbum != autoAlbum) settingsStore.update { it.copy(autoAlbum = autoAlbum) }
                    engine.updateDisplay { it.copy(mode = target) }
                }
            }
        }
        mainScope.launch {
            // Remember what each device reports (never pushed back to it: the device wins, §9.2).
            combine(connection, engine.display, ::Pair).collect { (state, live) ->
                if (state is ConnectionState.Connected && live != null) settingsStore.rememberDisplay(state.device.address, live)
            }
        }
        mainScope.launch {
            settings.map { it.autoReconnect }.distinctUntilChanged().drop(1).collect { enabled ->
                if (enabled) autoStart("auto-reconnect turned on")
            }
        }
    }

    // ---- MusicLinkFacade -------------------------------------------------------------------------

    override fun refreshPermissions() {
        val before = _permissions.value
        val now = recomputePermissions()
        if (now.notificationAccess) {
            media.start() // idempotent; also re-reads the session list
        } else if (before.notificationAccess) {
            media.stop()
        }
        // Called while the UI is in the foreground: a good moment to (re)start the link.
        autoStart("app opened")
        appUpdater.check(onlyIfStale = true)
    }

    override fun startScan() = scanner.start()

    override fun stopScan() = scanner.stop()

    override fun connect(device: BleDevice) {
        linkChoice++
        startLink(device)
    }

    private fun startLink(device: BleDevice) {
        scanner.stopNow()
        settingsStore.setUserDisconnected(false)
        settingsStore.update { it.copy(savedDevice = device) }
        log.i(TAG, "Connecting to ${device.displayName}")
        connectionManager.connect(device)
        noteLinkStartedThisBoot()
        // Always poke the service here: it may be stopping after a previous disconnect.
        startForegroundService(force = true)
    }

    override fun disconnect() {
        linkChoice++
        settingsStore.setUserDisconnected(true)
        connectionManager.stop(settings.value.savedDevice, reason = null)
        log.i(TAG, "Disconnected by user")
    }

    override fun forgetDevice() {
        linkChoice++
        val device = settings.value.savedDevice
        connectionManager.stop(device = null, reason = null)
        settingsStore.setUserDisconnected(false)
        settingsStore.update { it.copy(savedDevice = null) }
        if (device != null) log.i(TAG, "Forgot ${device.displayName}")
    }

    override fun sendMediaCommand(command: MediaCommand) = media.execute(command)

    override fun seekTo(positionMs: Long) = media.seekTo(positionMs)

    override fun resync() = engine.requestResync()

    override fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsStore.update(transform)

    override fun clearLogs() = log.clear()

    override fun updateDisplay(transform: (DisplaySettings) -> DisplaySettings) = engine.updateDisplay(transform)

    /** The song the user picked Lyrics on themselves (it stays on Lyrics even without any). */
    @Volatile
    private var pickedLyricsFor: Long? = null

    override fun selectDisplayMode(mode: DisplayMode) {
        notePick(mode)
        engine.updateDisplay { it.copy(mode = mode) }
    }

    /** The user picked [mode] (here, on the widget or on the device): Lyrics turns the switching on, anything else off. */
    private fun notePick(mode: DisplayMode) {
        pickedLyricsFor = if (mode == DisplayMode.LYRICS) nowPlayingTrackId() else null
        val auto = AutoMode.keepsAutoOn(mode)
        val s = settingsStore.settings.value
        if (s.autoMode != auto || s.autoAlbum) settingsStore.update { it.copy(autoMode = auto, autoAlbum = false) }
    }

    private fun nowPlayingTrackId(): Long? = media.nowPlaying.value?.let { TrackIds.of(it.title, it.artist, it.album) }

    override fun refreshLibrary() = libraryManager.refresh()

    override fun installFromLibrary(itemId: String, overWifi: Boolean, build: String?) = libraryManager.install(itemId, overWifi, build)

    override fun cancelInstall() = libraryManager.cancelInstall()

    override fun dismissInstall() = libraryManager.dismissInstall()

    override fun knowsUpdateHotspot(device: BleDevice): Boolean = libraryManager.knowsHotspot(device)

    override fun rescueDisplay(): BleDevice? = libraryManager.rescueDevice()

    override fun turnOffDisplay() = engine.powerOffDisplay()

    override fun deleteShow(showId: String) = engine.deleteShow(showId)

    override fun setScreensaver(showId: String, delaySec: Int) = engine.setScreensaver(showId, delaySec)

    override val pictures: StateFlow<PictureState> = pictureManager.state

    override fun addPicture(uri: Uri) = pictureManager.addPicture(uri)

    override fun choosePicture(id: String) = pictureManager.choosePicture(id)

    override fun setSongArt(on: Boolean) = pictureManager.setSongArt(on)

    override fun checkAppUpdate() = appUpdater.check()

    override fun installAppUpdate() = appUpdater.install()

    override fun setAiKey(key: String?): Boolean {
        if (key != null && !LyricsAi.looksLikeKey(key)) {
            lyricsAi.reset(AiLyricsStatus.Failed(AiLyricsFailure.NOT_A_KEY, null))
            return false
        }
        aiKeys.set(key)
        lyricsAi.reset()
        log.i(TAG, if (key == null) "AI key removed" else "AI key saved (${LyricsAi.providerFor(key)?.label})")
        return true
    }

    override fun testAiLyrics() {
        val key = aiKeys.key.value
        if (!LyricsAi.looksLikeKey(key)) {
            lyricsAi.reset(AiLyricsStatus.Failed(AiLyricsFailure.NO_KEY, null))
            return
        }
        val free = settingsStore.settings.value.aiFree
        mainScope.launch(Dispatchers.IO) { lyricsAi.test(key, free) }
    }

    // ---- hooks for the core's Android components -------------------------------------------------

    internal fun onNotificationListenerConnected() {
        recomputePermissions()
        media.start()
        // The system binds the listener by itself after every boot (at the first unlock, which
        // can be long after boot) and whenever it recreates our process. Restore the link then
        // only if it should start on boot, or if it was already running during this boot.
        if (settings.value.startOnBoot || linkStartedThisBoot()) autoStart("notification listener connected")
    }

    internal fun onNotificationListenerDisconnected() {
        // Session access depends on the listener being enabled, not bound: only stop if revoked.
        if (!recomputePermissions().notificationAccess) {
            media.stop()
            playerNotifications.clear()
        }
    }

    internal fun onBootOrUpdate(action: String?) {
        recomputePermissions()
        if (!settings.value.startOnBoot) return
        autoStart(if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "app updated" else "boot")
    }

    /**
     * Reconnects to the saved device if the user wants that (auto-reconnect on, not manually
     * disconnected, permission granted) and keeps the foreground service running.
     */
    internal fun autoStart(reason: String, startService: Boolean = true) {
        val s = settings.value
        val device = s.savedDevice ?: return
        if (!s.autoReconnect || settingsStore.userDisconnected) return
        if (!bluetooth.hasConnectPermission()) {
            log.w(TAG, "Not reconnecting ($reason): Bluetooth permission missing")
            return
        }
        if (!connectionManager.isActive) {
            log.i(TAG, "Reconnecting to ${device.displayName} ($reason)")
            connectionManager.connect(device)
        }
        noteLinkStartedThisBoot()
        if (startService) startForegroundService()
    }

    internal fun logWarning(tag: String, message: String) = log.w(tag, message)

    /** PackageInstaller's answer for an in-app update (AppInstallReceiver). */
    internal fun onAppInstallStatus(status: Int, message: String?) = appUpdater.onInstallStatus(status, message)

    /** PackageInstaller's "Update this app?" screen for an in-app update (AppInstallReceiver). */
    internal fun onAppInstallConfirm(intent: Intent) = appUpdater.onConfirmNeeded(intent)

    // ---- internals -------------------------------------------------------------------------------

    /** Settings.Global.BOOT_COUNT (API 24+), or -1 if the platform doesn't report it. */
    private fun currentBootCount(): Int = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)

    private fun noteLinkStartedThisBoot() {
        val bootCount = currentBootCount()
        if (bootCount >= 0 && bootCount != settingsStore.linkBootCount) settingsStore.setLinkBootCount(bootCount)
    }

    private fun linkStartedThisBoot(): Boolean {
        val bootCount = currentBootCount()
        // Without a boot counter, treat binds long after boot as process re-creations.
        if (bootCount < 0) return SystemClock.elapsedRealtime() >= BOOT_WINDOW_MS
        return settingsStore.linkBootCount == bootCount
    }

    private fun startForegroundService(force: Boolean = false) {
        if (serviceRunning && !force) return
        if (!MusicLinkService.start(app)) {
            log.w(TAG, "Android didn't allow the background service now; the link lasts while the app process does")
        }
    }

    private fun onDeviceCommand(command: DeviceCommand, arg: Int) {
        mainScope.launch {
            when (command) {
                DeviceCommand.PLAY -> media.execute(MediaCommand.PLAY)
                DeviceCommand.PAUSE -> media.execute(MediaCommand.PAUSE)
                DeviceCommand.TOGGLE -> media.execute(MediaCommand.TOGGLE)
                DeviceCommand.NEXT -> media.execute(MediaCommand.NEXT)
                DeviceCommand.PREVIOUS -> media.execute(MediaCommand.PREVIOUS)
                DeviceCommand.SEEK_TO -> media.seekTo(arg.toLong())
            }
        }
    }

    private fun recomputePermissions(): PermissionStatus {
        val status = PermissionStatus(
            notificationAccess = NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName),
            bluetoothPermissions = bluetooth.hasScanPermission() && bluetooth.hasConnectPermission(),
            postNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
            bluetoothSupported = bluetooth.isSupported,
            bluetoothEnabled = bluetooth.isEnabledNow(),
            batteryOptimizationIgnored =
                app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) == true,
            appleMusicInstalled = isInstalled(APPLE_MUSIC_PACKAGE),
        )
        _permissions.value = status
        return status
    }

    @Suppress("DEPRECATION")
    private fun isInstalled(packageName: String): Boolean = try {
        val pm = app.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageInfo(packageName, 0)
        }
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    companion object {
        private const val TAG = "Core"

        /** Fallback without BOOT_COUNT: uptime below which a listener bind counts as part of booting. */
        private const val BOOT_WINDOW_MS = 3 * 60_000L

        internal fun from(context: Context): MusicLinkRepository? =
            (context.applicationContext as? MusicLinkApp)?.musicLink as? MusicLinkRepository
    }
}
