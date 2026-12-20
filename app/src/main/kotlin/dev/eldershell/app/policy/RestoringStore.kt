package dev.eldershell.app.policy

/**
 * A [KeyValueStore] whose failed writes leave nothing behind in memory. Android's SharedPreferences changes what this
 * process reads before it writes to disk and keeps that change when the commit fails (a full disk); a later write
 * that works would then store it as well. Here every write first reads the keys it touches, and a write that fails
 * puts them back as they were (in memory; on disk they are still there), so this process acts on what the next
 * start reads.
 *
 * Only the keys of the failed write are put back, never the whole store: another thread (the crash handler) may write
 * other keys meanwhile. A key is read with its type ([stringKeys] holds the Strings, everything else read is a Long):
 * a read with another type would drop the value. [remove] of a key that is in neither [stringKeys] nor [longKeys] is
 * not put back. [inner] must not throw (a `SafeStore`).
 */
class RestoringStore(
    private val inner: KeyValueStore,
    private val stringKeys: Set<String>,
    private val longKeys: Set<String>,
) : KeyValueStore {
    override fun getLong(key: String): Long? = inner.getLong(key)
    override fun getString(key: String): String? = inner.getString(key)
    override fun getLongOrThrow(key: String): Long? = inner.getLongOrThrow(key)
    override fun getStringOrThrow(key: String): String? = inner.getStringOrThrow(key)
    override fun preload() = inner.preload()

    override fun putLong(key: String, value: Long) = write(mapOf(key to value)) { inner.putLong(key, value) }
    override fun putString(key: String, value: String) = write(mapOf(key to value)) { inner.putString(key, value) }
    override fun putAll(values: Map<String, Any>) = write(values) { inner.putAll(values) }

    private inline fun write(values: Map<String, Any>, commit: () -> Boolean): Boolean {
        val before = read(values.keys) { key -> if (values[key] is String) STRING else LONG }
        return commit() || restore(values.keys, before)
    }

    /** The written keys and the known removed ones are put back if the commit fails. */
    override fun putAllAndRemove(values: Map<String, Any>, removals: Set<String>): Boolean {
        val known = removals.filter { it in stringKeys || it in longKeys }.toSet()
        val keys = values.keys + known
        val before = read(keys) { key ->
            when {
                key in values -> if (values[key] is String) STRING else LONG
                key in stringKeys -> STRING
                else -> LONG
            }
        }
        return inner.putAllAndRemove(values, removals) || restore(keys, before)
    }

    override fun remove(vararg keys: String): Boolean {
        val known = keys.filter { it in stringKeys || it in longKeys }.toSet()
        val before = read(known) { key -> if (key in stringKeys) STRING else LONG }
        return inner.remove(*keys) || restore(known, before)
    }

    private fun read(keys: Set<String>, type: (String) -> Int): Map<String, Any> = keys.mapNotNull { key ->
        val value: Any? = if (type(key) == STRING) inner.getString(key) else inner.getLong(key)
        value?.let { key to it }
    }.toMap()

    /** Puts [keys] back as [before] had them (absent ones removed); always false: the write failed. */
    private fun restore(keys: Set<String>, before: Map<String, Any>): Boolean {
        val absent = keys.filter { it !in before }
        if (absent.isNotEmpty()) inner.remove(*absent.toTypedArray())
        if (before.isNotEmpty()) inner.putAll(before)
        logWarning("store: write of $keys failed, the previous values kept")
        return false
    }

    private companion object {
        const val STRING = 1
        const val LONG = 2
    }
}
