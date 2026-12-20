package dev.eldershell.app.update

import dev.eldershell.app.net.JsonException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseJsonTest {
    private val sha = "ab".repeat(32)

    private fun asset(
        name: String,
        id: Long = 10,
        size: Long = 1000,
        state: String = "uploaded",
        digest: String? = null,
    ) = """{"id":$id,"name":"$name","size":$size,"state":"$state","browser_download_url":"https://evil.example/x",""" +
        "\"digest\":${digest?.let { "\"$it\"" } ?: "null"}}"

    private fun release(
        tag: String = "v0.3.0",
        draft: Boolean = false,
        pre: Boolean = false,
        published: String? = "2026-12-01T10:00:00Z",
        assets: List<String> = listOf(asset("eldershell-3.apk")),
        extra: String = "",
    ) = """{"tag_name":"$tag","draft":$draft,"prerelease":$pre,""" +
        """"published_at":${published?.let { "\"$it\"" } ?: "null"},"assets":[${assets.joinToString(",")}],""" +
        """"body":"notes"$extra}"""

    private fun parse(vararg releases: String) = ReleaseJson.parse("[${releases.joinToString(",")}]")

    @Test
    fun readsAUsableRelease() {
        val p = parse(
            release(
                assets = listOf(asset("eldershell-3.apk", digest = "sha256:${sha.uppercase()}"), asset("notes.txt")),
            ),
        )
        val r = p.releases.single()
        assertEquals(3, r.versionCode)
        assertEquals("v0.3.0", r.tag)
        assertEquals(false, r.prerelease)
        assertEquals(1_796_119_200_000L, r.publishedAtMillis)
        assertEquals(ReleaseAsset(10, "eldershell-3.apk", 1000, sha), r.apk)
        assertNull(r.checksum)
        assertTrue(p.skipped.isEmpty())
    }

    @Test
    fun readsTheChecksumAsset() {
        val r = parse(
            release(assets = listOf(asset("eldershell-3.apk"), asset("eldershell-3.apk.sha256", id = 11, size = 80))),
        ).releases.single()
        assertEquals(ReleaseAsset(11, "eldershell-3.apk.sha256", 80, null), r.checksum)
    }

    @Test
    fun skipsEachOddReleaseWithAReason() {
        val p = parse(
            release(draft = true),
            release(published = null),
            release(published = "yesterday"),
            release(assets = emptyList()),
            release(assets = listOf(asset("eldershell-4.apk"), asset("eldershell-5.apk"))),
            release(assets = listOf(asset("eldershell-3.apk", state = "starter"))),
            release(assets = listOf(asset("eldershell-3.apk", size = 0))),
            release(assets = listOf(asset("eldershell-3.apk", size = ReleaseJson.MAX_APK_BYTES + 1))),
            release(assets = listOf(asset("eldershell-3.apk", digest = "sha256:zz"))),
            release(
                assets = listOf(asset("ElderShell-3.apk"), asset("eldershell-03.apk"), asset("eldershell-3.apk.zip")),
            ),
            release(assets = listOf("""{"id":"10","name":"eldershell-3.apk","size":1,"state":"uploaded"}""")),
            release(assets = listOf(asset("eldershell-3.apk"), asset("eldershell-3.apk.sha256", size = 5000))),
            release(
                assets = listOf(
                    asset("eldershell-3.apk"),
                    asset("eldershell-3.apk.sha256"),
                    asset("eldershell-3.apk.sha256", id = 12),
                ),
            ),
            """{"draft":false}""",
            "42",
        )
        assertTrue(p.releases.isEmpty())
        assertEquals(
            mapOf(
                "ambiguous_apk" to 1, "ambiguous_checksum" to 1, "apk_size" to 2, "asset_fields" to 1,
                "checksum_asset" to 1, "digest" to 1, "draft" to 1, "fields" to 1, "no_apk" to 2, "not_object" to 1,
                "not_uploaded" to 1, "published_at" to 2,
            ),
            p.skipped,
        )
    }

    @Test
    fun onlyFourDigitYearsAreReadAsPublicationTime() {
        // An expanded year (valid ISO-8601) gives a time the selection could overflow on.
        for (odd in listOf("+292278993-01-01T00:00:00Z", "+10000-01-01T00:00:00Z", "2026-01-01T00:00:00+01:00")) {
            assertEquals(odd, mapOf("published_at" to 1), parse(release(published = odd)).skipped)
        }
        assertEquals(1, parse(release(published = "2026-01-01T00:00:00.123Z")).releases.size)
    }

    @Test
    fun oneBadReleaseDoesNotHideTheOthers() {
        val p = parse(release(draft = true), release(tag = "v4", assets = listOf(asset("eldershell-4.apk"))))
        assertEquals(listOf(4), p.releases.map { it.versionCode })
    }

    @Test
    fun sameVersionTwiceIsSkippedEntirely() {
        val p = parse(release(pre = true), release(), release(assets = listOf(asset("eldershell-4.apk"))))
        assertEquals(listOf(4), p.releases.map { it.versionCode })
        assertEquals(2, p.skipped["duplicate_version"])
    }

    @Test
    fun hostileTagIsNotShown() {
        val r = parse(release(tag = "<script>\\n\\u0000")).releases.single()
        assertEquals("?", r.tag)
    }

    @Test
    fun ignoresAnotherDigestAlgorithmAndUnknownFields() {
        val r = parse(
            release(
                assets = listOf(asset("eldershell-3.apk", digest = "sha512:abc")),
                extra = ""","author":{"login":"x"},"reactions":[1,2,{"a":null}]""",
            ),
        ).releases.single()
        assertNull(r.apk.sha256)
    }

    @Test
    fun refusesANonList() {
        assertThrows(JsonException::class.java) { ReleaseJson.parse("""{"message":"Not Found"}""") }
        assertThrows(JsonException::class.java) { ReleaseJson.parse("<html>") }
        assertThrows(JsonException::class.java) { ReleaseJson.parse("[" + release()) }
    }

    @Test
    fun boundsTheNumberOfReleases() {
        val many = (1..(ReleaseJson.MAX_RELEASES + 5)).map {
            release(tag = "v$it", assets = listOf(asset("eldershell-$it.apk")))
        }
        val p = parse(*many.toTypedArray())
        assertEquals(ReleaseJson.MAX_RELEASES, p.releases.size)
        assertEquals(5, p.skipped["over_limit"])
    }

    @Test
    fun checksumFile() {
        assertEquals(sha, ReleaseJson.checksumFileHash("$sha  eldershell-3.apk\n"))
        assertEquals(sha, ReleaseJson.checksumFileHash("  ${sha.uppercase()}"))
        assertNull(ReleaseJson.checksumFileHash("abc"))
        assertNull(ReleaseJson.checksumFileHash(""))
        assertNull(ReleaseJson.checksumFileHash("x".repeat(64)))
    }

    @Test
    fun listCodecRoundTripsAndDropsGarbage() {
        val releases = parse(
            release(
                assets = listOf(
                    asset("eldershell-3.apk", digest = "sha256:$sha"),
                    asset("eldershell-3.apk.sha256", id = 11, size = 80),
                ),
            ),
            release(tag = "<x>", pre = true, assets = listOf(asset("eldershell-4.apk", id = 20))),
        ).releases
        val text = ReleaseListCodec.encode(releases)
        assertEquals(releases, ReleaseListCodec.decode(text))
        val damaged = text + "\n1|a|2|3|4|5|-|0|0\n5|v|0|1|2|3|-|0\n|||\nfoo"
        assertEquals(releases, ReleaseListCodec.decode(damaged))
        assertEquals(emptyList<Release>(), ReleaseListCodec.decode(null))
    }
}
