package dev.eldershell.app.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Read from the sources (main and debug): only [SystemAdminBackend] writes the per-device settings, so every change
 * gets the same follow-up (enforce, guard check, Signal listener, update job). Another writer goes through its
 * `updateSettings(source, change)` or `importSettings` instead of calling the store's `update` / `replace` itself.
 */
class SettingsWritersTest {
    private val sources: List<File> = run {
        val roots = listOf("src/main/kotlin", "src/debug/kotlin").map { dir ->
            listOf(File(dir), File("app/$dir")).firstOrNull { it.isDirectory } ?: error("$dir not found")
        }
        roots.flatMap { root -> root.walk().filter { it.isFile && it.extension == "kt" }.toList() }
    }

    /** `name.update(` / `name.replace(` where `name` holds the store, and calls on `DeviceSettingsStore.get(...)`. */
    private fun writes(text: String): List<String> {
        val names = Regex("""(?:val|var)\s+(\w+)\s*(?:=|by\s+lazy\s*\{)\s*DeviceSettingsStore\.get\(""")
            .findAll(text).map { it.groupValues[1] }.toSet()
        val viaName = names.flatMap { name ->
            Regex("""\b${Regex.escape(name)}\s*\.\s*(update|replace)\s*\(""").findAll(text).map { it.value }.toList()
        }
        val direct = Regex("""DeviceSettingsStore\.get\([^)]*\)\s*\.\s*(update|replace)\s*\(""")
            .findAll(text).map { it.value }.toList()
        return viaName + direct
    }

    @Test
    fun onlyTheAdminBackendWritesTheSettings() {
        val writers = sources.filter { writes(it.readText()).isNotEmpty() }.map { it.name }.toSet()
        assertEquals(setOf("AdminBackend.kt"), writers)
    }

    @Test
    fun theScanFindsAWriter() {
        assertTrue(writes("val store = DeviceSettingsStore.get(context)\nstore.update(\"debug\") { it }").isNotEmpty())
        assertTrue(writes("DeviceSettingsStore.get(app).replace(\"x\", a, b)").isNotEmpty())
        assertTrue(writes("val store = DeviceSettingsStore.get(context)\nstore.peek()").isEmpty())
    }
}
