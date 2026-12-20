package dev.eldershell.app.contacts

/** Photo files larger than this are not read: contact photos are a few hundred kB at most. */
const val MAX_PHOTO_BYTES = 4 * 1024 * 1024

/** Photos with more pixels than this (or a side longer than [MAX_PHOTO_SIDE]) are not decoded. */
const val MAX_PHOTO_PIXELS = 40_000_000L
const val MAX_PHOTO_SIDE = 8_192

/**
 * A decoded (sampled) photo never has more pixels than this (4 MB as ARGB_8888): a very long and narrow photo is
 * sampled further, below the target on its short side, rather than decoded at full size.
 */
const val MAX_DECODED_PIXELS = 1_000_000L

/** Favourite photos kept in memory; a home screen rarely has more favourites than this. */
const val MAX_CACHED_PHOTOS = 16

/**
 * The power-of-two `inSampleSize` that decodes a [width] x [height] photo as small as possible while still covering
 * [targetWidth] x [targetHeight], but never more than [MAX_DECODED_PIXELS] decoded. Null for an unusable image: empty, negative, or oversized (see [MAX_PHOTO_PIXELS]).
 */
fun photoSampleSize(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int? {
    if (width <= 0 || height <= 0 || targetWidth <= 0 || targetHeight <= 0) return null
    if (width > MAX_PHOTO_SIDE || height > MAX_PHOTO_SIDE || width.toLong() * height > MAX_PHOTO_PIXELS) return null
    var sample = 1
    while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) sample *= 2
    while ((width / sample).toLong() * (height / sample) > MAX_DECODED_PIXELS) sample *= 2
    return sample
}

/** A rectangle in pixels. */
data class PixelRect(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * The largest centred part of a [width] x [height] image with the aspect ratio of [targetWidth] x [targetHeight]:
 * what a "crop to fill" shows. Null if any size is 0 or less.
 */
fun coverCrop(width: Int, height: Int, targetWidth: Int, targetHeight: Int): PixelRect? {
    if (width <= 0 || height <= 0 || targetWidth <= 0 || targetHeight <= 0) return null
    // Compare width/height with targetWidth/targetHeight without rounding.
    return if (width.toLong() * targetHeight > height.toLong() * targetWidth) {
        val w = (height.toLong() * targetWidth / targetHeight).toInt().coerceIn(1, width)
        PixelRect((width - w) / 2, 0, w, height)
    } else {
        val h = (width.toLong() * targetHeight / targetWidth).toInt().coerceIn(1, height)
        PixelRect(0, (height - h) / 2, width, h)
    }
}

/** A small thread-safe LRU map: keeps the [maxEntries] most recently used entries. */
class BoundedCache<K : Any, V : Any>(private val maxEntries: Int) {
    private val map = object : LinkedHashMap<K, V>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > maxEntries
    }

    operator fun get(key: K): V? = synchronized(map) { map[key] }

    operator fun set(key: K, value: V) {
        synchronized(map) { map[key] = value }
    }

    val size: Int get() = synchronized(map) { map.size }
}
