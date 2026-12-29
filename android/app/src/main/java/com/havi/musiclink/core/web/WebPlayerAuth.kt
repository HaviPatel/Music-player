package com.havi.musiclink.core.web

import java.security.SecureRandom

/**
 * Who may use the Web Player (docs/WEB-PLAYER.md). A browser pairs once, with the 6-digit code the
 * app shows or with a one-time link from "Open on This Phone", and gets a long random key that it
 * sends with every request. Five wrong codes lock pairing for a minute and change the code, so it
 * can't be guessed by someone else on the Wi-Fi. Pure JVM and thread-safe.
 */
class WebPlayerAuth(
    initialKeys: Collection<String> = emptyList(),
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    /** Called (inside the lock, keep it quick) when the keys or the code change. */
    private val onChanged: (keys: Set<String>) -> Unit = {},
) {
    sealed interface Pairing {
        data class Ok(val key: String) : Pairing
        data object WrongCode : Pairing
        data class Locked(val retryInMs: Long) : Pairing
    }

    private val keys = LinkedHashSet(initialKeys.filter { it.length == KEY_CHARS })
    private val links = HashMap<String, Long>()
    private var failures = 0
    private var lockedUntil = 0L

    @Volatile
    var code: String = newCodeValue()
        private set

    val pairedCount: Int
        @Synchronized get() = keys.size

    /** Pairs with [code] (what the person typed) or a one-time [link]; a new key on success. */
    @Synchronized
    fun pair(code: String?, link: String?): Pairing {
        val t = now()
        if (!link.isNullOrEmpty()) {
            val expires = links.remove(link)
            return if (expires != null && expires >= t) Pairing.Ok(issue()) else Pairing.WrongCode
        }
        if (t < lockedUntil) return Pairing.Locked(lockedUntil - t)
        val typed = code?.filter { it.isDigit() }.orEmpty()
        if (typed.length == CODE_DIGITS && same(typed, this.code)) {
            failures = 0
            return Pairing.Ok(issue())
        }
        if (++failures >= MAX_FAILURES) {
            failures = 0
            lockedUntil = t + LOCK_MS
            this.code = newCodeValue()
            onChanged(keys.toSet())
        }
        return Pairing.WrongCode
    }

    /** A one-time link for a browser on this phone ("Open on This Phone"): no code to type. */
    @Synchronized
    fun newLink(): String {
        val t = now()
        links.entries.removeAll { it.value < t }
        while (links.size >= MAX_LINKS) links.remove(links.keys.first())
        val link = token()
        links[link] = t + LINK_MS
        return link
    }

    @Synchronized
    fun allowed(key: String?): Boolean = key != null && key.length == KEY_CHARS && keys.any { same(it, key) }

    @Synchronized
    fun newCode() {
        code = newCodeValue()
        failures = 0
        lockedUntil = 0
        onChanged(keys.toSet())
    }

    /** Every paired browser has to pair again. */
    @Synchronized
    fun forgetAll() {
        keys.clear()
        links.clear()
        onChanged(emptySet())
    }

    private fun issue(): String {
        val key = token()
        keys += key
        while (keys.size > MAX_KEYS) keys.remove(keys.first())
        onChanged(keys.toSet())
        return key
    }

    private fun token(): String {
        val bytes = ByteArray(KEY_CHARS / 2)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun newCodeValue(): String = (random.nextInt(900_000) + 100_000).toString()

    /** Compares without stopping at the first difference. */
    private fun same(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    companion object {
        const val CODE_DIGITS = 6
        const val KEY_CHARS = 32
        const val MAX_FAILURES = 5
        const val LOCK_MS = 60_000L
        const val LINK_MS = 120_000L
        const val MAX_KEYS = 8
        private const val MAX_LINKS = 4
    }
}
