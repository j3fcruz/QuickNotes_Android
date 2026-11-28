package com.patronhubdevs.quicknotes.crypto

/**
 * Minimal strict JSON codec (RFC 8259) so the pure-JVM modules need no JSON dependency and behave the same
 * on Android and the JVM. Values: Map<String,Any?>, List<Any?>, String, Long/Double, Boolean, null.
 */
object MiniJson {
    class JsonException(msg: String) : Exception(msg)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) throw JsonException("trailing data at ${p.i}")
        return v
    }

    fun stringify(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v.toString())
            is Double -> { require(v.isFinite()); sb.append(v.toString()) }
            is String -> str(sb, v)
            is Map<*, *> -> { sb.append('{'); var f = true
                for ((k, x) in v) { if (!f) sb.append(','); f = false; str(sb, k as String); sb.append(':'); write(sb, x) }
                sb.append('}') }
            is Collection<*> -> { sb.append('['); var f = true
                for (x in v) { if (!f) sb.append(','); f = false; write(sb, x) }
                sb.append(']') }
            else -> throw JsonException("unsupported type ${v::class}")
        }
    }

    private fun str(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\""); c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n"); c == '\r' -> sb.append("\\r"); c == '\t' -> sb.append("\\t")
            c.code < 0x20 -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        sb.append('"')
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun value(depth: Int): Any? {
            if (depth > 64) throw JsonException("nesting too deep")
            if (i >= s.length) throw JsonException("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth); '[' -> arr(depth); '"' -> string()
                't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw JsonException("unexpected '$c' at $i")
            }
        }
        fun lit(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) throw JsonException("bad literal at $i"); i += w.length; return v }
        fun num(): Any {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(st, i)
            return t.toLongOrNull() ?: t.toDoubleOrNull() ?: throw JsonException("bad number '$t'")
        }
        fun string(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw JsonException("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw JsonException("bad escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000c'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> { if (i + 4 > s.length) throw JsonException("bad \\u"); sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw JsonException("bad escape \\$e")
                        }
                    }
                    c.code < 0x20 && c != ' ' -> throw JsonException("control char in string")
                    else -> sb.append(c)
                }
            }
        }
        fun arr(d: Int): List<Any?> {
            i++; val out = ArrayList<Any?>(); ws()
            if (s[i] == ']') { i++; return out }
            while (true) {
                ws(); out.add(value(d + 1)); ws()
                if (i >= s.length) throw JsonException("unterminated array")
                when (s[i++]) { ',' -> {}; ']' -> return out; else -> throw JsonException("bad array at $i") }
            }
        }
        fun obj(d: Int): Map<String, Any?> {
            i++; val out = LinkedHashMap<String, Any?>(); ws()
            if (s[i] == '}') { i++; return out }
            while (true) {
                ws(); if (i >= s.length || s[i] != '"') throw JsonException("expected key at $i")
                val k = string(); ws()
                if (i >= s.length || s[i++] != ':') throw JsonException("expected ':'")
                ws(); out[k] = value(d + 1); ws()
                if (i >= s.length) throw JsonException("unterminated object")
                when (s[i++]) { ',' -> {}; '}' -> return out; else -> throw JsonException("bad object at $i") }
            }
        }
    }
}
