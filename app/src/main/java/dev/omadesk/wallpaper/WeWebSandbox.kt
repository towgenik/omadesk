package dev.omadesk.wallpaper

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Serves a Wallpaper Engine web project from an in-memory virtual origin.
 *
 * The WebView is pointed at `https://<token>.omadesk-we.local/<entry>`. Every resource request is
 * intercepted on the WebView's IO thread and answered from [rootDir] only; WebView network loads are
 * also disabled in the host. The random per-session token in the hostname gives each wallpaper its
 * own browser origin (isolating localStorage/IndexedDB/CacheStorage), and the path checks keep one
 * project from addressing files outside its folder. Paths are decoded segment-by-segment (never
 * wholesale), traversal and NUL/backslash tricks are rejected, and the canonical target must stay
 * inside the canonical root (so symlinks cannot escape either). The entry HTML gets a CSP +
 * media-mute + property-listener shim injected into `<head>` before any page script runs; every
 * response also carries the CSP header and only the entry document may load as a main frame.
 */
class WeWebSession(
    rootDir: File,
    entryFilePath: String,
    val token: String,
) {
    val root: File
    val entryRel: String
    val entryFile: File
    val host: String = "$token.$HOST_SUFFIX"
    val origin: String = "https://$host"
    val entryUrl: String

    init {
        val rootCanon = try {
            rootDir.canonicalFile
        } catch (t: Throwable) {
            throw IllegalArgumentException("invalid web root", t)
        }
        if (!rootCanon.isDirectory) throw IllegalArgumentException("web root is not a directory")
        val rel = normalizeRel(entryFilePath) ?: throw IllegalArgumentException("unsafe web entry path")
        val candidate = try {
            File(rootCanon, rel).canonicalFile
        } catch (t: Throwable) {
            throw IllegalArgumentException("invalid web entry", t)
        }
        if (!inside(rootCanon, candidate) || !candidate.isFile) {
            throw IllegalArgumentException("web entry outside root or missing")
        }
        root = rootCanon
        entryRel = rel
        entryFile = candidate
        entryUrl = "$origin/${encodeRel(rel)}"
    }

    fun isEntryUrl(url: String?): Boolean {
        if (url == null) return false
        return url.substringBefore('#') == entryUrl
    }

    /** Called by WebViewClient.shouldInterceptRequest (background IO thread). Never throws. */
    fun intercept(request: WebResourceRequest?): WebResourceResponse {
        if (request == null) return blocked(403, "Forbidden")
        val method = request.method ?: ""
        val url = request.url?.toString()
        // Only the declared entry document may be loaded as the top-level page. History/reload
        // tricks cannot navigate to another HTML file inside the project (or any other origin).
        if (request.isForMainFrame && !isEntryUrl(url)) return blocked(403, "Forbidden")
        return try {
            respond(method, url)
        } catch (_: Throwable) {
            blocked(403, "Forbidden")
        }
    }

    private fun respond(method: String, urlString: String?): WebResourceResponse {
        if (method != "GET" && method != "HEAD") return blocked(405, "Method Not Allowed")
        if (urlString == null) return blocked(403, "Forbidden")
        val uri = try {
            Uri.parse(urlString)
        } catch (_: Throwable) {
            return blocked(403, "Forbidden")
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return blocked(403, "Forbidden")
        if (!host.equals(uri.host, ignoreCase = true)) return blocked(403, "Forbidden")
        if (uri.port != -1 && uri.port != 443) return blocked(403, "Forbidden")
        val rawPath = uri.encodedPath ?: return blocked(403, "Forbidden")
        if (!rawPath.startsWith("/")) return blocked(403, "Forbidden")
        val encodedRel = rawPath.substring(1)
        if (encodedRel.length > 4096) return blocked(403, "Forbidden")
        if (encodedRel.contains('\\') || encodedRel.contains('\u0000')) return blocked(403, "Forbidden")

        val segments = ArrayList<String>()
        if (encodedRel.isNotEmpty()) {
            for (rawSeg in encodedRel.split('/')) {
                if (rawSeg.isEmpty()) continue
                // Decode one path segment at a time so %2f/%5c cannot smuggle a separator or "..".
                val decoded = try {
                    Uri.decode(rawSeg)
                } catch (_: Throwable) {
                    return blocked(403, "Forbidden")
                }
                if (decoded.isEmpty()) continue
                if (decoded == "." || decoded == "..") return blocked(403, "Forbidden")
                if (decoded.contains('/') || decoded.contains('\\') || decoded.indexOf('\u0000') >= 0) {
                    return blocked(403, "Forbidden")
                }
                var control = false
                for (ch in decoded) if (ch.code < 0x20 || ch.code == 0x7f) { control = true; break }
                if (control) return blocked(403, "Forbidden")
                segments.add(decoded)
            }
        }

        var target = if (segments.isEmpty()) root else File(root, segments.joinToString("/"))
        val canonical = try {
            target.canonicalFile
        } catch (_: Throwable) {
            return blocked(403, "Forbidden")
        }
        if (!inside(root, canonical)) return blocked(403, "Forbidden")
        target = if (canonical.isDirectory) File(canonical, "index.html") else canonical
        val file = try {
            target.canonicalFile
        } catch (_: Throwable) {
            return blocked(403, "Forbidden")
        }
        if (!inside(root, file) || !file.isFile) return blocked(404, "Not Found")

        val mime = mimeOf(file.name)
        val isEntryHtml = file == entryFile && mime == "text/html"
        val headers = HashMap<String, String>()
        headers["Cache-Control"] = "no-store"
        headers["X-Content-Type-Options"] = "nosniff"
        headers["Content-Security-Policy"] = CSP

        if (isEntryHtml) {
            val len = file.length()
            if (len <= 0L || len > MAX_HTML_BYTES) return blocked(413, "Payload Too Large")
            val raw = try {
                readBounded(file, MAX_HTML_BYTES.toInt()) ?: return blocked(413, "Payload Too Large")
            } catch (_: Throwable) {
                return blocked(404, "Not Found")
            }
            val sanitized = stripFrames(String(raw, Charsets.UTF_8))
            val rewritten = injectShim(sanitized).toByteArray(Charsets.UTF_8)
            val body: InputStream = if (method == "HEAD") ByteArrayInputStream(ByteArray(0)) else ByteArrayInputStream(rewritten)
            return WebResourceResponse(mime, "utf-8", 200, "OK", headers, body)
        }

        val stream: InputStream = if (method == "HEAD") {
            ByteArrayInputStream(ByteArray(0))
        } else {
            try {
                FileInputStream(file)
            } catch (_: Throwable) {
                return blocked(404, "Not Found")
            }
        }
        val encoding = if (isTextMime(mime)) "utf-8" else null
        return WebResourceResponse(mime, encoding, 200, "OK", headers, stream)
    }

    companion object {
        const val HOST_SUFFIX = "omadesk-we.local"
        private const val MAX_HTML_BYTES = 4 * 1024 * 1024

        const val CSP = "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob:; " +
            "connect-src 'none'; frame-src 'none'; child-src 'none'; object-src 'none'; base-uri 'none'; " +
            "form-action 'none'; media-src 'self' data: blob:; img-src 'self' data: blob:; " +
            "script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; " +
            "style-src 'self' 'unsafe-inline' blob:; worker-src 'none'"

        private const val SHIM = "<meta http-equiv=\"Content-Security-Policy\" content=\"$CSP\">" +
            "<script>(function(){" +
            "if(window.__omadeskGuardInstalled)return;window.__omadeskGuardInstalled=true;" +
            "try{var BL={IFRAME:1,FRAME:1,FRAMESET:1,OBJECT:1,EMBED:1};" +
            "var ce=Document.prototype.createElement;if(ce){Document.prototype.createElement=function(t){if(BL[String(t).toUpperCase()])throw new Error('blocked');return ce.apply(this,arguments);};}" +
            "var cen=Document.prototype.createElementNS;if(cen){Document.prototype.createElementNS=function(n,t){if(BL[String(t).toUpperCase()])throw new Error('blocked');return cen.apply(this,arguments);};}" +
            "var re=/<\\/?(?:iframe|frame|frameset|object|embed)\\b[^>]*>/gi;" +
            "var clean=function(s){s=String(s);return re.test(s)?s.replace(re,''):s;};" +
            "var ih=Object.getOwnPropertyDescriptor(Element.prototype,'innerHTML');" +
            "if(ih&&ih.set){Object.defineProperty(Element.prototype,'innerHTML',{configurable:true,get:ih.get,set:function(v){return ih.set.call(this,clean(v));}});}" +
            "var iah=Element.prototype.insertAdjacentHTML;if(iah){Element.prototype.insertAdjacentHTML=function(p,h){return iah.call(this,p,clean(h));};}" +
            "var dw=Document.prototype.write;if(dw){Document.prototype.write=function(){var a=[];for(var i=0;i<arguments.length;i++)a.push(clean(arguments[i]));return dw.apply(this,a);};}" +
            "var dwl=Document.prototype.writeln;if(dwl){Document.prototype.writeln=function(){var a=[];for(var i=0;i<arguments.length;i++)a.push(clean(arguments[i]));return dwl.apply(this,a);};}" +
            "var rcf=window.Range&&Range.prototype&&Range.prototype.createContextualFragment;if(rcf){Range.prototype.createContextualFragment=function(h){return rcf.call(this,clean(h));};}" +
            "}catch(e){}" +
            "try{var p=window.HTMLMediaElement&&HTMLMediaElement.prototype;" +
            "if(p&&!p.__omadeskMute){var op=p.play;" +
            "if(typeof op==='function'){p.play=function(){try{this.muted=true;this.volume=0;" +
            "if(this.setAttribute){this.setAttribute('muted','');}}catch(e){}return op.apply(this,arguments);};}" +
            "p.__omadeskMute=true;}" +
            "var me=function(e){var t=e&&e.target;if(t&&typeof t.muted!=='undefined'){" +
            "try{t.muted=true;t.volume=0;}catch(x){}}};" +
            "document.addEventListener('play',me,true);document.addEventListener('playing',me,true);}catch(e){}" +
            "try{window.open=function(){return null;};}catch(e){}" +
            "try{window.RTCPeerConnection=undefined;window.webkitRTCPeerConnection=undefined;}catch(e){}" +
            "try{var AC=window.AudioContext||window.webkitAudioContext;" +
            "if(AC&&!AC.__omadeskWrapped){" +
            "try{var ap=AC.prototype;if(ap){ap.resume=function(){return Promise.resolve();};" +
            "ap.__omadeskResume=true;}}catch(e){}" +
            "var W=function(){var ctx;try{ctx=Reflect.construct(AC,arguments);}catch(e){ctx=new AC();}" +
            "try{ctx.suspend();}catch(e){}try{ctx.resume=function(){return Promise.resolve();};}catch(e){}return ctx;};" +
            "try{W.prototype=AC.prototype;Object.setPrototypeOf(W,AC);}catch(e){}" +
            "W.__omadeskWrapped=true;" +
            "try{window.AudioContext=W;}catch(e){}try{window.webkitAudioContext=W;}catch(e){}}}" +
            "catch(e){}" +
            "try{var lu=null,lg=null,lp=null;" +
            "var call=function(n,a){var l=window.wallpaperPropertyListener;" +
            "if(l&&typeof l[n]==='function'){try{l[n](a);}catch(e){}}};" +
            "var replay=function(){if(lu!==null)call('applyUserProperties',lu);" +
            "if(lg!==null)call('applyGeneralProperties',lg);if(lp!==null)call('setPaused',lp);};" +
            "window.__omadeskUser=function(p){lu=p;call('applyUserProperties',p);};" +
            "window.__omadeskGeneral=function(p){lg=p;call('applyGeneralProperties',p);};" +
            "window.__omadeskPaused=function(b){lp=!!b;call('setPaused',!!b);};" +
            "var cur=window.wallpaperPropertyListener;" +
            "Object.defineProperty(window,'wallpaperPropertyListener',{configurable:true,enumerable:true," +
            "get:function(){return cur;},set:function(v){cur=v;if(v){setTimeout(replay,0);}}});" +
            "}catch(e){}})();</script>"

        fun injectShim(html: String): String = SHIM + html

        private val FRAME_TAGS = Regex("(?is)<\\s*/?\\s*(?:iframe|frame|frameset|object|embed)\\b[^>]*>")

        /** Removes nested-browsing-context/plugin tags from the entry HTML before it reaches WebView. */
        fun stripFrames(html: String): String = FRAME_TAGS.replace(html, "")

        /** The guard script injected at document start into every WebView frame (androidx.webkit). */
        fun guardScript(): String = SHIM.substringAfter("<script>").substringBeforeLast("</script>")

        fun normalizeRel(raw: String): String? {
            if (raw.isEmpty() || raw.length > 1024) return null
            if (raw.contains('\u0000') || raw.contains('\\')) return null
            val sanitized = raw.replace('\\', '/')
            val parts = ArrayList<String>()
            for (seg in sanitized.split('/')) {
                if (seg.isEmpty() || seg == ".") continue
                if (seg == "..") return null
                for (ch in seg) if (ch.code < 0x20 || ch.code == 0x7f) return null
                parts.add(seg)
            }
            if (parts.isEmpty()) return null
            return parts.joinToString("/")
        }

        fun encodeRel(rel: String): String = rel.split('/').joinToString("/") { Uri.encode(it, "-_.~") }

        fun relOf(root: File, file: File): String? {
            return try {
                val rc = root.canonicalFile
                val fc = file.canonicalFile
                if (!inside(rc, fc) || rc == fc) return null
                val r = rc.toPath().relativize(fc.toPath()).toString()
                normalizeRel(r)
            } catch (_: Throwable) {
                null
            }
        }

        private fun inside(root: File, file: File): Boolean {
            if (file == root) return true
            val rootPath = root.path
            val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
            return file.path.startsWith(prefix)
        }

        private fun readBounded(file: File, max: Int): ByteArray? {
            val len = file.length()
            if (len < 0L || len > max.toLong()) return null
            val out = ByteArray(len.toInt())
            FileInputStream(file).use { input ->
                var off = 0
                while (off < out.size) {
                    val n = input.read(out, off, out.size - off)
                    if (n < 0) break
                    if (n == 0) continue
                    off += n
                }
                if (off != out.size) return null
            }
            return out
        }

        private fun blocked(status: Int, reason: String): WebResourceResponse {
            val headers = HashMap<String, String>()
            headers["Cache-Control"] = "no-store"
            headers["X-Content-Type-Options"] = "nosniff"
            headers["Content-Security-Policy"] = CSP
            return WebResourceResponse(
                "text/plain", "utf-8", status, reason, headers, ByteArrayInputStream(ByteArray(0)),
            )
        }

        fun blockedResponse(): WebResourceResponse = blocked(403, "Forbidden")

        private fun isTextMime(mime: String): Boolean =
            mime.startsWith("text/") || mime == "application/javascript" || mime == "application/json" ||
                mime == "application/xml" || mime == "image/svg+xml"

        fun mimeOf(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                "html", "htm" -> "text/html"
                "css" -> "text/css"
                "js", "mjs" -> "application/javascript"
                "json" -> "application/json"
                "map" -> "application/json"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "svg" -> "image/svg+xml"
                "ico" -> "image/x-icon"
                "bmp" -> "image/bmp"
                "avif" -> "image/avif"
                "woff2" -> "font/woff2"
                "woff" -> "font/woff"
                "ttf" -> "font/ttf"
                "otf" -> "font/otf"
                "eot" -> "application/vnd.ms-fontobject"
                "mp3" -> "audio/mpeg"
                "ogg", "oga" -> "audio/ogg"
                "wav" -> "audio/wav"
                "m4a" -> "audio/mp4"
                "flac" -> "audio/flac"
                "mp4", "m4v" -> "video/mp4"
                "webm" -> "video/webm"
                "ogv" -> "video/ogg"
                "mov" -> "video/quicktime"
                "wasm" -> "application/wasm"
                "txt", "glsl", "frag", "vert" -> "text/plain"
                "xml" -> "application/xml"
                else -> "application/octet-stream"
            }
        }
    }
}

