package dev.eldershell.app.report.telegram

import dev.eldershell.app.net.MiniJson
import dev.eldershell.app.report.Report
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultipartBodyTest {
    @Test
    fun framingIsCrlfPerRfc7578() {
        val body = MultipartBody.multipart(
            "B0undary",
            listOf("chat_id" to "-100", "caption" to "Grüße"),
            "document",
            "eldershell-report-20261220-0101.txt",
            "text/plain; charset=utf-8",
            "line1\nline2".toByteArray(),
        )!!
        val expected = "--B0undary\r\n" +
            "Content-Disposition: form-data; name=\"chat_id\"\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n\r\n" +
            "-100\r\n" +
            "--B0undary\r\n" +
            "Content-Disposition: form-data; name=\"caption\"\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n\r\n" +
            "Grüße\r\n" +
            "--B0undary\r\n" +
            "Content-Disposition: form-data; name=\"document\"; filename=\"eldershell-report-20261220-0101.txt\"\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n\r\n" +
            "line1\nline2\r\n" +
            "--B0undary--\r\n"
        assertEquals(expected, body.toByteArray().toString(Charsets.UTF_8))
        assertEquals(expected.toByteArray().size.toLong(), body.size)
    }

    /** The file is one of the parts as it is: no copy of up to 1 MiB, and the size is exact for the fixed length. */
    @Test
    fun theFileIsNotCopied() {
        val file = ByteArray(300_000) { 'a'.code.toByte() }
        val body = MultipartBody.multipart(
            "B0undary",
            listOf("caption" to "ü".repeat(1_000)),
            "document",
            "a.txt",
            "text/plain",
            file,
        )!!
        assertEquals(3, body.parts.size)
        org.junit.Assert.assertSame(file, body.parts[1])
        // Counted independently of the body: the framing as text plus the file; a size that overestimates fails.
        val framing = "--B0undary\r\n" +
            "Content-Disposition: form-data; name=\"caption\"\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n\r\n" +
            "ü".repeat(1_000) + "\r\n" +
            "--B0undary\r\n" +
            "Content-Disposition: form-data; name=\"document\"; filename=\"a.txt\"\r\n" +
            "Content-Type: text/plain\r\n\r\n" +
            "\r\n--B0undary--\r\n"
        val expected = framing.toByteArray(Charsets.UTF_8).size.toLong() + file.size
        assertEquals(expected, body.size)
        assertEquals(expected, body.parts.sumOf { it.size.toLong() })
    }

    @Test
    fun boundaryInTheContentOrBadNamesAreRefused() {
        val file = "x--B0undary".toByteArray()
        assertNull(MultipartBody.multipart("B0undary", emptyList(), "document", "a.txt", "text/plain", file))
        assertNull(
            MultipartBody.multipart(
                "B0undary",
                listOf("caption" to "B0undary"),
                "document",
                "a.txt",
                "text/plain",
                byteArrayOf(),
            ),
        )
        assertNull(MultipartBody.multipart("B0undary", emptyList(), "document", "a\".txt", "text/plain", byteArrayOf()))
        assertNull(MultipartBody.multipart("B0undary", emptyList(), "doc\r\nX", "a.txt", "text/plain", byteArrayOf()))
        assertNull(MultipartBody.multipart("B0 undary", emptyList(), "document", "a.txt", "text/plain", byteArrayOf()))
        assertNotNull(MultipartBody.multipart("B1undary", emptyList(), "document", "a.txt", "text/plain", file))
        assertTrue(MultipartBody.boundary("00ff").startsWith("----ElderShell"))
    }

    @Test
    fun truncationKeepsTheLimitAndSurrogatePairs() {
        assertEquals("short", MultipartBody.truncate("short", 10))
        val long = "a".repeat(100)
        val cut = MultipartBody.truncate(long, 40)
        assertEquals(40, cut.length)
        assertTrue(cut.endsWith(MultipartBody.TRUNCATED))
        // An emoji (two chars) right at the cut is dropped whole.
        val emoji = "a".repeat(40 - MultipartBody.TRUNCATED.length - 1) + "😀" + "b".repeat(50)
        val c = MultipartBody.truncate(emoji, 40)
        assertTrue(c.length <= 40)
        assertTrue(c.removeSuffix(MultipartBody.TRUNCATED).none { Character.isSurrogate(it) })
    }

    @Test
    fun jsonEscapesEverything() {
        val text = "q\" b\\ n\n r\r t\t c\u0001 ä 😀  "
        val json = MultipartBody.messageJson("-100", text).toString(Charsets.UTF_8)
        val parsed = MiniJson.parse(json) as Map<*, *>
        assertEquals("-100", parsed["chat_id"])
        assertEquals(text, parsed["text"])
        assertEquals(mapOf("is_disabled" to true), parsed["link_preview_options"])
        assertTrue(json.none { it < ' ' })
    }

    private fun report(lines: Int, line: String) = Report(
        subject = "s",
        status = "ElderShell report v1\nstatus: ok\n",
        eventsSource = "archive",
        eventLines = List(lines) { "$it $line" },
        createdWallMillis = 0,
        highestSeq = lines.toLong(),
    )

    @Test
    fun reportFileShrinksToTheByteLimit() {
        val small = report(3, "x")
        assertEquals(small.text(), MultipartBody.reportFile(small, 1 shl 20)!!.toString(Charsets.UTF_8))
        // Multi-byte text: characters fit, bytes do not.
        val big = report(5_000, "ä€😀".repeat(20))
        val limit = 50_000
        val file = MultipartBody.reportFile(big, limit)!!
        assertTrue(file.size <= limit)
        assertTrue(file.size > limit / 2)
        val text = file.toString(Charsets.UTF_8)
        assertTrue(text.startsWith(big.status))
        assertTrue(text.contains("oldest left out"))
        assertTrue(text.trimEnd().endsWith("4999 " + "ä€😀".repeat(20)))
        assertNull(MultipartBody.reportFile(big, 10))
    }
}
