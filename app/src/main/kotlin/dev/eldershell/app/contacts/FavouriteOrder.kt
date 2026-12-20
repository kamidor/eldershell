package dev.eldershell.app.contacts

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// The order of the favourite tiles on the home screen. A tile keeps its place for as long as the contact stays a
// favourite; new favourites go to the end. A contact that is still in the address book but no longer starred is
// dropped from the order, so if it is starred again it counts as new. A contact that is missing from the read
// altogether (deleted, or a partial or empty read during a sync) keeps its slot as a hidden placeholder, so that it
// takes the same place again if it comes back.
//
// Identity: a stored entry is the pair (contact id, lookup key). A lookup key is a list of `.`-separated segments, one
// per raw contact. For a raw contact of an account the segment comes from its source id and survives re-aggregation
// and syncs that change the contact id. For a raw contact without an account (local phone contact) the segment is
// `<accountHash>r<rawContactId>-<encoded display name>`, so it changes on rename while the contact id does not.
// Matching, each pass only among entries and contacts not matched yet:
//   1. equal lookup key,
//   2. a shared lookup key segment (a raw contact was joined to or split from the contact),
//   3. equal contact id, if the lookup keys allow an in-place change: one of them is unknown, they share a segment,
//      or they share a local `<accountHash>r<rawContactId>` prefix (a rename). A reused id of another contact has
//      a different raw contact and is refused.

/** At most this many stored entries are hidden placeholders; the ones furthest up the order are dropped first. */
const val MAX_HIDDEN_FAVOURITE_ENTRIES = 50

/** One remembered favourite. [lookupKey] is null when the contact had none. */
data class FavouriteKey(val id: Long, val lookupKey: String?)

/** [contacts] in display order; [order] is what has to be stored for the next time, placeholders included. */
data class ArrangedFavourites(val contacts: List<Contact>, val order: List<FavouriteKey>)

fun Contact.favouriteKey() = FavouriteKey(id, lookupKey?.takeIf { it.isNotEmpty() })

private val LOCAL_SEGMENT = Regex("^(-?\\d+r\\d+)-")

private fun segments(key: String?): Set<String> = key?.split('.')?.filterTo(HashSet()) { it.isNotEmpty() }.orEmpty()

private fun localPrefixes(key: String?): Set<String> =
    segments(key).mapNotNullTo(HashSet()) { LOCAL_SEGMENT.find(it)?.groupValues?.get(1) }

private fun sharesSegment(a: String?, b: String?): Boolean {
    if (a == null || b == null) return false
    val other = segments(b)
    return segments(a).any { it in other }
}

private fun idMatchAllowed(a: String?, b: String?): Boolean =
    a == null || b == null || sharesSegment(a, b) || localPrefixes(a).any { it in localPrefixes(b) }

/**
 * Puts [favourites] into the [stored] order. [favourites] comes in the order that new favourites get among each
 * other (the repository gives them alphabetically); [all] is every contact that could be read, starred or not.
 * - A favourite that matches an entry takes its slot; the others follow in the order of [favourites].
 * - An entry whose contact is in [all] but not a favourite is dropped.
 * - An entry that matches nothing stays as a hidden placeholder (at most [maxHidden], see
 *   [MAX_HIDDEN_FAVOURITE_ENTRIES]).
 * Each contact appears once (first occurrence by id) and takes at most one slot; each slot takes at most one contact.
 */
fun arrangeFavourites(
    stored: List<FavouriteKey>,
    favourites: List<Contact>,
    all: List<Contact>,
    maxHidden: Int = MAX_HIDDEN_FAVOURITE_ENTRIES,
): ArrangedFavourites {
    val entries = stored.distinct()
    val favs = favourites.distinctBy { it.id }
    val favIds = favs.mapTo(HashSet()) { it.id }
    val candidates = favs + all.filter { it.id !in favIds }.distinctBy { it.id }
    val slots = arrayOfNulls<Contact>(entries.size)
    val claimed = HashSet<Long>()

    fun pass(matches: (FavouriteKey, FavouriteKey) -> Boolean) {
        entries.forEachIndexed { i, entry ->
            if (slots[i] != null) return@forEachIndexed
            candidates.firstOrNull { it.id !in claimed && matches(entry, it.favouriteKey()) }?.let {
                slots[i] = it
                claimed += it.id
            }
        }
    }
    pass { entry, key -> entry.lookupKey != null && entry.lookupKey == key.lookupKey }
    pass { entry, key -> sharesSegment(entry.lookupKey, key.lookupKey) }
    pass { entry, key -> entry.id == key.id && idMatchAllowed(entry.lookupKey, key.lookupKey) }

    // (key, contact shown for it or null for a placeholder)
    val order = ArrayList<Pair<FavouriteKey, Contact?>>()
    entries.forEachIndexed { i, entry ->
        val contact = slots[i]
        when {
            contact == null -> order += entry to null
            contact.id in favIds -> order += contact.favouriteKey() to contact
            else -> Unit // In the address book but not starred any more: forgotten.
        }
    }
    favs.filter { it.id !in claimed }.forEach { order += it.favouriteKey() to it }

    var excess = order.count { it.second == null } - maxHidden.coerceAtLeast(0)
    val bounded = order.filter { (_, contact) ->
        if (contact == null && excess > 0) {
            excess--
            false
        } else {
            true
        }
    }
    return ArrangedFavourites(bounded.mapNotNull { it.second }, bounded.map { it.first })
}

