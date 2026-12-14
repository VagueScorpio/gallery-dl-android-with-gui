package com.gallerydl.android

import com.gallerydl.android.storage.MediaStoreExporter
import com.gallerydl.android.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Test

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
