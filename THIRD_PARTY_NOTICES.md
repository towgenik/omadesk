# Third-party notices

Omadesk bundles the following third-party components:

## @noble crypto (Remote Play browser client)

- Source: `@noble/curves` 2.5.2, `@noble/ciphers` 2.5.0, `@noble/hashes` 2.5.1 (https://github.com/paulmillr/noble-curves,
  https://github.com/paulmillr/noble-ciphers, https://github.com/paulmillr/noble-hashes)
- License: MIT (see `app/src/main/assets/remote/vendor/LICENSE.txt`, also bundled in the APK)
- Use: pure-JavaScript P-256 ECDH, HKDF-SHA256, SHA-256 and AES-256-GCM bundled into
  `app/src/main/assets/remote/vendor.js`, served locally by the Remote Play host so the browser
  controller also works on plain-HTTP LAN origins where WebCrypto is unavailable. No CDN or
  external script is loaded.

The notice/license bundle for the bundled JVM libraries (JavaSteam, ZXing, Ktor client/server,
OkHttp, kotlinx, protobuf, zstd-jni, Bouncy Castle, etc.) is bundled in
`app/src/main/assets/third_party_notices.txt`. No native Wallpaper Engine scene renderer,
WebView wallpaper host or Wallpaper Engine assets are bundled.
