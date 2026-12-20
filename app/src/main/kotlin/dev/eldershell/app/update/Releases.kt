package dev.eldershell.app.update

import dev.eldershell.app.net.JsonException
import dev.eldershell.app.net.JsonNull
import dev.eldershell.app.net.MiniJson
import java.time.Instant

/** One downloadable file of a release, as the API lists it. [sha256] is lowercase hex from the API's `digest`. */
data class ReleaseAsset(val id: Long, val name: String, val size: Long, val sha256: String?)

/**
 * A usable release: not a draft, exactly one APK asset named `eldershell-<versionCode>.apk`, optionally one checksum
 * asset `<apk name>.sha256`. [tag] is for display only (sanitised); [versionCode] comes from the asset name and is
 * checked against the downloaded APK.
 */
data class Release(
    val tag: String,
    val prerelease: Boolean,
    val publishedAtMillis: Long,
    val versionCode: Int,
    val apk: ReleaseAsset,
    val checksum: ReleaseAsset? = null,
)

/** [skipped]: per reason id, how many releases of the list were not usable. */
data class ParsedReleases(val releases: List<Release>, val skipped: Map<String, Int>)

/**
 * Reads the GitHub "list releases" answer defensively: the root must be an array; each release is checked on its own
 * and skipped with a reason id if anything about it is unexpected, so one odd release never hides the others. Two
 * releases with the same versionCode are both skipped (which one is meant cannot be told). Throws [JsonException]
 * only if the text as a whole is not acceptable.
 */
object ReleaseJson {
    /** Asset size limit; the download is bounded by the announced size and by this. */
    const val MAX_APK_BYTES = 64L * 1024 * 1024
    const val MAX_CHECKSUM_BYTES = 1024L
    const val MAX_RELEASES = 100

    private val APK_NAME = Regex("^eldershell-([1-9][0-9]{0,8})\\.apk$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val TAG_CHARS = Regex("^[A-Za-z0-9._+-]{1,40}$")

    fun apkName(versionCode: Int) = "eldershell-$versionCode.apk"

    fun parse(text: String): ParsedReleases {
        val root = MiniJson.parse(text) as? List<*> ?: throw JsonException("not_a_list")
        val skipped = sortedMapOf<String, Int>()
        val found = mutableListOf<Release>()
        for (item in root.take(MAX_RELEASES)) {
            when (val r = release(item)) {
                is Release -> found += r
                is String -> skipped.merge(r, 1, Int::plus)
            }
        }
        if (root.size > MAX_RELEASES) skipped["over_limit"] = root.size - MAX_RELEASES
        val duplicated = found.groupBy { it.versionCode }.filterValues { it.size > 1 }.keys
        if (duplicated.isNotEmpty()) {
            skipped.merge("duplicate_version", found.count { it.versionCode in duplicated }, Int::plus)
        }
        return ParsedReleases(found.filter { it.versionCode !in duplicated }, skipped)
    }

    /** A [Release] or the reason id it is not usable. */
    private fun release(item: Any?): Any {
        val m = item as? Map<*, *> ?: return "not_object"
        val draft = m["draft"] as? Boolean ?: return "fields"
        if (draft) return "draft"
        val prerelease = m["prerelease"] as? Boolean ?: return "fields"
        val published = (m["published_at"] as? String)?.let(::parseTime) ?: return "published_at"
        val tag = (m["tag_name"] as? String)?.takeIf { TAG_CHARS.matches(it) } ?: "?"
        val assets = m["assets"] as? List<*> ?: return "fields"
        val parsed = assets.map { asset(it) ?: return "asset_fields" }
        val apks = parsed.filter { APK_NAME.matches(it.first.name) }
        if (apks.isEmpty()) return "no_apk"
        if (apks.size > 1) return "ambiguous_apk"
        val (apk, apkState) = apks.single()
        if (apkState != "uploaded") return "not_uploaded"
        if (apk.size !in 1..MAX_APK_BYTES) return "apk_size"
        if (apk.sha256 == BAD_DIGEST) return "digest"
        val code = APK_NAME.find(apk.name)!!.groupValues[1].toInt()
        val checksums = parsed.filter { it.first.name == apk.name + ".sha256" }
        if (checksums.size > 1) return "ambiguous_checksum"
        val checksum = checksums.singleOrNull()?.let { (asset, state) ->
            if (state != "uploaded" || asset.size !in 1..MAX_CHECKSUM_BYTES) return "checksum_asset"
            asset.copy(sha256 = null)
        }
        return Release(tag, prerelease, published, code, apk, checksum)
    }

    /** The asset and its `state`, or null if a field has the wrong type. */
    private fun asset(item: Any?): Pair<ReleaseAsset, String>? {
        val m = item as? Map<*, *> ?: return null
        val id = (m["id"] as? Long)?.takeIf { it > 0 } ?: return null
        val name = m["name"] as? String ?: return null
        val size = m["size"] as? Long ?: return null
        val state = m["state"] as? String ?: return null
        val sha = when (val digest = m["digest"]) {
            null, JsonNull -> null
            is String -> digest(digest)
            else -> return null
        }
        return ReleaseAsset(id, name, size, sha) to state
    }

    /** `sha256:<hex>` -> hex; another algorithm -> null (not used); a malformed sha256 -> [BAD_DIGEST]. */
    private fun digest(value: String): String? {
        if (!value.startsWith("sha256:")) return null
        val hex = value.removePrefix("sha256:").lowercase()
        return if (HEX64.matches(hex)) hex else BAD_DIGEST
    }

    private const val BAD_DIGEST = "bad"

    /** An ISO-8601 UTC time with a four-digit year (as GitHub writes it); anything else is unusable. */
    private fun parseTime(value: String): Long? = try {
        if (!TIME.matches(value)) null else Instant.parse(value).toEpochMilli()
    } catch (e: Exception) {
        null
    }

    private val TIME = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?Z$")

    /** The checksum file's hash: the first 64 hex characters (as `sha256sum` writes them), else null. */
    fun checksumFileHash(text: String): String? {
        val first = text.trimStart().take(64).lowercase()
        return first.takeIf { HEX64.matches(it) }
    }
}

/** Which releases a device takes. Stored by [id] in the per-device settings. */
enum class UpdateChannel(val id: String) {
    /** Releases only, after the per-device delay. */
    STABLE("stable"),

