package com.gallerydl.android.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatters {

    private val URL_REGEX = Regex("""https?://[^\s<>'"\])]+""", RegexOption.IGNORE_CASE)

    fun extractUrlsFromText(rawText: String): List<String> {
        val urls = LinkedHashSet<String>()
        rawText.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("-")) return@forEach
            val matches = URL_REGEX.findAll(line).toList()
            if (matches.isNotEmpty()) {
                matches.forEach { m ->
                    val cleaned = m.value.trimEnd('.', ',', ';', ':')
                    if (cleaned.isNotEmpty()) urls.add(cleaned)
                }
            } else if (line.contains("://")) {
                urls.add(line)
            }
        }
        return urls.toList()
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
        val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        return fmt.format(Date(epochMs))
    }
}
