package com.xerauq.xerauqterminal


internal object TerminalJsonFormatter {
    const val MAX_INPUT = 2 * 1024 * 1024
    const val MAX_OUTPUT = 16 * 1024 * 1024
    fun pretty(source: String, cancel: Cancellation): String {
        require(source.length <= MAX_INPUT) { "JSON exceeds 2 MiB input limit" }
        return Parser(source, cancel).format()
    }

    private class Parser(private val source: String, private val cancel: Cancellation) {
        private var pos = 0
        private val out = StringBuilder()
        private fun fail(): Nothing = error("Invalid JSON at character ${pos + 1}")
        private fun active() {
            if (cancel.cancelled || Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Cancelled")
        }

        private fun skip() {
            while (pos < source.length && source[pos] in " \t\r\n") pos++
        }

        private fun add(s: String) {
            require(out.length + s.length <= MAX_OUTPUT) { "Formatted JSON exceeds 16 MiB" }; out.append(s)
        }

        private fun newline(depth: Int) = add("\n" + "  ".repeat(depth))
        private fun take(c: Char): Boolean {
            skip(); if (source.getOrNull(pos) != c) return false; pos++; return true
        }

        private fun expect(c: Char) {
            if (!take(c)) fail()
        }

        fun format(): String {
            value(0); skip(); if (pos != source.length) fail(); add("\n"); return out.toString()
        }

        private fun value(depth: Int) {
            active(); require(depth <= 64) { "JSON exceeds maximum nesting depth of 64" }; skip()
            when (source.getOrNull(pos)) {
                '{' -> collection(depth, true)
                '[' -> collection(depth, false)
                '"' -> string()
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                '-', in '0'..'9' -> number()
                else -> fail()
            }
        }

        private fun collection(depth: Int, obj: Boolean) {
            val open = if (obj) '{' else '['
            val close = if (obj) '}' else ']'
            expect(open); add(open.toString())
            if (take(close)) {
                add(close.toString()); return
            }
            while (true) {
                active(); newline(depth + 1)
                if (obj) {
                    skip(); string(); expect(':'); add(": ")
                }
                value(depth + 1)
                if (take(close)) {
                    newline(depth); add(close.toString()); return
                }
                expect(','); add(",")
            }
        }

        private fun string() {
            if (source.getOrNull(pos) != '"') fail()
            val start = pos++
            while (pos < source.length) {
                if (pos % 4096 == 0) active()
                val c = source[pos++]
                when {
                    c == '"' -> {
                        add(source.substring(start, pos)); return
                    }

                    c == '\\' -> {
                        when (source.getOrNull(pos++)) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                            'u' -> repeat(4) {
                                val digit = source.getOrNull(pos++) ?: fail()
                                if (digit !in '0'..'9' && digit !in 'a'..'f' && digit !in 'A'..'F') fail()
                            }

                            else -> fail()
                        }
                    }

                    c < ' ' -> fail()
                }
            }
            fail()
        }

        private fun literal(text: String) {
            if (!source.startsWith(text, pos)) fail(); pos += text.length; add(text)
        }

        private fun digit() = source.getOrNull(pos)?.let { it in '0'..'9' } == true
        private fun digits() {
            if (!digit()) fail(); while (digit()) pos++
        }

        private fun number() {
            val start = pos
            if (source.getOrNull(pos) == '-') pos++
            if (source.getOrNull(pos) == '0') pos++ else digits()
            if (source.getOrNull(pos) == '.') {
                pos++; digits()
            }
            if (source.getOrNull(pos) in listOf('e', 'E')) {
                pos++; if (source.getOrNull(pos) in listOf('+', '-')) pos++; digits()
            }
            add(source.substring(start, pos))
        }
    }
}
