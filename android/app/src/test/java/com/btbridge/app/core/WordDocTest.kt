package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordDocTest {
    private fun page(items: String, at: Int = 0) = WordDoc.page(JSONObject("""{"ok":true,"tag":"t","title":"x","at":$at,"count":50,"saved":true,"items":[$items]}"""))!!
    private fun p(mark: String, more: String = "") = """{"r":"$mark","al":"r","rtl":true,"x":[{"t":"$mark","z":12}]$more}"""
    private fun texts(runs: List<WordRun>) = runs.map { it.text }

    @Test fun whatIsSaid() {
        assertNull(WordDoc.page(JSONObject("""{"ok":true,"tag":"t","same":true}""")))
        val a = page("""{"r":"1","al":"c","st":"h1","li":"•","in":1,"ro":true,"x":[{"t":"א","b":true,"c":"C00000","z":18.5,"a":"https://a"},{"t":"ב"}]}""").paras[0]
        assertEquals("אב", a.text)
        assertEquals("•", a.list)
        assertTrue(a.fixed && a.runs[0].bold && !a.runs[1].bold && a.kind == "h1" && a.side == "c")
        assertEquals(0xC00000, a.runs[0].color)
        assertEquals(18.5f, a.runs[0].size)
        assertNull(a.runs[1].link)
    }

    @Test fun tablesAreRows() {
        val pages = listOf(page(p("a") + "," + p("b", ",\"c\":0") + "," + p("c", ",\"c\":1")), page(p("d", ",\"c\":1") + """,{"k":"row","rtl":true},""" + p("a"), at = 3))
        val rows = WordDoc.rows(pages)
        assertEquals(listOf(false, true, false), rows.map { it.table })
        assertEquals(listOf(listOf(1), listOf(2, 3)), rows[1].cells.map { c -> c.map { it.first } })
        assertTrue(rows[1].rtl)
        assertEquals(5, rows[2].first)
        assertEquals(3, rows.map { it.key }.toSet().size)
    }

    @Test fun onlyWhatChanged() {
        fun of(a: String, b: String) = WordDoc.change(a, b)?.let { Triple(it.from, it.len, it.text) }
        assertNull(of("אבג", "אבג"))
        assertEquals(Triple(1, 1, "ד"), of("אבג", "אדג"))
        assertEquals(Triple(3, 0, "ד"), of("אבג", "אבגד"))
        assertEquals(Triple(2, 1, ""), of("אאא", "אא"))
        assertEquals(Triple(0, 3, ""), of("אבג", ""))
        assertEquals(Triple(0, 0, "א"), of("", "א"))
        // Two faces that begin with the same half.
        assertEquals(Triple(0, 2, "\uD83D\uDE01"), of("\uD83D\uDE00", "\uD83D\uDE01"))
    }

    @Test fun newLettersLookLikeTheOnesBefore() {
        val runs = listOf(WordRun("אב", bold = true), WordRun("גד"))
        fun after(new: String) = WordDoc.after(runs, WordDoc.change("אבגד", new)!!)
        assertEquals(listOf("אבX", "גד"), texts(after("אבXגד")))
        assertEquals(listOf("Xאב", "גד"), texts(after("Xאבגד")))
        assertEquals(listOf("אב", "גדX"), texts(after("אבגדX")))
        assertEquals(listOf("אX", "ד"), texts(after("אXד")))
        assertEquals(listOf("אב"), texts(after("אב")))
        assertEquals(listOf("X"), texts(after("X")))
        assertEquals(listOf("X"), texts(WordDoc.after(emptyList(), WordChange(0, 0, "X"))))
        // Whatever is written, the text is what was written.
        for (new in listOf("", "ד", "אבגדה", "אג", "XאבYגדZ", "גדאב")) assertEquals(new, WordDoc.after(runs, WordDoc.change("אבגד", new)!!).joinToString("") { it.text })
    }

    @Test fun looks() {
        val runs = listOf(WordRun("אב", bold = true, size = 12f), WordRun("גד", bold = false, size = 14f))
        assertTrue(WordDoc.look(runs, 0, 2).bold)
        assertFalse(WordDoc.look(runs, 1, 2).bold)
        assertFalse(WordDoc.look(runs, 0, 0).bold)
        assertEquals(14f, WordDoc.look(runs, 2, 1).size)
        assertNull(WordDoc.look(runs, 0, 0).size)
        assertFalse(WordDoc.look(emptyList(), 0, 0).bold)
    }

    @Test fun files() {
        assertTrue(WordDoc.isWordFile("C:\\א\\ב.DOCX"))
        assertFalse(WordDoc.isWordFile("docx"))
        assertEquals("a▣\nb", WordDoc.shown("a\uFFFC\u000Cb"))
    }
}
