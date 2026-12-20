package dev.eldershell.app.settings

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.policy.logWarning
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/** The file behind [DeviceSettingsStore]. Implementations may throw; the store catches. */
interface SettingsFile {
    /** Everything stored, unknown keys included. */
    fun readAll(): Map<String, Any?>

    /**
     * Puts and removes in one commit; true only if the commit succeeded. Never clears the file. A failed write leaves
     * [readAll] as it was before, or, if even that cannot be ensured, [settled] false.
     */
    fun write(puts: Map<String, String>, removes: Set<String>): Boolean

    /** False while what [readAll] would answer is unknown (a failed write could not be undone). */
    fun settled(): Boolean = true
}

/** The in-memory state is unknown after a failed write whose undo failed too; nothing is read until it settles. */
class SettingsUnsettledException : IllegalStateException("settings: in-memory state unknown after a failed write")

/**
 * What a log line says about [t]: "unsettled" for [SettingsUnsettledException], else only the class (the message can
 * carry a file path or stored text).
 */
internal fun logReason(t: Throwable): String =
    if (t is SettingsUnsettledException) "unsettled" else t.javaClass.simpleName

/**
 * `device_settings` in device-protected storage: readable before the first unlock, where the boot receiver and the
 * volume guard need it. A file of its own, so the release (which clears the policy bookkeeping) never touches it.
 * Android loads a corrupt file as empty, which reads as the defaults.
 */
class PrefsSettingsFile internal constructor(private val open: () -> SharedPreferences) : SettingsFile {
    constructor(context: Context, name: String = FILE_NAME) : this(opener(context.applicationContext ?: context, name))

    // The previous values of a failed write whose undo could not be committed either: the in-memory map may hold
    // values the disk does not have. Nothing is read or written before the undo succeeds.
    @Volatile private var pendingUndo: Map<String, Any?>? = null

    override fun readAll(): Map<String, Any?> {
        val prefs = open()
        if (!settle(prefs)) throw SettingsUnsettledException()
        return prefs.all
    }

    /**
     * Android's SharedPreferences changes its in-memory map before the disk write and keeps that change when the
     * write fails. So a failed commit is undone: every touched key gets its previous value and type back, a key the
     * write added is removed. Otherwise a failed import would leave the newer version's keys and schema removed in
     * memory, and a later successful commit would write that to disk.
     */
    override fun write(puts: Map<String, String>, removes: Set<String>): Boolean {
        val prefs = open()
        if (!settle(prefs)) return false
        val before = prefs.all
        val previous = (puts.keys + removes).associateWith { before[it] }
        val editor = prefs.edit()
        removes.forEach { editor.remove(it) }
        puts.forEach { (key, value) -> editor.putString(key, value) }
        if (editor.commit()) return true
        if (!undo(prefs, previous)) pendingUndo = previous
        return false
    }

    override fun settled(): Boolean = pendingUndo == null

    /** True once no undo is pending (retried here). */
    private fun settle(prefs: SharedPreferences): Boolean {
        val pending = pendingUndo ?: return true
        if (!undo(prefs, pending)) return false
        pendingUndo = null
        return true
    }

    private fun undo(prefs: SharedPreferences, previous: Map<String, Any?>): Boolean {
        val editor = prefs.edit()
        for ((key, value) in previous) {
            when (value) {
                null -> editor.remove(key)
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                else -> editor.remove(key)
            }
        }
        return editor.commit()
    }

    companion object {
        const val FILE_NAME = "device_settings"

        private fun opener(app: Context, name: String): () -> SharedPreferences =
            { app.createDeviceProtectedStorageContext().getSharedPreferences(name, Context.MODE_PRIVATE) }
    }
}

