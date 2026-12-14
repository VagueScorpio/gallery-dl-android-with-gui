# Fix Log: RT-04 — Fail-Closed Keystore Encryption in `CredentialCrypto`

## Before Fix

### The Finding
In `app/src/main/kotlin/com/gallerydl/android/data/CredentialCrypto.kt:27-42`, `encrypt()` catches any Android Keystore / `Cipher` exception (`getOrElse { err -> ... plaintext }`) and silently returns the raw plaintext password, causing `GalleryDlDatabase.upsertCredential()` to persist unencrypted passwords into SQLite with zero user warning.

### What Needs to Be Fixed
1. Remove the plaintext fallback from `CredentialCrypto.encrypt()`.
2. Throw a dedicated `CredentialEncryptionException` if Android Keystore encryption fails so callers never silently persist plaintext credentials.
3. Propagate encryption failure in `GalleryRepository.saveCredential()` and `GalleryDlViewModel.saveCredential()` so the UI shows a clear error message instead of claiming the login was saved.

### How It Should Be Fixed & Why
Failing closed guarantees that a transient Keystore glitch or invalidated hardware key can never silently downgrade password storage to plaintext, while surfacing the error lets the user know the save failed. Legacy `decrypt()` compatibility for pre-v1 rows can remain for read-only migration without compromising new writes.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/data/CredentialCrypto.kt`: Added `CredentialEncryptionException` and replaced the plaintext fallback in `encrypt()` with a fail-closed throw.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt`: Changed `saveCredential()` to `suspend fun saveCredential(...): Result<Unit>` so Keystore encryption errors propagate cleanly.
- `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt`: Updated `saveCredential()` to await `repository.saveCredential()` and show `"Failed to save login securely: ..."` on failure instead of reporting success.

Before (`CredentialCrypto.kt:38-41`):
```kotlin
}.getOrElse { err ->
    Log.e(TAG, "Keystore encryption failed; refusing to silently drop credential", err)
    plaintext
}
```

After (`CredentialCrypto.kt`):
```kotlin
}.getOrElse { err ->
    Log.e(TAG, "Keystore encryption failed; failing closed to avoid plaintext storage", err)
    throw CredentialEncryptionException("Android Keystore encryption unavailable", err)
}
```

### How It Was Fixed
Removing the plaintext return ensures `GalleryDlDatabase.upsertCredential()` cannot write an unencrypted password if Android Keystore fails, while `GalleryDlViewModel` gives the user immediate feedback.

### How It Relates to the Rest of the App
Connects `CredentialCrypto` -> `GalleryDlDatabase.upsertCredential` -> `GalleryRepository.saveCredential` -> `GalleryDlViewModel.saveCredential` -> `SettingsScreen` snackbar feedback.

### Test Result After Fix
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL` (verified clean compilation across `CredentialCrypto`, `GalleryRepository`, `GalleryDlViewModel`, and `SettingsScreen`).
