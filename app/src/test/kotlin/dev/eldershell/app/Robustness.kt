package dev.eldershell.app

import java.util.Random

/**
 * Broken inputs for the robustness tests of the parsers that read data from outside the app (settings import,
 * release list, Telegram answers). Everything is deterministic: random inputs come from [Random] with a seed derived
 * from [BASE_SEED] and the iteration, so one failing input can be replayed alone.
 */
object Robustness {
    const val BASE_SEED = 0x5EED_2026L

    // Invisible characters, built from their code so that the source shows which they are.
    val BOM = Char(0xFEFF).toString()
    val NBSP = Char(0xA0).toString()
    val LINE_SEPARATOR = Char(0x2028).toString()

    /** Every prefix of [sample], from empty to one byte short of the whole. */
    fun truncations(sample: ByteArray): Sequence<ByteArray> = (0 until sample.size).asSequence().map {
        sample.copyOf(it)
    }

    /** Bytes put in place of each byte: structure, quotes, escapes, line breaks, NUL, invalid UTF-8 starts. */
    private val REPLACEMENTS = "\u0000\"{}[]:,\\=#\n\r 9-.e".map { it.code.toByte() } +
        listOf(0x7F, 0x80, 0xC3, 0xED, 0xEF, 0xFF).map { it.toByte() }

    /** [sample] with one byte changed: each byte flipped in its lowest and highest bit and replaced by each byte above. */
    fun byteChanges(sample: ByteArray): Sequence<ByteArray> = sequence {
        for (i in sample.indices) {
            val original = sample[i].toInt()
            val candidates = (listOf(original xor 0x01, original xor 0x80).map { it.toByte() } + REPLACEMENTS)
                .distinct().filter { it != sample[i] }
            for (b in candidates) yield(sample.copyOf().also { it[i] = b })
        }
    }

    fun random(iteration: Int): Random = Random(BASE_SEED + iteration)

    /** Up to [maxLength] random bytes. */
    fun randomBytes(rnd: Random, maxLength: Int): ByteArray = ByteArray(rnd.nextInt(maxLength + 1)).also(rnd::nextBytes)

    /** Random text from an alphabet weighted towards the structure of [structure] (JSON or `key=value` lines). */
    fun randomText(rnd: Random, maxLength: Int, structure: String): ByteArray {
        val alphabet = structure + "\u0000" + BOM + "\uD800ä\t "
        val text = String(CharArray(rnd.nextInt(maxLength + 1)) { alphabet[rnd.nextInt(alphabet.length)] })
        return text.toByteArray(Charsets.UTF_8)
    }

    /** [sample] after one to four random edits: replace, insert, delete, duplicate or move a slice. */
    fun mutate(rnd: Random, sample: ByteArray): ByteArray {
        var b = sample
        repeat(1 + rnd.nextInt(4)) {
            val at = if (b.isEmpty()) 0 else rnd.nextInt(b.size)
            val len = 1 + rnd.nextInt(16)
            val end = minOf(b.size, at + len)
            b = when (rnd.nextInt(5)) {
                0 -> b.copyOf().also { if (it.isNotEmpty()) it[at] = rnd.nextInt(256).toByte() }
                1 -> b.copyOfRange(0, at) + ByteArray(len).also(rnd::nextBytes) + b.copyOfRange(at, b.size)
                2 -> b.copyOfRange(0, at) + b.copyOfRange(end, b.size)
                3 -> b.copyOfRange(0, end) + b.copyOfRange(at, end) + b.copyOfRange(end, b.size)
                else -> {
                    val slice = b.copyOfRange(at, end)
                    val rest = b.copyOfRange(0, at) + b.copyOfRange(end, b.size)
                    val to = if (rest.isEmpty()) 0 else rnd.nextInt(rest.size + 1)
                    rest.copyOfRange(0, to) + slice + rest.copyOfRange(to, rest.size)
                }
            }
        }
        return b
    }

    /** A short, printable description of [input] for a failure message: length and the first bytes as hex. */
    fun describe(input: ByteArray): String =
        "${input.size} bytes: " + input.take(MAX_SHOWN).joinToString("") { "%02x".format(it) } +
            if (input.size > MAX_SHOWN) "..." else ""

    fun describe(input: String): String = describe(input.toByteArray(Charsets.UTF_16BE)) + " (UTF-16BE)"

    /**
     * Runs [check] and turns anything it throws into an [AssertionError] that names [what] (the input, the seed or
     * the loop position), so a failing input can be found again.
     */
    inline fun <T> expect(what: () -> String, check: () -> T): T = try {
        check()
    } catch (t: Throwable) {
        throw AssertionError("${what()}: ${t.javaClass.simpleName}: ${t.message?.take(MAX_MESSAGE)}", t)
    }

    const val MAX_SHOWN = 400
    const val MAX_MESSAGE = 300
}
