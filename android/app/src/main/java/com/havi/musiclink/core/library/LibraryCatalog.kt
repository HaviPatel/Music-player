package com.havi.musiclink.core.library

import com.havi.musiclink.core.lyrics.MiniJson
import com.havi.musiclink.core.model.BuildId
import com.havi.musiclink.core.model.LibraryItem
import com.havi.musiclink.core.protocol.ShowIds

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * The published Library list (library.json, written by firmware/scripts/build_library.py and put
 * next to the programs in the GitHub release "library").
 */
internal data class LibraryCatalog(
    val schema: Int,
    val commit: String?,
    val builtAt: String?,
    val items: List<LibraryItem>,
) {
    companion object {
        /** The newest list layout this app understands. */
        const val SCHEMA = 1

        private val FILE_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,99}""")
        private val HEX32 = Regex("[0-9a-f]{32}")
        private val HEX64 = Regex("[0-9a-f]{64}")

        /** Largest program the app will download (the C3's app slot is 1,310,720 bytes). */
        const val MAX_PROGRAM_BYTES = 4L * 1024 * 1024

        /** Largest show (the C3's show store holds 1,433,600 bytes). */
        const val MAX_SHOW_BYTES = 2L * 1024 * 1024

        /**
         * Parses library.json. Throws IllegalArgumentException for something that isn't a Library
         * list or a newer layout; items this app can't use (unknown kind, odd file names, bad
         * checksums) are left out.
         */
        fun parse(json: String): LibraryCatalog {
            val root = MiniJson.parse(json) as? Map<*, *> ?: throw IllegalArgumentException("not a JSON object")
            val schema = (root["schema"] as? Double)?.toInt() ?: throw IllegalArgumentException("no schema")
            require(schema in 1..SCHEMA) { "list layout $schema is newer than this app (update the app)" }
            // A missing or non-list "items" is a broken list, not an empty Library (refresh() keeps the
            // previous one on this exception); an empty list is fine.
            val rawItems = root["items"] as? List<*> ?: throw IllegalArgumentException("no items list")
            val items = rawItems.mapNotNull { item(it as? Map<*, *>) }
            return LibraryCatalog(
                schema = schema,
                commit = root["commit"] as? String,
                builtAt = root["builtAt"] as? String,
                items = items.distinctBy { it.id },
            )
        }

        private fun item(m: Map<*, *>?): LibraryItem? {
            if (m == null) return null
            fun text(key: String): String? = (m[key] as? String)?.takeIf { it.isNotBlank() }
            val kind = text("kind") ?: return null
            val maxBytes = when (kind) {
                LibraryItem.KIND_PROGRAM -> MAX_PROGRAM_BYTES
                LibraryItem.KIND_SHOW -> MAX_SHOW_BYTES
                else -> return null // a kind from a newer app
            }
            val id = text("id") ?: return null
            if (kind == LibraryItem.KIND_SHOW && !ShowIds.isValid(id)) return null // it is the show's id on the display
            val file = text("file")?.takeIf { FILE_NAME.matches(it) } ?: return null
            val size = (m["size"] as? Double)?.toLong()?.takeIf { it in 1..maxBytes } ?: return null
            val md5 = text("md5")?.lowercase()?.takeIf { HEX32.matches(it) } ?: return null
            val sha256 = text("sha256")?.lowercase()?.takeIf { HEX64.matches(it) } ?: return null
            val item = LibraryItem(
                id = id,
                kind = kind,
                name = text("name") ?: return null,
                summary = text("summary").orEmpty(),
                version = text("version") ?: return null,
                build = text("build") ?: return null,
                board = text("board").orEmpty(),
                boardName = text("boardName") ?: text("board").orEmpty(),
                file = file,
                size = size,
                md5 = md5,
                sha256 = sha256,
                preview = text("preview")?.takeIf { FILE_NAME.matches(it) },
            )
            if (kind != LibraryItem.KIND_PROGRAM) return item
            // Earlier versions to roll back to (docs/LIBRARY-ROLLBACK.md): the same program in
            // another build. Bad ones are left out like bad items; the current version never repeats.
            val older = (m["older"] as? List<*>).orEmpty()
                .mapNotNull { olderBuild(item, it as? Map<*, *>) }
                .filter { it.version != item.version }
                .distinctBy { it.version }
                .take(MAX_OLDER)
            return item.copy(older = older)
        }

        /** An entry of a program's "older" list, as a copy of [current] with that build's file. */
        private fun olderBuild(current: LibraryItem, m: Map<*, *>?): LibraryItem? {
            if (m == null) return null
            fun text(key: String): String? = (m[key] as? String)?.takeIf { it.isNotBlank() }
            val build = text("build") ?: return null
            if (BuildId.from(build)?.id != current.id) return null // another program's build
            return current.copy(
                version = text("version") ?: return null,
                build = build,
                file = text("file")?.takeIf { FILE_NAME.matches(it) } ?: return null,
                size = (m["size"] as? Double)?.toLong()?.takeIf { it in 1..MAX_PROGRAM_BYTES } ?: return null,
                md5 = text("md5")?.lowercase()?.takeIf { HEX32.matches(it) } ?: return null,
                sha256 = text("sha256")?.lowercase()?.takeIf { HEX64.matches(it) } ?: return null,
                older = emptyList(),
            )
        }

        /** At most this many earlier versions per program (the build keeps 3). */
        const val MAX_OLDER = 5

        /** The URL of [file] next to the list at [catalogUrl]. */
        fun resolve(catalogUrl: String, file: String): String = catalogUrl.substringBeforeLast('/') + "/" + file
    }
}
