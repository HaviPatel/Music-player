package com.havi.musiclink.core.library

import com.havi.musiclink.core.model.BuildId
import com.havi.musiclink.core.model.LibraryItem

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** Which earlier version the Library's Roll Back offers (docs/LIBRARY-ROLLBACK.md). */
internal object Rollback {
    /**
     * The earlier version of [item] to go back to on a display that runs [deviceBuild] ("" if
     * unknown) and has run the versions [seenVersions] of it before: the newest earlier version it
     * has run, else the newest earlier version. Never the version it runs now; null if none.
     */
    fun target(item: LibraryItem, deviceBuild: String, seenVersions: Set<String>): LibraryItem? {
        val choices = others(item, deviceBuild)
        return choices.firstOrNull { it.version in seenVersions } ?: choices.firstOrNull()
    }

    /** The earlier versions of [item], newest first, without the one the display runs now. */
    fun others(item: LibraryItem, deviceBuild: String): List<LibraryItem> {
        val running = BuildId.from(deviceBuild)?.takeIf { it.id == item.id }?.version
        return item.older.filter { it.version != running }
    }
}
