package com.havi.musiclink.core.lyrics

// Pure Kotlin (no android.*): unit-tested on the JVM (Android's org.json is a stub there).

/** A small strict JSON reader: objects → Map, arrays → List, numbers → Double, plus String/Boolean/null. */
internal class MiniJson private constructor(private val s: String) {
    private var i = 0
    private var depth = 0

    companion object {
        /** Deepest nesting accepted: a deeper document would overflow the stack (a StackOverflowError
         *  escapes the callers' IllegalArgumentException handling and kills their coroutine). */
        const val MAX_DEPTH = 64

        /** Parses [text]; throws IllegalArgumentException on malformed input. */
        fun parse(text: String): Any? {
            val parser = MiniJson(text)
            val value = parser.value()
            parser.ws()
            require(parser.i == text.length) { "trailing data at ${parser.i}" }
            return value
        }
    }

    private fun value(): Any? {
        ws()
        require(i < s.length) { "unexpected end" }
        return when (val c = s[i]) {
            '{' -> nested { obj() }
            '[' -> nested { arr() }
            '"' -> str()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("bad char '$c' at $i")
        }
    }

    private inline fun <T> nested(block: () -> T): T {
        require(++depth <= MAX_DEPTH) { "nested deeper than $MAX_DEPTH at $i" }
        try {
            return block()
        } finally {
            depth--
        }
    }

    private fun obj(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        i++
        ws()
        if (peek() == '}') { i++; return map }
        while (true) {
            ws()
            require(peek() == '"') { "key expected at $i" }
            val key = str()
            ws()
            expect(':')
            map[key] = value()
            ws()
            when (next()) {
                ',' -> continue
                '}' -> return map
                else -> throw IllegalArgumentException("',' or '}' expected at $i")
            }
        }
    }

    private fun arr(): List<Any?> {
        val list = ArrayList<Any?>()
        i++
        ws()
        if (peek() == ']') { i++; return list }
        while (true) {
            list += value()
            ws()
            when (next()) {
                ',' -> continue
                ']' -> return list
                else -> throw IllegalArgumentException("',' or ']' expected at $i")
            }
        }
    }

    private fun str(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            val c = next()
            when (c) {
                '"' -> return out.toString()
                '\\' -> when (val e = next()) {
                    '"', '\\', '/' -> out.append(e)
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        require(i + 4 <= s.length) { "bad \\u escape" }
                        out.append(s.substring(i, i + 4).toInt(16).toChar())
                        i += 4
                    }
                    else -> throw IllegalArgumentException("bad escape '\\$e'")
                }
                else -> out.append(c)
            }
        }
    }

    private fun num(): Double {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i).toDoubleOrNull() ?: throw IllegalArgumentException("bad number at $start")
    }

    private fun literal(word: String, value: Any?): Any? {
        require(s.startsWith(word, i)) { "bad literal at $i" }
        i += word.length
        return value
    }

    private fun ws() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun peek(): Char? = s.getOrNull(i)

    private fun next(): Char {
        require(i < s.length) { "unexpected end" }
        return s[i++]
    }

    private fun expect(c: Char) {
        require(next() == c) { "'$c' expected at ${i - 1}" }
    }
}
