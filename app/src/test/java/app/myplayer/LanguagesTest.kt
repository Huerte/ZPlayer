package app.myplayer

import app.myplayer.cast.TvStyle
import app.myplayer.cast.TvSubs
import app.myplayer.cast.vtt
import app.myplayer.data.Languages
import app.myplayer.data.SubLine
import org.junit.Assert.*
import org.junit.Test

class LanguagesTest {
    @Test fun oneLanguageManySpellings() {
        for (s in listOf("en", "eng", "en-US", "English", "EN")) assertEquals(s, "en", Languages.code(s))
        for (s in listOf("tl", "tgl", "fil", "Tagalog", "Filipino")) assertEquals(s, "fil", Languages.code(s))
        assertTrue(Languages.same("ger", "de")); assertTrue(Languages.same("chi", "zh")); assertTrue(Languages.same("zh-cn", "zh")); assertTrue(Languages.same("jpn", "ja"))
        assertFalse(Languages.same("en", "ja")); assertFalse(Languages.same(null, "")); assertFalse(Languages.same("und", "und"))
    }
    @Test fun languageOfAFile() {
        assertEquals("en", Languages.ofFile("Film.2019.en.srt")); assertEquals("fil", Languages.ofFile("Film.2019.tl.srt")); assertEquals("en", Languages.ofFile("Film.eng.forced.srt"))
        assertEquals("pt", Languages.ofFile("Film.pt-br.srt")); assertEquals("ja", Languages.ofFile("Film [Japanese].ass"))
        assertNull(Languages.ofFile("English.srt")); assertNull(Languages.ofFile("Film.2019.srt"))
    }
    @Test fun positionReachesTheTv() {
        fun v(at: Float) = vtt(TvSubs(listOf(SubLine(0, 1000, "One\nTwo"), SubLine(2000, 3000, "Up", top = true)), 0, TvStyle(1f, -1, 1f, false, false, false, at)))
        assertFalse("line:-" in v(0.04f)); assertTrue(v(0.5f), "line:-10" in v(0.5f)); assertTrue("line:0" in v(0.5f))
    }
}
