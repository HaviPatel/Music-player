package com.havi.musiclink.core.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.DisplayCodec
import com.havi.musiclink.core.protocol.FrameType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "music_link_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * [AppSettings] persisted in DataStore. The in-memory [settings] flow is the source of truth
 * (updated synchronously so the UI reacts at once); every change is written back in order.
 */
internal class SettingsStore(context: Context, scope: CoroutineScope, private val log: CoreLog) {

    private object Keys {
        val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        val DEVICE_ADDRESS = stringPreferencesKey("device_address")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val SOURCE_FILTER = stringPreferencesKey("source_filter")
        val SEND_ARTWORK = booleanPreferencesKey("send_artwork")
        val MOVING_COVERS = booleanPreferencesKey("moving_covers")
        val GEMINI_FIRST = booleanPreferencesKey("gemini_first")
        val SHOW_MOVING_PARTS = booleanPreferencesKey("show_moving_parts")
        val START_ON_BOOT = booleanPreferencesKey("start_on_boot")
        val SHOW_ALL_DEVICES = booleanPreferencesKey("show_all_devices")
        val HAPTICS = booleanPreferencesKey("haptics")
        val SEND_LYRICS = booleanPreferencesKey("send_lyrics")
        val AI_LYRICS = booleanPreferencesKey("ai_lyrics")
        val AI_FREE = booleanPreferencesKey("ai_free")
        val AUTO_MODE = booleanPreferencesKey("auto_mode")
        val AUTO_ALBUM = booleanPreferencesKey("auto_album")

        /** Not part of AppSettings: the user pressed Disconnect (sticky across restarts until connect()). */
        val USER_DISCONNECTED = booleanPreferencesKey("user_disconnected")

        /** Not part of AppSettings: Settings.Global.BOOT_COUNT when the link was last started. */
        val LINK_BOOT_COUNT = intPreferencesKey("link_boot_count")

        /** Not part of AppSettings: last DISPLAY_STATE per device, "address=hex;…" (§9.2). */
        val DISPLAY_CACHE = stringPreferencesKey("display_cache")
    }

    private data class Snapshot(
        val settings: AppSettings,
        val userDisconnected: Boolean,
        val linkBootCount: Int,
        val displayCache: Map<String, DisplaySettings>,
    )

    private val dataStore = context.applicationContext.settingsDataStore

    private val _settings: MutableStateFlow<AppSettings>
    val settings: StateFlow<AppSettings>

    private val _userDisconnected: MutableStateFlow<Boolean>
    val userDisconnected: Boolean get() = _userDisconnected.value

    private val _linkBootCount: MutableStateFlow<Int>

    /** The boot (Settings.Global.BOOT_COUNT) during which the link was last started, or -1. */
    val linkBootCount: Int get() = _linkBootCount.value

    private val _displayCache: MutableStateFlow<Map<String, DisplaySettings>>

    /** Each device's last reported screen settings, by address (shown while reconnecting). */
    val displayCache: StateFlow<Map<String, DisplaySettings>>

    init {
        // Synchronous first read so the UI never flashes onboarding for an already set-up app.
        val prefs = try {
            runBlocking { dataStore.data.first() }
        } catch (e: IOException) {
            log.w(TAG, "Couldn't read settings, using defaults", e)
            emptyPreferences()
        }
        _settings = MutableStateFlow(prefs.toAppSettings())
        settings = _settings.asStateFlow()
        _userDisconnected = MutableStateFlow(prefs[Keys.USER_DISCONNECTED] ?: false)
        _linkBootCount = MutableStateFlow(prefs[Keys.LINK_BOOT_COUNT] ?: -1)
        _displayCache = MutableStateFlow(decodeDisplayCache(prefs[Keys.DISPLAY_CACHE]))
        displayCache = _displayCache.asStateFlow()

        val loaded = Snapshot(_settings.value, _userDisconnected.value, _linkBootCount.value, _displayCache.value)
        scope.launch {
            var persisted = loaded
            combine(_settings, _userDisconnected, _linkBootCount, _displayCache, ::Snapshot).collect { snapshot ->
                if (snapshot == persisted) return@collect
                try {
                    dataStore.edit { it.write(snapshot) }
                    persisted = snapshot
                } catch (e: IOException) {
                    log.e(TAG, "Couldn't save settings", e)
                }
            }
        }
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        _settings.update(transform)
    }

    fun setUserDisconnected(value: Boolean) {
        _userDisconnected.value = value
    }

    fun setLinkBootCount(value: Int) {
        _linkBootCount.value = value
    }

    /** Remembers [settings] for [address], keeping the [DISPLAY_CACHE_DEVICES] most recent devices. */
    fun rememberDisplay(address: String, settings: DisplaySettings) {
        _displayCache.update { cache ->
            if (cache[address] == settings) {
                cache
            } else {
                (cache - address).entries.toList().takeLast(DISPLAY_CACHE_DEVICES - 1).associate { it.key to it.value } +
                    (address to settings)
            }
        }
    }

