package com.havi.musiclink.core.model

// Pure Kotlin (no android.* imports): shared with the library package and its JVM tests.

/**
 * One thing the Library offers: a program built for one board, or a show (an animation the
 * display plays as its screensaver), made by GitHub Actions (firmware/library, published as the
 * release "library").
 */
data class LibraryItem(
    val id: String,
    /** [KIND_PROGRAM] (a whole firmware, over Wi-Fi) or [KIND_SHOW] (over Bluetooth). */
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
    /**
     * Programs: earlier versions still published, newest first, to roll back to
     * (docs/LIBRARY-ROLLBACK.md). Each is this item with another build; their own list is empty.
     */
    val older: List<LibraryItem> = emptyList(),
) {
    val isShow: Boolean get() = kind == KIND_SHOW

    /** This build or one of [older] with [build]; null if neither. */
    fun build(build: String): LibraryItem? = if (build == this.build) this else older.firstOrNull { it.build == build }

    companion object {
        const val KIND_PROGRAM = "program"
        const val KIND_SHOW = "show"
    }
}

/** One show on the display (SHOWS, PROTOCOL.md §11.2). */
data class ShowEntry(val id: String, val build: String, val size: Long)

/** The shows the display keeps (SHOWS, §11.2). */
data class DeviceShows(
    /** The largest show that fits next to the stored ones. */
    val freeBytes: Long,
    val totalBytes: Long,
    /** The screensaver's show id, "" = none. */
    val screensaver: String,
    /** How long the music must be stopped before it starts. */
    val delaySec: Int,
    val items: List<ShowEntry>,
    /** v1.9 §17: the picture mode's show id, "" = none (or the device has no picture mode). */
    val picture: String = "",
) {
    fun entry(id: String): ShowEntry? = items.firstOrNull { it.id == id }

    /** The user's own pictures (song art's two slots aside). */
    val pictures: List<ShowEntry> get() = items.filter { it.id.startsWith(PICTURE_PREFIX) && it.id !in SONG_ART_SLOTS }

    /** Library shows (the screensaver choices): no pictures. */
    val animations: List<ShowEntry> get() = items.filterNot { it.id.startsWith(PICTURE_PREFIX) }

    companion object {
        /** v1.9: pictures are shows whose id starts with this (never picked as the screensaver). */
        const val PICTURE_PREFIX = "pic-"

        /** Song art takes turns between these two (one shows while the next arrives). */
        val SONG_ART_SLOTS = listOf("pic-art-a", "pic-art-b")
    }
}

/** What a display last reported running over Bluetooth (docs/LIBRARY-ROLLBACK.md). */
data class DisplayProgram(
    /** Its INFO buildId ("<id>@<version>+<commit>"), "" if it never reported one. */
    val build: String,
    /** System.currentTimeMillis() when it last reported it; 0 if unknown. */
    val seenAt: Long,
    /** "<id>@<version>" of every program it has run (the most recent few). */
    val ran: Set<String>,
    /** The build of the last install that was sent but never came back running; null if none since. */
    val didntStart: String?,
) {
    /** The versions of program [itemId] it has run. */
    fun versionsOf(itemId: String): Set<String> =
        ran.mapNotNull { r -> r.substringAfter('@', "").takeIf { r.substringBefore('@') == itemId } }.toSet()
}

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

    /** Sending the program (or show) to the display (progress 0..1). */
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

    /** A show doesn't fit next to the ones already on the display. */
    NO_ROOM,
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

        /** A show: on the display in this build, in another one, or not at all. */
        fun ofShow(item: LibraryItem, shows: DeviceShows?): InstallAction {
            val entry = shows?.entry(item.id) ?: return INSTALL
            return if (entry.build == item.build) INSTALLED else UPDATE
        }
    }
}

/** v1.9: picture mode on the phone's side (adding photos and GIFs, and song art). */
data class PictureState(
    /** Song art: the phone draws a pixel scene for each part of the song (instead of your pictures). */
    val songArt: Boolean = false,
    /** A photo or GIF being made or sent; null when idle. */
    val adding: PictureAdding? = null,
    /** What the last add came to, until the next one; null if nothing to say. */
    val lastAdd: PictureAddResult? = null,
    /** Song art for the current song: its parts and which one shows; null when off or not playing. */
    val songArtNow: SongArtNow? = null,
)

data class PictureAdding(val name: String, val sending: Boolean, val progress: Float)

sealed interface PictureAddResult {
    /** Sent. The flags say what had to give to fit (all false: as it was). */
    data class Added(val id: String, val qualityLowered: Boolean, val slowed: Boolean, val shortened: Boolean) : PictureAddResult

    data object TooBig : PictureAddResult
    data object CantRead : PictureAddResult
    data object NoRoom : PictureAddResult
    data object NotConnected : PictureAddResult

    /** The connected display has no picture mode (or its screen size is unknown). */
    data object NotSupported : PictureAddResult

    /** The display said no (its status code, PROTOCOL §11). */
    data class Refused(val code: Int) : PictureAddResult
}

/** [parts] scenes for this song, [showing] the one on screen (-1 before the first arrives). */
data class SongArtNow(val trackId: Long, val parts: Int, val showing: Int, val fromAi: Boolean)
