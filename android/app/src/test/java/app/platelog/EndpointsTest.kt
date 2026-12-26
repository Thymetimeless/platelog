package app.platelog

import app.platelog.data.DEFAULT_CHANNEL
import app.platelog.data.normalizeChannel
import app.platelog.data.normalizeServer
import app.platelog.data.releaseUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointsTest {
    @Test fun serverMustBeHttps() {
        assertEquals("https://host.example/platelog/", normalizeServer(" Host.Example/platelog "))
        assertEquals("https://host.example:8443/platelog/", normalizeServer("https://host.example:8443/platelog/"))
        assertNull(normalizeServer("http://host.example/platelog/"))
        assertNull(normalizeServer("https://user:pw@host.example/"))
        assertNull(normalizeServer("https://host.example/?x=1"))
        assertNull(normalizeServer("  "))
    }

    @Test fun channelIsAGitHubRepository() {
        assertEquals(DEFAULT_CHANNEL, normalizeChannel("https://github.com/Thymetimeless/kalculator.git"))
        assertEquals("a-b/c.d_e", normalizeChannel("a-b/c.d_e"))
        assertNull(normalizeChannel("https://evil.example/owner/repo"))
        assertNull(normalizeChannel("owner/.."))
        assertNull(normalizeChannel("owner/repo/extra"))
        assertEquals("https://github.com/a/b/releases/latest/download/latest.json", releaseUrl("a/b", "latest.json"))
    }
}
