package dev.eldershell.app.update

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** What the verifier reads from an APK's own manifest. */
data class ManifestInfo(
    val packageName: String,
    val versionCode: Long,
    val debuggable: Boolean,
    val testOnly: Boolean,
    /** The `<meta-data>` [ManifestReader.UPDATE_REPOSITORY] under `<application>`; null if absent. */
    val updateRepository: String? = null,
)

/**
 * Reads `AndroidManifest.xml` of an APK directly (the compiled binary XML), without Android's resource machinery:
 * no cache keyed by path, no asset cookies, plain Kotlin and testable on the JVM. Only what the verifier needs: the
 * package and versionCode of `<manifest>` and the debuggable and testOnly flags of `<application>` (depth 2, under
 * `<manifest>`; several are ORed). Attributes are matched by resource id. A flag is false only if it is absent or a
 * literal boolean false; anything else (true, a reference, another type) counts as set. Also the update repository
 * the APK was built for, a `<meta-data>` [UPDATE_REPOSITORY] directly under `<application>` (a string value; given
 * twice or not as a string, the manifest is unreadable).
 *
 * Hostile input: every read is bounds-checked, every chunk must move forward inside the file, nothing is allocated
 * from a claimed count, strings are decoded one at a time with a length cap. Anything unexpected gives null (the
 * caller then treats both flags as set). Never throws.
 */
object ManifestReader {
    const val MAX_MANIFEST_BYTES = 512 * 1024
    const val UPDATE_REPOSITORY = "dev.eldershell.updateRepository"
    private const val MAX_STRING_CHARS = 256

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103
    private const val UTF8_FLAG = 0x100
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12
    private const val NO_INDEX = 0xffffffffL

    // android.R.attr ids (stable platform values).
    private const val ATTR_NAME = 0x01010003
    private const val ATTR_VALUE = 0x01010024
    private const val ATTR_DEBUGGABLE = 0x0101000f
    private const val ATTR_TEST_ONLY = 0x01010272
    private const val ATTR_VERSION_CODE = 0x0101021b
    private const val ATTR_VERSION_CODE_MAJOR = 0x01010576

