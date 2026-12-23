# Third-party notices

Omadesk bundles the following third-party components:

## apolline-scene

- Source: `third_party/apolline-scene` (from https://github.com/Pisosenie/apolline-scene, v0.2.0)
- License: MIT OR Apache-2.0 (see `third_party/apolline-scene/LICENSE-MIT` and `LICENSE-APACHE`)
- Use: native Wallpaper Engine scene renderer compiled into `libapolline_android.so` together with
  Omadesk's JNI wrapper in `third_party/apolline-android`.

The bundled native library statically links Rust crates used by apolline-scene, including
`glow`, `image`, `rquickjs`/QuickJS, `ab_glyph`, `lz4_flex`, `serde`, `serde_json` and their
transitive dependencies. Their license texts and copyright notices are available from their
respective crates (see `third_party/apolline-scene/Cargo.lock` for the exact versions).

No Wallpaper Engine application files, shared `assets` or Workshop content are included in the
repository or APK. Users import their own locally owned copies.

## @noble crypto (Remote Play browser client)

- Source: `@noble/curves` 2.5.2, `@noble/ciphers` 2.5.0, `@noble/hashes` 2.5.1 (https://github.com/paulmillr/noble-curves,
  https://github.com/paulmillr/noble-ciphers, https://github.com/paulmillr/noble-hashes)
- License: MIT (see `app/src/main/assets/remote/vendor/LICENSE.txt`, also bundled in the APK)
- Use: pure-JavaScript P-256 ECDH, HKDF-SHA256, SHA-256 and AES-256-GCM bundled into
  `app/src/main/assets/remote/vendor.js`, served locally by the Remote Play host so the browser
  controller also works on plain-HTTP LAN origins where WebCrypto is unavailable. No CDN or
  external script is loaded.

The full generated notice/license bundle for the statically linked Rust crates and the JVM
libraries (JavaSteam, ZXing, Ktor client/server, OkHttp, kotlinx, etc.) is bundled in
`app/src/main/assets/third_party_notices.txt`.
