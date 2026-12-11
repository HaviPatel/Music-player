package com.havi.musiclink.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AppReleaseCodecTest {
    // What the Build workflow ("Describe the build for in-app updates") writes next to MusicLink.apk.
    private val published = """
        {
          "schema": 1,
          "versionCode": 57,
          "versionName": "1.2.57",
          "commit": "28bf3c82c922820dd22d311c29b2b8e4a05580ac",
          "builtAt": "2026-12-07T06:40:00Z",
          "file": "MusicLink.apk",
          "size": 9876543,
          "sha256": "9F86D081884C7D659A2FEAA0C55AD015A3BF4F1B2B0B822CD15D6C15B0F00A08",
          "minSdk": 26
        }
    """.trimIndent()

    private val sha = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    @Test
    fun readsWhatTheWorkflowWrites() {
        val r = AppReleaseCodec.parse(published)
        assertEquals(57, r.versionCode)
        assertEquals("1.2.57", r.versionName)
        assertEquals("28bf3c82c922820dd22d311c29b2b8e4a05580ac", r.commit)
        assertEquals("2026-12-07T06:40:00Z", r.builtAt)
        assertEquals("MusicLink.apk", r.file)
        assertEquals(9_876_543L, r.size)
        assertEquals(sha, r.sha256) // lower-cased, so it compares with the download's digest
    }

    @Test
    fun optionalFieldsMayBeMissing() {
        val r = AppReleaseCodec.parse("""{"schema":1,"versionCode":3,"file":"a.apk","size":10,"sha256":"$sha"}""")
        assertEquals("3", r.versionName)
        assertNull(r.commit)
        assertNull(r.builtAt)
    }

    @Test
    fun refusesWhatItCannotUse() {
        fun bad(json: String) = assertThrows(IllegalArgumentException::class.java) { AppReleaseCodec.parse(json) }
        val ok = mapOf(
            "schema" to "1", "versionCode" to "3", "file" to "\"a.apk\"", "size" to "10", "sha256" to "\"$sha\"",
        )
        fun with(key: String, value: String?) =
            (ok + (key to value)).filterValues { it != null }.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }

        bad("[]")
        bad("not json")
        bad(with("schema", "2")) // a newer layout than this app knows
        bad(with("schema", null))
        bad(with("versionCode", "0"))
        bad(with("versionCode", null))
        bad(with("file", "\"../evil.apk\"")) // stays next to app.json
        bad(with("file", "\"MusicLink.zip\""))
        bad(with("file", "\"sub/MusicLink.apk\""))
        bad(with("size", "0"))
        bad(with("size", "${AppReleaseCodec.MAX_APK_BYTES + 1}"))
        bad(with("sha256", "\"abc\""))
        bad(with("sha256", "\"${"g".repeat(64)}\""))
        // and the baseline really is fine
        assertEquals(3, AppReleaseCodec.parse(with("schema", "1")).versionCode)
    }

    @Test
    fun resolvesTheApkNextToTheList() {
        assertEquals(
            "https://github.com/havipatel/music-player/releases/download/app/MusicLink.apk",
            AppReleaseCodec.resolve("https://github.com/havipatel/music-player/releases/download/app/app.json", "MusicLink.apk"),
        )
    }
}
