package com.havi.musiclink.ui.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.AiLyricsState
import com.havi.musiclink.core.model.AiLyricsStatus
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.AppUpdateState
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMemory
import com.havi.musiclink.core.model.DisplayProgram
import com.havi.musiclink.core.model.ShowEntry
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.InstallState
import com.havi.musiclink.core.model.LibraryItem
import com.havi.musiclink.core.model.LibraryState
import com.havi.musiclink.core.model.LinkStats
import com.havi.musiclink.core.model.LogEntry
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PermissionStatus
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.model.ScanState
import com.havi.musiclink.core.model.ScannedDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory [MusicLinkFacade] with believable sample data, for `@Preview`s and UI tests.
 * Commands mutate the fake state so interactive previews behave plausibly.
 */
class FakeMusicLink(
    nowPlaying: NowPlaying? = sampleNowPlaying(),
    connection: ConnectionState = sampleConnected(),
    scan: ScanState = sampleScan(),
    settings: AppSettings = AppSettings(onboardingComplete = true, savedDevice = SampleDevice),
    stats: LinkStats = sampleStats(),
    logs: List<LogEntry> = sampleLogs(),
    permissions: PermissionStatus = AllGranted,
    display: DisplaySettings? = DisplaySettings(),
    lyrics: LyricsStatus = LyricsStatus.SYNCED,
    library: LibraryState = sampleLibrary(),
    install: InstallState = InstallState.Idle,
    deviceShows: DeviceShows? = sampleShows(),
    appUpdate: AppUpdateState = AppUpdateState.UpToDate(System.currentTimeMillis()),
) : MusicLinkFacade {

    private val nowPlayingState = MutableStateFlow(nowPlaying)
    private val connectionState = MutableStateFlow(connection)
    private val scanState = MutableStateFlow(scan)
    private val settingsState = MutableStateFlow(settings)
    private val statsState = MutableStateFlow(stats)
    private val logsState = MutableStateFlow(logs)
    private val permissionsState = MutableStateFlow(permissions)
    private val displayState = MutableStateFlow(display)
    private val lyricsState = MutableStateFlow(lyrics)
    private val libraryState = MutableStateFlow(library)
    private val installState = MutableStateFlow(install)
    private val showsState = MutableStateFlow(deviceShows)
    private val appUpdateState = MutableStateFlow(appUpdate)

    override val nowPlaying: StateFlow<NowPlaying?> = nowPlayingState.asStateFlow()
    override val connection: StateFlow<ConnectionState> = connectionState.asStateFlow()
    override val scan: StateFlow<ScanState> = scanState.asStateFlow()
    override val settings: StateFlow<AppSettings> = settingsState.asStateFlow()
    override val stats: StateFlow<LinkStats> = statsState.asStateFlow()
    override val logs: StateFlow<List<LogEntry>> = logsState.asStateFlow()
    override val permissions: StateFlow<PermissionStatus> = permissionsState.asStateFlow()
    override val display: StateFlow<DisplaySettings?> = displayState.asStateFlow()
    override val lyrics: StateFlow<LyricsStatus> = lyricsState.asStateFlow()
    override val library: StateFlow<LibraryState> = libraryState.asStateFlow()
    override val install: StateFlow<InstallState> = installState.asStateFlow()
    override val displayPrograms: StateFlow<Map<String, DisplayProgram>> = MutableStateFlow(emptyMap<String, DisplayProgram>()).asStateFlow()
    override val deviceShows: StateFlow<DeviceShows?> = showsState.asStateFlow()
    override val displayMemory: StateFlow<DisplayMemory?> =
        MutableStateFlow(DisplayMemory(47_104, 38_912, 31_744, DisplayMemory.FLAG_LYRICS_STRIP)).asStateFlow()
    override val appUpdate: StateFlow<AppUpdateState> = appUpdateState.asStateFlow()
    private val aiLyricsState = MutableStateFlow(AiLyricsState())
    override val aiLyrics: StateFlow<AiLyricsState> = aiLyricsState.asStateFlow()

    override fun setAiKey(key: String?): Boolean {
        aiLyricsState.update { it.copy(maskedKey = key?.let { k -> k.take(10) + "…" + k.takeLast(4) }, provider = key?.let { "OpenRouter" }) }
        return true
    }

    override fun testAiLyrics() {
        aiLyricsState.update { it.copy(status = AiLyricsStatus.Done("tere bina jiya jaye na", 0.8, 1, 1, test = true)) }
    }

    override fun refreshPermissions() = Unit

    override fun startScan() {
        scanState.update { it.copy(isScanning = true) }
    }

    override fun stopScan() {
        scanState.update { it.copy(isScanning = false) }
    }

    override fun connect(device: BleDevice) {
        settingsState.update { it.copy(savedDevice = device) }
        connectionState.value = ConnectionState.Connecting(device)
    }

    override fun disconnect() {
        val device = settingsState.value.savedDevice ?: return
        connectionState.value = ConnectionState.Disconnected(device)
        displayState.value = null
    }

    override fun forgetDevice() {
        settingsState.update { it.copy(savedDevice = null) }
        connectionState.value = ConnectionState.Idle
        displayState.value = null
    }

    override fun sendMediaCommand(command: MediaCommand) {
        nowPlayingState.update { current ->
            current ?: return@update null
            val now = SystemClock.elapsedRealtime()
            val playing = when (command) {
                MediaCommand.PLAY -> true
                MediaCommand.PAUSE -> false
                MediaCommand.TOGGLE -> !current.isPlaying
                MediaCommand.NEXT, MediaCommand.PREVIOUS -> current.isPlaying
            }
            current.copy(
                status = if (playing) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
                positionMs = if (command == MediaCommand.NEXT || command == MediaCommand.PREVIOUS) 0 else current.livePositionMs(now),
                positionUpdatedAt = now,
            )
        }
    }

    override fun seekTo(positionMs: Long) {
        nowPlayingState.update { it?.copy(positionMs = positionMs, positionUpdatedAt = SystemClock.elapsedRealtime()) }
    }

    override fun resync() = Unit

    override fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsState.update(transform)
    }

    override fun clearLogs() {
        logsState.value = emptyList()
    }

    override fun updateDisplay(transform: (DisplaySettings) -> DisplaySettings) {
        displayState.update { current -> current?.let(transform) }
    }

    override fun selectDisplayMode(mode: DisplayMode) = updateDisplay { it.copy(mode = mode) }

    override fun refreshLibrary() {
        libraryState.update { it.copy(checkedAt = System.currentTimeMillis(), error = null) }
    }

    override fun installFromLibrary(itemId: String, overWifi: Boolean, build: String?) {
        val item = libraryState.value.items.firstOrNull { it.id == itemId } ?: return
        installState.value = InstallState.Done(item.id, build ?: item.build)
    }

    override fun cancelInstall() = Unit

    override fun dismissInstall() {
        installState.value = InstallState.Idle
    }

    override fun knowsUpdateHotspot(device: BleDevice): Boolean = true

    override fun rescueDisplay(): BleDevice? = null

    override fun turnOffDisplay() = Unit

    override fun deleteShow(showId: String) {
        showsState.update { s ->
            s?.copy(items = s.items.filterNot { it.id == showId }, screensaver = if (s.screensaver == showId) "" else s.screensaver)
        }
    }

    override fun setScreensaver(showId: String, delaySec: Int) {
        showsState.update { s -> s?.copy(screensaver = showId, delaySec = if (delaySec > 0) delaySec else s.delaySec) }
    }

    override fun checkAppUpdate() {
        appUpdateState.value = AppUpdateState.UpToDate(System.currentTimeMillis())
    }

    override fun installAppUpdate() = Unit

    companion object {
        val SampleDevice = BleDevice(address = "24:6F:28:1A:2B:3C", name = "MusicLink-2B3C")

        val SampleInfo = DeviceInfo(
            protocolVersion = 1,
            artFormat = ArtFormat.JPEG,
            artWidth = 240,
            artHeight = 240,
            maxArtBytes = 32_768,
            hasDisplay = true,
            hasControls = true,
            jpegQuality = 0,
            firmwareName = "MusicLink ESP32 1.1",
            supportsDisplaySettings = true,
            supportsLyrics = true,
            maxLyricsBytes = 6_144,
            supportsUpdateMode = true,
            buildId = "nowplaying-c3@1.1.0+5e1d2c4",
            supportsShows = true,
            supportsEyes = true,
            supportsColors = true,
        )

        val SampleLibraryItem = LibraryItem(
            id = "nowplaying-c3",
            kind = "program",
            name = "Music player",
            summary = "The cover, song and artist from Apple Music, with lyrics. BOOT plays and pauses, skips, and switches off.",
            version = "1.2.0",
            build = "nowplaying-c3@1.2.0+3f2a1b0",
            board = "pocket-c3",
            boardName = "Pocket: ESP32-C3 SuperMini + 2.0\" ST7789",
            file = "nowplaying-c3-pocket-c3.bin",
            size = 1_165_072,
            md5 = "ff451f4ad442d6937a4613ba1d26b622",
            sha256 = "49833ebdae3c457a5ee17d2d5eb4caf5b9d79ac4bdec3639dfeac683185b721b",
            preview = "nowplaying-c3.png",
        )

        val SampleShowItem = LibraryItem(
            id = "xm5",
            kind = LibraryItem.KIND_SHOW,
            name = "XM5",
            summary = "Black over-ear headphones turning slowly on black.",
            version = "1.0.0",
            build = "xm5@1.0.0+3f2a1b0",
            board = "",
            boardName = "",
            file = "xm5.show",
            size = 150_424,
            md5 = "0123456789abcdef0123456789abcdef",
            sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            preview = "xm5.webp",
        )

        fun sampleShows(): DeviceShows = DeviceShows(
            freeBytes = 1_282_048,
            totalBytes = 1_433_600,
            screensaver = "xm5",
            delaySec = 60,
            items = listOf(ShowEntry("xm5", "xm5@1.0.0+3f2a1b0", 150_424)),
        )

        fun sampleLibrary(): LibraryState = LibraryState(
            items = listOf(SampleLibraryItem, SampleShowItem),
            commit = "3f2a1b0c9d8e7f6a5b4c3d2e1f0a9b8c7d6e5f4a",
            builtAt = "2026-12-07T04:11:19Z",
            checkedAt = System.currentTimeMillis() - 5 * 60_000,
        )

        val AllGranted = PermissionStatus(
            notificationAccess = true,
            bluetoothPermissions = true,
            postNotifications = true,
            bluetoothSupported = true,
            bluetoothEnabled = true,
            batteryOptimizationIgnored = false,
            appleMusicInstalled = true,
        )

        fun sampleConnected(): ConnectionState = ConnectionState.Connected(SampleDevice, SampleInfo, mtu = 517)

        fun sampleNowPlaying(
            status: PlaybackStatus = PlaybackStatus.PLAYING,
            artwork: Bitmap? = sampleArtwork(),
        ): NowPlaying = NowPlaying(
            packageName = "com.apple.android.music",
            appLabel = "Apple Music",
            title = "Midnight City Lights (Extended Mix)",
            artist = "The Neon Harbor",
            album = "Afterglow",
            durationMs = 243_000,
            artwork = artwork,
            status = status,
            positionMs = 71_000,
            positionUpdatedAt = SystemClock.elapsedRealtime(),
            playbackSpeed = 1f,
            actions = MediaActions.ALL,
        )

        fun sampleScan(): ScanState {
            val now = SystemClock.elapsedRealtime()
            return ScanState(
                isScanning = true,
                devices = listOf(
                    ScannedDevice("24:6F:28:44:91:0A", "MusicLink-910A", rssi = -58, isMusicLink = true, lastSeenAt = now),
                    ScannedDevice("7C:9E:BD:10:22:31", "Desk Display", rssi = -71, isMusicLink = true, lastSeenAt = now),
                    ScannedDevice("C4:4F:33:0B:7E:19", null, rssi = -86, isMusicLink = false, lastSeenAt = now),
                ),
            )
        }

        fun sampleStats(): LinkStats = LinkStats(
            mtu = 517,
            phy = "2M",
            rssi = -61,
            connectedSince = SystemClock.elapsedRealtime() - 754_000,
            bytesSent = 1_482_331,
            packetsSent = 3_118,
            commandsReceived = 42,
            lastArtBytes = 18_734,
            lastArtMillis = 312,
            lastArtStatus = "OK",
            lastArtPreview = sampleArtwork(size = 240),
            artTransferProgress = null,
        )

        fun sampleLogs(): List<LogEntry> {
            val now = System.currentTimeMillis()
            // Most recent first, with unique ids (the Diagnostics list is keyed on them).
            return listOf(
                LogEntry(now - 1_000, LogEntry.Level.INFO, "Link", "ART_STATUS OK (artId 7, 18734 bytes, 312 ms)", id = 5),
                LogEntry(now - 4_000, LogEntry.Level.DEBUG, "Gatt", "MTU 517, PHY 2M", id = 4),
                LogEntry(now - 9_000, LogEntry.Level.WARN, "Media", "Artwork arrived late; re-sending", id = 3),
                LogEntry(now - 15_000, LogEntry.Level.ERROR, "Gatt", "Connection lost (status 8); retrying in 2 s", id = 2),
                LogEntry(now - 20_000, LogEntry.Level.INFO, "Core", "Connecting to MusicLink-2B3C", id = 1),
            )
        }

        /** A synthetic album cover: warm gradient with soft light blooms. */
        fun sampleArtwork(size: Int = 600): Bitmap {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val side = size.toFloat()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = LinearGradient(
                0f, 0f, side, side,
                intArrayOf(0xFF1B1446.toInt(), 0xFFB0307E.toInt(), 0xFFFF9E5E.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, side, side, paint)
            paint.shader = RadialGradient(
                side * 0.7f, side * 0.32f, side * 0.32f,
                0xCCFFE3B0.toInt(), 0x00FFE3B0, Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(side * 0.7f, side * 0.32f, side * 0.32f, paint)
            paint.shader = RadialGradient(
                side * 0.22f, side * 0.78f, side * 0.4f,
                0x995E2BFF.toInt(), 0x005E2BFF, Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(side * 0.22f, side * 0.78f, side * 0.4f, paint)
            return bitmap
        }
    }
}
