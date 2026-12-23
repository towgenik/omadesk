package dev.omadesk.wallpaper

/**
 * JNI bridge to the bundled clean-room Wallpaper Engine scene renderer in
 * `third_party/apolline-android` (MIT OR Apache-2.0, built from `third_party/apolline-scene`).
 *
 * All calls are thread-affine: create/frame/setPointer/destroy must run on the one thread that has
 * the OpenGL ES 3 context current. [EglSceneRenderer] owns that thread and serialises them.
 */
class ApollineNative private constructor() {
    companion object {
        init {
            System.loadLibrary("apolline_android")
        }

        /** Returns a native renderer handle or throws IllegalStateException with the reason. */
        @JvmStatic
        external fun create(projectDir: String, assetsDir: String): Long

        @JvmStatic
        external fun setPointer(handle: Long, x: Float, y: Float)

        /**
         * Draws one frame into the current framebuffer. Returns a non-negative bitmask: bit 0
         * means the renderer wants another frame (animated or easing the pointer); negative values
         * are errors.
         */
        @JvmStatic
        external fun frame(handle: Long, time: Float, delta: Float, width: Int, height: Int, contain: Boolean): Int

        @JvmStatic
        external fun destroy(handle: Long)
    }
}
