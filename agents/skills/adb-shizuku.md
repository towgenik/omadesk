# ADB & Shizuku Bridge

Omadesk provisions `WRITE_SECURE_SETTINGS`, enables Android desktop flags, activates `DeskService`, and starts `omadesk_shell` from the phone itself via either Shizuku/Shizuku-Next or loopback Wireless debugging.

## Key Files

- `app/src/main/java/dev/omadesk/adb/Adb.kt` — RSA-2048 ADB client (`libadb-android`), pairing, provisioning, `start()`
- `app/src/main/java/dev/omadesk/adb/AdbSupport.kt` — pure-JVM port planning, error classification, exponential backoff, SDK 36/37 permissions & redacted switch normalization
- `app/src/main/java/dev/omadesk/adb/WirelessPortFinder.kt` — serialized NSD `_adb-tls-connect._tcp` discovery + `service.adb.tls.port` polling
- `app/src/main/java/dev/omadesk/adb/ShizukuBridge.kt` — `ShizukuBridge` & `ShizukuBridgeProvider` (`dev.omadesk.shizuku`)
- `app/src/main/java/dev/omadesk/PairingService.kt` — event-driven heads-up `RemoteInput` pairing service
- `app/src/main/aidl/moe/shizuku/server/*.aidl` & `app/src/main/java/moe/shizuku/api/BinderContainer.java`

## Provisioning Flow

1. **Shizuku fast-path (`ShizukuBridge.ready`):** `ShizukuBridgeProvider` receives the server binder pushed from Shizuku / Shizuku-Next. `Adb.provision()` and `Adb.start()` prefer `ShizukuBridge` over Wireless ADB when authorized, completing setup in one tap with zero Wi-Fi/pairing requirement.
2. **Heads-up Wireless ADB (`PairingService`):** `Adb.watchPairingPort()` watches `_adb-tls-pairing._tcp` (ref-counted while onboarding/pairing UI is foregrounded). When the system pairing dialog opens, `Adb.onPairingFound` (verified via `isPortListening` and local address match) triggers `PairingService` to post a silent high-importance `RemoteInput` notification (`adb_pairing`). Submitting the 6-digit code runs `Adb.pair()` → `Adb.provision()` and opens `MainActivity` with `guide_ready = true`.
3. **Reconnect & Port Discovery:** `planPortCandidates()` tries live `service.adb.tls.port`, boot-scoped cached `Prefs.lastAdbPort` (`Prefs.lastAdbPortBoot == getBootCount()`), and TCP prop before falling back to `WirelessPortFinder`. Failures are classified by `classifyAdbError()` with `AdbBackoff` (`15s → 30s → 60s → 120s`).
4. **Android 17 (`SDK >= 37`):** Global keys (`adb_enabled`, `development_settings_enabled`, `adb_wifi_enabled`) may be redacted; `platformDebugSwitchState()` maps them to `DebugSwitchState.UNKNOWN` instead of falsely blocking setup. Local-network discovery requests `ACCESS_LOCAL_NETWORK` on SDK 37+ (`NEARBY_WIFI_DEVICES` on SDK 36).
5. **Restricted settings (Android 13+ sideloads):** `Adb.provisionOnIo` runs `cmd appops set dev.omadesk ACCESS_RESTRICTED_SETTINGS allow` (best-effort; unknown-op errors on older/OEM shells are ignored) before enabling `DeskService`, then verifies the service is still registered and actually bound. If it was blocked, `Adb.needsRestrictedSettings` makes the setup guide and Settings status point to **App info → ⋮ → Allow restricted settings**. Pure command/parsing helpers live in `AdbSupport.kt` and are covered by `AdbSupportTest`.

## Hard Invariant

- **Do not touch `moe.shizuku.*`:** Keep `app/src/main/aidl/moe/shizuku/server/{IRemoteProcess,IShizukuApplication,IShizukuService}.aidl` and `BinderContainer.java` package names, Parcelable contracts, and method signatures unmodified. Verify pure logic changes with `./gradlew :app:testDebugUnitTest` (`AdbSupportTest`).

## Termux ADB (separate from Omadesk's pairing)

- Termux can run its own `adb` (`pkg install android-tools`) and pair with this phone's **Wireless debugging** using keys stored in Termux's home (`~/.android`). It is independent of Omadesk's `Adb`/`PairingService` and of `omadesk_shell`: Termux's adb works even when Omadesk's helper is offline, and revoking Termux's key under *Developer options → Wireless debugging → Paired devices* does not affect Omadesk.
- Omadesk's only Termux-related permission is `com.termux.permission.RUN_COMMAND` (grant with `pm grant dev.omadesk com.termux.permission.RUN_COMMAND` from adb or the helper console `!`); do not conflate it with `WRITE_SECURE_SETTINGS` or Termux's own adb authorization.
