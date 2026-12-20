package dev.eldershell.app.report.telegram

import dev.eldershell.app.policy.KeyValueStore

/**
 * The caretaker's bot token and the chat it sends to. Both are secrets of this phone: kept only in the credential
 * store ([TelegramCredentialsStore]), never exported, logged or written into the event log, shown only masked.
 * [toString] never prints them; not a data class, so no generated `toString` or `componentN` hands them out.
 * Built only through [of], so both always have the checked format.
 */
class TelegramCredentials private constructor(val token: String, val chatId: String) {
    override fun equals(other: Any?): Boolean =
        other is TelegramCredentials && other.token == token && other.chatId == chatId

    override fun hashCode(): Int = 31 * token.hashCode() + chatId.hashCode()

    override fun toString(): String = "TelegramCredentials(redacted)"

    companion object {
        /** `<bot id>:<secret>`: no `/`, `?`, `#`, `@`, `%`, whitespace or control characters can reach the URL path. */
        private val TOKEN = Regex("^[0-9]{5,16}:[A-Za-z0-9_-]{20,100}$")

        /** A numeric user, group or channel id (`-100…`); `@username` is not accepted. */
        private val CHAT_ID = Regex("^-?[0-9]{1,20}$")

        /** The longest bot token [TOKEN] accepts: 16 digits, the colon, 100 characters. */
        const val TOKEN_MAX_LENGTH = 16 + 1 + 100

        /** The longest chat id [CHAT_ID] accepts: the sign and 20 digits. */
        const val CHAT_ID_MAX_LENGTH = 1 + 20

        /** [raw] without surrounding whitespace if it is a bot token, else null. */
        fun validateToken(raw: String): String? = raw.trim().takeIf { TOKEN.matches(it) }

        /**
         * [raw] without surrounding whitespace if it is a chat id, else null: a signed 64-bit number other than 0
         * (`-0` included), written without a sign other than `-`.
         */
        fun validateChatId(raw: String): String? =
            raw.trim().takeIf { CHAT_ID.matches(it) && (it.toLongOrNull() ?: 0L) != 0L }

        fun of(token: String, chatId: String): TelegramCredentials? {
            val t = validateToken(token) ?: return null
            val c = validateChatId(chatId) ?: return null
            return TelegramCredentials(t, c)
        }

        /** Only the last four characters: enough to recognise a token, too little to use it. */
        fun maskToken(token: String): String = mask(token, 2 * MASK_KEEP)

        /** The last four digits of an id with at least eight digits (the sign not counted); a shorter one not at all. */
        fun maskChatId(chatId: String): String = mask(chatId.trimStart('-'), 2 * MASK_KEEP - 1)

        /** The tail only of a value longer than [minLength]; a shorter one is not shown at all. */
        private fun mask(value: String, minLength: Int) =
            "••••" + if (value.length > minLength) value.takeLast(MASK_KEEP) else ""

        private const val MASK_KEEP = 4
    }
}

/** What the credential store holds. */
sealed interface StoredCredentials {
    class Present(val credentials: TelegramCredentials) : StoredCredentials {
        override fun toString() = "Present(redacted)"
    }

    /**
     * Nothing stored: not set up. A file Android could not parse, and one it failed to open or read at its first load
     * in this process, loads as empty and reads as this too (Android's SharedPreferences keeps that empty load for the
     * process): those cases cannot be told apart here. A caller must not take it as a final decision across processes.
     */
    data object Absent : StoredCredentials

    /**
     * Android said the user is still locked (before the first unlock after a boot): transient, try again after the
     * unlock. Any other reason the store cannot be opened is [Unreadable].
     */
    data object Locked : StoredCredentials

    /**
     * Reading the values failed (the store could not be opened or read): what is stored is unknown, not "nothing";
     * may pass. A file Android failed to read at its first load may instead read as [Absent] (see there).
     */
    data object Unreadable : StoredCredentials

    /**
     * Values were read and are wrong: only one of the two, not of the checked format, or stored as another type. They
     * stay until they are replaced; permanent until re-entered.
     */
    data object Malformed : StoredCredentials
}

