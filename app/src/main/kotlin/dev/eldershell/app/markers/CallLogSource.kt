package dev.eldershell.app.markers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** The call log as the missed-call markers need it. Tests use a fake. */
interface CallLogSource {
    /** Calls since [sinceMillis], newest first. Empty without READ_CALL_LOG or when unreadable; never throws. */
    suspend fun recentCalls(sinceMillis: Long): List<CallRecord>

    /**
     * Compares two numbers (+49 and 0 forms included) as of now. Get a new one for every evaluation: the country it
     * assumes for numbers without country code can change (the SIM may be ready only later).
     */
    fun numberMatcher(): (String, String) -> Boolean
}

/** No call log: no markers. */
object NoCallLog : CallLogSource {
    override suspend fun recentCalls(sinceMillis: Long) = emptyList<CallRecord>()
    override fun numberMatcher(): (String, String) -> Boolean = { a, b -> a == b }
}

/** At most this many rows are read; more calls within the marker window are not plausible. */
private const val MAX_CALL_ROWS = 500

class SystemCallLogSource(context: Context) : CallLogSource {
    private val context = context.applicationContext ?: context

    fun granted() = context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** Read on every evaluation: the SIM may not be ready the first time. */
    private fun countryIso(): String {
        val tm = try {
            context.getSystemService(TelephonyManager::class.java)
        } catch (e: Exception) {
            null
        }
        fun read(get: () -> String?) = try {
            get()
        } catch (e: Exception) {
            null
        }
        return resolveCountryIso(read { tm?.simCountryIso }, read { tm?.networkCountryIso })
    }

    override fun numberMatcher(): (String, String) -> Boolean {
        val iso = countryIso()
        return { a, b -> sameNumberIn(iso, a, b) }
    }

    override suspend fun recentCalls(sinceMillis: Long): List<CallRecord> = withContext(Dispatchers.IO) {
        if (!granted()) return@withContext emptyList()
        try {
            val rows = ArrayList<CallRecord>()
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.NUMBER_PRESENTATION,
                ),
                "${CallLog.Calls.DATE} > ?",
                arrayOf(sinceMillis.toString()),
                "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && rows.size < MAX_CALL_ROWS) {
                    val allowed = c.isNull(3) || c.getInt(3) == CallLog.Calls.PRESENTATION_ALLOWED
                    val number = if (allowed) c.getString(0)?.trim()?.takeIf { it.isNotEmpty() } else null
                    rows += CallRecord(number, callKindOf(c.getInt(1)), c.getLong(2))
                }
            }
            rows
        } catch (e: SecurityException) {
            emptyList()
        } catch (e: Exception) {
            // Only the class: the message can carry a number or a Uri.
            Log.w("ElderShellMarker", "call log unreadable (${e.javaClass.simpleName})")
            emptyList()
        }
    }
}

/**
 * The country for numbers without country code: the SIM's, else the network's, else Germany (where the phone is
 * used; the locale is not asked, a wrong locale country would silently break the matching). Only two-letter codes
 * count; the result is upper case.
 */
fun resolveCountryIso(sim: String?, network: String?): String =
    listOf(sim, network).firstNotNullOfOrNull { it?.trim()?.takeIf { c -> c.length == 2 && c.all(Char::isLetter) } }
        ?.uppercase(Locale.ROOT) ?: "DE"

/** `PhoneNumberUtils.areSamePhoneNumber` with [countryIso] for numbers without country code. */
fun sameNumberIn(countryIso: String, a: String, b: String): Boolean = try {
    PhoneNumberUtils.areSamePhoneNumber(a, b, countryIso)
} catch (e: Exception) {
    false
}
