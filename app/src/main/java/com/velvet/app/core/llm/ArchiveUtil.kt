package com.velvet.app.core.llm

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File

object ArchiveUtil {
    /**
     * Unpacks a .tar.bz2 into [dest], flattening the archive's single top-level folder.
     * Writes dest/.complete when done so half-unpacked folders are never used.
     */
    fun extractTarBz2(archive: File, dest: File) {
        dest.deleteRecursively()
        dest.mkdirs()
        val root = dest.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(1 shl 16))).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty()) continue
                val out = File(dest, rel).canonicalFile
                require(out.path.startsWith(root.path)) { "Bad archive entry ${e.name}" }
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { tar.copyTo(it) }
            }
        }
        File(dest, ".complete").writeText("ok")
    }
}
