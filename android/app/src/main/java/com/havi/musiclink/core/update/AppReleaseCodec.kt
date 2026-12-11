package com.havi.musiclink.core.update

import com.havi.musiclink.core.lyrics.MiniJson
import com.havi.musiclink.core.model.AppRelease

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** app.json, written by the Build workflow next to MusicLink.apk in the GitHub release "app". */
internal object AppReleaseCodec {
    const val SCHEMA = 1
    private val FILE_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,99}\.apk""")
    private val HEX64 = Regex("[0-9a-f]{64}")

    /** Largest APK the app will download. */
    const val MAX_APK_BYTES = 64L * 1024 * 1024

    /** Throws IllegalArgumentException for anything that isn't a usable app.json. */
    fun parse(json: String): AppRelease {
        val root = MiniJson.parse(json) as? Map<*, *> ?: throw IllegalArgumentException("not a JSON object")
        val schema = (root["schema"] as? Double)?.toInt() ?: throw IllegalArgumentException("no schema")
        require(schema in 1..SCHEMA) { "layout $schema is newer than this app" }
        val versionCode = (root["versionCode"] as? Double)?.toInt()?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("no versionCode")
        val file = (root["file"] as? String)?.takeIf { FILE_NAME.matches(it) } ?: throw IllegalArgumentException("bad file name")
        val size = (root["size"] as? Double)?.toLong()?.takeIf { it in 1..MAX_APK_BYTES }
            ?: throw IllegalArgumentException("bad size")
        val sha256 = (root["sha256"] as? String)?.lowercase()?.takeIf { HEX64.matches(it) }
            ?: throw IllegalArgumentException("bad sha256")
        return AppRelease(
            versionCode = versionCode,
            versionName = (root["versionName"] as? String)?.takeIf { it.isNotBlank() } ?: versionCode.toString(),
            commit = root["commit"] as? String,
            builtAt = root["builtAt"] as? String,
            file = file,
            size = size,
            sha256 = sha256,
        )
    }

    /** The URL of [file] next to app.json at [listUrl]. */
    fun resolve(listUrl: String, file: String): String = listUrl.substringBeforeLast('/') + "/" + file
}
