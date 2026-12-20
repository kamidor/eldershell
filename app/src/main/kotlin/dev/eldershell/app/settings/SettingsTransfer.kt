package dev.eldershell.app.settings

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * The settings as a file, for export and import between phones. Pure. The file is the text form of
 * [SettingsCodec] (sorted `key=value` lines of the values that differ from the defaults, plus `schema_version`)
 * under a header line naming the app version and the schema. It holds only the known per-device settings: never the
 * PIN or its hash and salt (stored elsewhere), never the event log, never contact data.
 *
 * Reading is strict and never throws: a file that is too large, not UTF-8 text, without the header, with a line
 * that is not `key=value`, with a key twice, without a schema version or with a newer one is refused as a whole.
 * Otherwise every known key is read like the stored file ([SettingsCodec.decode]); values that had to be changed to
 * be usable are listed in [Parsed.Ok.adjusted], keys this version does not know in [Parsed.Ok.unknownKeys] (they are
 * not applied). An import replaces the settings: a key that is not in the file means its default.
 */
object SettingsTransfer {
    /** Start of the first line; the rest of the line names app version and schema. */
    const val HEADER = "# ElderShell settings"

    /** A real file is well under 2 KiB; anything larger is not one. */
    const val MAX_BYTES = 16 * 1024

    private const val MAX_KEY = 100
    private const val MAX_VALUE = 4_000
    private val KEY = Regex("^[a-z0-9_.]+$")

    private val PACKAGE_LIST_KEYS = setOf(SettingsCodec.KEY_UNINSTALL_ADD, SettingsCodec.KEY_UNINSTALL_REMOVE)

    /**
     * The file content for [settings]; [appVersion] goes into the header line only. [newerVersion] and [unknownKeys]
     * (see [DeviceSettingsStore.ExportSource]) describe what the stored file holds that this version cannot export;
     * a comment line under the header says so, as the outcome text does.
     */
    fun exportText(
        settings: DeviceSettings,
        appVersion: String,
        newerVersion: Long? = null,
        unknownKeys: List<String> = emptyList(),
    ): String {
        val values =
            SettingsCodec.encode(settings) + (SettingsCodec.KEY_VERSION to SettingsCodec.SCHEMA_VERSION.toString())
        val header = "$HEADER, app $appVersion, schema ${SettingsCodec.SCHEMA_VERSION}\n"
        return header + notExportedComment(newerVersion, unknownKeys) + SettingsCodec.toText(values) + "\n"
    }

    private fun notExportedComment(newerVersion: Long?, unknownKeys: List<String>): String {
        if (newerVersion == null && unknownKeys.isEmpty()) return ""
        val parts = buildList {
            if (newerVersion != null) {
                add("this phone's settings were last written by a newer app version (schema $newerVersion)")
            }
            if (unknownKeys.isNotEmpty()) {
                add(
                    "settings this app version does not know: ${unknownKeys.sorted().joinToString(", ")}",
                )
            }
        }
        return "# Not exported: " + parts.joinToString("; ") + "\n"
    }

    enum class Refusal {
        TOO_LARGE,
        NOT_TEXT,
        NOT_SETTINGS,
        MALFORMED_LINE,
        DUPLICATE_KEY,
        NO_VERSION,
        NEWER_SCHEMA,
    }

    /** A known value of the file that was not usable as it was: [used] is what the import would set instead. */
    data class Adjusted(val key: String, val inFile: String, val used: String)

    sealed interface Parsed {
        data class Ok(
            val settings: DeviceSettings,
            val fileVersion: Long,
            val adjusted: List<Adjusted>,
            val unknownKeys: List<String>,
        ) : Parsed

        /** [detail]: the line number, the key or the schema version, depending on [reason]. */
        data class Refused(val reason: Refusal, val detail: String? = null) : Parsed
    }

    fun parse(bytes: ByteArray?): Parsed = try {
        parseChecked(bytes)
    } catch (t: Throwable) {
        Parsed.Refused(Refusal.NOT_TEXT)
    }

    private fun parseChecked(bytes: ByteArray?): Parsed {
        if (bytes == null) return Parsed.Refused(Refusal.NOT_TEXT)
        if (bytes.size > MAX_BYTES) return Parsed.Refused(Refusal.TOO_LARGE)
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        } catch (e: CharacterCodingException) {
            return Parsed.Refused(Refusal.NOT_TEXT)
        }
        if (text.any { (it < ' ' && it != '\n' && it != '\r' && it != '\t') || it == '\u007f' }) {
            return Parsed.Refused(Refusal.NOT_TEXT)
        }
        // CRLF, CR and LF are all line breaks.
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val first = lines.indexOfFirst { it.isNotBlank() }
        if (first < 0 || !lines[first].trim().startsWith(HEADER)) return Parsed.Refused(Refusal.NOT_SETTINGS)

        val values = LinkedHashMap<String, String>()
        for ((index, raw) in lines.withIndex()) {
            if (index <= first) continue
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            val key = if (eq > 0) line.substring(0, eq).trim() else ""
            val value = if (eq > 0) line.substring(eq + 1).trim() else ""
            if (key.length > MAX_KEY || value.length > MAX_VALUE || !KEY.matches(key)) {
                return Parsed.Refused(Refusal.MALFORMED_LINE, (index + 1).toString())
            }
            if (values.put(key, value) != null) return Parsed.Refused(Refusal.DUPLICATE_KEY, key)
        }

        val versionText = values[SettingsCodec.KEY_VERSION] ?: return Parsed.Refused(Refusal.NO_VERSION)
        val version = versionText.toLongOrNull()?.takeIf { it >= 1 } ?: return Parsed.Refused(Refusal.NO_VERSION)
        if (version > SettingsCodec.SCHEMA_VERSION) return Parsed.Refused(Refusal.NEWER_SCHEMA, version.toString())

        val known = values.filterKeys { it != SettingsCodec.KEY_VERSION && SettingsCodec.isKnownKey(it) }
        val unknown = values.keys.filter { it != SettingsCodec.KEY_VERSION && !SettingsCodec.isKnownKey(it) }.sorted()
        val settings = SettingsCodec.decode(known + (SettingsCodec.KEY_VERSION to versionText)).settings
        val used = SettingsCodec.allValues(settings)
        val adjusted = known.mapNotNull { (key, inFile) ->
            val now = used[key] ?: return@mapNotNull null
            if (canonical(key, inFile) == now) null else Adjusted(key, inFile, now)
        }.sortedBy { it.key }
        return Parsed.Ok(settings, version, adjusted, unknown)
    }

    /** The file's text as [SettingsCodec.allValues] would write it, so that a mere difference in form is no change. */
    private fun canonical(key: String, value: String): String = if (key in PACKAGE_LIST_KEYS) {
        value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.sorted().distinct().joinToString(",")
    } else {
        value.trim()
    }
}
