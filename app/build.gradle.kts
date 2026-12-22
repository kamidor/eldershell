import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
}

ktlint {
    version.set(libs.versions.ktlint)
}

// The PIN screen offers only the digits 0-9 and takes at most 8 of them (MAX_PIN_DIGITS in ui/PinScreen.kt), and
// an empty PIN never matches (admin/PinChecker.kt). Any other value builds an admin area that can never be opened, so it
// fails the build; the value is never trimmed (a trailing space in gradle.properties must not slip through). The
// value itself is never printed.
val adminPinProperty: String? = providers.gradleProperty("eldershell.adminPin").orNull
val adminPin: String = adminPinProperty ?: "1234"
if (!adminPin.matches(Regex("^[0-9]{1,8}$"))) {
    throw GradleException(
        "eldershell.adminPin must be 1 to 8 digits (0-9), with no spaces or other characters " +
            "(check for a trailing space in gradle.properties).",
    )
}
// Release builds must not ship the default PIN. Checked when a release APK or bundle is packaged, so debug builds
// and tests keep the default.
val releasePinProblem: String? = when {
    adminPinProperty == null -> "eldershell.adminPin is not set"
    adminPin == "1234" -> "eldershell.adminPin is still the default 1234"
    else -> null
}

// Raise both for every release (see docs/updates.md, "Raising the version"). versionCode must grow, or Android refuses
// the update.
val appVersionCode = 10
val appVersionName = "0.4.1"

// Debug builds only: -Peldershell.debugTestOnly=false builds a debug APK that is not testOnly (see the debug build type).
val debugTestOnly: String = providers.gradleProperty("eldershell.debugTestOnly").orNull ?: "true"
if (debugTestOnly != "true" && debugTestOnly != "false") {
    throw GradleException("eldershell.debugTestOnly must be true or false.")
}

// The GitHub repository (owner/name) whose releases the self-update reads (docs/updates.md, "Updates"). Build-time
// only: no per-device setting and no settings import can change it. Empty (the default) builds an app without updates.
val updateRepository: String = providers.gradleProperty("eldershell.updateRepository").orNull ?: ""

// owner/name as the GitHub API names it: not ".", "..", or a clone URL's "name.git" (the API answers 404 for it).
fun isRepositoryName(value: String): Boolean = value.matches(Regex("^[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}\$")) &&
    value.substringAfter('/').let { it != "." && it != ".." && !it.endsWith(".git", ignoreCase = true) }
if (updateRepository.isNotEmpty() && !isRepositoryName(updateRepository)) {
    throw GradleException("eldershell.updateRepository must be empty or owner/name of a GitHub repository.")
}
// A release without a repository would never look for an update again on every phone it reaches: packaging one
// needs the explicit opt-out -Peldershell.noUpdates=true.
val noUpdates: String = providers.gradleProperty("eldershell.noUpdates").orNull ?: "false"
if (noUpdates != "true" && noUpdates != "false") {
    throw GradleException("eldershell.noUpdates must be true or false.")
}
// A deliberate move to another repository: a transitional release (built for the old repository) names the new one,
// so the phones accept a release built for it (docs/updates.md, "Moving the update repository").
val updateRepositorySuccessor: String = providers.gradleProperty("eldershell.updateRepositorySuccessor").orNull ?: ""
if (updateRepositorySuccessor.isNotEmpty() &&
    (
        updateRepository.isEmpty() || updateRepositorySuccessor.equals(updateRepository, ignoreCase = true) ||
            !isRepositoryName(updateRepositorySuccessor)
        )
) {
    throw GradleException(
        "eldershell.updateRepositorySuccessor must be owner/name of another GitHub repository, next to " +
            "eldershell.updateRepository.",
    )
}
if (noUpdates == "true" && updateRepository.isNotEmpty()) {
    throw GradleException("eldershell.noUpdates=true and eldershell.updateRepository contradict each other.")
}

// Debug builds only: -Peldershell.versionCode=<n> builds this tree with another versionCode, for the self-update check
// (N to N+1 with the same debug key, scripts/acceptance.sh). Packaging a release with it fails.
val versionCodeOverride: Int? = providers.gradleProperty("eldershell.versionCode").orNull?.let {
    it.toIntOrNull()?.takeIf { code -> code > 0 }
        ?: throw GradleException("eldershell.versionCode must be a positive integer.")
}

/**
 * Short commit hash, with "-dirty" if the working tree has changes (or their state cannot be read), or "unknown"
 * without git or outside a repository. A ValueSource keeps it compatible with the configuration cache: Gradle runs
 * it again to decide whether a cached configuration is still valid.
 */
abstract class GitCommitSource : ValueSource<String, GitCommitSource.Params> {
    interface Params : ValueSourceParameters {
        val dir: DirectoryProperty
    }

    @get:javax.inject.Inject
    abstract val execOperations: ExecOperations

