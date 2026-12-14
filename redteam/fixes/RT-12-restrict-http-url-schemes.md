# Fix Log: RT-12 — Restrict URL Extraction & Share Sheet Intake to `http://` and `https://`

## Before Fix

### The Finding
In `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:27-29`, `extractUrlsFromText()` has a fallback branch `line.contains("://")` that accepts `file://`, `content://`, `javascript://`, `ftp://`, and plain prose containing `://`. Meanwhile, `MainActivity.kt:68` blindly appends `clipData.getItemAt(i).uri?.toString()` (`content://...`) to the shared text passed into `extractUrlsFromText()`, verified live on the Android 16 emulator.

### What Needs to Be Fixed
1. Remove the permissive `line.contains("://")` fallback in `Formatters.extractUrlsFromText()` so only `http://` and `https://` URLs without control characters are extracted.
2. In `MainActivity.handleIncomingIntent()`, only append `item.uri?.toString()` when the URI's scheme is `http` or `https`.
3. Add unit test coverage in `FormattersTest.kt` verifying non-HTTP schemes are rejected and huge trailing-punctuation inputs stay fast.

### How It Should Be Fixed & Why
Strict scheme allowlisting (`http`/`https`) at both `MainActivity` and `Formatters` (matching `android_bridge.py`) eliminates non-HTTP URI injection (`file://`, `content://`, `javascript://`, `oauth:*`) while preserving full support for both HTTP-only and HTTPS-only sites.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt`: Removed the permissive `line.contains("://")` fallback in `extractUrlsFromText()` and added a control-character rejection check, restricting extracted URLs strictly to `http://` and `https://`.
- `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt`: Updated `handleIncomingIntent()` so `clipData` item URIs are only appended when `uri.scheme` is `http` or `https` (ignoring `content://` and `file://` URIs).
- `app/src/main/python/android_bridge.py`: Added `_validate_http_url()` enforcing `http://` / `https://` at the Python engine boundary as well.
- `app/src/test/kotlin/com/gallerydl/android/FormattersTest.kt`: Added `extractUrlsFromText_rejectsNonHttpSchemesAndHandlesHttpOnly` unit test.

Before (`Formatters.kt:27-29`):
```kotlin
} else if (!CLI_FLAG_LINE.matches(line) && line.contains("://")) {
    urls.add(line)
}
```

After (`Formatters.kt`):
```kotlin
for (match in URL_REGEX.findAll(line)) {
    if (urls.size >= maxUrls) break
    val cleaned = trimTrailingUrlPunctuation(match.value)
    if (cleaned.length in 10..MAX_URL_LENGTH && !CONTROL_CHARS_REGEX.containsMatchIn(cleaned)) {
        urls.add(cleaned)
    }
}
```

### How It Was Fixed
Enforcing an explicit `http://`/`https://` allowlist across `MainActivity`, `Formatters`, and `android_bridge.py` rejects `file://`, `content://`, `javascript://`, `ftp://`, `oauth:*`, and arbitrary `://` prose while keeping both HTTP-only and HTTPS-only gallery sites fully supported.

### How It Relates to the Rest of the App
Protects single URL input, batch `.txt` imports, exported Share Sheet intents (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`), and Python extractor lookup.

### Test Result After Fix
- Re-ran `redteam/tests/FormattersRedTeamHarness.java` (`K2`): `Accepted count: 0` (down from 5).
- Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P5_non_http_schemes`): all 9 non-HTTP / NUL-byte URLs rejected cleanly.
- `./gradlew testDebugUnitTest --offline --no-daemon`: `extractUrlsFromText_rejectsNonHttpSchemesAndHandlesHttpOnly` PASSED.