/**
 * Reads the defaults out of a Wallpaper Engine `project.json` (`general.properties`) and turns
 * them into the `{ key: { value: ... } }` map Web wallpapers receive via
 * `wallpaperPropertyListener.applyUserProperties`. The file is untrusted: bounded at 1 MiB and
 * every failure degrades to an empty map rather than throwing.
 */
object WeWebProject {
    private const val MAX_PROJECT_JSON = 1024 * 1024

    fun userPropertiesJson(rootDir: File): String {
        return try {
            val file = File(rootDir, "project.json")
            if (!file.isFile) {
                "{}"
            } else {
                val len = file.length()
                if (len <= 0L || len > MAX_PROJECT_JSON.toLong()) {
                    "{}"
                } else {
                    val bytes = ByteArray(len.toInt())
                    var complete = true
                    FileInputStream(file).use { input ->
                        var off = 0
                        while (off < bytes.size) {
                            val n = input.read(bytes, off, bytes.size - off)
                            if (n < 0) break
                            if (n == 0) continue
                            off += n
                        }
                        if (off != bytes.size) complete = false
                    }
                    if (!complete) {
                        "{}"
                    } else {
                        val root = JSONObject(String(bytes, Charsets.UTF_8))
                        val general = root.optJSONObject("general")
                        val props = general?.optJSONObject("properties") ?: return "{}"
                        val keys = props.keys().asSequence().toList().sortedWith(
                            compareBy<String> { key ->
                                val obj = props.optJSONObject(key)
                                obj?.optInt("order", Int.MAX_VALUE) ?: Int.MAX_VALUE
                            }.thenBy { it },
                        )
                        val out = JSONObject()
                        for (key in keys) {
                            val raw = props.opt(key)
                            val value: Any = if (raw is JSONObject) {
                                val type = raw.optString("type", "").trim().lowercase(Locale.ROOT)
                                val v = if (raw.has("value")) raw.opt("value") else raw.opt("default")
                                convert(type, v)
                            } else {
                                convert("", raw)
                            }
                            out.put(key, JSONObject().put("value", value))
                        }
                        out.toString()
                    }
                }
            }
        } catch (_: Throwable) {
            "{}"
        }
    }

