package com.gallerydl.android.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class FileTooLargeException(message: String) : IOException(message)

object Formatters {

    const val MAX_URL_LENGTH = 8_192
    const val MAX_EXTRACTED_URLS = 500
    const val MAX_COOKIE_FILE_BYTES = 2 * 1024 * 1024 // 2 MB
    const val MAX_BATCH_FILE_BYTES = 1 * 1024 * 1024 // 1 MB
    const val MAX_SHARED_TEXT_CHARS = 128 * 1024 // 128 KB

    private val TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())

    private val URL_REGEX = Regex("""https?://[^\s<>'"]+""", RegexOption.IGNORE_CASE)
    private val CONTROL_CHARS_REGEX = Regex("[\\x00-\\x1F\\x7F]")
    private val SITE_NAME_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

    private val RESERVED_EXTRACTOR_KEYS = setOf(
        "archive",
        "archive-event",
        "archive-format",
        "archive-mode",
        "archive-pragma",
        "archive-prefix",
        "archive-reuse",
        "archive-table",
        "base-directory",
        "browser",
        "category-transfer",
        "children",
        "config-map",
        "cookies",
        "cookies-update",
        "directory",
        "download",
        "extension-map",
        "fallback",
        "filename",
        "headers",
        "http-metadata",
        "keywords",
        "keywords-default",
        "keywords-eval",
        "keywords-global",
        "metadata-extractor",
        "metadata-http",
        "metadata-parent",
        "metadata-path",
        "metadata-url",
        "metadata-version",
        "parent",
        "parent-directory",
        "parent-metadata",
        "parent-session",
        "parent-skip",
        "path-convert",
        "path-extended",
        "path-remove",
        "path-replace",
        "path-restrict",
        "path-strip",
        "path-sub",
        "path-subl",
        "postprocessors",
        "proxy",
        "retries",
        "retry-codes",
        "skip",
        "sleep",
        "sleep-429",
        "sleep-extractor",
        "sleep-request",
        "sleep-retries",
        "sleep-skip",
        "timeout",
        "user-agent",
        "verify",
    )

    fun isValidCredentialSiteName(rawSite: String): Boolean {
        val normalized = rawSite.trim().lowercase(Locale.ROOT)
        return SITE_NAME_REGEX.matches(normalized) && normalized !in RESERVED_EXTRACTOR_KEYS
    }

    /**
     * Reads UTF-8 text from [inputStream] up to [maxBytes], throwing [FileTooLargeException]
     * before allocating unbounded heap memory.
     */
    fun readBoundedText(inputStream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16_384))
        val buffer = ByteArray(8_192)
        var total = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw FileTooLargeException(
                    "File exceeds maximum supported size (${formatBytes(maxBytes.toLong())})"
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    @JvmOverloads
    fun extractUrlsFromText(rawText: String, maxUrls: Int = MAX_EXTRACTED_URLS): List<String> {
        if (rawText.isEmpty() || maxUrls <= 0) return emptyList()
        val boundedText = if (rawText.length > MAX_BATCH_FILE_BYTES) {
            rawText.substring(0, MAX_BATCH_FILE_BYTES)
        } else {
            rawText
        }
        val urls = LinkedHashSet<String>()
        for (rawLine in boundedText.lineSequence()) {
            if (urls.size >= maxUrls) break
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            for (match in URL_REGEX.findAll(line)) {
                if (urls.size >= maxUrls) break
                val cleaned = trimTrailingUrlPunctuation(match.value)
                if (cleaned.length in 10..MAX_URL_LENGTH && !CONTROL_CHARS_REGEX.containsMatchIn(cleaned)) {
                    urls.add(cleaned)
                }
            }
        }
        return urls.toList()
    }

    /**
     * Linear O(N) trailing punctuation trimmer with a single substring allocation.
     */
    private fun trimTrailingUrlPunctuation(raw: String): String {
        var openParen = 0
        var closeParen = 0
        var openBracket = 0
        var closeBracket = 0
        for (i in 0 until raw.length) {
            when (raw[i]) {
                '(' -> openParen++
                ')' -> closeParen++
                '[' -> openBracket++
                ']' -> closeBracket++
            }
        }

        var end = raw.length
        while (end > 0) {
            val last = raw[end - 1]
            val shouldTrim = when (last) {
                '.', ',', ';', ':' -> true
                ')' -> if (closeParen > openParen) {
                    closeParen--
                    true
                } else {
                    false
                }
                ']' -> if (closeBracket > openBracket) {
                    closeBracket--
                    true
                } else {
                    false
                }
                else -> false
            }
            if (shouldTrim) {
                end--
            } else {
                break
            }
        }
        return if (end == raw.length) raw else raw.substring(0, end)
    }

    data class CookieStats(val domainCount: Int, val cookieCount: Int)

    fun analyzeNetscapeCookies(rawContent: String): CookieStats {
        val domains = HashSet<String>()
        var cookies = 0
        rawContent.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEach
            val effective = if (trimmed.startsWith("#HttpOnly_")) {
                trimmed.removePrefix("#HttpOnly_")
            } else if (trimmed.startsWith("#")) {
                return@forEach
            } else {
                trimmed
            }
            val cols = effective.split('\t')
            if (cols.size >= 7) {
                val domain = cols[0].trim().trimStart('.')
                if (domain.isNotEmpty()) domains.add(domain)
                cookies++
            }
        }
        return CookieStats(domainCount = domains.size, cookieCount = cookies)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "—"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0L) return ""
        return "${formatBytes(bytesPerSecond)}/s"
    }

    fun formatTimestamp(epochMs: Long): String {
        return Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(TIMESTAMP_FORMATTER)
    }
}