    /** The manifest of the APK at [apk]; null if missing, duplicated, too large or unreadable. */
    fun fromApk(apk: File): ManifestInfo? = try {
        ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence().filter { it.name == "AndroidManifest.xml" }.toList()
            if (entries.size != 1) return null
            zip.getInputStream(entries[0]).use { read(it) }?.let { parse(it) }
        }
    } catch (e: Exception) {
        null
    }

    /** At most [MAX_MANIFEST_BYTES] (whatever the zip entry claims), else null. */
    private fun read(input: InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > MAX_MANIFEST_BYTES) return null
            out.write(buffer, 0, n)
        }
    }

    /** Parses compiled manifest [bytes]; null if anything is unexpected. Never throws. */
    fun parse(bytes: ByteArray): ManifestInfo? = try {
        Parser(bytes).run()
    } catch (e: Exception) {
        null
    }

    private class Parser(private val b: ByteArray) {
        private var poolStart = -1
        private var poolEnd = 0
        private var poolCount = 0
        private var poolStrings = 0
        private var poolUtf8 = false
        private var mapStart = 0
        private var mapCount = 0

        fun run(): ManifestInfo? {
            if (b.size < 8 || u16(0) != RES_XML_TYPE || u16(2) < 8) return null
            val end = u32(4)
            if (end > b.size || end < u16(2)) return null
            var pos = u16(2).toLong()
            var depth = 0
            var packageName: String? = null
            var versionCode: Long? = null
            var debuggable = false
            var testOnly = false
            var inApplication = false
            var repositorySeen = false
            var rootSeen = false
            var repository: String? = null
            while (pos < end) {
                if (end - pos < 8) return null
                val p = pos.toInt()
                val type = u16(p)
                val headerSize = u16(p + 2)
                val size = u32(p + 4)
                // Every chunk moves forward and stays inside the document.
                if (headerSize < 8 || size < headerSize || size > end - pos) return null
                val chunkEnd = (pos + size).toInt()
                when (type) {
                    RES_STRING_POOL_TYPE -> if (poolStart < 0 && !stringPool(p, headerSize, chunkEnd)) return null
                    RES_XML_RESOURCE_MAP_TYPE -> {
                        mapStart = p + headerSize
                        mapCount = (chunkEnd - mapStart) / 4
                    }
                    RES_XML_START_ELEMENT_TYPE -> {
                        depth++
                        val element = Element.read(this, p, headerSize, chunkEnd) ?: return null
                        val name = string(element.name)
                        if (depth == 1) {
                            // One root, the manifest: a second one would be another manifest's facts.
                            if (name != "manifest" || rootSeen) return null
                            rootSeen = true
                            packageName = element.attributes(this).firstOrNull { it.nameIs("package") }?.string()
                            versionCode = manifestVersion(element)
                        } else if (depth == 2) {
                            inApplication = name == "application"
                            if (inApplication) {
                                debuggable = debuggable || element.flag(this, ATTR_DEBUGGABLE)
                                testOnly = testOnly || element.flag(this, ATTR_TEST_ONLY)
                            }
                        } else if (depth == 3 && inApplication && name == "meta-data") {
                            val attrs = element.attributes(this).toList()
                            val key = attrs.firstOrNull { resourceId(it.name) == ATTR_NAME }?.string()
                            if (key == UPDATE_REPOSITORY) {
                                if (repositorySeen) return null
                                repositorySeen = true
                                val value = attrs.firstOrNull { resourceId(it.name) == ATTR_VALUE } ?: return null
                                if (value.type != TYPE_STRING) return null
                                repository = value.string() ?: return null
                            }
                        }
                    }
                    RES_XML_END_ELEMENT_TYPE -> {
                        depth--
                        if (depth < 0) return null
                    }
                }
                pos += size
            }
            // Every element closed: a document cut short or with elements left open is not a whole manifest.
            if (depth != 0) return null
            val pkg = packageName ?: return null
            val code = versionCode ?: return null
            return ManifestInfo(pkg, code, debuggable, testOnly, repository)
        }

        private fun manifestVersion(element: Element): Long? {
            var minor: Long? = null
            var major = 0L
            for (a in element.attributes(this)) {
                when (resourceId(a.name)) {
                    ATTR_VERSION_CODE -> minor = a.int() ?: return null
                    ATTR_VERSION_CODE_MAJOR -> major = a.int() ?: return null
                }
            }
            return minor?.let { (major shl 32) or it }
        }

        private fun stringPool(p: Int, headerSize: Int, chunkEnd: Int): Boolean {
            if (headerSize < 28) return false
            val count = u32(p + 8)
            val flags = u32(p + 16)
            val stringsStart = u32(p + 20)
            // The offsets table must fit in the chunk: the count is checked against the bytes, never allocated.
            if (count > (chunkEnd - p - headerSize) / 4) return false
            if (stringsStart > chunkEnd - p) return false
            poolStart = p
            poolEnd = chunkEnd
            poolCount = count.toInt()
            poolStrings = p + stringsStart.toInt()
            poolUtf8 = flags and UTF8_FLAG.toLong() != 0L
            return true
        }

        fun resourceId(nameIndex: Long): Int = if (nameIndex < mapCount) i32(mapStart + nameIndex.toInt() * 4) else 0

        /** String [index] of the pool, at most [MAX_STRING_CHARS] characters; null if absent or unreadable. */
        fun string(index: Long): String? {
            if (poolStart < 0 || index < 0 || index >= poolCount) return null
            val offset = u32(poolStart + u16(poolStart + 2) + index.toInt() * 4)
            if (offset >= poolEnd - poolStrings) return null
            var p = poolStrings + offset.toInt()
            return if (poolUtf8) {
                val (chars, n1) = utf8Length(p) ?: return null
                p += n1
                val (length, n2) = utf8Length(p) ?: return null
                p += n2
                if (chars > MAX_STRING_CHARS || length > MAX_STRING_CHARS * 4 || length > poolEnd - p) return null
                String(b, p, length, Charsets.UTF_8)
            } else {
                if (p + 2 > poolEnd) return null
                var chars = u16(p)
                p += 2
                if (chars and 0x8000 != 0) {
                    if (p + 2 > poolEnd) return null
                    chars = ((chars and 0x7fff) shl 16) or u16(p)
                    p += 2
                }
                if (chars > MAX_STRING_CHARS || chars * 2 > poolEnd - p) return null
                String(b, p, chars * 2, Charsets.UTF_16LE)
            }
        }

        private fun utf8Length(p: Int): Pair<Int, Int>? {
            if (p >= poolEnd) return null
            val first = b[p].toInt() and 0xff
            if (first and 0x80 == 0) return first to 1
            if (p + 1 >= poolEnd) return null
            return (((first and 0x7f) shl 8) or (b[p + 1].toInt() and 0xff)) to 2
        }

        fun u16(p: Int): Int {
            if (p < 0 || p + 2 > b.size) throw IndexOutOfBoundsException()
            return (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)
        }

        fun u32(p: Int): Long = i32(p).toLong() and 0xffffffffL

        fun i32(p: Int): Int {
            if (p < 0 || p + 4 > b.size) throw IndexOutOfBoundsException()
            return (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8) or
                ((b[p + 2].toInt() and 0xff) shl 16) or ((b[p + 3].toInt() and 0xff) shl 24)
        }

        fun u8(p: Int): Int {
            if (p < 0 || p >= b.size) throw IndexOutOfBoundsException()
            return b[p].toInt() and 0xff
        }
    }

    private class Element(val name: Long, private val first: Int, private val stride: Int, private val count: Int) {
        fun attributes(parser: Parser): Sequence<Attribute> =
            (0 until count).asSequence().map { Attribute(parser, first + it * stride) }

        /** Absent: false; a literal boolean: its value; anything else: set. Given twice: set if either is. */
        fun flag(parser: Parser, id: Int): Boolean = attributes(parser)
            .filter { parser.resourceId(it.name) == id }
            .any { !(it.type == TYPE_INT_BOOLEAN && it.data == 0L) }

        companion object {
            fun read(parser: Parser, p: Int, headerSize: Int, chunkEnd: Int): Element? {
                val ext = p + headerSize
                if (ext + 20 > chunkEnd) return null
                val name = parser.u32(ext + 4)
                val start = parser.u16(ext + 8)
                val stride = parser.u16(ext + 10)
                val count = parser.u16(ext + 12)
                if (stride < 20) return null
                val first = ext + start
                if (first < ext + 20 || first.toLong() + count.toLong() * stride > chunkEnd) return null
                return Element(name, first, stride, count)
            }
        }
    }

    private class Attribute(private val parser: Parser, p: Int) {
        val name: Long = parser.u32(p + 4)
        private val raw: Long = parser.u32(p + 8)
        val type: Int = parser.u8(p + 15)
        val data: Long = parser.u32(p + 16)

        fun nameIs(text: String): Boolean = parser.resourceId(name) == 0 && parser.string(name) == text

        fun string(): String? = when {
            type == TYPE_STRING -> parser.string(data)
            raw != NO_INDEX -> parser.string(raw)
            else -> null
        }

        fun int(): Long? = if (type == TYPE_INT_DEC || type == TYPE_INT_HEX) data else null
    }
}
