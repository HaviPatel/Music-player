package com.havi.musiclink.core.library

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import com.havi.musiclink.BuildConfig
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.link.LinkEngine
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.BuildId
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DisplayProgram
import com.havi.musiclink.core.model.InstallProblem
import com.havi.musiclink.core.model.InstallState
import com.havi.musiclink.core.model.InstallStep
import com.havi.musiclink.core.model.LibraryItem
import com.havi.musiclink.core.model.LibraryState
import com.havi.musiclink.core.protocol.ShowFile
import com.havi.musiclink.core.protocol.ShowStatusCode
import com.havi.musiclink.core.protocol.UpdateSecrets
import com.havi.musiclink.core.protocol.UpdateStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The Library: the list of programs and shows published on GitHub (the release "library", see
 * firmware/library) and installing one on the connected display. A show (§11) goes over Bluetooth
 * (download, check, SHOW_BEGIN … SHOW_END). A program (§10):
 *
 * 1. download the program from GitHub and check its SHA-256 / MD5;
 * 2. ask the display over Bluetooth to start its updater (UPDATE_MODE with this phone's secret
 *    for it); it answers with the updater's hotspot name and restarts;
 * 3. join that hotspot (Android asks the user once) and send the program over HTTP;
 * 4. reconnect over Bluetooth and check the display now reports the new build.
 *
 * The list is kept on disk so the Library shows without a network.
 */
