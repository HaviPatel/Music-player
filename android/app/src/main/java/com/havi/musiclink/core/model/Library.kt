package com.havi.musiclink.core.model

// Pure Kotlin (no android.* imports): shared with the library package and its JVM tests.

/**
 * One thing the Library offers: a program built for one board by GitHub Actions
 * (firmware/library, published as the release "library").
 */
data class LibraryItem(
    val id: String,
    /** "program" (a whole firmware); more kinds later. */
    val kind: String,
    val name: String,
    val summary: String,
    val version: String,
    /** "<id>@<version>+<commit>": what the device reports in INFO once it runs this build (§10.1). */
    val build: String,
    val board: String,
    val boardName: String,
    /** File name next to library.json. */
    val file: String,
    val size: Long,
    val md5: String,
    val sha256: String,
    /** File name of a picture of it on the screen, next to library.json; null if none. */
    val preview: String? = null,
)

/** The Library list as last downloaded (or remembered from the last download). */
data class LibraryState(
    val items: List<LibraryItem> = emptyList(),
    /** The commit it was built from and when (ISO 8601), as the list says. */
    val commit: String? = null,
    val builtAt: String? = null,
    val loading: Boolean = false,
    /** Why the last check failed; [items] may still hold the list from before. */
    val error: String? = null,
    /** System.currentTimeMillis() of the last successful check, null if never. */
    val checkedAt: Long? = null,
    /** Item id -> local file of its preview picture. */
    val previews: Map<String, String> = emptyMap(),
)

/** How far an install has got. */
enum class InstallStep {
    /** Fetching the program from GitHub (progress 0..1). */
    DOWNLOADING,

    /** Asking the display over Bluetooth to start its updater. */
    ASKING_DISPLAY,

    /** Joining the display's own Wi-Fi (Android asks the user once). */
    JOINING_WIFI,

    /** Sending the program to the display (progress 0..1). */
    SENDING,

    /** The display restarts with the new program; waiting for it on Bluetooth. */
    RESTARTING,
}

/** Why an install stopped. */
enum class InstallProblem {
    NOT_CONNECTED,
    NOT_SUPPORTED,
    NO_UPDATER,
    UPDATER_TOO_OLD,
    NO_ANSWER,
    OLD_ANDROID,
    WIFI_OFF,
    DOWNLOAD_FAILED,
    CORRUPT_DOWNLOAD,
    WIFI_NOT_JOINED,
    UPDATER_UNREACHABLE,
    TOO_BIG,
    UPLOAD_FAILED,
    REJECTED,
    DIDNT_COME_BACK,
    WRONG_BUILD,
    CANCELLED,

    /** Something this app didn't expect (the detail says what). */
    INTERNAL,
}

sealed interface InstallState {
    data object Idle : InstallState

    data class Running(val itemId: String, val step: InstallStep, val progress: Float? = null) : InstallState

    /** The display came back running [build]. */
    data class Done(val itemId: String, val build: String) : InstallState

    data class Failed(val itemId: String, val problem: InstallProblem, val detail: String? = null) : InstallState
}

/** "<id>@<version>+<commit>" (§10.1), split up; [from] returns null for anything else. */
data class BuildId(val id: String, val version: String, val commit: String) {
    /** Built on a computer from the IDE, not by GitHub. */
    val isLocal: Boolean get() = commit == "local"

    companion object {
        private val PATTERN = Regex("""([A-Za-z0-9][A-Za-z0-9._-]*)@([0-9A-Za-z.\-]+)\+([0-9A-Za-z._-]+)""")

        fun from(text: String): BuildId? =
            PATTERN.matchEntire(text.trim())?.destructured?.let { (id, version, commit) -> BuildId(id, version, commit) }
    }
}

/** What the Library shows for an item next to what the display runs. */
enum class InstallAction {
    INSTALL,
    UPDATE,
    INSTALLED;

    companion object {
        fun of(item: LibraryItem, deviceBuild: String): InstallAction {
            if (deviceBuild == item.build) return INSTALLED
            val running = BuildId.from(deviceBuild)
            return if (running != null && running.id == item.id) UPDATE else INSTALL
        }
    }
}
