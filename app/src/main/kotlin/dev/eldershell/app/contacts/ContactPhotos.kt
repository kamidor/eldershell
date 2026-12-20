package dev.eldershell.app.contacts

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract.Contacts
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Photos of the favourite tiles, injectable for tests. */
interface ContactPhotoSource {
    /** The photo last loaded for [contactId], without any I/O; null if none is known yet. */
    fun peek(contactId: Long): ImageBitmap?

    /**
     * The contact's photo, at most about [widthPx] x [heightPx] and cropped to that aspect ratio; null without a
     * photo. A failure gives the photo loaded last, if any. Suspends off the main thread.
     */
    suspend fun photo(contact: Contact, widthPx: Int, heightPx: Int): ImageBitmap?
}

/**
 * Display photo of the system contact (`Contacts.PHOTO_URI`: the large photo, else the thumbnail), read with a size
 * cap, decoded with a sample size and cropped to the tile, at most two at a time. Loaded photos stay in a small
 * process-wide LRU; a reload decodes again only when the contact's photo changed. A failure (provider not reachable,
 * out of memory) keeps the photo loaded last.
 */
class SystemContactPhotoSource(private val resolver: ContentResolver) : ContactPhotoSource {
    private class Entry(val identity: String?, val width: Int, val height: Int, val bitmap: ImageBitmap?)

    override fun peek(contactId: Long): ImageBitmap? = cache[contactId]?.bitmap

    override suspend fun photo(contact: Contact, widthPx: Int, heightPx: Int): ImageBitmap? = withContext(decoding) {
        try {
            val (identity, uri) = photoOf(contact.id)
            val known = cache[contact.id]
            if (known != null && known.identity == identity && known.width == widthPx && known.height == heightPx) {
                return@withContext known.bitmap
            }
            val bitmap = uri?.let { decode(it, widthPx, heightPx) }?.asImageBitmap()
            cache[contact.id] = Entry(identity, widthPx, heightPx, bitmap)
            bitmap
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the class: the message can name the photo's Uri or file.
            Log.w(TAG, "photo of contact ${contact.id} not loaded (${e.javaClass.simpleName})")
            cache[contact.id]?.bitmap
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "photo of contact ${contact.id} too large (${e.javaClass.simpleName})")
            cache[contact.id]?.bitmap
        }
    }

    /** What identifies the current photo (changes when it is replaced), and where it is; both null without one. */
    private fun photoOf(contactId: Long): Pair<String?, Uri?> {
        val projection = arrayOf(Contacts.PHOTO_ID, Contacts.PHOTO_FILE_ID, Contacts.PHOTO_URI)
        // No cursor means the provider is not reachable, not "no photo": the photo loaded last stays.
        requireCursor(
            resolver.query(ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId), projection, null, null, null),
        )
            .use { c ->
                if (!c.moveToFirst()) return null to null
                val uri = c.getString(2)?.takeIf { it.isNotEmpty() } ?: return null to null
                return "${c.getLong(0)}/${c.getLong(1)}/$uri" to Uri.parse(uri)
            }
    }

    private fun decode(uri: Uri, width: Int, height: Int): Bitmap? {
        val bytes = resolver.openInputStream(uri)?.use { readCapped(it, MAX_PHOTO_BYTES) } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = photoSampleSize(bounds.outWidth, bounds.outHeight, width, height) ?: return null
        val decoded =
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
        val crop = coverCrop(decoded.width, decoded.height, width, height)
        if (crop == null) {
            decoded.recycle()
            return null
        }
        val cropped = Bitmap.createBitmap(decoded, crop.left, crop.top, crop.width, crop.height)
        // createBitmap returns the source itself when nothing is cropped.
        if (cropped !== decoded) decoded.recycle()
        // Larger than the tile only by the power-of-two step: scale down to the tile. A smaller photo stays as it is.
        if (cropped.width <= width) return cropped
        val scaled = Bitmap.createScaledBitmap(cropped, width, height, true)
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    private companion object {
        const val TAG = "ElderShellPhotos"

        // Process-wide: the photos outlive the home screen composition and the activity.
        val cache = BoundedCache<Long, Entry>(MAX_CACHED_PHOTOS)

        // Every favourite tile loads at once; two decodes at a time keep the peak memory low.
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val decoding = Dispatchers.IO.limitedParallelism(2)

        /** The whole stream, or null if it is longer than [max] bytes. */
        fun readCapped(input: InputStream, max: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > max) return null
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }
}

/** A `ContentResolver.query` result; null (provider not reachable) throws [ContactsUnavailableException]. */
fun <T> requireCursor(cursor: T?): T = cursor ?: throw ContactsUnavailableException()
