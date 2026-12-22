package dev.eldershell.app.update

import dev.eldershell.app.net.NetworkUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Every reason id the updater can record for a failed attempt is classified on purpose by
 * [Updater.countsAsAttempt], the one function that decides it. The reasons are collected from the sources (the
 * `fail`/`failed` calls of the updater, the checksum problems, the download, checksum-file and verifier reasons they
 * are built from) and expanded; each must be listed below with what it counts as. A new reason id, or a new way to
 * build one, fails this test until it is added here.
 */
class UpdateFailureReasonsTest {
    /** What each reason counts as: true for a failure of the candidate itself. */
    private val expected: Map<String, Boolean> = buildMap {
        put("interrupted_downloading", false)
        put("interrupted_verifying", true)
        put("user_action", false)
        put("no_result", false)
        put("state_not_written", false)
        put("session:IOException", false)
        put("commit:IOException", false)
        put("run:IOException", false)
        put("check:IOException", false)
        put("digest_mismatch", true)
        put("checksum_mismatch", true)
        put("checksum_unreadable", true)
        for (status in 1..8) put("install_status_$status", status in setOf(4, 5, 7))
        put("install_status_missing", false)
        // The asset (APK or checksum file): gone or not what the release says counts; the network never does.
        for (prefix in listOf("download_", "checksum_")) {
            for (code in HTTP_CODES) put("${prefix}http_$code", code == 404 || code == 410)
            put("${prefix}refused_redirect", false)
            put("${prefix}io:IOException", false)
            put("${prefix}too_large", true)
        }
        put("download_size", true)
        put("download_size_mismatch", true)
        put("download_truncated", false)
        put("download_cancelled", false)
        put("download_rename", false)
        for (reason in listOf(
            "unparseable", "package", "version_mismatch", "not_newer", "unsigned", "signer", "signer_lineage",
            "debuggable", "test_only", "repository",
        )) {
            put("verify_$reason", true)
        }
        put("verify_installed_unreadable", false)
        put("verify_error:IOException", false)
    }

    @Test
    fun everyReasonTheUpdaterCanRecordIsClassified() {
        val reasons = possibleReasons()
        assertTrue("too few reasons found: $reasons", reasons.size >= 40)
        val unknown = reasons - expected.keys
        if (unknown.isNotEmpty()) fail("reasons without a classification in this test: ${unknown.sorted()}")
        for ((reason, counts) in expected) assertEquals(reason, counts, Updater.countsAsAttempt(reason))
    }

    /**
     * The admin area says in words what a failed attempt was about (the id only as a
     * detail). Only the phone's own errors are "an error on the phone"; every failure of the candidate names its step.
     */
    @Test
    fun everyReasonIsShownWithTheStepItFailedIn() {
        val reasons = possibleReasons()
        val phone = reasons.filter { UpdateView.failureKind(it) == FailureKind.PHONE }.toSet()
        assertEquals(
            setOf(
                "state_not_written",
                "run:IOException",
                "check:IOException",
                "verify_installed_unreadable",
                "verify_error:IOException",
            ),
            phone,
        )
        for (reason in reasons.filter(Updater::countsAsAttempt)) {
            assertTrue(reason, UpdateView.failureKind(reason) != FailureKind.PHONE)
        }
        assertEquals(FailureKind.DOWNLOAD, UpdateView.failureKind("download_http_503"))
        assertEquals(FailureKind.DOWNLOAD, UpdateView.failureKind("checksum_http_404"))
        assertEquals(FailureKind.VERIFY, UpdateView.failureKind("verify_signer"))
        assertEquals(FailureKind.VERIFY, UpdateView.failureKind("checksum_mismatch"))
        assertEquals(FailureKind.INSTALL, UpdateView.failureKind("install_status_4"))
        assertEquals(FailureKind.INSTALL, UpdateView.failureKind("no_result"))
    }

    /**
     * The network rule (`net.NetworkUse`) never makes a failure: every place the updater asks it ends in a block (or
     * remembers the answer for one), so a run without Wi-Fi records no failed attempt and needs no new check.
     */
    @Test
    fun theNetworkRuleOnlyEverBlocks() {
        // Every use of the rule, and of notAFailure (a request that failed while the network went away), with the
        // line after it: it may only hold the run back, never record a failure.
        val lines = source("update/Updater.kt").lines()
        val uses = lines.indices.filter {
            Regex("""\bnetwork\(|\bnotAFailure\(""").containsMatchIn(lines[it]) &&
                "private fun notAFailure(" !in lines[it]
        }.map { lines[it] + if (lines[it].trimEnd().endsWith("{")) "\n" + lines[it + 1] else "" }
        assertTrue("network rule uses: $uses", uses.size >= 8)
        val holdsBack = listOf(
            "blocked(it)",
            "stoppedAfterStart(code, it)",
            "stoppedInDownload(code, it)",
            "networkProblem = ",
            "UpdateOutcome.Kind.BLOCKED, it)",
            "else -> network(meteredAllowed)",
        )
        for (use in uses) {
            assertTrue(use, holdsBack.any { it in use })
            assertFalse(use, "fail" in use.replace("notAFailure", ""))
        }
        // Inside notAFailure: the route's stop and the rule now are reasons to wait.
        val notAFailure = source("update/Updater.kt").substringAfter("private fun notAFailure(").substringBefore("\n\n")
        assertTrue(notAFailure, "UpdateHttp.NETWORK_STOPPED" in notAFailure && "network(meteredAllowed)" in notAFailure)
        assertFalse(Updater.countsAsAttempt(NetworkUse.WAITS_FOR_UNMETERED))
        assertFalse(Updater.countsAsAttempt(NetworkUse.NO_NETWORK))
    }

