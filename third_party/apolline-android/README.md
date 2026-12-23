# apolline-android

Minimal C ABI + JNI wrapper that lets Omadesk drive the clean-room Wallpaper Engine scene
renderer [`apolline-scene`](../apolline-scene) from Android's OpenGL ES 3 context.

`src/lib.rs` is Omadesk's own wrapper (MIT OR Apache-2.0). It exposes
`dev.omadesk.wallpaper.ApollineNative.create/frame/setPointer/destroy` and keeps all calls
thread-affine; `EglSceneRenderer.kt` owns the EGL context thread.

Rebuild the libraries committed in `app/src/main/jniLibs/` with:

```bash
scripts/build-apolline-android.sh all
```

The build needs Rust with the Android targets, NDK r27+, libclang and (first time) crates.io access.
`rquickjs-sys` generates Android bindings during the build.
