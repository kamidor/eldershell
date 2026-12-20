package dev.eldershell.app.contacts

import android.content.ContentResolver
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.RawContacts
import android.util.Log
import dev.eldershell.app.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

interface ContactsRepository {
    /**
     * Starred contacts with a phone number, sorted by name. The order on the home screen comes from [FavouriteOrder].
     * @throws SecurityException if READ_CONTACTS is missing; callers must treat that as "no permission".
     * @throws ContactsUnavailableException if the contacts provider gave no result; callers keep what they show.
     */
    suspend fun favourites(): List<Contact>

    /** All contacts with a phone number, sorted by name. Throws like [favourites]. */
    suspend fun all(): List<Contact>
}

/**
 * The contacts provider returned no cursor or failed while being read (provider not available, database busy or
 * being migrated). Not the same as "no contacts".
 */
class ContactsUnavailableException(cause: Throwable? = null) :
    IllegalStateException("contacts provider unavailable", cause)

/**
 * Runs a contacts provider read. [SecurityException] (permission missing) and cancellation pass through; any other
 * exception becomes [ContactsUnavailableException], which callers handle by keeping what they show. A provider
 * failure must never crash the launcher.
 */
fun <T> readingContactsProvider(block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: SecurityException) {
    throw e
} catch (e: ContactsUnavailableException) {
    throw e
} catch (e: Exception) {
    logContactsFailure(e)
    throw ContactsUnavailableException(e)
}

/** Only the exception class: the message could contain contact data. Never throws (also not in JVM tests). */
fun logContactsFailure(e: Exception) {
    try {
        Log.w("ElderShell", "contacts provider read failed: ${e.javaClass.name}")
    } catch (ignored: Throwable) {
    }
}

/**
 * True for contacts stored on the SIM card, e.g. `com.android.contacts.usim` (Xiaomi) or `vnd.sec.contact.sim`
 * (Samsung). Carriers preload SIM cards with service and premium-rate numbers.
 */
fun isSimAccountType(accountType: String?): Boolean = accountType != null &&
    Regex("(^|[._\\s-])([uc]?sim\\d?|ruim|simcard)($|[._\\s-])", RegexOption.IGNORE_CASE).containsMatchIn(
        accountType,
    )

/** [hideSimContacts] is asked on every load (on the IO thread), so a changed setting applies to the next reload. */
class SystemContactsRepository(
    private val resolver: ContentResolver,
    private val hideSimContacts: () -> Boolean = { Config.HIDE_SIM_CONTACTS },
) : ContactsRepository {
    override suspend fun favourites() = load(starredOnly = true)
    override suspend fun all() = load(starredOnly = false)

    private class Row(val name: String, val lookupKey: String?, val numbers: MutableList<PhoneNumber> = mutableListOf())

    private suspend fun load(starredOnly: Boolean): List<Contact> = withContext(Dispatchers.IO) {
        readingContactsProvider { query(starredOnly) }
    }

    private fun query(starredOnly: Boolean): List<Contact> {
        val rows = LinkedHashMap<Long, Row>()
        val projection = arrayOf(
            Phone.CONTACT_ID,
            Phone.DISPLAY_NAME_PRIMARY,
            Phone.NUMBER,
            Phone.TYPE,
            Phone.IS_SUPER_PRIMARY,
            RawContacts.ACCOUNT_TYPE,
            Phone.LOOKUP_KEY,
        )
        resolver.query(
            Phone.CONTENT_URI,
            projection,
            if (starredOnly) "${Phone.STARRED} = 1" else null,
            null,
            "${Phone.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC, ${Phone.CONTACT_ID} ASC, ${Phone._ID} ASC",
        )?.use { c ->
            val hideSim = hideSimContacts()
            while (c.moveToNext()) {
                val number = c.getString(2) ?: continue
                if (hideSim && isSimAccountType(c.getString(5))) continue
                val row = rows.getOrPut(c.getLong(0)) { Row(c.getString(1).orEmpty(), c.getString(6)) }
                row.numbers += PhoneNumber(number, c.getInt(4) != 0, c.getInt(3) == Phone.TYPE_MOBILE)
            }
        } ?: throw ContactsUnavailableException()
        val collator = Collator.getInstance(Locale.GERMAN)
        return rows.mapNotNull { (id, row) ->
            val number = pickNumber(row.numbers) ?: return@mapNotNull null
            Contact(
                id,
                row.name.ifBlank { number },
                number,
                row.lookupKey?.takeIf { it.isNotEmpty() },
                row.numbers.map { it.number.trim() }.filter { it.isNotEmpty() }.distinct(),
            )
        }.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }
}
