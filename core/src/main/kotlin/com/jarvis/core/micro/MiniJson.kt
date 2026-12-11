package com.jarvis.core.micro

/**
 * Minimal strict JSON reader for `.jmm` headers (objects, arrays, strings, numbers, booleans, null).
 * Objects keep key order; duplicate keys, trailing data and nesting deeper than [MAX_DEPTH] are rejected.
 */
internal object MiniJson {
    const val MAX_DEPTH = 16

    class SyntaxError(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value(0)
        reader.skipWhitespace()
        if (!reader.atEnd()) throw SyntaxError("trailing data at ${reader.position}")
        return value
    }

    private class Reader(private val text: String) {
        var position = 0

        fun atEnd() = position >= text.length

        fun skipWhitespace() {
            while (!atEnd() && text[position] in " \t\r\n") position++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw SyntaxError("nesting too deep")
            skipWhitespace()
            if (atEnd()) throw SyntaxError("unexpected end")
            return when (val c = text[position]) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') number() else throw SyntaxError("unexpected '$c' at $position")
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            position++
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && text[position] == '}') { position++; return result }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[position] != '"') throw SyntaxError("expected key at $position")
                val key = string()
                skipWhitespace()
                expect(':')
                if (result.containsKey(key)) throw SyntaxError("duplicate key \"$key\"")
                result[key] = value(depth + 1)
                skipWhitespace()
                if (atEnd()) throw SyntaxError("unterminated object")
                when (text[position++]) {
                    ',' -> continue
                    '}' -> return result
                    else -> throw SyntaxError("expected ',' or '}' at ${position - 1}")
                }
            }
        }

        private fun array(depth: Int): List<Any?> {
            position++
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (!atEnd() && text[position] == ']') { position++; return result }
            while (true) {
                result += value(depth + 1)
                skipWhitespace()
                if (atEnd()) throw SyntaxError("unterminated array")
                when (text[position++]) {
                    ',' -> continue
                    ']' -> return result
                    else -> throw SyntaxError("expected ',' or ']' at ${position - 1}")
                }
            }
        }

        fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                if (atEnd()) throw SyntaxError("unterminated string")
                val c = text[position++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (atEnd()) throw SyntaxError("unterminated escape")
                        when (val e = text[position++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (position + 4 > text.length) throw SyntaxError("bad unicode escape")
                                val hex = text.substring(position, position + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) throw SyntaxError("bad unicode escape")
                                out.append(hex.toInt(16).toChar())
                                position += 4
                            }
                            else -> throw SyntaxError("bad escape '\\$e'")
                        }
                    }
                    c < ' ' -> throw SyntaxError("control character in string")
                    else -> out.append(c)
                }
            }
        }

        private fun number(): Number {
            val start = position
            if (text[position] == '-') position++
            while (!atEnd() && (text[position] in '0'..'9' || text[position] in ".eE+-")) position++
            val token = text.substring(start, position)
            if (!NUMBER.matches(token)) throw SyntaxError("bad number '$token'")
            return if (token.any { it in ".eE" }) token.toDouble() else token.toLongOrNull() ?: throw SyntaxError("integer out of range")
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!text.startsWith(word, position)) throw SyntaxError("bad literal at $position")
            position += word.length
            return result
        }

        private fun expect(c: Char) {
            if (atEnd() || text[position] != c) throw SyntaxError("expected '$c' at $position")
            position++
        }
    }

    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
}