internal class LibraryManager(
    context: Context,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val engine: LinkEngine,
    private val connection: StateFlow<ConnectionState>,
    /** Starts (or restarts) connecting to the device over Bluetooth. */
    private val reconnect: (BleDevice) -> Unit,
    /** Changes whenever the user connects, disconnects or forgets a device: their choice wins over an install. */
    private val linkChoice: () -> Long,
    private val catalogUrl: String = BuildConfig.LIBRARY_URL,
) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "library").apply { mkdirs() }
    private val cache = File(app.cacheDir, "library").apply { mkdirs() }
    private val prefs = app.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val random = SecureRandom()

    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    private val _install = MutableStateFlow<InstallState>(InstallState.Idle)
    val install: StateFlow<InstallState> = _install.asStateFlow()

    private var refreshJob: Job? = null
    private var installJob: Job? = null

    @Volatile
    private var updater: UpdaterClient? = null

    @Volatile
    private var download: HttpURLConnection? = null

    private val _seen = MutableStateFlow<Map<String, DisplayProgram>>(emptyMap())

    /** What each display (by address) last reported running, and the versions it ran (docs/LIBRARY-ROLLBACK.md). */
    val seen: StateFlow<Map<String, DisplayProgram>> = _seen.asStateFlow()

    init {
        // Just the saved list: the network check happens when the Library is opened (refresh()).
        scope.launch { withContext(Dispatchers.IO) { loadSaved() } }
        scope.launch {
            withContext(Dispatchers.IO) { loadSeen() }
            connection.collect { state ->
                val connected = state as? ConnectionState.Connected ?: return@collect
                val build = connected.info.buildId
                if (build.isNotEmpty()) withContext(Dispatchers.IO) { rememberRunning(connected.device.address, build) }
            }
        }
    }

    // ---- what the display runs --------------------------------------------------------------

    private fun loadSeen() {
        val out = HashMap<String, DisplayProgram>()
        for (key in prefs.all.keys) {
            if (!key.startsWith(KEY_SEEN)) continue
            val address = key.removePrefix(KEY_SEEN)
            out[address] = DisplayProgram(
                build = prefs.getString(key, null) ?: continue,
                seenAt = prefs.getLong(KEY_SEEN_AT + address, 0L),
                ran = readRan(address),
                didntStart = prefs.getString(KEY_DIDNT_START + address, null),
            )
        }
        _seen.update { out + it }
    }

    /** The display at [address] reports [build] over Bluetooth: it started, so it works. */
    private fun rememberRunning(address: String, build: String) {
        val before = _seen.value[address] ?: prefs.getString(KEY_SEEN + address, null)?.let {
            DisplayProgram(it, 0L, readRan(address), null)
        }
        // (the connection's state changes often while connected: write when something changed)
        if (before != null && before.build == build && before.didntStart == null &&
            System.currentTimeMillis() - before.seenAt < SEEN_REFRESH_MS
        ) {
            return
        }
        // "id@version" of the builds it ran (versions count, not commits: each push rebuilds)
        val ran = BuildId.from(build)?.let { id ->
            (before?.ran.orEmpty() - "${id.id}@${id.version}").toList().takeLast(MAX_RAN - 1) + "${id.id}@${id.version}"
        }?.let { LinkedHashSet(it) } ?: before?.ran.orEmpty()
        val now = DisplayProgram(build, System.currentTimeMillis(), ran, didntStart = null)
        prefs.edit()
            .putString(KEY_SEEN + address, build)
            .putLong(KEY_SEEN_AT + address, now.seenAt)
            .putString(KEY_RAN_LIST + address, ran.joinToString(RAN_SEPARATOR))
            .remove(KEY_RAN + address)
            .remove(KEY_DIDNT_START + address)
            .apply()
        _seen.update { it + (address to now) }
    }

    /**
     * The builds the display at [address] ran, oldest first. Kept as one string in that order: a
     * string set comes back from the preferences in no order, and trimming it to the newest few
     * then dropped versions at random. (Older copies still have only the set: read once.)
     */
    private fun readRan(address: String): Set<String> {
        prefs.getString(KEY_RAN_LIST + address, null)?.let { list ->
            return LinkedHashSet(list.split(RAN_SEPARATOR).filter { it.isNotEmpty() })
        }
        return prefs.getStringSet(KEY_RAN + address, null).orEmpty()
    }

    /** An install of [build] on [address] was sent but the display never came back running it. */
    private fun rememberDidntStart(address: String, build: String) {
        prefs.edit().putString(KEY_DIDNT_START + address, build).apply()
        _seen.update { map ->
            val old = map[address] ?: DisplayProgram(build = "", seenAt = 0L, ran = emptySet(), didntStart = null)
            map + (address to old.copy(didntStart = build))
        }
    }

    // ---- the list ---------------------------------------------------------------------------

    /** Downloads the list (and the preview pictures) again. */
    fun refresh() {
        if (refreshJob?.isActive == true) return
        _state.update { it.copy(loading = true, error = null) }
        refreshJob = scope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    val json = String(httpGet(catalogUrl, MAX_LIST_BYTES), Charsets.UTF_8)
                    val catalog = LibraryCatalog.parse(json)
                    File(dir, LIST_FILE).writeText(json)
                    val previews = fetchPreviews(catalog, sameBuild = catalog.commit != null && catalog.commit == _state.value.commit)
                    _state.update {
                        it.copy(
                            items = catalog.items,
                            commit = catalog.commit,
                            builtAt = catalog.builtAt,
                            checkedAt = System.currentTimeMillis(),
                            previews = previews,
                        )
                    }
                    prefs.edit().putLong(KEY_CHECKED_AT, System.currentTimeMillis()).apply()
                    log.i(TAG, "Library: ${catalog.items.size} item(s) from ${catalog.commit?.take(7) ?: "?"}")
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    log.w(TAG, "Library list not downloaded: ${e.message ?: e.javaClass.simpleName}")
                    e.message ?: "no connection"
                } catch (e: IllegalArgumentException) {
                    log.w(TAG, "Library list unreadable: ${e.message}")
                    e.message ?: "unreadable list"
                }
            }
            _state.update { it.copy(loading = false, error = error) }
        }
    }

    private fun loadSaved() {
        val file = File(dir, LIST_FILE)
        if (!file.isFile) return
        try {
            val catalog = LibraryCatalog.parse(file.readText())
            val previews = catalog.items.mapNotNull { item ->
                previewFile(item).takeIf { it.isFile }?.let { item.id to it.path }
            }.toMap()
            val checkedAt = prefs.getLong(KEY_CHECKED_AT, 0L).takeIf { it > 0 }
            _state.update {
                if (it.items.isNotEmpty()) it else it.copy(
                    items = catalog.items,
                    commit = catalog.commit,
                    builtAt = catalog.builtAt,
                    checkedAt = checkedAt,
                    previews = previews,
                )
            }
        } catch (e: IOException) {
            log.w(TAG, "Saved Library list unreadable: ${e.message}")
        } catch (e: IllegalArgumentException) {
            log.w(TAG, "Saved Library list unreadable: ${e.message}")
        }
    }

    private fun previewFile(item: LibraryItem): File {
        val ext = item.preview?.substringAfterLast('.', "png")?.lowercase() ?: "png"
        return File(dir, "preview-${item.id}.$ext")
    }

    /** Downloads the pictures; [sameBuild]: the list is the one already shown, keep pictures we have. */
    private fun fetchPreviews(catalog: LibraryCatalog, sameBuild: Boolean): Map<String, String> {
        val out = HashMap<String, String>()
        for (item in catalog.items) {
            val name = item.preview ?: continue
            val file = previewFile(item)
            if (sameBuild && file.isFile) {
                out[item.id] = file.path
                continue
            }
            try {
                val bytes = httpGet(LibraryCatalog.resolve(catalogUrl, name), MAX_PREVIEW_BYTES)
                val tmp = File(dir, file.name + ".part")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) tmp.delete()
            } catch (e: IOException) {
                log.w(TAG, "Preview for ${item.id} not downloaded: ${e.message}")
            }
            if (file.isFile) out[item.id] = file.path
        }
        return out
    }

    // ---- installing -------------------------------------------------------------------------

    /**
     * Installs [itemId] (with [build], one of its earlier versions: Roll Back) on the connected
     * display. With [overWifi] it skips the Bluetooth step and
     * goes straight to the display's hotspot (for a display already in update mode, e.g. after a
     * program that didn't start); that needs an earlier install from this phone.
     */
    fun install(itemId: String, overWifi: Boolean = false, build: String? = null) {
        if (installJob?.isActive == true) return
        val current = _state.value.items.firstOrNull { it.id == itemId } ?: return
        // [build]: one of its earlier versions (Roll Back); the install itself is the same
        val item = if (build == null) current else current.build(build) ?: return
        _install.value = InstallState.Running(item.id, InstallStep.DOWNLOADING, 0f)
        installJob = scope.launch { runInstall(item, overWifi) }
    }

    fun cancelInstall() {
        updater?.cancel()
        download?.disconnect()
        installJob?.cancel()
    }

    /** Forget a finished (or failed) install, back to [InstallState.Idle]. */
    fun dismissInstall() {
        if (installJob?.isActive == true) return
        _install.value = InstallState.Idle
    }

    /** True if this phone already knows the update-mode hotspot of [device] (an earlier install). */
    fun knowsHotspot(device: BleDevice): Boolean =
        prefs.getString(KEY_SSID + device.address, null) != null && prefs.getString(KEY_SECRET + device.address, null) != null

    /**
     * A display this phone installed on before and can reach on its update Wi-Fi without Bluetooth:
     * the one installed on last. For a display waiting in its updater ("Didn't start", §10.4) even
     * after the user forgot it, where Bluetooth can't find it.
     */
    fun rescueDevice(): BleDevice? {
        val last = prefs.getString(KEY_LAST, null)
        val address = last?.takeIf { knowsHotspot(BleDevice(it, null)) }
            ?: prefs.all.keys.filter { it.startsWith(KEY_SSID) }.map { it.removePrefix(KEY_SSID) }
                .sorted().firstOrNull { knowsHotspot(BleDevice(it, null)) }
            ?: return null
        val name = prefs.getString(KEY_NAME + address, null) ?: prefs.getString(KEY_SSID + address, null)
        return BleDevice(address, name)
    }

    private class Stop(val problem: InstallProblem, val detail: String? = null) : Exception(detail)

    private suspend fun runInstall(item: LibraryItem, overWifi: Boolean) {
        fun step(step: InstallStep, progress: Float? = null) {
            _install.value = InstallState.Running(item.id, step, progress)
        }
        try {
            val result = if (item.isShow) showSteps(item, ::step) else installSteps(item, overWifi, ::step)
            _install.value = InstallState.Done(item.id, result)
            log.i(TAG, "Installed ${item.build}")
        } catch (e: Stop) {
            log.w(TAG, "Install of ${item.id} stopped: ${e.problem}${e.detail?.let { " ($it)" } ?: ""}")
            _install.value = InstallState.Failed(item.id, e.problem, e.detail)
        } catch (e: CancellationException) {
            log.i(TAG, "Install of ${item.id} cancelled")
            _install.value = InstallState.Failed(item.id, InstallProblem.CANCELLED)
            throw e
        } catch (e: Exception) { // never leave the page showing a step that will never end
            log.e(TAG, "Install of ${item.id} failed unexpectedly", e)
            _install.value = InstallState.Failed(item.id, InstallProblem.INTERNAL, e.message ?: e.javaClass.simpleName)
        } finally {
            updater = null
            download = null
        }
    }

    /** Returns the build the display reports afterwards; throws [Stop] with the reason otherwise. */
    private suspend fun installSteps(
        item: LibraryItem,
        overWifi: Boolean,
        step: (InstallStep, Float?) -> Unit,
    ): String {
        val choice = linkChoice()
        val device: BleDevice
        if (overWifi) {
            device = (connection.value as? ConnectionState.Connected)?.device
                ?: (connection.value as? ConnectionState.Connecting)?.device
                ?: (connection.value as? ConnectionState.Disconnected)?.device
                ?: rescueDevice() // (forgotten, but still waiting on its Wi-Fi)
                ?: throw Stop(InstallProblem.NOT_CONNECTED)
            if (!knowsHotspot(device)) throw Stop(InstallProblem.NOT_CONNECTED, "no earlier install from this phone")
        } else {
            val connected = connection.value as? ConnectionState.Connected ?: throw Stop(InstallProblem.NOT_CONNECTED)
            if (!connected.info.supportsUpdateMode) throw Stop(InstallProblem.NOT_SUPPORTED, connected.info.firmwareName)
            device = connected.device
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw Stop(InstallProblem.OLD_ANDROID)
        val wifi = app.getSystemService(WifiManager::class.java)
        if (wifi?.isWifiEnabled != true) throw Stop(InstallProblem.WIFI_OFF)

        // 1. The program, checked.
        step(InstallStep.DOWNLOADING, 0f)
        val image = withContext(Dispatchers.IO) { program(item) { p -> step(InstallStep.DOWNLOADING, p) } }

        // 2. The display starts its updater (or is already in it).
        val secret = secretFor(device)
        val ssid: String
        if (overWifi) {
            ssid = prefs.getString(KEY_SSID + device.address, null) ?: throw Stop(InstallProblem.NOT_CONNECTED)
        } else {
            step(InstallStep.ASKING_DISPLAY, null)
            // The download took a while: still the same display? (Another one would get this one's secret.)
            val still = connection.value as? ConnectionState.Connected
            if (still == null || still.device.address != device.address) throw Stop(InstallProblem.NOT_CONNECTED)
            val reply = engine.requestUpdateMode(secret) ?: throw Stop(InstallProblem.NO_ANSWER)
            when (reply.status) {
                UpdateStatusCode.READY -> Unit
                UpdateStatusCode.NO_UPDATER -> throw Stop(InstallProblem.NO_UPDATER)
                UpdateStatusCode.UPDATER_TOO_OLD -> throw Stop(InstallProblem.UPDATER_TOO_OLD)
                UpdateStatusCode.BAD_SECRET, null -> throw Stop(InstallProblem.REJECTED, "status ${reply.code}")
            }
            if (reply.ssid.isEmpty()) throw Stop(InstallProblem.REJECTED, "no hotspot name")
            ssid = reply.ssid
            prefs.edit()
                .putString(KEY_SSID + device.address, ssid)
                .putString(KEY_NAME + device.address, device.name)
                .putString(KEY_LAST, device.address)
                .apply()
            delay(HANDOVER_MS) // it restarts into the updater and opens the hotspot
        }

        // 3. Its hotspot: check it's the updater, then send the program.
        step(InstallStep.JOINING_WIFI, null)
        val hotspot = DeviceHotspot(app)
        val sent = hotspot.use(ssid, secret, JOIN_TIMEOUT_MS) { network ->
            val client = UpdaterClient({ url -> network.openConnection(url) as HttpURLConnection })
            updater = client
            val info = updaterInfo(client) ?: throw Stop(InstallProblem.UPDATER_UNREACHABLE)
            log.i(TAG, "On the display's Wi-Fi: ${info.updater}, ${info.program.ifEmpty { "no program" }}, room for ${info.slotBytes} B")
            if (info.slotBytes in 1 until image.size) throw Stop(InstallProblem.TOO_BIG, "${image.size} > ${info.slotBytes} bytes")
            step(InstallStep.SENDING, 0f)
            try {
                blockingIo(onCancel = client::cancel) {
                    client.upload(image, item.md5, secret) { done, total -> step(InstallStep.SENDING, done.toFloat() / total) }
                }
            } catch (e: UpdaterClient.UpdaterException) {
                throw Stop(InstallProblem.REJECTED, e.message)
            } catch (e: IOException) {
                throw Stop(InstallProblem.UPLOAD_FAILED, e.message)
            }
            true
        } ?: throw Stop(InstallProblem.WIFI_NOT_JOINED)
        check(sent)

        // 4. Back on Bluetooth, running the new build? Unless the user disconnected, forgot the
        // device or picked another one meanwhile: then the program is sent, and checking it would
        // undo their choice.
        fun reconnectIfStillWanted() {
            if (linkChoice() != choice) throw Stop(InstallProblem.CANCELLED, "sent; not checked (you disconnected)")
            reconnect(device)
        }
        step(InstallStep.RESTARTING, null)
        delay(RESTART_MS)
        reconnectIfStillWanted()
        val back = withTimeoutOrNull(COME_BACK_MS) {
            coroutineScope {
                val nudge = launch {
                    for (wait in NUDGES_MS) {
                        delay(wait)
                        if (connection.value !is ConnectionState.Connected) reconnectIfStillWanted()
                    }
                }
                val connected = connection.first { it is ConnectionState.Connected && it.device.address == device.address }
                nudge.cancel()
                connected as ConnectionState.Connected
            }
        }
        if (back == null) {
            // Still in the updater after its 3 tries (§10.4)? Then it's on its hotspot again.
            withContext(Dispatchers.IO) { rememberDidntStart(device.address, item.build) }
            throw Stop(InstallProblem.DIDNT_COME_BACK)
        }
        val build = back.info.buildId
        if (build != item.build) throw Stop(InstallProblem.WRONG_BUILD, build.ifEmpty { back.info.firmwareName })
        return build
    }

    /** A show: download it, check it, send it over Bluetooth. Returns its build; throws [Stop] otherwise. */
    private suspend fun showSteps(item: LibraryItem, step: (InstallStep, Float?) -> Unit): String {
        val connected = connection.value as? ConnectionState.Connected ?: throw Stop(InstallProblem.NOT_CONNECTED)
        if (!connected.info.supportsShows) throw Stop(InstallProblem.NOT_SUPPORTED, connected.info.firmwareName)
        step(InstallStep.DOWNLOADING, 0f)
        val bytes = withContext(Dispatchers.IO) { program(item) { p -> step(InstallStep.DOWNLOADING, p) } }
        if (ShowFile.parse(bytes) == null) throw Stop(InstallProblem.CORRUPT_DOWNLOAD, "not a show file")
        engine.shows.value?.let { shows ->
            if (shows.totalBytes > 0 && bytes.size > shows.totalBytes) throw Stop(InstallProblem.TOO_BIG)
        }
        val still = connection.value as? ConnectionState.Connected
        if (still == null || still.device.address != connected.device.address) throw Stop(InstallProblem.NOT_CONNECTED)
        step(InstallStep.SENDING, 0f)
        return when (val result = engine.installShow(item.id, item.build, bytes) { p -> step(InstallStep.SENDING, p) }) {
            LinkEngine.ShowResult.Done -> item.build
            LinkEngine.ShowResult.NotSupported -> throw Stop(InstallProblem.NOT_SUPPORTED, connected.info.firmwareName)
            LinkEngine.ShowResult.NoAnswer -> throw Stop(InstallProblem.NO_ANSWER)
            LinkEngine.ShowResult.LinkLost -> throw Stop(InstallProblem.NOT_CONNECTED, "the connection dropped")
            is LinkEngine.ShowResult.Refused -> throw when (result.status) {
                ShowStatusCode.NO_SPACE -> Stop(InstallProblem.NO_ROOM)
                ShowStatusCode.BAD_DATA -> Stop(InstallProblem.UPLOAD_FAILED, "it arrived damaged")
                ShowStatusCode.ABORTED -> Stop(InstallProblem.UPLOAD_FAILED, "interrupted")
                else -> Stop(InstallProblem.REJECTED, ShowStatusCode.label(result.code))
            }
        }
    }

    /** GET /info, retried while the updater is still starting its web server. */
    private suspend fun updaterInfo(client: UpdaterClient): UpdaterClient.Info? {
        val until = System.currentTimeMillis() + INFO_RETRY_MS
        while (true) {
            try {
                return blockingIo(onCancel = client::cancel) { client.info() }
            } catch (e: IOException) {
                if (System.currentTimeMillis() > until) {
                    log.w(TAG, "The display's updater didn't answer: ${e.message}")
                    return null
                }
            }
            delay(INFO_RETRY_PAUSE_MS)
        }
    }

    /** The program's (or show's) bytes: from the cache if already downloaded, else from GitHub; both checked. */
    private fun program(item: LibraryItem, progress: (Float) -> Unit): ByteArray {
        val cached = File(cache, "${item.sha256}.bin")
        if (cached.isFile && cached.length() == item.size) {
            val bytes = cached.readBytes()
            if (hex("SHA-256", bytes) == item.sha256) {
                cached.setLastModified(System.currentTimeMillis())
                progress(1f)
                return bytes
            }
            cached.delete()
        }
        // Keep the last few (one of them is what Roll Back goes to), the newest first.
        cache.listFiles { f -> f.name.endsWith(".bin") }?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP_DOWNLOADS - 1)?.forEach { it.delete() }
        val bytes = try {
            httpGet(LibraryCatalog.resolve(catalogUrl, item.file), item.size + 1, item.size, progress, forInstall = true)
        } catch (e: IOException) {
            throw Stop(InstallProblem.DOWNLOAD_FAILED, e.message)
        }
        if (bytes.size.toLong() != item.size || hex("SHA-256", bytes) != item.sha256 || hex("MD5", bytes) != item.md5) {
            throw Stop(InstallProblem.CORRUPT_DOWNLOAD)
        }
        cached.writeBytes(bytes)
        return bytes
    }

    /** This phone's secret for [device] (made once, kept): the hotspot password and upload key. */
    private fun secretFor(device: BleDevice): String {
        val key = KEY_SECRET + device.address
        prefs.getString(key, null)?.takeIf { UpdateSecrets.isValid(it) }?.let { return it }
        val secret = UpdateSecrets.generate(random)
        prefs.edit().putString(key, secret).apply()
        return secret
    }

    // ---- HTTP (GitHub) ----------------------------------------------------------------------

    /** [forInstall]: the install's own download, the one cancelInstall() stops (a refresh meanwhile mustn't replace it). */
    private fun httpGet(
        url: String,
        maxBytes: Long,
        expected: Long = -1,
        progress: ((Float) -> Unit)? = null,
        forInstall: Boolean = false,
    ): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        if (forInstall) download = connection
        try {
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Cache-Control", "no-cache")
            val code = connection.responseCode
            if (code != 200) throw IOException(if (code == 404) "not published yet (HTTP 404)" else "HTTP $code")
            val length = connection.contentLengthLong
            if (length > maxBytes) throw IOException("too big ($length bytes)")
            val total = if (expected > 0) expected else length
            val out = java.io.ByteArrayOutputStream(if (total in 1..maxBytes) total.toInt() else 64 * 1024)
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > maxBytes) throw IOException("too big")
                    if (progress != null && total > 0) progress((out.size().toFloat() / total).coerceAtMost(1f))
                }
            }
            return out.toByteArray()
        } finally {
            if (download === connection) download = null
            connection.disconnect()
        }
    }

    /**
     * Runs blocking network I/O on the I/O pool; cancelling the coroutine calls [onCancel] (which
     * closes the connection) so the blocked thread gets out at once.
     */
    private suspend fun <T> blockingIo(onCancel: () -> Unit, block: () -> T): T = coroutineScope {
        val job = async(Dispatchers.IO) { block() }
        try {
            job.await()
        } catch (e: CancellationException) {
            onCancel()
            throw e
        }
    }

    private fun hex(algorithm: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        private const val TAG = "Library"
        private const val LIST_FILE = "library.json"
        private const val KEY_SECRET = "secret."
        private const val KEY_SSID = "ssid."
        private const val KEY_NAME = "name."
        private const val KEY_LAST = "last_hotspot"
        private const val KEY_CHECKED_AT = "checked_at"
        private const val KEY_SEEN = "seen."
        private const val KEY_SEEN_AT = "seen_at."
        private const val KEY_RAN = "ran." // (the old unordered set; replaced by KEY_RAN_LIST)
        private const val KEY_RAN_LIST = "ranList."
        private const val RAN_SEPARATOR = "\n"
        private const val KEY_DIDNT_START = "didnt_start."

        /** How often "last seen" is written while the display stays connected. */
        private const val SEEN_REFRESH_MS = 5 * 60_000L

        /** Versions remembered per display. */
        private const val MAX_RAN = 12

        /** Program (and show) downloads kept in the cache. */
        private const val KEEP_DOWNLOADS = 3
        private const val MAX_LIST_BYTES = 256L * 1024
        private const val MAX_PREVIEW_BYTES = 1024L * 1024
        private const val HTTP_TIMEOUT_MS = 20_000
        private val USER_AGENT = "MusicLink/${BuildConfig.VERSION_NAME} (Android)"

        /** UPDATE_STATUS(READY) -> the display restarts into its updater and opens the hotspot. */
        private const val HANDOVER_MS = 1_500L

        /** Long enough for Android's "connect to device?" question and the user's tap. */
        private const val JOIN_TIMEOUT_MS = 120_000
        private const val INFO_RETRY_MS = 20_000L
        private const val INFO_RETRY_PAUSE_MS = 1_000L

        /** The updater answers, then restarts into the new program. */
        private const val RESTART_MS = 2_000L
        private const val COME_BACK_MS = 90_000L

        /** Re-start the Bluetooth connection at these points while waiting (cuts long backoffs short). */
        private val NUDGES_MS = listOf(10_000L, 15_000L, 20_000L)
    }
}
