package dev.omadesk.steam

import `in`.dragonbra.javasteam.depotdownloader.BaseCaseInsensitiveFileSystem
import okio.Path
import java.io.File
import java.io.IOException

/**
 * JavaSteam's DepotDownloader builds paths from manifest file names and normally writes through
 * a plain filesystem without canonical containment. This wrapper rejects any path that is not an
 * absolute path inside [rootDir] (after resolving symlinks and `..`), so a hostile or malformed
 * Workshop manifest cannot write outside the per-download staging directory.
 */
internal class ContainedFileSystem(rootDir: File) : BaseCaseInsensitiveFileSystem() {
    private val root: File = try {
        rootDir.canonicalFile
    } catch (t: Throwable) {
        throw IOException("invalid download root", t)
    }

    private fun checked(path: Path, operation: String): Path {
        val raw = path.toString()
        if (raw.isEmpty() || raw.indexOf('\u0000') >= 0) {
            throw IOException("unsafe download path in $operation")
        }
        val file = File(raw)
        if (!file.isAbsolute) throw IOException("relative download path in $operation")
        val canonical = try {
            file.canonicalFile
        } catch (t: Throwable) {
            throw IOException("invalid download path in $operation", t)
        }
        val rootText = root.path
        val prefix = if (rootText.endsWith(File.separator)) rootText else rootText + File.separator
        if (canonical != root && !canonical.path.startsWith(prefix)) {
            throw IOException("download path escapes staging directory in $operation")
        }
        return path
    }

    override fun onPathParameter(path: Path, functionName: String, parameterName: String): Path {
        checked(path, functionName)
        return super.onPathParameter(path, functionName, parameterName)
    }

    override fun toResolvedFile(path: Path): File {
        checked(path, "toResolvedFile")
        return super.toResolvedFile(path)
    }
}