/** What the admin area shows of the credentials: never the raw values. */
sealed interface CredentialsStatus {
    /** Set up; the values masked ([TelegramCredentials.maskToken], [TelegramCredentials.maskChatId]). */
    data class Configured(val maskedToken: String, val maskedChatId: String) : CredentialsStatus

    data object NotConfigured : CredentialsStatus

    /** Not readable before the first unlock. */
    data object Locked : CredentialsStatus

    /** Could not be read this time. */
    data object Unreadable : CredentialsStatus

    /** Stored, but broken: enter them again. */
    data object Malformed : CredentialsStatus

    companion object {
        fun of(stored: StoredCredentials): CredentialsStatus = when (stored) {
            is StoredCredentials.Present -> Configured(
                TelegramCredentials.maskToken(stored.credentials.token),
                TelegramCredentials.maskChatId(stored.credentials.chatId),
            )
            StoredCredentials.Absent -> NotConfigured
            StoredCredentials.Locked -> Locked
            StoredCredentials.Unreadable -> Unreadable
            StoredCredentials.Malformed -> Malformed
        }
    }
}

/** What the store holds and the credentials identity it was read with ([TelegramCredentialsRepo.identity]). */
class IdentifiedCredentials(val stored: StoredCredentials, val identity: Long?) {
    override fun toString() = "IdentifiedCredentials($stored, identity=$identity)"
}

/**
 * The caretaker's credentials. Blocking (file reads and writes): call from a background thread only. Never throws.
 */
interface TelegramCredentialsRepo {
    fun load(): StoredCredentials

    /** Both values in one write; false if that write failed (then the previous ones stay). */
    fun save(credentials: TelegramCredentials): Boolean

    fun clear(): Boolean

    /**
     * The credentials identity: a random non-zero number, new with every successful [save] and [clear], so a caller
     * can tell whether the credentials changed since it last looked (an automatic report stopped by a setup error
     * resumes once it differs). Random, not counted: a store that lost its file and starts again cannot hand out an
     * identity it handed out before. Not a secret. Null: unknown (locked before the first unlock, read error, none
     * stored and none could be written, or the repo keeps none); an unknown identity never holds a stop or back-off.
     */
    fun identity(): Long? = null

    /** [load] and [identity] as one consistent read; the default reads them one after the other. */
    fun loadWithIdentity(): IdentifiedCredentials = IdentifiedCredentials(load(), identity())

    /** The state for the admin area, masked: the UI never needs the raw token to show it. */
    fun status(): CredentialsStatus = try {
        CredentialsStatus.of(load())
    } catch (t: Throwable) {
        CredentialsStatus.Unreadable
    }
}

/**
 * The credentials on a [KeyValueStore] (in the app: [CredentialProtectedStore] through `SafeStore` and
 * `RestoringStore`; one instance per process, [TelegramWiring.credentials]). [locked]: Android said the user is still
 * locked; true reads as [StoredCredentials.Locked], never as "not set up"; a store that cannot be opened for another
 * reason throws on its reads ([StoredCredentials.Unreadable]). [load], [save] and [clear] (with the restore
 * of a failed write) run under one lock, so a load never sees half of a save or a value a failed write left in memory
 * before it was put back. [random] gives the identities ([java.security.SecureRandom] in the app). Blocking: background
 * threads only. Never throws.
 */
