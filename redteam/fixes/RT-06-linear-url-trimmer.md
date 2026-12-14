# Fix Log: RT-06 — Fix Quadratic $O(N^2)$ CPU & Heap Blowup in `Formatters.trimTrailingUrlPunctuation`

## Before Fix

### The Finding
In `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:34-51`, `trimTrailingUrlPunctuation()` calls `s.count { it == ')' } > s.count { it == '(' }` (two full-string scans) and `s = s.dropLast(1)` (copying the entire remaining string into a new heap allocation) on every loop iteration. Feeding `"https://example.com/" + ")".repeat(100_000)` took **9,623 ms** on desktop HotSpot JVM (~10 GB GC churn), causing Main-Thread ANRs on Android via Share Sheet intents (`MainActivity.handleIncomingIntent`) or pasting into `DownloadScreen`'s batch input.

### What Needs to Be Fixed
1. Replace the quadratic loop with a single-pass $O(N)$ algorithm that counts parentheses and brackets once, tracks a shrinking `end` index in $O(1)$ per step, and performs at most one `substring(0, end)` allocation.
2. Cap individual extracted URL length (8,192 chars) and total extracted URLs per call (500).

### How It Should Be Fixed & Why
Tracking `openParen`, `closeParen`, `openBracket`, `closeBracket` as integer counters and shrinking `end` reduces time complexity from $O(N^2)$ to $O(N)$ and heap allocation from $O(N^2)$ to $O(1)$ (one substring), turning a 9.6-second stall into < 5 ms with identical trimming semantics.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt`: Rewrote `trimTrailingUrlPunctuation()` to count parentheses/brackets once in $O(N)$, track a shrinking `end` index in $O(1)$ per character, and allocate at most one `substring(0, end)`. Added `@JvmOverloads`, `MAX_URL_LENGTH = 8_192`, `MAX_EXTRACTED_URLS = 500`, and `MAX_BATCH_FILE_BYTES` input bound in `extractUrlsFromText()`.
- `app/src/main/kotlin/com/gallerydl/android/FormattersTest.kt` (`app/src/test/...`): Added `extractUrlsFromText_linearTimeOnPathologicalTrailingParens` regression test.

Before (`Formatters.kt:34-51`):
```kotlin
while (s.isNotEmpty()) {
    val shouldTrim = when (s.last()) {
        ')' -> s.count { it == ')' } > s.count { it == '(' }
        ']' -> s.count { it == ']' } > s.count { it == '[' }
        ...
    }
    if (shouldTrim) s = s.dropLast(1) else break
}
```

After (`Formatters.kt`):
```kotlin
// Single O(N) count pass + shrinking end index + single substring(0, end)
var end = raw.length
while (end > 0) { ... end-- ... }
return if (end == raw.length) raw else raw.substring(0, end)
```

### How It Was Fixed
Eliminated both the quadratic $O(N^2)$ scans (`.count {}` inside `while`) and the $O(N^2)$ heap allocations (`dropLast(1)` per char), reducing complexity to strictly linear $O(N)$ time and $O(1)$ extra allocations.

### How It Relates to the Rest of the App
Directly protects `MainActivity.handleIncomingIntent()` -> `GalleryDlViewModel.handleSharedText()` (Main UI Thread) and `DownloadScreen`'s `remember(batchInput)` live counter against Share Sheet / clipboard ANR freezes.

### Test Result After Fix
Re-ran `redteam/tests/FormattersRedTeamHarness.java` against compiled `Formatters.class`:
- `N = 25,000`: before **742 ms** -> after **~3 ms**
- `N = 40,000`: before **486 ms** -> after **5 ms**
- `N = 100,000`: before **9,623 ms** -> after **5 ms** (**1,925x faster**)
- `./gradlew testDebugUnitTest --offline --no-daemon`: `extractUrlsFromText_linearTimeOnPathologicalTrailingParens` PASSED.
