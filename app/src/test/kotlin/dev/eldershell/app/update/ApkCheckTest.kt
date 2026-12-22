package dev.eldershell.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkCheckTest {
    private val installed = ApkFacts(
        packageName = "dev.eldershell.app",
        versionCode = 2,
        signers = setOf("k1"),
        history = listOf("k1"),
        multipleSigners = false,
        debuggable = false,
        testOnly = false,
    )
    private val good = installed.copy(versionCode = 3)

    private fun check(candidate: ApkFacts?, inst: ApkFacts = installed, expected: Long? = 3) =
        ApkCheck.check(candidate, inst, expected)?.id

    @Test
    fun sameKeyNewerVersionPasses() {
        assertNull(check(good))
        assertNull(check(good, expected = null))
    }

    @Test
    fun refusals() {
        assertEquals("unparseable", check(null))
        assertEquals("package", check(good.copy(packageName = "dev.eldershell.other")))
        assertEquals("version_mismatch", check(good.copy(versionCode = 4)))
        assertEquals("not_newer", check(good.copy(versionCode = 2), expected = 2))
        assertEquals("not_newer", check(good.copy(versionCode = 1), expected = null))
        assertEquals("unsigned", check(good.copy(signers = emptySet())))
        assertEquals("unsigned", check(good, inst = installed.copy(signers = emptySet())))
        assertEquals("signer", check(good.copy(signers = setOf("k2"), history = listOf("k2"))))
        assertEquals(
            "signer",
            check(good.copy(signers = setOf("k1", "k2"), multipleSigners = true, history = emptyList())),
        )
        // A rotated key whose lineage includes the installed one: Android would accept it, the app does not.
        assertEquals("signer", check(good.copy(signers = setOf("k2"), history = listOf("k1", "k2"))))
        // Same current key, but a lineage was added.
        assertEquals("signer_lineage", check(good.copy(history = listOf("k0", "k1"))))
        assertEquals("debuggable", check(good.copy(debuggable = true)))
        assertEquals("test_only", check(good.copy(testOnly = true)))
    }

    @Test
    fun debugBuildsMayUpdateToDebugBuilds() {
        val debug = installed.copy(debuggable = true, testOnly = true)
        assertNull(check(good.copy(debuggable = true, testOnly = true), inst = debug))
        assertNull(check(good, inst = debug))
    }

    @Test
    fun severalSignersMustMatchAsASet() {
        val multi = installed.copy(signers = setOf("a", "b"), history = emptyList(), multipleSigners = true)
        assertNull(
            check(good.copy(signers = setOf("b", "a"), history = emptyList(), multipleSigners = true), inst = multi),
        )
        assertEquals(
            "signer",
            check(good.copy(signers = setOf("a"), history = emptyList(), multipleSigners = true), inst = multi),
        )
    }

    @Test
    fun theIdentityIsCheckedBeforeTheFlags() {
        // The manifest is read only after this passed; the flags are the full check's.
        val debug = good.copy(debuggable = true, testOnly = true)
        assertEquals(null, ApkCheck.identityProblem(debug, installed, null))
        assertEquals(ApkProblem.DEBUGGABLE, ApkCheck.check(debug, installed, null))
        assertEquals(ApkProblem.SIGNER, ApkCheck.identityProblem(debug.copy(signers = setOf("x")), installed, null))
        assertEquals(ApkProblem.UNPARSEABLE, ApkCheck.identityProblem(null, installed, null))
    }

    @Test
    fun aCandidateMustBeBuiltForTheInstalledRepository() {
        val own = installed.copy(updateRepository = "owner/repo")
        val built = { repo: String? -> good.copy(updateRepository = repo) }
        assertNull(check(built("owner/repo"), inst = own))
        assertEquals("repository", check(built("owner/rep0"), inst = own))
        assertEquals("repository", check(built("fork/repo"), inst = own))
        assertEquals("repository", check(built(""), inst = own))
        assertEquals("repository", check(built(null), inst = own))
        // A deliberate move: the installed build names the successor.
        val moving = own.copy(repositorySuccessor = "owner/new")
        assertNull(check(built("owner/new"), inst = moving))
        assertNull(check(built("owner/repo"), inst = moving))
        assertEquals("repository", check(built("owner/other"), inst = moving))
        // GitHub names are case-insensitive.
        assertNull(check(built("Owner/Repo"), inst = own))
        assertNull(check(built("OWNER/NEW"), inst = moving))
        assertEquals("repository", check(built("Owner/Other"), inst = moving))
        // An installed build without a repository (no updates in a release) accepts any.
        for (repo in listOf(null, "", "owner/repo")) assertNull(check(built(repo), inst = installed))
        // Not part of the identity checked before the manifest is read.
        assertNull(ApkCheck.identityProblem(built(null), own, null))
    }
}
