//! Minimal proof that apolline-scene can be driven from Android as a native library.
//!
//! Every function here is thread-affine: create, frame, pointer and destroy have to be
//! called on the one thread that has the EGL/GLES3 context current, and the GL context must
//! stay current (and alive) for the whole lifetime of the handle. Nothing locks or
//! marshals across threads; the Android host is expected to own one dedicated GL thread.
//!
//! The C ABI is the real surface; the `Java_dev_omadesk_wallpaper_ApollineNative_*`
//! exports are a thin JNI shim over it.

use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::sync::OnceLock;
use std::time::Instant;

use apolline_scene::render::Fit;
use apolline_scene::{Project, Renderer};

type EglGetProcAddress = unsafe extern "C" fn(*const c_char) -> *const c_void;

/// Process-wide handles for the GLES driver's entry points. Kept open for process lifetime.
struct GlProcs {
    egl_get_proc_address: Option<EglGetProcAddress>,
    gles: *mut c_void,
    _egl: *mut c_void,
}

// The handles and function pointer are immutable process-wide state.
unsafe impl Send for GlProcs {}
unsafe impl Sync for GlProcs {}

static PROCS: OnceLock<GlProcs> = OnceLock::new();

fn procs() -> &'static GlProcs {
    PROCS.get_or_init(|| unsafe {
        #[cfg(target_os = "android")]
        let (egl_name, gles_name) = (c"libEGL.so", c"libGLESv3.so");
        // Desktop names only to let the same source build and run on a Linux host.
        #[cfg(not(target_os = "android"))]
        let (egl_name, gles_name) = (c"libEGL.so.1", c"libGLESv2.so.2");

        let egl = libc::dlopen(egl_name.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
        let gles = libc::dlopen(gles_name.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
        let egl_get_proc_address = if egl.is_null() {
            None
        } else {
            let sym = libc::dlsym(egl, c"eglGetProcAddress".as_ptr());
            if sym.is_null() {
                None
            } else {
                Some(std::mem::transmute::<*mut c_void, EglGetProcAddress>(sym))
            }
        };
        GlProcs {
            egl_get_proc_address,
            gles,
            _egl: egl,
        }
    })
}

impl GlProcs {
    /// eglGetProcAddress first (extensions and, per EGL 1.4, core functions), then
    /// libGLESv3.so and the global namespace, which is where Android's dispatch stubs for
    /// core GLES entry points live.
    unsafe fn lookup(&self, name: &CStr) -> *const c_void {
        let mut ptr = match self.egl_get_proc_address {
            Some(get) => unsafe { get(name.as_ptr()) },
            None => std::ptr::null(),
        };
        if ptr.is_null() && !self.gles.is_null() {
            ptr = unsafe { libc::dlsym(self.gles, name.as_ptr()) } as *const c_void;
        }
        if ptr.is_null() {
            ptr = unsafe { libc::dlsym(libc::RTLD_DEFAULT, name.as_ptr()) } as *const c_void;
        }
        ptr
    }
}

/// Checks that this thread really has a GLES 3 context current before glow touches it:
/// `glow::Context::from_loader_function_cstr` panics on a missing/unknown GL_VERSION.
unsafe fn probe_gles3(procs: &GlProcs) -> Result<String, String> {
    if procs.gles.is_null() {
        return Err("could not dlopen libGLESv3.so".into());
    }
    let sym = unsafe { libc::dlsym(procs.gles, c"glGetString".as_ptr()) };
    if sym.is_null() {
        return Err("libGLESv3.so has no glGetString".into());
    }
    let get_string: unsafe extern "C" fn(u32) -> *const u8 =
        unsafe { std::mem::transmute(sym) };
    let version = unsafe { get_string(0x1F02) }; // GL_VERSION
    if version.is_null() {
        return Err(
            "no current GLES context on this thread (make the EGL context current first)".into(),
        );
    }
    let text = unsafe { CStr::from_ptr(version as *const c_char) }
        .to_string_lossy()
        .into_owned();
    if !text.starts_with("OpenGL ES 3") && !text.starts_with("OpenGL ES 3.") {
        return Err(format!(
            "apolline-scene needs an OpenGL ES 3 context, current context is {text:?}"
        ));
    }
    Ok(text)
}

/// What the Kotlin/Java side needs to know after a scene was created.
#[repr(C)]
#[derive(Clone, Copy, Debug)]
pub struct ApollineInfo {
    /// Scene's own pixel size, for aspect decisions.
    pub width: u32,
    pub height: u32,
    /// 1 when `apolline_frame` should keep being called (scripts, particles, timelines...).
    pub animated: u8,
    /// 1 when the scene reads the pointer; call `apolline_set_pointer` with real values.
    pub needs_pointer: u8,
    /// 1 when the scene reads time of day (the shim does not feed it yet).
    pub needs_daytime: u8,
    /// 1 when the scene reads the audio spectrum (the shim does not feed it yet).
    pub needs_audio: u8,
}

/// Opaque handle returned by `apolline_create`.
pub struct Host {
    gl: glow::Context,
    renderer: Renderer,
    pointer: [f32; 2],
    started: Instant,
    last_frame: Option<Instant>,
    gl_version: String,
}

fn copy_error(err: *mut c_char, err_len: usize, msg: &str) {
    if err.is_null() || err_len == 0 {
        return;
    }
    let bytes = msg.as_bytes();
    let n = bytes.len().min(err_len - 1);
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr() as *const c_char, err, n);
        *err.add(n) = 0;
    }
}

