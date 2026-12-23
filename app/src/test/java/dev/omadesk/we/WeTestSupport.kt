package dev.omadesk.we

import org.junit.Assume.assumeNoException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun expectWeImport(block: () -> Unit): WeImportException = expectWeImport("expected WeImportException", block)

internal fun expectWeImport(message: String, block: () -> Unit): WeImportException {
    try {
        block()
    } catch (e: WeImportException) {
        return e
    }
    throw AssertionError(message)
}

internal fun createSymlinkOrSkip(link: File, target: File) {
    try {
        Files.createSymbolicLink(link.toPath(), target.toPath())
    } catch (e: Exception) {
        assumeNoException("symbolic links are not supported here", e)
    }
}

internal fun writeZip(file: File, entries: List<Pair<String, ByteArray>>, deflated: Boolean = true) {
    ZipOutputStream(FileOutputStream(file)).use { zout ->
        for ((name, data) in entries) {
            val e = ZipEntry(name)
            if (!deflated) {
                e.method = ZipEntry.STORED
                e.size = data.size.toLong()
                e.compressedSize = data.size.toLong()
                e.crc = CRC32().also { it.update(data) }.value
            }
            zout.putNextEntry(e)
            zout.write(data)
            zout.closeEntry()
        }
    }
}

internal data class RawZipEntry(
    val name: String,
    val data: ByteArray = ByteArray(0),
    val versionMadeBy: Int = 20,
    val externalAttrs: Long = 0L,
    val method: Int = 0,
    val compressedData: ByteArray? = null,
    val declaredUncompressed: Long? = null,
    val declaredCompressed: Long? = null,
    val crc: Long? = null,
)

internal fun rawDeflate(data: ByteArray): ByteArray {
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
    val out = ByteArrayOutputStream()
    try {
        deflater.setInput(data)
        deflater.finish()
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
    } finally {
        deflater.end()
    }
    return out.toByteArray()
}

internal fun writeRawZip(file: File, entries: List<RawZipEntry>) {
    val out = ByteArrayOutputStream()
    val central = ByteArrayOutputStream()
    for (e in entries) {
        val nameBytes = e.name.toByteArray(Charsets.UTF_8)
        val flags = if (nameBytes.any { (it.toInt() and 0xFF) >= 0x80 }) 0x0800 else 0
        val payload = e.compressedData ?: e.data
        val crc = e.crc ?: CRC32().also { it.update(e.data) }.value
        val comp = e.declaredCompressed ?: payload.size.toLong()
        val uncomp = e.declaredUncompressed ?: e.data.size.toLong()
        val localOffset = out.size().toLong()

        writeU32(out, 0x04034b50L)
        writeU16(out, 20)
        writeU16(out, flags)
        writeU16(out, e.method)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU32(out, crc)
        writeU32(out, comp)
        writeU32(out, uncomp)
        writeU16(out, nameBytes.size)
        writeU16(out, 0)
        out.write(nameBytes)
        out.write(payload)

        writeU32(central, 0x02014b50L)
        writeU16(central, e.versionMadeBy)
        writeU16(central, 20)
        writeU16(central, flags)
        writeU16(central, e.method)
        writeU16(central, 0)
        writeU16(central, 0)
        writeU32(central, crc)
        writeU32(central, comp)
        writeU32(central, uncomp)
        writeU16(central, nameBytes.size)
        writeU16(central, 0)
        writeU16(central, 0)
        writeU16(central, 0)
        writeU16(central, 0)
        writeU32(central, e.externalAttrs)
        writeU32(central, localOffset)
        central.write(nameBytes)
    }
    val cdOffset = out.size().toLong()
    val cd = central.toByteArray()
    out.write(cd)
    writeU32(out, 0x06054b50L)
    writeU16(out, 0)
    writeU16(out, 0)
    writeU16(out, entries.size)
    writeU16(out, entries.size)
    writeU32(out, cd.size.toLong())
    writeU32(out, cdOffset)
    writeU16(out, 0)
    file.parentFile?.mkdirs()
    file.writeBytes(out.toByteArray())
}

internal fun buildMpkg(
    entries: List<Pair<String, ByteArray>>,
    magic: ByteArray = "PKGM0014".toByteArray(Charsets.US_ASCII),
    magicLen: Long = magic.size.toLong(),
    declaredCount: Long = entries.size.toLong(),
): ByteArray {
    val nameBytes = entries.map { it.first.toByteArray(Charsets.UTF_8) }
    var dataStart = 4L + magicLen + 4L
    for (nb in nameBytes) dataStart += 4L + nb.size + 8L
    val out = ByteArrayOutputStream()
    writeU32(out, magicLen)
    out.write(magic)
    writeU32(out, declaredCount)
    var offset = 0L
    for ((idx, pair) in entries.withIndex()) {
        val nb = nameBytes[idx]
        writeU32(out, nb.size.toLong())
        out.write(nb)
        writeU32(out, offset)
        writeU32(out, pair.second.size.toLong())
        offset += pair.second.size
    }
    for ((_, data) in entries) out.write(data)
    return out.toByteArray()
}

internal fun writeU16(out: ByteArrayOutputStream, value: Int) {
    out.write(value and 0xFF)
    out.write((value ushr 8) and 0xFF)
}

internal fun writeU32(out: ByteArrayOutputStream, value: Long) {
    out.write((value and 0xFF).toInt())
    out.write(((value ushr 8) and 0xFF).toInt())
    out.write(((value ushr 16) and 0xFF).toInt())
    out.write(((value ushr 24) and 0xFF).toInt())
}
