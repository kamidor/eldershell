package dev.eldershell.app.update

import dev.eldershell.app.net.TransportPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPolicyTest {
    private val release = TransportPolicy.RELEASE

    @Test
    fun releaseAllowsOnlyGithubOverHttps() {
        for (url in listOf(
            "https://api.github.com/repos/o/r/releases?per_page=10",
            "https://API.GitHub.com/x",
            "https://api.github.com:443/x",
            "https://objects.githubusercontent.com/github-production-release-asset/1",
            "https://release-assets.githubusercontent.com/x?sig=1",
        )) {
            assertTrue(url, release.allows(url))
        }
        for (url in listOf(
            "http://api.github.com/x",
            "https://api.github.com:8443/x",
            "https://user:pw@api.github.com/x",
            "https://github.com/o/r/releases/download/v1/eldershell-3.apk",
            "https://githubusercontent.com/x",
            "https://evilgithubusercontent.com/x",
            "https://api.github.com.evil.example/x",
            "https://evil.example/api.github.com",
            "https://127.0.0.1/x",
            "http://127.0.0.1:8765/x",
            "http://localhost:8765/x",
            "https://api.github.com./x",
            "https://-api.github.com/x",
            "https://[::1]/x",
            "javascript:alert(1)",
            "file:///data/x",
            "",
            "not a url",
        )) {
            assertFalse(url, release.allows(url))
        }
    }

    @Test
    fun loopbackOnlyForTheDebugBase() {
        val debug = TransportPolicy.forBase("http://127.0.0.1:8765")
        assertTrue(debug.allows("http://127.0.0.1:8765/repos/o/r/releases"))
        assertTrue(debug.allows("http://localhost:1/x"))
        assertTrue(debug.allows("https://api.github.com/x"))
        assertFalse(debug.allows("http://10.0.2.2:8765/x"))
        assertFalse(debug.allows("http://evil.example/x"))
        assertEquals(release, TransportPolicy.forBase(TransportPolicy.API_BASE))
    }

    @Test
    fun endpointBuildsFixedUrls() {
        val e = UpdateEndpoint(TransportPolicy.API_BASE, "owner/repo")
        assertEquals("https://api.github.com/repos/owner/repo/releases?per_page=10", e.releasesUrl)
        assertEquals("https://api.github.com/repos/owner/repo/releases/assets/42", e.assetUrl(42))
        assertThrows(IllegalArgumentException::class.java) { UpdateEndpoint("https://evil.example", "o/r") }
        assertThrows(IllegalArgumentException::class.java) { UpdateEndpoint("http://10.0.0.1", "o/r") }
        assertThrows(IllegalArgumentException::class.java) { UpdateEndpoint(TransportPolicy.API_BASE, "o/../r") }
    }

    @Test
    fun repositoryNames() {
        val good = listOf("owner/repo", "a-b/c.d_e", "x/y-1", "o/git", "o/r.gitx")
        for (ok in good) assertTrue(ok, Repository.isValid(ok))
        // A clone URL's "name.git" is no repository name of the API.
        val bad = listOf("", "owner", "owner/", "/repo", "o/r/x", "o/..", "o/.", "o r/x", "o/r?x", "o/r#", "ö/r") +
            listOf("o/r.git", "o/r.GIT")
        for (b in bad) assertFalse(b, Repository.isValid(b))
    }

    @Test
    fun backoff() {
        val h = UpdateBackoff.HOUR
        assertEquals(6 * h, UpdateBackoff.afterSuccess(0, 0.0))
        assertEquals(7 * h, UpdateBackoff.afterSuccess(0, 1.0))
        assertEquals(30 * UpdateBackoff.MINUTE, UpdateBackoff.afterError(0, 0, 0.0))
        assertEquals(h, UpdateBackoff.afterError(0, 1, 0.0))
        assertEquals(24 * h, UpdateBackoff.afterError(0, 50, 0.0))
        assertEquals(h, UpdateBackoff.afterRateLimit(0, 1_000, 0))
        assertEquals(3 * h, UpdateBackoff.afterRateLimit(0, 3 * h, 0))
        assertEquals(24 * h, UpdateBackoff.afterRateLimit(0, 1_000 * h, 0))
        assertEquals(h, UpdateBackoff.afterRateLimit(0, -5, 0))
        assertEquals(4 * h, UpdateBackoff.afterRateLimit(0, null, 2))
        assertEquals(24 * h, UpdateBackoff.afterRateLimit(0, null, 30))
        assertTrue(UpdateBackoff.isDue(10, null))
        assertTrue(UpdateBackoff.isDue(10, 10))
        assertFalse(UpdateBackoff.isDue(10, 11))
        // A due time far in the future means the clock was moved back: due.
        assertTrue(UpdateBackoff.isDue(0, 26 * h))
    }
}