unsafe fn create_inner(
    project_dir: &str,
    assets_dir: Option<&str>,
    info: *mut ApollineInfo,
) -> Result<*mut Host, String> {
    let procs = procs();
    let gl_version = unsafe { probe_gles3(procs) }?;
    let gl = unsafe { glow::Context::from_loader_function_cstr(|name| procs.lookup(name)) };

    let assets = assets_dir.filter(|s| !s.is_empty()).map(Path::new);
    let project = Project::open(Path::new(project_dir), assets)
        .map_err(|e| format!("Project::open: {e}"))?;
    // prepare_pointed() allows pointer parallax and pointer-reading shaders, i.e. all
    // supported animated 2D scenes. It refuses anything unsupported before we touch GL.
    let prepared = project
        .prepare_pointed()
        .map_err(|e| format!("Project::prepare_pointed: {e}"))?;
    let mut renderer = unsafe { Renderer::new(&gl, &prepared.scene, &prepared.layers) }
        .map_err(|e| format!("Renderer::new: {e}"))?;
    if let Some(stage) = prepared.stage().map_err(|e| format!("Prepared::stage: {e}"))? {
        renderer.script(stage);
    }

    let needs = renderer.needs();
    let (width, height) = renderer.size();
    if !info.is_null() {
        unsafe {
            *info = ApollineInfo {
                width: width.max(0.0) as u32,
                height: height.max(0.0) as u32,
                animated: renderer.animated() as u8,
                needs_pointer: needs.pointer as u8,
                needs_daytime: needs.daytime as u8,
                needs_audio: needs.audio as u8,
            };
        }
    }
    let now = Instant::now();
    Ok(Box::into_raw(Box::new(Host {
        gl,
        renderer,
        pointer: [0.0; 2],
        started: now,
        last_frame: None,
        gl_version,
    })))
}

/// Creates a renderer from `project_dir` (a Wallpaper Engine scene project folder, or the
/// unpacked contents of a `scene.pkg`) and optional `assets_dir` (Wallpaper Engine's
/// `assets` folder), using the calling thread's current GLES3 context.
///
/// Returns null on failure and writes a NUL-terminated message into `err` (if non-null).
/// `info` may be null. On success the returned pointer must be freed with
/// `apolline_destroy` on the same thread.
///
/// # Safety
/// A GLES3 context must be current on this thread. Pointers must be valid.
#[no_mangle]
pub unsafe extern "C" fn apolline_create(
    project_dir: *const c_char,
    assets_dir: *const c_char,
    info: *mut ApollineInfo,
    err: *mut c_char,
    err_len: usize,
) -> *mut Host {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if project_dir.is_null() {
            return Err("project_dir is null".to_string());
        }
        let project_dir = unsafe { CStr::from_ptr(project_dir) }
            .to_str()
            .map_err(|_| "project_dir is not UTF-8".to_string())?;
        let assets_dir = if assets_dir.is_null() {
            None
        } else {
            let raw = unsafe { CStr::from_ptr(assets_dir) };
            if raw.to_bytes().is_empty() {
                None
            } else {
                Some(
                    raw.to_str()
                        .map_err(|_| "assets_dir is not UTF-8".to_string())?,
                )
            }
        };
        unsafe { create_inner(project_dir, assets_dir, info) }
    }));
    match result {
        Ok(Ok(host)) => host,
        Ok(Err(message)) => {
            copy_error(err, err_len, &message);
            std::ptr::null_mut()
        }
        Err(_) => {
            copy_error(err, err_len, "panic while creating the scene renderer");
            std::ptr::null_mut()
        }
    }
}

