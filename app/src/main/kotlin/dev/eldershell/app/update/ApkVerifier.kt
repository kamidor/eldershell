package dev.eldershell.app.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import dev.eldershell.app.BuildConfig
import java.io.File
import java.security.MessageDigest

/**
 * What the verification compares of an APK. [signers] are the SHA-256 digests of the current signing certificates,
 * [history] the certificate lineage (oldest first, the current one last; empty with several signers).
 */
data class ApkFacts(
    val packageName: String,
    val versionCode: Long,
    val signers: Set<String>,
    val history: List<String>,
    val multipleSigners: Boolean,
    val debuggable: Boolean,
    val testOnly: Boolean,
    /**
     * The update repository the APK was built for (its manifest `<meta-data>`, see [ManifestReader]); null if it has
     * none. For the installed app: its own build's repository.
     */
    val updateRepository: String? = null,
    /** Installed app only: a repository it accepts as successor of its own (a deliberate move); empty if none. */
    val repositorySuccessor: String = "",
)

/**
 * The rule an APK must pass before it is handed to the installer. Pure. Returns null if [candidate] may replace
 * [installed], else the problem. Stricter than Android on purpose: any change of the signing certificates is
 * refused, also a key rotation that Android would accept (v3 lineage), and a debuggable or testOnly APK is refused
 * unless the installed build is one too (so a debug build can be tested, a release build never gets a debug one).
 */
object ApkCheck {
    fun check(candidate: ApkFacts?, installed: ApkFacts, expectedVersionCode: Long?): ApkProblem? = when {
        candidate == null -> ApkProblem.UNPARSEABLE
        candidate.packageName != installed.packageName -> ApkProblem.PACKAGE
        expectedVersionCode != null && candidate.versionCode != expectedVersionCode -> ApkProblem.VERSION_MISMATCH
        candidate.versionCode <= installed.versionCode -> ApkProblem.NOT_NEWER
        candidate.signers.isEmpty() || installed.signers.isEmpty() -> ApkProblem.UNSIGNED
        candidate.multipleSigners != installed.multipleSigners || candidate.signers != installed.signers ->
            ApkProblem.SIGNER
        candidate.history != installed.history -> ApkProblem.SIGNER_LINEAGE
        candidate.debuggable && !installed.debuggable -> ApkProblem.DEBUGGABLE
        candidate.testOnly && !installed.testOnly -> ApkProblem.TEST_ONLY
        repositoryProblem(candidate.updateRepository, installed) -> ApkProblem.REPOSITORY
        else -> null
    }

    /**
     * An installed build with a repository accepts only a candidate built for the same one (or for the successor it
     * names): a release with a mistyped, other or no repository would end updates on every phone it reaches. An
     * installed build without one never fetches an update in a release; it accepts any. GitHub names are
     * case-insensitive, and so is this comparison.
     */
    private fun repositoryProblem(candidate: String?, installed: ApkFacts): Boolean {
        val own = installed.updateRepository.orEmpty()
        if (own.isEmpty()) return false
        if (candidate == null) return true
        val successor = installed.repositorySuccessor
        return !candidate.equals(own, ignoreCase = true) &&
            (successor.isEmpty() || !candidate.equals(successor, ignoreCase = true))
    }

    /** [check] without the debuggable, testOnly and repository rules: what is checked before reading the manifest. */
    fun identityProblem(candidate: ApkFacts?, installed: ApkFacts, expectedVersionCode: Long?): ApkProblem? = check(
        candidate?.copy(debuggable = false, testOnly = false, updateRepository = installed.updateRepository),
        installed,
        expectedVersionCode,
    )
}

/**
 * Reads [ApkFacts] from the installed app and from an APK file through the platform parser
 * (`getPackageArchiveInfo` with `GET_SIGNING_CERTIFICATES`, which verifies the APK signature while it collects the
 * certificates: an unsigned or tampered APK yields no signers or no info at all). Blocking; may be slow for a large
 * APK: background thread only. Never throws from [verify].
 */
class ApkVerifier(private val context: Context) {
    fun installedFacts(): ApkFacts? = facts(
        context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(FLAGS)),
    )?.copy(
        updateRepository = BuildConfig.UPDATE_REPOSITORY,
        repositorySuccessor = BuildConfig.UPDATE_REPOSITORY_SUCCESSOR,
    )

    /**
     * The archive's facts. Its debuggable and testOnly flags come from its own manifest, read by [ManifestReader]
     * straight from the file (the platform parser leaves `ApplicationInfo.flags` empty for an archive: 0 on API 35,
     * also for a debuggable testOnly APK). A manifest that cannot be read, or whose package or versionCode differ
     * from what the platform parsed, counts as both set (refused unless the installed build has them too) and as
     * built for no known repository.
     */
    fun archiveFacts(apk: File): ApkFacts? = platformFacts(apk)?.let { withManifestFlags(apk, it) }

    private fun platformFacts(apk: File): ApkFacts? =
        facts(context.packageManager.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(FLAGS)))

    private fun withManifestFlags(apk: File, facts: ApkFacts): ApkFacts {
        val manifest = ManifestReader.fromApk(apk)
            ?.takeIf { it.packageName == facts.packageName && it.versionCode == facts.versionCode }
            ?: return facts.copy(debuggable = true, testOnly = true, updateRepository = UNREADABLE)
        return facts.copy(
            debuggable = manifest.debuggable,
            testOnly = manifest.testOnly,
            updateRepository = manifest.updateRepository,
        )
    }

    /**
     * Null if [apk] may be installed over this app, else why not. The manifest is read only once package,
     * versionCode and signers passed (an APK signed with another key is never parsed by this app's own code).
     */
    fun verify(apk: File, expectedVersionCode: Long?): VerifyFailure? = try {
        val installed = installedFacts() ?: return VerifyFailure.InstalledUnreadable
        val candidate = platformFacts(apk)
        ApkCheck.identityProblem(candidate, installed, expectedVersionCode)
            ?: ApkCheck.check(withManifestFlags(apk, candidate!!), installed, expectedVersionCode)
    } catch (t: Throwable) {
        VerifyFailure.Threw(t)
    }

    private fun facts(info: PackageInfo?): ApkFacts? {
        info ?: return null
        val signing = info.signingInfo
        val multiple = signing?.hasMultipleSigners() == true
        val current = signing?.apkContentsSigners.orEmpty().map(::digest).toSet()
        val history = if (signing == null ||
            multiple
        ) {
            emptyList()
        } else {
            signing.signingCertificateHistory.orEmpty().map(::digest)
        }
        val flags = info.applicationInfo?.flags ?: 0
        return ApkFacts(
            packageName = info.packageName,
            versionCode = info.longVersionCode,
            signers = current,
            history = history,
            multipleSigners = multiple,
            debuggable = flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            testOnly = flags and ApplicationInfo.FLAG_TEST_ONLY != 0,
        )
    }

    private fun digest(signature: Signature): String =
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val FLAGS = PackageManager.GET_SIGNING_CERTIFICATES.toLong()

        /** A repository name no build can have (the format allows no space): an unreadable manifest matches none. */
        const val UNREADABLE = " unreadable"
    }
}
