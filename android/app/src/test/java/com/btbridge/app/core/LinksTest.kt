package com.btbridge.app.core

import com.btbridge.app.Links
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which addresses from other apps may reach the computer's browser. */
class LinksTest {
    @Test
    fun onlyWebAddresses() {
        assertEquals("https://example.com/a?b=1", Links.webAddress(" https://example.com/a?b=1 "))
        assertEquals("HTTP://example.com", Links.webAddress("HTTP://example.com"))
        for (bad in listOf(null, "", "file:///C:/Windows/win.ini", "javascript:alert(1)", "data:text/html,x", "content://a/b", "example.com"))
            assertNull(bad, Links.webAddress(bad))
    }

    @Test
    fun addressInsideSharedText() {
        assertEquals("https://example.com/page", Links.inText("כתבה מעניינת: https://example.com/page."))
        assertEquals("http://a.co/x", Links.inText("(http://a.co/x) ועוד https://b.co"))
        assertNull(Links.inText("בלי קישור"))
        assertNull(Links.inText(null))
    }
}