/// Sets the pointer position, -1..1 across the target with y up (the convention
/// `Renderer::follow` documents). Values are clamped; non-finite input is ignored.
///
/// # Safety
/// `host` must be a live pointer from `apolline_create`.
#[no_mangle]
pub unsafe extern "C" fn apolline_set_pointer(host: *mut Host, x: f32, y: f32) {
    let Some(host) = (unsafe { host.as_mut() }) else {
        return;
    };
    if x.is_finite() && y.is_finite() {
        host.pointer = [x.clamp(-1.0, 1.0), y.clamp(-1.0, 1.0)];
    }
}

/// Advances scripts/timelines/particles by `delta` seconds at scene time `time` seconds and
/// draws into the framebuffer currently bound on this thread (normally default framebuffer
/// 0) at `width` x `height` pixels. `contain != 0` letterboxes, otherwise covers/crops.
///
/// Returns a nonnegative bitmask: bit 0 (1) means the renderer wants another frame
/// (animated or still easing the pointer), 0 means the picture is static. Negative values
/// are errors (-1 bad arguments, -2 panic).
///
/// # Safety
/// `host` must be live, on its own thread, with the same GLES context current.
#[no_mangle]
pub unsafe extern "C" fn apolline_frame(
    host: *mut Host,
    time: f32,
    delta: f32,
    width: i32,
    height: i32,
    contain: u8,
) -> c_int {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(host) = (unsafe { host.as_mut() }) else {
            return Err(-1);
        };
        if !(1..=16384).contains(&width) || !(1..=16384).contains(&height) {
            return Err(-1);
        }
        let time = if time.is_finite() { time.max(0.0) } else { 0.0 };
        let delta = if delta.is_finite() {
            delta.clamp(0.0, 0.25)
        } else {
            0.0
        };
        let w = width as u32;
        let h = height as u32;
        let fit = if contain != 0 { Fit::Contain } else { Fit::Cover };
        // `follow` returns whether the picture moved; keep it so a static scene only
        // redraws while the pointer/easing is still moving.
        let moved = host.renderer.follow(host.pointer, delta);
        let animated = host.renderer.animated();
        unsafe {
            host.renderer.animate(&host.gl, time, delta);
            host.renderer.draw_timed(&host.gl, (w, h), fit, time, delta);
        }
        host.last_frame = Some(Instant::now());
        Ok(if moved || animated { 1 } else { 0 })
    }));
    match result {
        Ok(Ok(mask)) => mask as c_int,
        Ok(Err(code)) => code as c_int,
        Err(_) => -2,
    }
}

/// Releases GPU objects (shaders, textures, buffers, FBOs) and the QuickJS runtime.
/// Call before the EGL context is destroyed or the thread ends.
///
/// # Safety
/// `host` must come from `apolline_create` and not be used afterwards; the same GL
/// context has to be current on this thread.
#[no_mangle]
pub unsafe extern "C" fn apolline_destroy(host: *mut Host) {
    if host.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        let host = Box::from_raw(host);
        let Host { gl, renderer, .. } = *host;
        renderer.delete(&gl);
    }));
}

/// Elapsed wall-clock seconds since creation, for hosts that prefer not to keep their own
/// monotonic clock. Not required: `apolline_frame` takes the time from the caller.
///
/// # Safety
/// `host` must be a live pointer from `apolline_create`.
#[no_mangle]
pub unsafe extern "C" fn apolline_elapsed(host: *const Host) -> f32 {
    match unsafe { host.as_ref() } {
        Some(host) => host.started.elapsed().as_secs_f32(),
        None => 0.0,
    }
}