class TelegramCredentialsStore(
    private val store: KeyValueStore,
    private val random: () -> Long = { secureRandom.nextLong() },
    private val locked: () -> Boolean,
) : TelegramCredentialsRepo {
    private val lock = Any()

    override fun load(): StoredCredentials = synchronized(lock) { loadLocked() }

    override fun identity(): Long? = synchronized(lock) { identityLocked(loadLocked()) }

    override fun loadWithIdentity(): IdentifiedCredentials = synchronized(lock) {
        val stored = loadLocked()
        IdentifiedCredentials(stored, identityLocked(stored))
    }

    // Caller holds [lock].
    private fun loadLocked(): StoredCredentials {
        return try {
            if (locked()) return StoredCredentials.Locked
            // The throwing reads: a read error is "unreadable", never "nothing stored"; another type is "malformed".
            val (token, chatId) = try {
                store.getStringOrThrow(TOKEN_KEY) to store.getStringOrThrow(CHAT_KEY)
            } catch (e: ClassCastException) {
                // A value of another type: read and wrong, as permanent as a malformed one; it stays until replaced.
                return StoredCredentials.Malformed
            }
            when {
                token == null && chatId == null -> StoredCredentials.Absent
                token == null || chatId == null -> StoredCredentials.Malformed
                else -> TelegramCredentials.of(token, chatId)?.let { StoredCredentials.Present(it) }
                    ?: StoredCredentials.Malformed
            }
        } catch (t: Throwable) {
            TelegramWiring.warn("telegram: credentials unreadable (${t.javaClass.simpleName})")
            StoredCredentials.Unreadable
        }
    }

    /** Both values and a new identity in one write. */
    override fun save(credentials: TelegramCredentials): Boolean = synchronized(lock) {
        try {
            if (locked()) return false
            // A store whose identity cannot be read is not written either.
            val next = newIdentity(storedIdentityLocked() ?: return false) ?: return false
            store.putAll(mapOf(TOKEN_KEY to credentials.token, CHAT_KEY to credentials.chatId, IDENTITY_KEY to next))
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * A new identity and the removal of both values in one write: true, both are gone and the identity changed; false,
     * nothing changed (the values and their identity stay as they were).
     */
    override fun clear(): Boolean = synchronized(lock) {
        try {
            if (locked()) return false
            // A store whose identity cannot be read is not written either.
            val next = newIdentity(storedIdentityLocked() ?: return false) ?: return false
            store.putAllAndRemove(mapOf(IDENTITY_KEY to next), KEYS)
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Caller holds [lock]. The identity read with [stored]; null if unknown. Credentials stored before identities
     * existed ([stored] read as present, no identity) get one here, in one write; if that write fails it stays unknown.
     * Nothing is written for another [stored]: an empty load may be a file Android failed to read, which a write would
     * overwrite.
     */
    private fun identityLocked(stored: StoredCredentials): Long? {
        if (stored is StoredCredentials.Locked || stored is StoredCredentials.Unreadable) return null
        val current = storedIdentityLocked() ?: return null
        if (current != 0L) return current
        if (stored !is StoredCredentials.Present) return null
        val next = newIdentity(0) ?: return null
        val written = try {
            store.putLong(IDENTITY_KEY, next)
        } catch (t: Throwable) {
            false
        }
        return next.takeIf { written }
    }

    // Caller holds [lock]. 0 if none is stored; another type (corrupt) counts as 0 and is overwritten by the next
    // write; null if it cannot be read.
    private fun storedIdentityLocked(): Long? = try {
        if (locked()) {
            null
        } else {
            try {
                store.getLongOrThrow(IDENTITY_KEY) ?: 0L
            } catch (e: ClassCastException) {
                0L
            }
        }
    } catch (t: Throwable) {
        null
    }

    // A random non-zero identity other than [current]; null if [random] gives none (it throws or keeps repeating).
    private fun newIdentity(current: Long): Long? = try {
        generateSequence { random() }.take(IDENTITY_TRIES).firstOrNull { it != 0L && it != current }
    } catch (t: Throwable) {
        null
    }

    companion object {
        /** File of its own, credential-protected (never device-protected), never exported. */
        const val FILE = "telegram_credentials"
        const val TOKEN_KEY = "bot_token"
        const val CHAT_KEY = "chat_id"
        val KEYS = setOf(TOKEN_KEY, CHAT_KEY)

        /**
         * The credentials identity ([identity]); not a secret, kept in the same file so it changes with the values.
         * A file from before identities may still hold the old counter under `generation`: never read.
         */
        const val IDENTITY_KEY = "identity"
        val LONG_KEYS = setOf(IDENTITY_KEY)

        private const val IDENTITY_TRIES = 8
        private val secureRandom by lazy { java.security.SecureRandom() }
    }
}
