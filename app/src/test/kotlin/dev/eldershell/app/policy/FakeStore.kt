package dev.eldershell.app.policy

/** In-memory [KeyValueStore]; values of the wrong type read as missing and are removed, like the real one. */
class FakeStore : KeyValueStore {
    val values = mutableMapOf<String, Any>()
    var failWrites = false

    override fun getLong(key: String): Long? = read(key)

    /** Like the real store: another type throws (and stays), where [getLong] reads it as missing. */
    var unavailable = false

    override fun getLongOrThrow(key: String): Long? {
        check(!unavailable) { "unavailable" }
        val v = values[key] ?: return null
        return v as? Long ?: throw ClassCastException("not a Long: $key")
    }

    override fun getStringOrThrow(key: String): String? {
        check(!unavailable) { "unavailable" }
        val v = values[key] ?: return null
        return v as? String ?: throw ClassCastException("not a String: $key")
    }
    override fun getString(key: String): String? = read(key)
    override fun putLong(key: String, value: Long) = write { values[key] = value }
    override fun putString(key: String, value: String) = write { values[key] = value }
    override fun remove(vararg keys: String) = !failBatchRemovals && write { keys.forEach { values.remove(it) } }
    var batchWrites = 0

    override fun putAll(values: Map<String, Any>): Boolean {
        if (values.values.any { it !is Long && it !is String }) return false
        return write {
            batchWrites++
            this.values.putAll(values)
        }
    }

    /** True: [putAllAndRemove] and [remove] fail (nothing changed) while the other writes still work. */
    var failBatchRemovals = false

    override fun putAllAndRemove(values: Map<String, Any>, removals: Set<String>): Boolean {
        if (failBatchRemovals || values.values.any { it !is Long && it !is String }) return false
        return write {
            batchWrites++
            this.values.putAll(values)
            removals.forEach { this.values.remove(it) }
        }
    }

    private inline fun <reified T> read(key: String): T? {
        if (unavailable) return null
        val v = values[key] ?: return null
        if (v is T) return v
        values.remove(key)
        return null
    }

    private fun write(block: () -> Unit): Boolean {
        if (failWrites) return false
        block()
        return true
    }
}

class FakeClock(var elapsed: Long, var boot: Int?) : BootClock {
    override fun elapsedRealtime() = elapsed
    override fun bootCount() = boot
}

/** Breaks every promise: each call throws. For the "never throws" tests. */
class ThrowingStore : KeyValueStore {
    override fun getLong(key: String): Long? = throw IllegalStateException("store broken")
    override fun getString(key: String): String? = throw IllegalStateException("store broken")
    override fun putLong(key: String, value: Long): Boolean = throw IllegalStateException("store broken")
    override fun putString(key: String, value: String): Boolean = throw IllegalStateException("store broken")
    override fun remove(vararg keys: String): Boolean = throw IllegalStateException("store broken")
    override fun putAll(values: Map<String, Any>): Boolean = throw IllegalStateException("store broken")
}

class ThrowingClock : BootClock {
    override fun elapsedRealtime(): Long = throw IllegalStateException("clock broken")
    override fun bootCount(): Int? = throw SecurityException("settings broken")
}

/**
 * Like Android's SharedPreferences: a write whose commit fails ([failWrites]) still changes what this process reads;
 * [disk] holds what the next process would read.
 */
class CommitFailingStore : KeyValueStore {
    val values = mutableMapOf<String, Any>()
    val disk = mutableMapOf<String, Any>()
    var failWrites = false

    /** Every write tried, stored or not. */
    var writes = 0

    override fun getLong(key: String): Long? = values[key] as? Long
    override fun getString(key: String): String? = values[key] as? String
    override fun getLongOrThrow(key: String): Long? {
        val v = values[key] ?: return null
        return v as? Long ?: throw ClassCastException(key)
    }
    override fun getStringOrThrow(key: String): String? {
        val v = values[key] ?: return null
        return v as? String ?: throw ClassCastException(key)
    }
    override fun putLong(key: String, value: Long) = commit { values[key] = value }
    override fun putString(key: String, value: String) = commit { values[key] = value }
    override fun putAll(values: Map<String, Any>) = commit { this.values.putAll(values) }
    override fun remove(vararg keys: String) = commit { keys.forEach { values.remove(it) } }
    override fun putAllAndRemove(values: Map<String, Any>, removals: Set<String>) = commit {
        this.values.putAll(values)
        removals.forEach { this.values.remove(it) }
    }

    private fun commit(change: () -> Unit): Boolean {
        writes++
        change()
        if (failWrites) return false
        disk.clear()
        disk.putAll(values)
        return true
    }
}
