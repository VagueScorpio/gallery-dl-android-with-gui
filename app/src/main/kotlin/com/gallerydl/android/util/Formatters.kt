package com.gallerydl.android.util

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Formatters {

    private val TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())

    private val URL_REGEX = Regex("""https?://[^\s<>'"]+""", RegexOption.IGNORE_CASE)
    private val CLI_FLAG_LINE = Regex("""^--?[a-zA-Z0-9][^\s]*(\s+.*)?$""")

    fun extractUrlsFromText(rawText: String): List<String> {
        val urls = LinkedHashSet<String>()
        rawText.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val matches = URL_REGEX.findAll(line).toList()
            if (matches.isNotEmpty()) {
                matches.forEach { m ->
                    val cleaned = trimTrailingUrlPunctuation(m.value)
                    if (cleaned.isNotEmpty()) urls.add(cleaned)
                }
            } else if (!CLI_FLAG_LINE.matches(line) && line.contains("://")) {
                urls.add(line)
            }
        }
        return urls.toList()
    }

    private fun trimTrailingUrlPunctuation(raw: String): String {
        var s = raw
        while (s.isNotEmpty()) {
            val last = s.last()
            val shouldTrim = when (last) {
                '.', ',', ';', ':' -> true
                ')' -> s.count { it == ')' } > s.count { it == '(' }
                ']' -> s.count { it == ']' } > s.count { it == '[' }
                else -> false
            }
            if (shouldTrim) {
                s = s.dropLast(1)
            } else {
                break
            }
        }
        return s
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