/**
 * The per-device settings, cached for the process (the app runs in one process). Never throws.
 *
 * - [current] loads the file on first use (disk access: not on the main thread) and from then on answers from the
 *   cache. A file that cannot be read gives the defaults for display, but is not cached: the next call tries again.
 * - [currentOrNull] is the same for policy code: null while the file cannot be read, so nothing is applied or lifted
 *   on defaults that may be wrong.
 * - [peek] never touches the disk: null until loaded. Main-thread callers use it (see [settingsForCaller]) and skip
 *   what depends on the settings until the preload is done, rather than acting on defaults that may be wrong.
 * - [update] starts from the last loaded or written state, writes only the known keys that differ from the file and
 *   updates the cache only after a successful commit.
 */
class DeviceSettingsStore(
    private val file: SettingsFile,
    private val unreadableEvent: (unreadable: Boolean, errorClass: String?) -> Unit = ::recordUnreadable,
    private val changedEvent: (source: String, changes: List<SettingsCodec.Change>) -> Unit = ::recordChanged,
) {
    @Volatile private var loaded: SettingsCodec.Decoded? = null

    /** The last read failed and nothing is loaded: a real read failure, not the moment before the preload. */
    @Volatile private var readFailed = false
    private val lock = Any()
    private val state = MutableStateFlow<DeviceSettings?>(null)

    /** Null until loaded; then every successful change. */
    val flow: StateFlow<DeviceSettings?> = state.asStateFlow()

    fun peek(): DeviceSettings? = loaded?.settings

    /**
     * True while the file could not be read (and nothing was ever loaded): the policy then leaves restrictions, user
     * control and further uninstall blocks as they are, and the admin area reports it. False before the first read.
     */
    fun isUnreadable(): Boolean = loaded == null && readFailed

    fun current(): DeviceSettings = decoded().settings

    /** Like [current], but null while the file cannot be read. */
    fun currentOrNull(): DeviceSettings? = load()?.settings

    /** Version and problems of the last load or write; loads like [current] (an unreadable file: defaults, uncached). */
    fun decoded(): SettingsCodec.Decoded = load() ?: UNREADABLE

    /** The cache, or a fresh load that is cached only if the file could be read. */
    private fun load(): SettingsCodec.Decoded? = loaded ?: synchronized(lock) {
        loaded ?: read()?.also { publish(it) }
    }

    /**
     * Applies [change] to the current settings, sanitises the result and writes the difference. False if nothing
     * could be written (nothing changed; if the file cannot say so, see [SettingsFile.settled], the next use reads
     * it again instead of the cache). Blocks on disk: not on the main thread. A stored change is
     * recorded in the event log with [source] (`admin`, `import`, `debug`) and every value as old -> new.
     *
     * The change starts from the cache (loaded first if needed), never from the file's map: Android's
     * SharedPreferences changes its in-memory map before the disk write and keeps that change when the write fails,
     * so the map may hold a change that never reached the disk. The difference is taken against that map, which
     * undoes such leftovers, and the commit always runs: a commit that changes nothing in memory still writes while
     * the disk lags behind the map, so its result says whether the file has the settings.
     */
    fun update(source: String = "admin", change: (DeviceSettings) -> DeviceSettings): Boolean = synchronized(lock) {
        try {
            val before = load() ?: return@synchronized false
            val after = SettingsCodec.sanitize(change(before.settings))
            val raw = file.readAll()
            val changes = SettingsCodec.changes(raw, after)
            val written = if (changes.isEmpty) {
                file.write(emptyMap(), emptySet())
            } else {
                file.write(
                    changes.puts,
                    changes.removes,
                )
            }
            if (written) {
                // An empty change can still commit a version that an earlier failed write left in memory.
                val stored =
                    SettingsCodec.decode(mapOf(SettingsCodec.KEY_VERSION to raw[SettingsCodec.KEY_VERSION])).version
                val version = if (changes.isEmpty) {
                    maxOf(before.version, stored)
                } else {
                    maxOf(
                        before.version,
                        SettingsCodec.SCHEMA_VERSION,
                    )
                }
                publish(SettingsCodec.Decoded(after, version, emptyList()))
                val diff = SettingsCodec.diff(before.settings, after)
                if (diff.isNotEmpty()) changedEvent(source, diff)
            } else {
                // The file layer undoes the failed change; if even that failed, its state is unknown: read it again.
                if (!file.settled()) loaded = null
                logWarning("settings: write failed")
            }
            written
        } catch (t: Throwable) {
            if (!file.settled()) loaded = null
            logWarning("settings: update failed (${logReason(t)})")
            false
        }
    }

    /** Outcome of [replace]. */
    enum class ReplaceResult { DONE, CHANGED_MEANWHILE, FAILED }

    /**
     * An import: makes the stored settings exactly [settings] (sanitised; unknown keys left by a newer version are
     * removed, the version becomes [SettingsCodec.SCHEMA_VERSION]), one write, recorded with [source]. Only if the
     * settings are still [expected], the state the confirmation listed its changes against; otherwise nothing is
     * written ([ReplaceResult.CHANGED_MEANWHILE]). [ReplaceResult.FAILED] if unreadable or not written. Blocks on disk.
     */
    fun replace(source: String, expected: DeviceSettings, settings: DeviceSettings): ReplaceResult =
        synchronized(lock) {
            try {
                val before = load() ?: return@synchronized ReplaceResult.FAILED
                if (before.settings != expected) return@synchronized ReplaceResult.CHANGED_MEANWHILE
                val after = SettingsCodec.sanitize(settings)
                val changes = SettingsCodec.changes(file.readAll(), after, replace = true)
                if (!file.write(changes.puts, changes.removes)) {
                    if (!file.settled()) loaded = null
                    logWarning("settings: write failed")
                    return@synchronized ReplaceResult.FAILED
                }
                publish(SettingsCodec.Decoded(after, SettingsCodec.SCHEMA_VERSION, emptyList()))
                val diff = SettingsCodec.diff(before.settings, after)
                if (diff.isNotEmpty()) changedEvent(source, diff)
                ReplaceResult.DONE
            } catch (t: Throwable) {
                if (!file.settled()) loaded = null
                logWarning("settings: replace failed (${logReason(t)})")
                ReplaceResult.FAILED
            }
        }

    /**
     * What an export writes: the settings, and what the stored file holds that this version cannot export
     * ([newerVersion]: the stored schema if a newer app version wrote it; [unknownKeys]: keys this version does not
     * know).
     */
    data class ExportSource(val settings: DeviceSettings, val newerVersion: Long?, val unknownKeys: List<String>)

    /** The [ExportSource]; null while the file cannot be read (an export then says so instead of writing defaults). */
    fun exportSource(): ExportSource? = synchronized(lock) {
        try {
            val decoded = load() ?: return@synchronized null
            val raw = file.readAll()
            val stored =
                SettingsCodec.decode(mapOf(SettingsCodec.KEY_VERSION to raw[SettingsCodec.KEY_VERSION])).version
            ExportSource(
                settings = decoded.settings,
                newerVersion = stored.takeIf { it > SettingsCodec.SCHEMA_VERSION },
                unknownKeys = raw.keys.filter { !SettingsCodec.isKnownKey(it) }.sorted(),
            )
        } catch (t: Throwable) {
            logWarning("settings: export source not readable (${logReason(t)})")
            null
        }
    }

    private fun read(): SettingsCodec.Decoded? = try {
        SettingsCodec.decode(file.readAll()).also {
            if (it.problems.isNotEmpty()) logWarning("settings: unusable values, defaults used for ${it.problems}")
            if (readFailed) {
                readFailed = false
                unreadableEvent(false, null)
            }
        }
    } catch (t: Throwable) {
        logWarning("settings: unreadable, defaults used and tried again later (${logReason(t)})")
        // Recorded once per failure streak: the guard tick and every enforce try again.
        if (!readFailed) {
            readFailed = true
            unreadableEvent(true, t.javaClass.simpleName)
        }
        null
    }

    private fun publish(decoded: SettingsCodec.Decoded) {
        loaded = decoded
        state.value = decoded.settings
    }

    companion object {
        private fun recordUnreadable(unreadable: Boolean, errorClass: String?) = if (unreadable) {
            Events.record(
                EventKind.SETTINGS_UNREADABLE,
                "$errorClass; restrictions and further blocks left as they are",
            )
        } else {
            Events.record(EventKind.SETTINGS_READ_AGAIN, "")
        }

        private fun recordChanged(source: String, changes: List<SettingsCodec.Change>) =
            Events.record(EventKind.SETTINGS_CHANGED, "$source: " + SettingsCodec.describe(changes))

        private val UNREADABLE = SettingsCodec.Decoded(DeviceSettings.DEFAULTS, 0, listOf("file"))

        /** Attempts of one preload run, and the pause before each further attempt. */
        internal const val PRELOAD_ATTEMPTS = 3
        internal const val PRELOAD_RETRY_MILLIS = 1_000L

        @Volatile private var instance: DeviceSettingsStore? = null
        private val preloading = AtomicBoolean(false)

        /** The process-wide store on [PrefsSettingsFile]. */
        fun get(context: Context): DeviceSettingsStore = instance ?: synchronized(this) {
            instance ?: DeviceSettingsStore(PrefsSettingsFile(context)).also { instance = it }
        }

        /**
         * Loads the settings on a background thread, so main-thread callers find them in the cache. One run at a
         * time, at most [PRELOAD_ATTEMPTS] reads per run; a later call starts a new run. Never throws.
         */
        fun preload(context: Context) {
            try {
                val store = get(context)
                if (store.peek() != null || !preloading.compareAndSet(false, true)) return
                try {
                    Thread({
                        try {
                            store.preloadRun()
                        } finally {
                            preloading.set(false)
                        }
                    }, "eldershell-settings").apply { isDaemon = true }.start()
                } catch (t: Throwable) {
                    preloading.set(false)
                    throw t
                }
            } catch (t: Throwable) {
                logWarning("settings: preload not started (${logReason(t)})")
            }
        }
    }

    /** One preload run: up to [PRELOAD_ATTEMPTS] reads, [PRELOAD_RETRY_MILLIS] apart. True once loaded. */
    internal fun preloadRun(pause: (Long) -> Unit = { Thread.sleep(it) }): Boolean {
        repeat(PRELOAD_ATTEMPTS) { attempt ->
            try {
                if (attempt > 0) pause(PRELOAD_RETRY_MILLIS)
                if (currentOrNull() != null) return true
            } catch (t: Throwable) {
                logWarning("settings: preload failed (${logReason(t)})")
            }
        }
        return false
    }
}

/**
 * The settings for a caller that must not block on disk when it runs on the main thread: there only what is
 * loaded already (null before the preload finished, see [DeviceSettingsStore.preload], which this starts);
 * elsewhere loaded when needed. Null too while the file cannot be read. Never throws.
 */
fun settingsForCaller(context: Context): DeviceSettings? = try {
    val store = DeviceSettingsStore.get(context)
    if (Looper.myLooper() == Looper.getMainLooper()) {
        store.peek() ?: run {
            DeviceSettingsStore.preload(context)
            null
        }
    } else {
        store.currentOrNull()
    }
} catch (t: Throwable) {
    logWarning("settings: not available (${logReason(t)})")
    null
}

/**
 * Counts the core enforces that ran because the settings finished loading ([dev.eldershell.app.ElderShellApp]).
 * The home screen follows it: READ_CALL_LOG may have been granted only then, after its own settings collector ran.
 */
object SettingsApplied {
    private val state = MutableStateFlow(0)
    val count: StateFlow<Int> = state.asStateFlow()

    fun signal() {
        state.update { it + 1 }
    }
}
