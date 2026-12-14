package com.gallerydl.android

import com.gallerydl.android.storage.MediaStoreExporter
import com.gallerydl.android.util.FileTooLargeException
import com.gallerydl.android.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class FormattersTest {

    @Test
    fun extractUrlsFromText_handlesCommentsDuplicatesParenthesesAndBullets() {
        val raw = """
            # gallery-dl input file
            --verbose
            - https://www.reddit.com/r/pics/comments/abc123/test/
            Check this gallery: (https://imgur.com/a/xyz99), and https://imgur.com/a/xyz99.
            https://en.wikipedia.org/wiki/Cat_(disambiguation)
            https://commons.wikimedia.org/wiki/File:Foo_(2024).jpg
        """.trimIndent()

        val result = Formatters.extractUrlsFromText(raw)
        assertEquals(
            listOf(
                "https://www.reddit.com/r/pics/comments/abc123/test/",
                "https://imgur.com/a/xyz99",
                "https://en.wikipedia.org/wiki/Cat_(disambiguation)",
                "https://commons.wikimedia.org/wiki/File:Foo_(2024).jpg",
            ),
            result,
        )
    }

    @Test
    fun extractUrlsFromText_rejectsNonHttpSchemesAndHandlesHttpOnly() {
        val raw = """
            file:///data/data/com.gallerydl.android/databases/gallery_dl_android.db
            content://com.example/doc/1
            javascript://alert(1)
            ftp://example.com/file.zip
            Note: check foo://bar inside plain prose
            http://example.org/legacy/photo.jpg
            https://example.org/secure/photo.png
        """.trimIndent()

        val result = Formatters.extractUrlsFromText(raw)
        assertEquals(
            listOf(
                "http://example.org/legacy/photo.jpg",
                "https://example.org/secure/photo.png",
            ),
            result,
        )
    }

    @Test
    fun extractUrlsFromText_linearTimeOnPathologicalTrailingParens() {
        val payload = "https://example.com/" + ")".repeat(100_000)
        val t0 = System.nanoTime()
        val result = Formatters.extractUrlsFromText(payload)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals(listOf("https://example.com/"), result)
        assertTrue("Expected linear runtime (< 500 ms), got $elapsedMs ms", elapsedMs < 500L)
    }

    @Test
    fun readBoundedText_enforcesMaxBytes() {
        val okBytes = "hello world".toByteArray(Charsets.UTF_8)
        assertEquals("hello world", Formatters.readBoundedText(ByteArrayInputStream(okBytes), 64))

        val tooBig = ByteArray(128) { 'a'.code.toByte() }
        var threw = false
        try {
            Formatters.readBoundedText(ByteArrayInputStream(tooBig), 64)
        } catch (_: FileTooLargeException) {
            threw = true
        }
        assertTrue("Expected FileTooLargeException", threw)
    }

    @Test
    fun isValidCredentialSiteName_blocksReservedExtractorKeys() {
        assertTrue(Formatters.isValidCredentialSiteName("danbooru"))
        assertTrue(Formatters.isValidCredentialSiteName("pixiv"))
        assertFalse(Formatters.isValidCredentialSiteName("filename"))
        assertFalse(Formatters.isValidCredentialSiteName("sleep-request"))
        assertFalse(Formatters.isValidCredentialSiteName("base-directory"))
        assertFalse(Formatters.isValidCredentialSiteName("bad/site"))
        assertFalse(Formatters.isValidCredentialSiteName(""))
    }

    @Test
    fun analyzeNetscapeCookies_countsDomainsAndHttpOnlyRows() {
        val sample = """
            # Netscape HTTP Cookie File
            .pixiv.net	TRUE	/	TRUE	1893456000	PHPSESSID	abc123
            #HttpOnly_.reddit.com	TRUE	/	TRUE	1893456000	reddit_session	xyz789
            .reddit.com	TRUE	/	FALSE	1893456000	over18	1
        """.trimIndent()

        val stats = Formatters.analyzeNetscapeCookies(sample)
        assertEquals(2, stats.domainCount)
        assertEquals(3, stats.cookieCount)
    }

    @Test
    fun formatBytesAndSpeed_formatsHumanReadableUnits() {
        assertEquals("512 B", Formatters.formatBytes(512))
        assertEquals("1.5 KB", Formatters.formatBytes(1536))
        assertEquals("2.0 MB", Formatters.formatBytes(2L * 1024 * 1024))
        assertEquals("1.0 MB/s", Formatters.formatSpeed(1024L * 1024))
        assertEquals("", Formatters.formatSpeed(0))
    }

    @Test
    fun sanitizePathSegment_stripsUnsafeCharsAndTraversal() {
        assertEquals("pixiv_user", MediaStoreExporter.sanitizePathSegment("pixiv/user"))
        assertEquals("general", MediaStoreExporter.sanitizePathSegment(""))
        assertEquals("general", MediaStoreExporter.sanitizePathSegment(".."))
        assertEquals("general", MediaStoreExporter.sanitizePathSegment("."))
        assertEquals("etc_passwd", MediaStoreExporter.sanitizePathSegment("../etc/passwd"))
    }
}
