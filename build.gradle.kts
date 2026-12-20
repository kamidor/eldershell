plugins {
    // Gives the root project a `check` task, so `./gradlew check` also checks the shell scripts.
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    // Checks the Kotlin sources and build scripts; rules in .editorconfig. ktlintFormat fixes what it can.
    alias(libs.plugins.ktlint)
}

ktlint {
    version.set(libs.versions.ktlint)
}

/**
 * Runs `bash -n` and shellcheck on every script. Needs shellcheck on the PATH (the Nix shell provides it). Writes a
 * marker file so that the task is up to date while the scripts are unchanged.
 */
abstract class CheckScriptsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val scripts: ConfigurableFileCollection

    @get:OutputFile
    abstract val marker: RegularFileProperty

    /** PATH of the Gradle client. A daemon started from another shell would otherwise look the tools up in its own. */
    @get:Internal
    abstract val searchPath: Property<String>

    @get:javax.inject.Inject
    abstract val execOperations: ExecOperations

    private fun tool(name: String): String = searchPath.get().split(':').filter { it.isNotEmpty() }
        .map { File(it, name) }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.absolutePath
        ?: throw GradleException("$name is not on the PATH. Run Gradle inside `nix develop`, which provides it.")

    @TaskAction
    fun check() {
        val bash = tool("bash")
        val shellcheck = tool("shellcheck")
        val files = scripts.files.sorted().map { it.absolutePath }
        if (files.isEmpty()) throw GradleException("checkScripts found no scripts to check.")
        val syntaxErrors = files.filter { file ->
            execOperations.exec {
                commandLine(bash, "-n", file)
                isIgnoreExitValue = true
            }.exitValue != 0
        }
        if (syntaxErrors.isNotEmpty()) {
            throw GradleException("bash -n found syntax errors in: ${syntaxErrors.joinToString()}")
        }
        val result = execOperations.exec {
            commandLine(listOf(shellcheck) + files)
            isIgnoreExitValue = true
        }
        if (result.exitValue != 0) throw GradleException("shellcheck found problems (see the output above).")
        marker.get().asFile.writeText(files.joinToString("\n", postfix = "\n"))
    }
}

val checkScripts = tasks.register<CheckScriptsTask>("checkScripts") {
    group = "verification"
    description = "Runs bash -n and shellcheck on scripts/*.sh and the git hooks in scripts/hooks."
    scripts.from(fileTree("scripts") { include("*.sh", "hooks/*") })
    marker.set(layout.buildDirectory.file("checkScripts/checked.txt"))
    searchPath.set(providers.environmentVariable("PATH").orElse(""))
}

tasks.named("check") { dependsOn(checkScripts) }