    private fun Preferences.toAppSettings(): AppSettings {
        val defaults = AppSettings()
        val address = this[Keys.DEVICE_ADDRESS]
        return AppSettings(
            onboardingComplete = this[Keys.ONBOARDING_COMPLETE] ?: defaults.onboardingComplete,
            savedDevice = address?.let { BleDevice(it, this[Keys.DEVICE_NAME]) },
            autoReconnect = this[Keys.AUTO_RECONNECT] ?: defaults.autoReconnect,
            sourceFilter = enumOrDefault(this[Keys.SOURCE_FILTER], defaults.sourceFilter),
            sendArtwork = this[Keys.SEND_ARTWORK] ?: defaults.sendArtwork,
            movingCovers = this[Keys.MOVING_COVERS] ?: defaults.movingCovers,
            geminiFirst = this[Keys.GEMINI_FIRST] ?: defaults.geminiFirst,
            showMovingParts = this[Keys.SHOW_MOVING_PARTS] ?: defaults.showMovingParts,
            startOnBoot = this[Keys.START_ON_BOOT] ?: defaults.startOnBoot,
            showAllDevices = this[Keys.SHOW_ALL_DEVICES] ?: defaults.showAllDevices,
            haptics = this[Keys.HAPTICS] ?: defaults.haptics,
            sendLyrics = this[Keys.SEND_LYRICS] ?: defaults.sendLyrics,
            aiLyrics = this[Keys.AI_LYRICS] ?: defaults.aiLyrics,
            aiFree = this[Keys.AI_FREE] ?: defaults.aiFree,
            autoMode = this[Keys.AUTO_MODE] ?: defaults.autoMode,
            autoAlbum = this[Keys.AUTO_ALBUM] ?: defaults.autoAlbum,
        )
    }

    private fun MutablePreferences.write(snapshot: Snapshot) {
        val s = snapshot.settings
        this[Keys.ONBOARDING_COMPLETE] = s.onboardingComplete
        val device = s.savedDevice
        if (device == null) {
            remove(Keys.DEVICE_ADDRESS)
            remove(Keys.DEVICE_NAME)
        } else {
            this[Keys.DEVICE_ADDRESS] = device.address
            val name = device.name
            if (name == null) remove(Keys.DEVICE_NAME) else this[Keys.DEVICE_NAME] = name
        }
        this[Keys.AUTO_RECONNECT] = s.autoReconnect
        this[Keys.SOURCE_FILTER] = s.sourceFilter.name
        this[Keys.SEND_ARTWORK] = s.sendArtwork
        this[Keys.MOVING_COVERS] = s.movingCovers
        this[Keys.GEMINI_FIRST] = s.geminiFirst
        this[Keys.SHOW_MOVING_PARTS] = s.showMovingParts
        this[Keys.START_ON_BOOT] = s.startOnBoot
        this[Keys.SHOW_ALL_DEVICES] = s.showAllDevices
        this[Keys.HAPTICS] = s.haptics
        this[Keys.SEND_LYRICS] = s.sendLyrics
        this[Keys.AI_LYRICS] = s.aiLyrics
        this[Keys.AI_FREE] = s.aiFree
        this[Keys.AUTO_MODE] = s.autoMode
        this[Keys.AUTO_ALBUM] = s.autoAlbum
        this[Keys.USER_DISCONNECTED] = snapshot.userDisconnected
        this[Keys.LINK_BOOT_COUNT] = snapshot.linkBootCount
        this[Keys.DISPLAY_CACHE] = snapshot.displayCache.entries.joinToString(";") { (address, settings) ->
            address + "=" + DisplayCodec.encode(FrameType.DISPLAY_STATE, settings).joinToString("") { "%02x".format(it) }
        }
    }

    private companion object {
        const val TAG = "Settings"
        const val DISPLAY_CACHE_DEVICES = 4

        fun decodeDisplayCache(stored: String?): Map<String, DisplaySettings> {
            if (stored.isNullOrEmpty()) return emptyMap()
            val out = LinkedHashMap<String, DisplaySettings>()
            for (entry in stored.split(';')) {
                val address = entry.substringBefore('=', "")
                val hex = entry.substringAfter('=', "")
                if (address.isEmpty() || hex.length % 2 != 0) continue
                val bytes = ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toIntOrNull(16)?.toByte() ?: 0 }
                (DeviceMessage.decode(bytes) as? DeviceMessage.DisplayState)?.let { out[address] = it.settings }
            }
            return out
        }

        inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T =
            name?.let { stored -> enumValues<T>().firstOrNull { it.name == stored } } ?: default
    }
}
