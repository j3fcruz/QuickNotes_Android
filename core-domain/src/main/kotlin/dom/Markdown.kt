package com.patronhubdevs.quicknotes.domain

/** Tiny, safe Markdown subset: headings, bullets, task items, quotes, code fences, bold/italic/code spans. No HTML, no links fetched. */
sealed interface MdBlock {
    data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock
    data class Bullet(val spans: List<MdSpan>, val checked: Boolean?) : MdBlock
    data class Quote(val spans: List<MdSpan>) : MdBlock
    data class Code(val text: String) : MdBlock
    data class Paragraph(val spans: List<MdSpan>) : MdBlock
}
data class MdSpan(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

object Markdown {
    fun parse(src: String): List<MdBlock> {
        val out = ArrayList<MdBlock>(); var inCode = false; val code = StringBuilder()
        for (line in src.lines()) {
            if (line.trimStart().startsWith("```")) { if (inCode) { out += MdBlock.Code(code.toString().trimEnd('\n')); code.clear() }; inCode = !inCode; continue }
            if (inCode) { code.append(line).append('\n'); continue }
            val t = line.trimEnd()
            when {
                t.isBlank() -> {}
                Regex("^#{1,6} ").containsMatchIn(t) -> { val l = t.takeWhile { it == '#' }.length; out += MdBlock.Heading(l, spans(t.drop(l + 1))) }
                Regex("^\\s*[-*] \\[( |x|X)] ").containsMatchIn(t) -> { val c = t.substringAfter('[').first() != ' '; out += MdBlock.Bullet(spans(t.substringAfter("] ")), c) }
                Regex("^\\s*[-*+] ").containsMatchIn(t) -> out += MdBlock.Bullet(spans(t.trimStart().drop(2)), null)
                t.startsWith("> ") -> out += MdBlock.Quote(spans(t.drop(2)))
                else -> out += MdBlock.Paragraph(spans(t))
            }
        }
        if (inCode) out += MdBlock.Code(code.toString().trimEnd('\n'))
        return out
    }

    fun spans(s: String): List<MdSpan> {
        val out = ArrayList<MdSpan>(); var i = 0; val buf = StringBuilder()
        fun flush() { if (buf.isNotEmpty()) { out += MdSpan(buf.toString()); buf.clear() } }
        while (i < s.length) {
            when {
                s.startsWith("**", i) && s.indexOf("**", i + 2) > 0 -> { flush(); val e = s.indexOf("**", i + 2); out += MdSpan(s.substring(i + 2, e), bold = true); i = e + 2 }
                s[i] == '`' && s.indexOf('`', i + 1) > 0 -> { flush(); val e = s.indexOf('`', i + 1); out += MdSpan(s.substring(i + 1, e), code = true); i = e + 1 }
                (s[i] == '*' || s[i] == '_') && s.indexOf(s[i], i + 1) > i + 1 -> { flush(); val e = s.indexOf(s[i], i + 1); out += MdSpan(s.substring(i + 1, e), italic = true); i = e + 1 }
                else -> { buf.append(s[i]); i++ }
            }
        }
        flush(); return out
    }
}