    override fun obtain(): String {
        fun git(vararg args: String): String? = try {
            val out = ByteArrayOutputStream()
            val result = execOperations.exec {
                workingDir = parameters.dir.get().asFile
                commandLine("git", *args)
                standardOutput = out
                errorOutput = OutputStream.nullOutputStream()
                isIgnoreExitValue = true
            }
            if (result.exitValue == 0) out.toString().trim() else null
        } catch (e: Exception) {
            null
        }
        val hash = git("rev-parse", "--short", "HEAD")?.takeIf { it.isNotEmpty() } ?: return "unknown"
        return if (git("status", "--porcelain") == "") hash else "$hash-dirty"
    }
}

val gitCommit: String = providers.of(GitCommitSource::class) { parameters.dir.set(layout.projectDirectory) }.get()

android {
    namespace = "dev.eldershell.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    // Pinned to the build-tools version provided by the Nix SDK (read-only).
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // Final: it cannot change once a phone is provisioned (the Device Owner and every update are bound to it).
        applicationId = "dev.eldershell.app"
        minSdk = 33
        targetSdk = 36
        versionCode = versionCodeOverride ?: appVersionCode
        versionName = appVersionName
        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
        buildConfigField("String", "UPDATE_REPOSITORY", "\"$updateRepository\"")
        buildConfigField("String", "UPDATE_REPOSITORY_SUCCESSOR", "\"$updateRepositorySuccessor\"")
        // Read by the installed version from a candidate APK's manifest: it refuses one built for another repository.
        manifestPlaceholders["updateRepository"] = updateRepository

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The real PIN is supplied via -Peldershell.adminPin or ~/.gradle/gradle.properties. Only a salted hash of it
        // goes into the APK (see adminPinHash at the end of this file).
        buildConfigField("String", "ADMIN_PIN_HASH", "\"${adminPinHash(adminPin, "dev.eldershell.app")}\"")
        // Only for PinHashTest and PinHashDeviceTest: whether the build hash is that of the default PIN, so that a
        // default build must pass them (they skip only when a real PIN was set).
        buildConfigField("boolean", "DEFAULT_ADMIN_PIN", (adminPinProperty == null).toString())
    }

    // Release signing with the maintainer's own key. The key stays outside the repo. None of the four properties
    // set (-P or ~/.gradle/gradle.properties): the release APK stays unsigned. Only some set: fail loudly.
    val signingNames = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    val signingValues = signingNames.associateWith {
        providers.gradleProperty("eldershell.signing.$it").orNull?.takeIf { v -> v.isNotBlank() }
    }
    val signingMissing = signingValues.filterValues { it == null }.keys
    if (signingMissing.isNotEmpty() && signingMissing.size < signingNames.size) {
        throw GradleException(
            "Incomplete release signing setup. Missing or blank: " +
                signingMissing.joinToString { "eldershell.signing.$it" } +
                ". Set all four eldershell.signing.* properties or none.",
        )
    }
    val releaseSigning =
        if (signingMissing.isEmpty()) {
            signingConfigs.create("release") {
                storeFile = file(signingValues.getValue("storeFile")!!)
                storePassword = signingValues.getValue("storePassword")
                keyAlias = signingValues.getValue("keyAlias")
                keyPassword = signingValues.getValue("keyPassword")
            }
        } else {
            null
        }

    buildTypes {
        debug {
            // testOnly lets a Device Owner set on an emulator be removed again. -Peldershell.debugTestOnly=false builds
            // the N+1 APK of the self-update check: Android refuses a testOnly APK in a PackageInstaller session that
            // is not the shell's (INSTALL_FAILED_TEST_ONLY, seen on the Android 15 emulator). scripts/provision.sh
            // refuses such a debuggable, not testOnly APK always.
            manifestPlaceholders["testOnly"] = debugTestOnly
        }
        release {
            isMinifyEnabled = false
            manifestPlaceholders["testOnly"] = "false"
            if (releaseSigning != null) signingConfig = releaseSigning
        }
    }

    // Built-in Kotlin derives its JVM target from targetCompatibility.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        animationsDisabled = true
    }

    // Android Lint runs in ./gradlew check for the debug and the release variant (lintRelease below). Every finding
    // fails the build; checks that do not apply are switched off in lint.xml, each with its reason.
    lint {
        abortOnError = true
        warningsAsErrors = true
        checkDependencies = true
        checkReleaseBuilds = true
        lintConfig = file("lint.xml")
    }
}

// Kotlin warnings fail the build, in main, test and androidTest code alike.
kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

// check runs neither the instrumented tests nor a device; it compiles them (and the release code) so that their
// warnings count too.
tasks.named("check") { dependsOn("lintRelease", "compileReleaseKotlin", "compileDebugAndroidTestKotlin") }

