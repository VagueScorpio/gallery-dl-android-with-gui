# Fix Log: RT-05 — Exclude `raw_config_json` from Cloud Backup & Device Transfer

## Before Fix

### The Finding
`app/src/main/res/xml/backup_rules.xml:4` and `app/src/main/res/xml/data_extraction_rules.xml:5, 8` allowlist `gallery_dl_settings.xml` for Android Auto Backup and Device Transfer. `SettingsStore.kt:41, 69` stores `raw_config_json` (`gallery-dl.conf`) inside `gallery_dl_settings.xml` in plaintext, exposing any API keys, OAuth tokens, proxy credentials, or passwords users place in `gallery-dl.conf`.

### What Needs to Be Fixed
1. Store `raw_config_json` in a dedicated private `SharedPreferences` file (`gallery_dl_config_private.xml`) that is NOT included in `backup_rules.xml` or `data_extraction_rules.xml`.
2. Migrate any existing `raw_config_json` value out of `gallery_dl_settings.xml` on startup and remove `KEY_RAW_CONFIG` from `gallery_dl_settings.xml` so existing installs stop backing it up too.

### How It Should Be Fixed & Why
Separating `raw_config_json` into its own non-backed-up SharedPreferences file keeps safe UI preferences backed up cleanly (satisfying Android's strict allowlist rules) while ensuring `gallery-dl.conf` secrets never leave the device in cloud backup or device transfer.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/data/SettingsStore.kt`: Separated `raw_config_json` into a dedicated `SharedPreferences` file (`gallery_dl_config_private`), added automatic one-time migration removing any legacy `raw_config_json` key from `gallery_dl_settings.xml`, and ensured `update()` writes `raw_config_json` exclusively to `gallery_dl_config_private`.
- `app/src/main/res/xml/backup_rules.xml` & `app/src/main/res/xml/data_extraction_rules.xml`: Updated comments to document that `gallery_dl_config_private.xml` is excluded from the strict allowlist (`gallery_dl_settings.xml` only).

Before (`SettingsStore.kt:12, 41`):
```kotlin
private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
...
prefs.edit()...putString(KEY_RAW_CONFIG, updated.rawConfigJson).apply()
```

After (`SettingsStore.kt`):
```kotlin
private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
private val privateConfigPrefs = context.getSharedPreferences(PRIVATE_CONFIG_PREFS_NAME, Context.MODE_PRIVATE)
// Migrates legacy KEY_RAW_CONFIG out of prefs and removes it; writes only to privateConfigPrefs
```

### How It Was Fixed
Because both Android backup rule files operate in strict `<include>` allowlist mode covering only `gallery_dl_settings.xml`, relocating `raw_config_json` to `gallery_dl_config_private.xml` automatically excludes all user-entered `gallery-dl.conf` tokens/secrets from Cloud Backup and device-to-device transfer without breaking backup of benign UI toggles.

### How It Relates to the Rest of the App
Transparent to `GalleryRepository`, `GalleryDlViewModel`, and `SettingsScreen`, which read/write `AppSettings.rawConfigJson` through `SettingsStore` as before.

### Test Result After Fix
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL` (manifest/backup XML resource parsing clean).
