package dev.orbit.launcher

import org.junit.Assert.*
import org.junit.Test

class WebUrlTest {
    @Test fun webPages() {
        for (u in listOf("https://www.youtube.com/tv", "http://192.168.1.1:8080", "HTTPS://Example.com?q=a b", "https://a.b/#x", "https://[::1]/x"))
            assertTrue(u, WebUrl.ok(u))
    }

    @Test fun everythingElse() {
        for (u in listOf(null, "", " ", "javascript:alert(1)", "JavaScript://x.com/%0aalert(1)", "java\nscript:alert(1)", " javascript:alert(1)",
            "file:///sdcard/a.html", "content://a/b", "data:text/html,x", "about:blank", "intent://x#Intent;end", "orbit://start", "blob:https://a.b/c",
            "https:", "https://", "https:///x", "http:x", "https://?x", "https:\\\\x.com", "https://a.b/\u0000", "view-source:https://a.b", "xhttps://a.b"))
            assertFalse("$u", WebUrl.ok(u))
    }

    @Test fun appLinkFallback() {
        assertEquals("https://a.b/c", WebUrl.fallback(true, "https://a.b/c"))
        assertNull(WebUrl.fallback(false, "https://a.b/c"))
        assertNull(WebUrl.fallback(true, "javascript:alert(1)"))
        assertNull(WebUrl.fallback(true, "file:///data/x"))
        assertNull(WebUrl.fallback(true, null))
    }

    @Test fun youTubeOnly() {
        for (ok in listOf("youtube.com", "www.youtube.com", "M.YouTube.com")) assertTrue(ok, WebUrl.isYouTube(ok))
        for (bad in listOf(null, "", "notyoutube.com", "youtube.com.evil.example")) assertFalse(WebUrl.isYouTube(bad))
    }
}