tasks.configureEach {
    if (name == "packageRelease" || name == "packageReleaseBundle") {
        val problem = releasePinProblem
        val overridden = versionCodeOverride != null
        val withoutUpdates = updateRepository.isEmpty() && noUpdates != "true"
        doFirst {
            if (withoutUpdates) {
                throw GradleException(
                    "A release without eldershell.updateRepository never updates itself again on the phones it " +
                        "reaches. Set -Peldershell.updateRepository=<owner>/<name>, or -Peldershell.noUpdates=true " +
                        "to build one without updates on purpose (docs/updates.md, \"Updates\").",
                )
            }
            if (overridden) {
                throw GradleException("eldershell.versionCode is only for debug builds; raise appVersionCode instead.")
            }
            if (problem != null) {
                throw GradleException(
                    "$problem. Release builds need their own PIN (docs/administration.md, \"Setting the admin PIN\").",
                )
            }
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)

    // Registers the empty activity that createComposeRule() launches.
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // Only raises the version Compose brings along: 3.5.0 does not run on Android 17.
    androidTestImplementation(libs.androidx.test.espresso.core)
}

/**
 * Hash of the initial admin PIN as admin/PinHash.kt reads it: "pbkdf2-sha256:<iterations>:<salt hex>:<hash hex>".
 * The salt is derived from the application id, so the same PIN always gives the same BuildConfig (reproducible
 * builds, configuration cache). A 1-8 digit PIN can be brute-forced from the APK anyway; the hash only keeps it from
 * being read in passing. Keep the iteration count in step with PinHash.ITERATIONS.
 */
fun adminPinHash(pin: String, applicationId: String): String {
    val iterations = 10_000
    val salt = MessageDigest.getInstance("SHA-256")
        .digest("eldershell-admin-pin:$applicationId".toByteArray(Charsets.UTF_8))
        .copyOf(16)
    val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
    val hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    spec.clearPassword()
    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    return "pbkdf2-sha256:$iterations:${hex(salt)}:${hex(hash)}"
}

/**
 * APK fixtures of the instrumented ApkVerifierTest (scripts/make-update-fixtures.sh): tiny APKs without code, signed
 * with the debug key or with a throwaway key that the script creates in this task's temporary directory. They are
 * assets of the debug androidTest APK only.
 */
abstract class UpdateFixturesTask : DefaultTask() {
    @get:InputFile
    abstract val script: RegularFileProperty

    @get:Input
    abstract val buildTools: Property<String>

    @get:Input
    abstract val androidJar: Property<String>

    @get:Input
    abstract val debugKeystore: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:javax.inject.Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        val tools = buildTools.get()
        execOperations.exec {
            commandLine(
                "bash",
                script.get().asFile.path,
                "$tools/aapt2",
                "$tools/apksigner",
                androidJar.get(),
                debugKeystore.get(),
                outputDir.get().asFile.path,
                temporaryDir.path,
            )
        }
    }
}

val updateFixtures = tasks.register<UpdateFixturesTask>("updateFixtures") {
    script.set(rootProject.layout.projectDirectory.file("scripts/make-update-fixtures.sh"))
    val sdk = androidComponents.sdkComponents.sdkDirectory
    buildTools.set(sdk.map { it.dir("build-tools/${android.buildToolsVersion}").asFile.path })
    val platform = "android-${android.compileSdk}.${android.compileSdkMinor}"
    androidJar.set(sdk.map { it.file("platforms/$platform/android.jar").asFile.path })
    debugKeystore.set(provider { checkNotNull(android.signingConfigs.getByName("debug").storeFile).path })
    // Creates the debug keystore where there is none yet (a fresh machine, the CI runner).
    dependsOn("validateSigningDebug")
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(updateFixtures, UpdateFixturesTask::outputDir)
    }
}

// The release unit tests run only what is about the release build itself (the update and Telegram transports and
// their test seams); the
// rest runs once, in the debug unit tests.
tasks.withType<Test>().configureEach {
    // Debug unit tests only: the manifest reader's JVM tests read the same real APK fixtures, and
    // EventDetailSourceTest reads the main Kotlin sources (a change there, even one that leaves the bytecode as it
    // is, runs the tests again).
    if (name == "testDebugUnitTest") {
        val fixtures = updateFixtures.flatMap { it.outputDir }
        inputs.dir(fixtures)
        systemProperty("eldershell.updateFixtures", fixtures.get().asFile.path)
        inputs.dir(layout.projectDirectory.dir("src/main/kotlin"))
            .withPathSensitivity(PathSensitivity.RELATIVE)
            .withPropertyName("mainKotlinSources")
        // ReleaseConsistencyTest compares CHANGELOG.md with the version above.
        inputs.file(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
            .withPathSensitivity(PathSensitivity.RELATIVE)
            .withPropertyName("changelog")
        inputs.file(layout.projectDirectory.file("build.gradle.kts"))
            .withPathSensitivity(PathSensitivity.RELATIVE)
            .withPropertyName("buildFile")
    }
    if (name == "testReleaseUnitTest") {
        filter {
            includeTestsMatching("dev.eldershell.app.ReleaseUpdateSeamTest")
            includeTestsMatching("dev.eldershell.app.ReleaseTelegramSeamTest")
            includeTestsMatching("dev.eldershell.app.update.TransportPolicyTest")
            includeTestsMatching("dev.eldershell.app.report.telegram.TelegramEndpointTest")
        }
    }
}
