package com.havi.musiclink.core.model

// Pure Kotlin (no android.* imports): shared with the update package and its JVM tests.

/** The newest app build GitHub Actions published (the release "app", app.json). */
data class AppRelease(
    val versionCode: Int,
    val versionName: String,
    val commit: String?,
    val builtAt: String?,
    /** File name next to app.json. */
    val file: String,
    val size: Long,
    val sha256: String,
)

/** In-app updates: what Settings ▸ App Update shows. */
sealed interface AppUpdateState {
    /** Not checked yet. */
    data object Unknown : AppUpdateState

    data object Checking : AppUpdateState

    /** This is the newest build ([checkedAt] = System.currentTimeMillis()). */
    data class UpToDate(val checkedAt: Long) : AppUpdateState

    data class Available(val release: AppRelease) : AppUpdateState

    data class Downloading(val release: AppRelease, val progress: Float) : AppUpdateState

    /** Android's "Install unknown apps" is off for Music Link: the user has to allow it once. */
    data class NeedsPermission(val release: AppRelease) : AppUpdateState

    /** Handed to Android: it asks the user, then replaces the app (and restarts it). */
    data class Installing(val release: AppRelease) : AppUpdateState

    /** [release] is set when trying again makes sense. */
    data class Failed(val reason: String, val release: AppRelease?) : AppUpdateState
}
