package com.btbridge.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class WebAddressTest {
    @Test
    fun typed() {
        assertEquals("https://example.com/a", WebAddress.of(" example.com/a "))
        assertEquals("http://example.com", WebAddress.of("http://example.com"))
        assertEquals("https://www.google.com/search?q=%D7%A9%D7%9C%D7%95%D7%9D", WebAddress.of("שלום"))
        assertEquals("https://www.google.com/search?q=what+is+example.com", WebAddress.of("what is example.com"))
        // Nothing that reaches into the phone, or runs in the page.
        for (t in listOf("file:///sdcard/a.html", "javascript:alert(1)", "content://x/y", "data:text/html,x"))
            assertEquals(t, "https://", WebAddress.of(t).take(8))
    }

    @Test
    fun sites() {
        // The same as WEB-SITE-OF in AppTests.cs.
        assertEquals("example.com", WebAddress.siteOf("https://www.example.com/a"))
        assertEquals("example.co.il", WebAddress.siteOf("http://m.example.co.il"))
        assertEquals("he.wikipedia.org", WebAddress.siteOf("https://he.m.wikipedia.org/x"))
        assertEquals("m.co.il", WebAddress.siteOf("https://m.co.il/"))
        assertEquals("mail.example.com", WebAddress.siteOf("https://mail.example.com"))
        assertEquals("example.com", WebAddress.siteOf("https://example.com/x?u=a b|c#d"))
        assertEquals("", WebAddress.siteOf("about:blank"))
        assertEquals("a_b.example.com", WebAddress.host("https://user@A_b.example.com:8443/x?y#z"))
        assertEquals("2a00::1", WebAddress.host("http://[2a00::1]:80/"))
    }

    @Test
    fun googleSignIn() {
        val url = "https://accounts.google.com/v3/signin/rejected?continue=https%3A%2F%2Fmail.google.com%2Fmail%2F%3Fa%3D1&hl=iw#x"
        assertEquals(true, WebAddress.isGoogleSignIn(url))
        assertEquals("https://mail.google.com/mail/?a=1", WebAddress.afterSignIn(url))
        for (other in listOf("https://www.google.com/", "https://accounts.google.com.example.com/", "https://example.com/?u=accounts.google.com", ""))
            assertEquals(other, false, WebAddress.isGoogleSignIn(other))
        // Not another step of the same, and nothing that isn't a site.
        for (next in listOf("https%3A%2F%2Faccounts.google.com%2Fo%2Foauth2", "javascript%3Aalert(1)", "%zz", ""))
            assertEquals(next, null, WebAddress.afterSignIn("https://accounts.google.com/signin?continue=$next"))
        assertEquals(null, WebAddress.afterSignIn("https://accounts.google.com/"))
    }

    @Test
    fun fileNames() {
        fun name(url: String, d: String? = null, mime: String? = null) = WebAddress.fileName(url, d, mime) { if (it == "application/pdf") "pdf" else null }
        assertEquals("דוח שנתי.pdf", name("https://a.com/x", "attachment; filename=\"a.pdf\"; filename*=UTF-8''%D7%93%D7%95%D7%97%20%D7%A9%D7%A0%D7%AA%D7%99.pdf"))
        assertEquals("a b.zip", name("https://a.com/x", "attachment; filename=\"a b.zip\""))
        assertEquals("a.zip", name("https://a.com/x", "attachment;filename=a.zip;size=5"))
        assertEquals("c+d.txt", name("https://a.com/b/c%2Bd.txt?x=1/2"))
        assertEquals("קובץ", name("https://a.com/"))
        assertEquals("קובץ.pdf", name("https://a.com", null, "application/pdf; charset=x"))
        assertEquals("report.pdf", name("https://a.com/report", null, "application/pdf"))
        // A site must not choose a folder, or hide the file.
        assertEquals("evil.sh", name("https://a.com/x", "attachment; filename=\"../../evil.sh\""))
        assertEquals("evil.sh", name("https://a.com/x", "attachment; filename*=UTF-8''..%2F..%2Fevil.sh"))
        assertEquals("evil.sh", name("https://a.com/x", "attachment; filename=\"C:\\\\x\\\\evil.sh\""))
        assertEquals("htaccess", name("https://a.com/x", "attachment; filename=\".htaccess\""))
        assertEquals(105, name("https://a.com/" + "a".repeat(300) + ".html").length)
    }
}
