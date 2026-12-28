// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import java.util.Locale

/** Files name the same language in many ways: "en", "eng", "en-US" or "English". */
object Languages {
    private val names: Map<String, String> by lazy {
        buildMap {
            for (c in Locale.getISOLanguages()) {
                val l = Locale(c)
                put(c, c)
                runCatching { put(l.isO3Language, c) }
                put(l.getDisplayLanguage(Locale.ENGLISH).lowercase(), c)
            }
            // The older three-letter codes many files still use, and the names of one language that differ.
            "ger de,fre fr,chi zh,dut nl,gre el,cze cs,rum ro,per fa,slo sk,alb sq,arm hy,baq eu,bur my,geo ka,ice is,mac mk,may ms,wel cy,tib bo,iw he,in id,tl fil,tgl fil,tagalog fil,fil fil,filipino fil,pilipino fil,scc sr,scr hr,nob no,nb no".split(',').forEach { val (a, b) = it.split(' '); put(a, b) }
        }
    }

    /** One short code for every spelling, or null for something that isn't a language. */
    fun code(s: String?): String? {
        val t = s?.trim()?.lowercase()?.ifEmpty { null } ?: return null
        return names[t] ?: names[t.substringBefore('-').substringBefore('_').substringBefore(' ')]
    }

    fun same(a: String?, b: String?): Boolean { val x = code(a); return x != null && x == code(b) }

    /** All codes a file may use for [code], for players that compare letters. */
    fun spellings(code: String): Array<String> = if (code.isEmpty()) emptyArray() else if (code(code) == "fil") arrayOf("fil", "tl") else arrayOf(code)

    /** "Film.2019.en.srt" is in English. Only the end counts, because titles contain words too. */
    fun ofFile(name: String): String? {
        fun last(vararg cut: Char): String? {
            val words = name.substringBeforeLast('.').split(*cut).filter { it.isNotEmpty() }
            if (words.size < 2) return null
            return words.takeLast(minOf(2, words.size - 1)).reversed().firstNotNullOfOrNull { w -> names[w.lowercase()] ?: if (REGION.matches(w)) code(w) else null }
        }
        return last('.', '_', ' ', '(', ')', '[', ']') ?: last('.', '_', ' ', '(', ')', '[', ']', '-')
    }

    private val REGION = Regex("""[a-zA-Z]{2,3}-[a-zA-Z]{2,4}""") // "pt-br"
}