/** One entry per line: `id<TAB>lookupKey`. `%`, tab and line breaks in the key are percent-encoded. */
fun serializeFavouriteOrder(order: List<FavouriteKey>): String =
    order.joinToString("\n") { it.id.toString() + "\t" + escapeKey(it.lookupKey.orEmpty()) }

/** Never throws: lines without a valid id are skipped; unreadable content gives an empty list. */
fun parseFavouriteOrder(raw: String?): List<FavouriteKey> {
    if (raw.isNullOrEmpty()) return emptyList()
    return raw.split('\n').mapNotNull { line ->
        val id = line.substringBefore('\t').trim().toLongOrNull() ?: return@mapNotNull null
        val key = if (line.contains('\t')) unescapeKey(line.substringAfter('\t')) else ""
        FavouriteKey(id, key.ifEmpty { null })
    }
}

private val ESCAPED = Regex("%(25|09|0A|0D)")

private fun escapeKey(key: String) =
    key.replace("%", "%25").replace("\t", "%09").replace("\n", "%0A").replace("\r", "%0D")

private fun unescapeKey(key: String) =
    ESCAPED.replace(key) { Integer.parseInt(it.groupValues[1], 16).toChar().toString() }

/** Turns the favourites into the home screen order. */
interface FavouriteOrder {
    /** [favourites] and [all] as described at [arrangeFavourites]; returns the favourites in display order. */
    suspend fun arrange(favourites: List<Contact>, all: List<Contact>): List<Contact>

    /** No remembered order, for previews and tests that do not care. */
    object Alphabetical : FavouriteOrder {
        override suspend fun arrange(favourites: List<Contact>, all: List<Contact>) = favourites
    }
}

/**
 * The remembered order in its own SharedPreferences file, opened on first use off the main thread. Never throws
 * (except for cancellation): unreadable content counts as nothing stored, a failed write only loses the update (the
 * next load stores it again). A cancelled caller does not write.
 */
class FavouriteOrderStore(openPrefs: () -> SharedPreferences) : FavouriteOrder {
    constructor(prefs: SharedPreferences) : this({ prefs })

    private val prefs by lazy(openPrefs)

    /** Blocking (disk). */
    fun load(): List<FavouriteKey> = try {
        parseFavouriteOrder(prefs.getString(KEY, null))
    } catch (e: Exception) {
        // E.g. a value of another type under the key, or the file could not be opened.
        // Only the class: the message can quote the stored contact keys.
        Log.w(TAG, "unreadable favourite order (${e.javaClass.simpleName})")
        emptyList()
    }

    override suspend fun arrange(favourites: List<Contact>, all: List<Contact>): List<Contact> =
        withContext(Dispatchers.IO) {
            synchronized(LOCK) {
                val stored = load()
                val result = arrangeFavourites(stored, favourites, all)
                if (result.order != stored) {
                    // A load that was superseded must not overwrite the order of a newer one.
                    ensureActive()
                    val written = try {
                        prefs.edit().putString(KEY, serializeFavouriteOrder(result.order)).commit()
                    } catch (e: Exception) {
                        Log.w(TAG, "writing favourite order failed (${e.javaClass.simpleName})")
                        false
                    }
                    if (!written) Log.w(TAG, "favourite order not stored")
                }
                result.contacts
            }
        }

    companion object {
        const val FILE = "favourite_order"
        private const val KEY = "order"
        private const val TAG = "ElderShellContacts"
        private val LOCK = Any()

        /** Does not touch the disk; the file is opened on the first [arrange] or [load]. */
        fun from(context: Context): FavouriteOrderStore {
            val app = context.applicationContext ?: context
            return FavouriteOrderStore { app.getSharedPreferences(FILE, Context.MODE_PRIVATE) }
        }
    }
}