    /** Pre-releases too, at once. */
    BETA("beta"),

    /** No checks, no installs. */
    OFF("off"),
    ;

    companion object {
        fun of(id: String?): UpdateChannel? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Picks what to install. Usable: in the channel, versionCode strictly above [installedCode], not [excluded] (bad or
 * given up). Stable releases become installable [delayDays] after their publication, measured with [trustedNow] (see
 * [TrustedTime]); without a trusted time none is. Beta has no delay. [install] is the highest installable release;
 * [waiting] the highest usable one above it that is not installable yet, with the time it becomes so.
 */
object ReleaseSelection {
    const val DAY_MILLIS = 24L * 60 * 60 * 1000

    data class Result(val install: Release?, val waiting: Release?, val waitingUntilMillis: Long?)

    fun select(
        releases: List<Release>,
        channel: UpdateChannel,
        installedCode: Long,
        excluded: Set<Int>,
        delayDays: Int,
        trustedNow: Long?,
    ): Result {
        if (channel == UpdateChannel.OFF) return Result(null, null, null)
        val usable = releases.filter {
            (channel == UpdateChannel.BETA || !it.prerelease) && it.versionCode > installedCode &&
                it.versionCode !in excluded
        }.sortedByDescending { it.versionCode }
        val delay = delayDays.coerceAtLeast(0) * DAY_MILLIS

        // Saturating: a publication time near the end of the Long range never wraps into the past.
        fun eligibleAt(r: Release): Long = if (channel == UpdateChannel.BETA) {
            Long.MIN_VALUE
        } else if (r.publishedAtMillis > Long.MAX_VALUE - delay) {
            Long.MAX_VALUE
        } else {
            r.publishedAtMillis + delay
        }

        // Published (not in the future) and the delay passed since; no addition that could overflow.
        fun installable(r: Release) = channel == UpdateChannel.BETA ||
            (trustedNow != null && r.publishedAtMillis <= trustedNow && trustedNow - r.publishedAtMillis >= delay)
        val install = usable.firstOrNull(::installable)
        val waiting = usable.firstOrNull { !installable(it) && it.versionCode > (install?.versionCode ?: 0) }
        return Result(install, waiting, waiting?.let(::eligibleAt))
    }
}

/**
 * The time the stable delay is measured with. The device clock alone could run ahead and let a release in early, so
 * it is capped by the server's clock: the HTTP `Date` of the last check, carried forward with `elapsedRealtime` within
 * the same boot (after a reboot it is not carried forward, which only delays). A device clock that runs behind only
 * delays. Without a server time there is no trusted time (null): the stable delay never counts as passed.
 */
object TrustedTime {
    /** The server's `Date` at a check, with `elapsedRealtime` and the boot count at that moment. */
    data class ServerTime(val dateMillis: Long, val elapsedAt: Long, val boot: Int)

    /** How far the device clock may be from the server's before automatic installs stop (the night window). */
    const val MAX_SKEW_MILLIS = 2L * 60 * 60 * 1000

    fun serverNow(server: ServerTime, elapsedNow: Long, bootNow: Int?): Long? =
        if (bootNow != null && server.boot == bootNow && elapsedNow >= server.elapsedAt) {
            server.dateMillis + (elapsedNow - server.elapsedAt)
        } else {
            null
        }

    fun now(deviceNow: Long, server: ServerTime?, elapsedNow: Long, bootNow: Int?): Long? {
        server ?: return null
        return minOf(deviceNow, serverNow(server, elapsedNow, bootNow) ?: server.dateMillis)
    }

    /** Whether the device clock agrees with the server's (same boot only; else unknown, which is false). */
    fun deviceClockTrusted(deviceNow: Long, server: ServerTime?, elapsedNow: Long, bootNow: Int?): Boolean {
        val serverNow = server?.let { serverNow(it, elapsedNow, bootNow) } ?: return false
        return kotlin.math.abs(deviceNow - serverNow) <= MAX_SKEW_MILLIS
    }
}

/**
 * The usable releases of the last list as compact text (one line per release), kept with the ETag so that a "not
 * modified" answer can still be selected from again (for example after a channel change). Decoding drops every line
 * that is not exactly as written here.
 */
object ReleaseListCodec {
    private val SHA = Regex("^[0-9a-f]{64}$")
    private val TAG = Regex("^[A-Za-z0-9._+?-]{1,40}$")

    fun encode(releases: List<Release>): String = releases.joinToString("\n") { r ->
        listOf(
            r.versionCode,
            r.tag,
            if (r.prerelease) 1 else 0,
            r.publishedAtMillis,
            r.apk.id,
            r.apk.size,
            r.apk.sha256 ?: "-",
            r.checksum?.id ?: 0,
            r.checksum?.size ?: 0,
        ).joinToString("|")
    }

    fun decode(text: String?): List<Release> = text.orEmpty().lines().mapNotNull(::line)

    private fun line(line: String): Release? {
        val f = line.split('|')
        if (f.size != 9) return null
        val code = f[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val tag = f[1].takeIf { TAG.matches(it) } ?: return null
        val pre = when (f[2]) {
            "1" -> true
            "0" -> false
            else -> return null
        }
        val published = f[3].toLongOrNull() ?: return null
        val apkId = f[4].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val apkSize = f[5].toLongOrNull()?.takeIf { it in 1..ReleaseJson.MAX_APK_BYTES } ?: return null
        val sha = if (f[6] == "-") null else f[6].takeIf { SHA.matches(it) } ?: return null
        val checksumId = f[7].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val checksumSize = f[8].toLongOrNull()?.takeIf { it in 0..ReleaseJson.MAX_CHECKSUM_BYTES } ?: return null
        val name = ReleaseJson.apkName(code)
        val checksum = if (checksumId == 0L) {
            null
        } else {
            if (checksumSize < 1) return null
            ReleaseAsset(checksumId, "$name.sha256", checksumSize, null)
        }
        return Release(tag, pre, published, code, ReleaseAsset(apkId, name, apkSize, sha), checksum)
    }
}