    /** The reason ids the sources can produce, every template expanded. */
    private fun possibleReasons(): Set<String> {
        val updater = source("update/Updater.kt")
        val http = source("update/UpdateHttp.kt")
        val work = source("update/UpdateWork.kt")
        val verifier = source("update/ApkVerifier.kt")

        // Only these non-literal reasons may reach fail/failed; each is covered by a template below.
        val passedOn = Regex("""\bfail(?:ed)?\([^"\n()]*(?:\([^()\n]*\)[^"\n()]*)?,\s*([a-zA-Z][\w.]*)\s*\)""")
            .findAll(updater).map { it.groupValues[1] }.toSet()
        assertEquals("non-literal reasons", setOf("it", "c.reason", "reason"), passedOn)

        val templates = mutableSetOf<String>()
        templates += Regex("""\bfail(?:ed)?\([^"\n]*?,\s*"([^"\n]*)"\s*\)""").findAll(updater).map { it.groupValues[1] }
        // `failed(code, c.reason)`: the checksum file's problems.
        templates += Regex("""Problem\("([^"\n]*)"[,)]""").findAll(updater).map { it.groupValues[1] }
        // `failed(code, it)`: what checksumProblem returns.
        val checksumProblem = updater.substringAfter("private fun checksumProblem(").substringBefore("\n    }\n")
        templates += Regex(""""([a-z_]+)"""").findAll(checksumProblem).map { it.groupValues[1] }
        // `fail(..., reason)` in runOrError: "$what:<exception class>".
        Regex("""runOrError\("(\w+)"\)""").findAll(updater).forEach { templates += "${it.groupValues[1]}:\$EXC" }
        assertTrue("templates: $templates", templates.size >= 10)

        // `stoppedOr("x", route)`: x, unless the network route stopped the request (never a failure then).
        // A request that threw: failure() in UpdateHttp (an exception class; a stop by the network route never
        // reaches a failure, see theNetworkRuleOnlyEverBlocks).
        val failure = http.substringAfter("private fun failure(")
        val thrown = Regex(""""(io:[^"\n]*)"""").findAll(failure).first().groupValues[1]
        val download = Regex("""DownloadResult\.Failed\((?:stoppedOr\()?"([^"\n]*)"[,)]""").findAll(http + work)
            .map { it.groupValues[1] }.toSet() + thrown
        val small = Regex("""SmallResult\.Failed\((?:stoppedOr\()?"([^"\n]*)"[,)]""").findAll(http + updater)
            .map { it.groupValues[1] }.toSet() + thrown
        val verify = Regex("""(?:->|return)\s+"([a-z][a-z_]*)"""").findAll(verifier).map { it.groupValues[1] }.toSet() +
            Regex(""""(error:[^"\n]*)"""").findAll(verifier).map { it.groupValues[1] }
        assertTrue("download reasons: $download", download.size >= 7)
        assertTrue("checksum file reasons: $small", small.size >= 3)
        assertTrue("verifier reasons: $verify", verify.size >= 10)

        val placeholders: Map<String, List<String>> = mapOf(
            "\${d.reason}" to download.toList(),
            "\${result.reason}" to small.toList(),
            "\$phase" to listOf("downloading", "verifying"),
            "\$status" to (1..8).map(Int::toString),
            "\$code" to HTTP_CODES.map(Int::toString),
            "\${t.javaClass.simpleName}" to listOf("IOException"),
            "\$EXC" to listOf("IOException"),
        )
        fun expand(template: String): List<String> {
            if (template.startsWith("verify_\$it")) return verify.flatMap { expand("verify_$it") }
            val placeholder = placeholders.keys.firstOrNull { it in template } ?: run {
                assertTrue("unknown placeholder in \"$template\"", '$' !in template)
                return listOf(template)
            }
            return placeholders.getValue(placeholder).flatMap { expand(template.replaceFirst(placeholder, it)) }
        }
        return templates.flatMap(::expand).toSet()
    }

    private fun source(path: String): String {
        val candidates = listOf("src/main/kotlin/dev/eldershell/app", "app/src/main/kotlin/dev/eldershell/app")
        val root = candidates.map(::File).firstOrNull { it.isDirectory } ?: error("main sources not found")
        return File(root, path).readText()
    }

    private companion object {
        val HTTP_CODES = listOf(403, 404, 410, 429, 500, 503)
    }
}