    private fun convert(type: String, raw: Any?): Any {
        if (raw == null || raw == JSONObject.NULL) {
            return when (type) {
                "color" -> JSONArray().put(0.0).put(0.0).put(0.0)
                "bool", "boolean" -> false
                "slider", "number", "range" -> 0.0
                "text", "combo", "textinput", "scenetext", "label" -> ""
                else -> JSONObject.NULL
            }
        }
        return when (type) {
            "color" -> parseColor(raw)
            "bool", "boolean" -> toBool(raw)
            "slider", "number", "range" -> toNumber(raw)
            "text", "combo", "textinput", "scenetext", "label" -> raw.toString()
            else -> when (raw) {
                is Boolean, is Number, is String, is JSONArray, is JSONObject -> raw
                else -> raw.toString()
            }
        }
    }

    private fun toBool(raw: Any): Boolean = when (raw) {
        is Boolean -> raw
        is Number -> raw.toDouble() != 0.0
        is String -> {
            val s = raw.trim().lowercase(Locale.ROOT)
            s == "true" || s == "1" || s == "yes" || s == "on"
        }
        else -> false
    }

    private fun toNumber(raw: Any): Any = when (raw) {
        is Number -> raw
        is Boolean -> if (raw) 1.0 else 0.0
        is String -> raw.trim().toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    private fun parseColor(raw: Any): Any {
        if (raw is JSONArray) return raw
        if (raw is Number) return JSONArray().put(raw.toDouble()).put(raw.toDouble()).put(raw.toDouble())
        if (raw is String) {
            val parts = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (parts.size == 3 || parts.size == 4) {
                val nums = ArrayList<Double>(parts.size)
                var ok = true
                for (p in parts) {
                    val d = p.toDoubleOrNull()
                    if (d == null) { ok = false; break }
                    nums.add(d)
                }
                if (ok) {
                    val arr = JSONArray()
                    for (n in nums) arr.put(n)
                    return arr
                }
            }
        }
        return JSONArray().put(0.0).put(0.0).put(0.0)
    }
}