/// The GL_VERSION string seen when the renderer was created. The pointer is owned by the
/// handle and valid until it is destroyed. Mostly for logs/diagnostics.
///
/// # Safety
/// `host` must be a live pointer from `apolline_create`.
#[no_mangle]
pub unsafe extern "C" fn apolline_gl_version(host: *const Host) -> *const c_char {
    static FALLBACK: &CStr = c"";
    match unsafe { host.as_ref() } {
        Some(host) => host.gl_version.as_ptr() as *const c_char,
        None => FALLBACK.as_ptr(),
    }
    .cast()
}

// ---------------------------------------------------------------------------------------
// Thin JNI shim: package dev.omadesk.wallpaper, class ApollineNative.
//
//   public final class ApollineNative {
//       static { System.loadLibrary("apolline_android"); }
//       public static native long create(String projectDir, String assetsDir);
//       public static native void setPointer(long handle, float x, float y);
//       public static native int frame(long handle, float time, float delta,
//                                      int width, int height, boolean contain);
//       public static native void destroy(long handle);
//   }
//
// create() throws java/lang/IllegalStateException with the C ABI error text on failure and
// returns 0. Call all four from the GL thread that owns the EGL context.
// ---------------------------------------------------------------------------------------

mod jni_exports {
    use super::*;
    use jni::objects::{JClass, JObject, JString};
    use jni::sys::{jboolean, jfloat, jint, jlong};
    use jni::JNIEnv;

    fn cstring(value: String) -> Option<CString> {
        CString::new(value).ok()
    }

    fn java_string(env: &mut JNIEnv, value: &JString) -> Option<String> {
        let object: &JObject = value.as_ref();
        if object.is_null() {
            return None;
        }
        env.get_string(value).ok().map(Into::into)
    }

    #[no_mangle]
    pub extern "system" fn Java_dev_omadesk_wallpaper_ApollineNative_create(
        mut env: JNIEnv,
        _class: JClass,
        project_dir: JString,
        assets_dir: JString,
    ) -> jlong {
        let Some(project_dir) = java_string(&mut env, &project_dir) else {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                "projectDir is null or not valid Java string",
            );
            return 0;
        };
        let assets_dir = java_string(&mut env, &assets_dir).unwrap_or_default();
        let Some(dir) = cstring(project_dir) else {
            let _ = env.throw_new("java/lang/IllegalStateException", "projectDir contains NUL");
            return 0;
        };
        let Some(assets) = cstring(assets_dir) else {
            let _ = env.throw_new("java/lang/IllegalStateException", "assetsDir contains NUL");
            return 0;
        };
        let mut info = ApollineInfo {
            width: 0,
            height: 0,
            animated: 0,
            needs_pointer: 0,
            needs_daytime: 0,
            needs_audio: 0,
        };
        let mut err = [0 as c_char; 512];
        let host = unsafe {
            apolline_create(
                dir.as_ptr(),
                assets.as_ptr(),
                &mut info,
                err.as_mut_ptr(),
                err.len(),
            )
        };
        if host.is_null() {
            let message = unsafe { CStr::from_ptr(err.as_ptr()) }
                .to_string_lossy()
                .into_owned();
            let _ = env.throw_new("java/lang/IllegalStateException", message);
            return 0;
        }
        host as jlong
    }

    #[no_mangle]
    pub extern "system" fn Java_dev_omadesk_wallpaper_ApollineNative_setPointer(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
        x: jfloat,
        y: jfloat,
    ) {
        unsafe { apolline_set_pointer(handle as *mut Host, x, y) };
    }

    #[no_mangle]
    pub extern "system" fn Java_dev_omadesk_wallpaper_ApollineNative_frame(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
        time: jfloat,
        delta: jfloat,
        width: jint,
        height: jint,
        contain: jboolean,
    ) -> jint {
        unsafe {
            apolline_frame(
                handle as *mut Host,
                time,
                delta,
                width,
                height,
                if contain != 0 { 1 } else { 0 },
            ) as jint
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_dev_omadesk_wallpaper_ApollineNative_destroy(
        _env: JNIEnv,
        _class: JClass,
        handle: jlong,
    ) {
        unsafe { apolline_destroy(handle as *mut Host) };
    }
}
