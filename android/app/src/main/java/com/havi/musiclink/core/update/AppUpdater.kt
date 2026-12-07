package com.havi.musiclink.core.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.havi.musiclink.BuildConfig
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppRelease
import com.havi.musiclink.core.model.AppUpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app updates for the sideloaded APK: GitHub Actions publishes every build of the default
 * branch as the release "app" (MusicLink.apk + app.json). This checks app.json, downloads a newer
 * APK, checks its SHA-256 and hands it to Android's PackageInstaller, which asks the user
 * ("Update this app?") and replaces the app in place. Settings and data stay: every build is signed
 * with the same key (android/app/musiclink.keystore).
 */
internal class AppUpdater(
    context: Context,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val listUrl: String = BuildConfig.APP_UPDATE_URL,
    private val installedVersion: Int = BuildConfig.VERSION_CODE,
) {
    private val app = context.applicationContext
    private val dir = File(app.cacheDir, "update")

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Unknown)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var installJob: Job? = null
    private var lastCheck = 0L

    /** Android's "Update this app?" screen for the install in progress (shown again by [install]). */
    private var confirm: Intent? = null

    init {
        // An APK from an earlier update is no longer needed (the app replacing itself got here).
        scope.launch(Dispatchers.IO) { dir.listFiles()?.forEach { it.delete() } }
    }

    /** Looks for a newer build; with [onlyIfStale], at most every [STALE_MS]. */
    fun check(onlyIfStale: Boolean = false) {
        if (onlyIfStale && System.currentTimeMillis() - lastCheck < STALE_MS) return
        if (checkJob?.isActive == true || installJob?.isActive == true) return
        val before = _state.value
        if (before is AppUpdateState.Installing) return
        _state.value = AppUpdateState.Checking
        checkJob = scope.launch {
            _state.value = try {
                val release = withContext(Dispatchers.IO) {
                    AppReleaseCodec.parse(String(get(listUrl), Charsets.UTF_8))
                }
                lastCheck = System.currentTimeMillis()
                if (release.versionCode > installedVersion) {
                    log.i(TAG, "App update available: ${release.versionName} (installed ${BuildConfig.VERSION_NAME})")
                    AppUpdateState.Available(release)
                } else {
                    AppUpdateState.UpToDate(lastCheck)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                log.w(TAG, "App update check failed: ${e.message}")
                AppUpdateState.Failed(e.message ?: "no connection", null)
            } catch (e: IllegalArgumentException) {
                log.w(TAG, "App update list unreadable: ${e.message}")
                AppUpdateState.Failed(e.message ?: "unreadable", null)
            }
        }
    }

    /**
     * Downloads and installs the available build (asks for "Install unknown apps" first if needed).
     * While installing, shows Android's question again (it may have been blocked or closed).
     */
    fun install() {
        if (_state.value is AppUpdateState.Installing) {
            if (!showConfirm()) log.w(TAG, "No update question to show")
            return
        }
        val release = when (val s = _state.value) {
            is AppUpdateState.Available -> s.release
            is AppUpdateState.NeedsPermission -> s.release
            is AppUpdateState.Failed -> s.release
            else -> null
        } ?: return
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            if (!app.packageManager.canRequestPackageInstalls()) {
                _state.value = AppUpdateState.NeedsPermission(release)
                return@launch
            }
            try {
                _state.value = AppUpdateState.Downloading(release, 0f)
                val apk = withContext(Dispatchers.IO) { download(release) }
                confirm = null
                _state.value = AppUpdateState.Installing(release)
                withContext(Dispatchers.IO) { commit(apk) }
                log.i(TAG, "Installing app ${release.versionName}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w(TAG, "App update failed: ${e.message}")
                _state.value = AppUpdateState.Failed(e.message ?: e.javaClass.simpleName, release)
            }
        }
    }

    /**
     * PackageInstaller needs the user ([intent] = its "Update this app?" screen). Android may block
     * showing it while the app is in the background (Android 14+); Settings then offers Continue.
     */
    fun onConfirmNeeded(intent: Intent) {
        confirm = intent
        if (!showConfirm()) log.w(TAG, "Couldn't show the update question; Continue in Settings shows it")
    }

    /** PackageInstaller's answer (AppInstallReceiver). On success Android restarts the app as the new version. */
    fun onInstallStatus(status: Int, message: String?) {
        val release = (_state.value as? AppUpdateState.Installing)?.release
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) confirm = null
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Unit // Android is asking the user
            PackageInstaller.STATUS_SUCCESS -> log.i(TAG, "App updated")
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                log.i(TAG, "App update cancelled")
                if (release != null) _state.value = AppUpdateState.Available(release)
            }
            else -> {
                val why = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        "Android refused it: the installed app is signed differently. Uninstall it once, then install this build."
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage."
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the install."
                    else -> message?.takeIf { it.isNotBlank() } ?: "Android couldn't install it."
                }
                log.w(TAG, "App update failed: status $status ${message.orEmpty()}")
                _state.value = AppUpdateState.Failed(why, release)
            }
        }
    }

    private fun showConfirm(): Boolean {
        val intent = confirm ?: return false
        return runCatching { app.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    private fun download(release: AppRelease): File {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "MusicLink-${release.versionCode}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(AppReleaseCodec.resolve(listUrl, release.file))
        try {
            val code = connection.responseCode
            if (code != 200) throw IOException("download: HTTP $code")
            var done = 0L
            connection.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > release.size) throw IOException("download is bigger than announced")
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        _state.value = AppUpdateState.Downloading(release, done.toFloat() / release.size)
                    }
                }
            }
            if (done != release.size) throw IOException("download incomplete")
        } finally {
            connection.disconnect()
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        if (sha != release.sha256) {
            file.delete()
            throw IOException("download damaged (checksum)")
        }
        return file
    }

    private fun commit(apk: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            // After the first update the app is its own installer, and Android 12+ may then skip the question.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("MusicLink.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(app, AppInstallReceiver::class.java).setAction(AppInstallReceiver.ACTION)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(app, sessionId, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    private fun get(url: String): ByteArray {
        val connection = open(url)
        try {
            val code = connection.responseCode
            if (code != 200) throw IOException(if (code == 404) "no app build published yet" else "HTTP $code")
            return connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_LIST_BYTES) throw IOException("list too big")
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
        useCaches = false
        setRequestProperty("User-Agent", "MusicLink/${BuildConfig.VERSION_NAME} (Android)")
        setRequestProperty("Cache-Control", "no-cache")
    }

    companion object {
        private const val TAG = "Update"
        private const val TIMEOUT_MS = 20_000
        private const val MAX_LIST_BYTES = 64 * 1024

        /** Automatic checks (app opened) at most this often. */
        const val STALE_MS = 6 * 60 * 60_000L
    }
}
