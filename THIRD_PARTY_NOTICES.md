# Third-party notices

Omadesk bundles the following third-party component:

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

The full generated notice/license bundle for the statically linked Rust crates and the JVM
libraries (JavaSteam, ZXing, Ktor, OkHttp, kotlinx, etc.) is bundled in
`app/src/main/assets/third_party_notices.txt`.
