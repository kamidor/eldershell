package dev.eldershell.app.update

import dev.eldershell.app.update.ReleaseSelection.DAY_MILLIS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseSelectionTest {
    private val t0 = 1_800_000_000_000L

    private fun r(code: Int, pre: Boolean = false, publishedDaysAgo: Double = 30.0) = Release(
        tag = "v$code",
        prerelease = pre,
        publishedAtMillis = t0 - (publishedDaysAgo * DAY_MILLIS).toLong(),
        versionCode = code,
        apk = ReleaseAsset(code.toLong(), ReleaseJson.apkName(code), 100, null),
    )

    private fun select(
        releases: List<Release>,
        channel: UpdateChannel = UpdateChannel.STABLE,
        installed: Long = 2,
        excluded: Set<Int> = emptySet(),
        delay: Int = 7,
        now: Long? = t0,
    ) = ReleaseSelection.select(releases, channel, installed, excluded, delay, now)

    @Test
    fun stableTakesTheHighestRelease() {
        val s = select(listOf(r(3), r(5), r(4), r(6, pre = true)))
        assertEquals(5, s.install?.versionCode)
        assertNull(s.waiting)
    }

    @Test
    fun betaTakesPreReleasesAtOnce() {
        val s = select(listOf(r(3), r(6, pre = true, publishedDaysAgo = 0.0)), channel = UpdateChannel.BETA, now = null)
        assertEquals(6, s.install?.versionCode)
    }

    @Test
    fun offTakesNothing() {
        assertEquals(ReleaseSelection.Result(null, null, null), select(listOf(r(9)), channel = UpdateChannel.OFF))
    }

    @Test
    fun neverTheSameOrALowerVersion() {
        assertNull(select(listOf(r(1), r(2)), installed = 2).install)
        assertEquals(3, select(listOf(r(1), r(3)), installed = 2).install?.versionCode)
    }

    @Test
    fun excludedVersionsAreNeverOffered() {
        val s = select(listOf(r(3), r(4)), excluded = setOf(4))
        assertEquals(3, s.install?.versionCode)
        assertNull(select(listOf(r(4)), excluded = setOf(4), channel = UpdateChannel.BETA).install)
    }

    @Test
    fun stableWaitsForTheDelay() {
        val young = r(4, publishedDaysAgo = 6.5)
        val s = select(listOf(r(3), young))
        assertEquals(3, s.install?.versionCode)
        assertEquals(4, s.waiting?.versionCode)
        assertEquals(young.publishedAtMillis + 7 * DAY_MILLIS, s.waitingUntilMillis)
        // Exactly at the boundary it is installable.
        assertEquals(4, select(listOf(young), now = young.publishedAtMillis + 7 * DAY_MILLIS).install?.versionCode)
        assertNull(select(listOf(young), now = young.publishedAtMillis + 7 * DAY_MILLIS - 1).install)
        assertEquals(4, select(listOf(young), delay = 1).install?.versionCode)
    }

    @Test
    fun frequentReleasesDoNotStarveStable() {
        // A new release every 3 days: the newest one that is old enough is installed.
        val releases = (3..12).map { r(it, publishedDaysAgo = (12 - it) * 3.0) }
        assertEquals(9, select(releases).install?.versionCode)
        assertEquals(12, select(releases).waiting?.versionCode)
    }

    @Test
    fun withoutTrustedTimeStableNeverInstalls() {
        assertNull(select(listOf(r(3, publishedDaysAgo = 400.0)), now = null).install)
    }

    @Test
    fun futurePublicationIsNotInstallable() {
        assertNull(select(listOf(r(3, publishedDaysAgo = -1.0)), delay = 1).install)
    }

    @Test
    fun aPublicationTimeNearTheEndOfTimeNeverWrapsIntoThePast() {
        // Published + delay overflowed to a negative time, so the release was "eligible" at once.
        val far = r(3).copy(publishedAtMillis = Long.MAX_VALUE - DAY_MILLIS)
        val result = select(listOf(far), delay = 7)
        assertNull(result.install)
        assertEquals(Long.MAX_VALUE, result.waitingUntilMillis)
        assertNull(select(listOf(far), delay = 0).install)
    }

    @Test
    fun trustedTimeIsCappedByTheServerClock() {
        val server = TrustedTime.ServerTime(dateMillis = t0, elapsedAt = 1_000, boot = 7)
        // Device clock a year ahead: the server clock, carried forward with the elapsed time, wins.
        assertEquals(t0 + 5_000, TrustedTime.now(t0 + 365 * DAY_MILLIS, server, elapsedNow = 6_000, bootNow = 7))
        // Device clock behind: it wins (only delays).
        assertEquals(t0 - DAY_MILLIS, TrustedTime.now(t0 - DAY_MILLIS, server, 6_000, 7))
        // Another boot or an unreadable boot count: the server time is not carried forward.
        assertEquals(t0, TrustedTime.now(t0 + DAY_MILLIS, server, 99_999_999, 8))
        assertEquals(t0, TrustedTime.now(t0 + DAY_MILLIS, server, 99_999_999, null))
        // elapsedRealtime smaller than at the check (cannot happen in one boot): not carried forward.
        assertEquals(t0, TrustedTime.now(t0 + DAY_MILLIS, server, 500, 7))
        assertNull(TrustedTime.now(t0, null, 0, 7))
    }

    @Test
    fun deviceClockSkew() {
        val server = TrustedTime.ServerTime(dateMillis = t0, elapsedAt = 0, boot = 1)
        val max = TrustedTime.MAX_SKEW_MILLIS
        assertTrue(TrustedTime.deviceClockTrusted(t0 + max, server, 0, 1))
        assertTrue(TrustedTime.deviceClockTrusted(t0 - max, server, 0, 1))
        assertFalse(TrustedTime.deviceClockTrusted(t0 + max + 1, server, 0, 1))
        assertFalse(TrustedTime.deviceClockTrusted(t0 - max - 1, server, 0, 1))
        assertFalse(TrustedTime.deviceClockTrusted(t0, server, 0, 2))
        assertFalse(TrustedTime.deviceClockTrusted(t0, null, 0, 1))
    }

    @Test
    fun channelIds() {
        assertEquals(UpdateChannel.BETA, UpdateChannel.of("beta"))
        assertNull(UpdateChannel.of("Beta"))
        assertNull(UpdateChannel.of(null))
    }
}
