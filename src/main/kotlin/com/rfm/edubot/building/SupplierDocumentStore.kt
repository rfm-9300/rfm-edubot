package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import org.bson.types.ObjectId
import java.nio.file.Files
import java.nio.file.Path

/** What a supplier's file can be. The server tells them apart by their first bytes and never trusts the name or type the browser sends. */
enum class DocumentFileType(val extension: String, val contentType: String) {
    PDF("pdf", "application/pdf"),
    JPEG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    ;

    companion object {
        private val PDF_MARK = "%PDF-".toByteArray(Charsets.US_ASCII)
        private val PNG_MARK = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /** What [bytes] is, or null when it is none of these. A PDF may have a few stray bytes before its mark. */
        fun of(bytes: ByteArray): DocumentFileType? = when {
            bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> JPEG
            bytes.size >= PNG_MARK.size && PNG_MARK.indices.all { bytes[it] == PNG_MARK[it] } -> PNG
            indexOf(bytes, PDF_MARK, limit = 1024) >= 0 -> PDF
            else -> null
        }

        private fun indexOf(bytes: ByteArray, mark: ByteArray, limit: Int): Int {
            val last = minOf(bytes.size, limit + mark.size) - mark.size
            for (start in 0..last) {
                if (mark.indices.all { bytes[start + it] == mark[it] }) return start
            }
            return -1
        }
    }
}

/**
 * Supplier documents on disk, beside the project photos on the PDF volume: `<root>/<slug>/suppliers/<supplierId>/`.
 * Each upload gets a name of its own, so replacing a document's file writes the new one before the old one goes.
 */
class SupplierDocumentStore(private val root: () -> String) {
    fun write(slug: String, supplierId: ObjectId, bytes: ByteArray, type: DocumentFileType, uploadedName: String?): DocumentFile {
        val dir = supplierDir(slug, supplierId)
        Files.createDirectories(dir)
        val path = dir.resolve("${ObjectId().toHexString()}.${type.extension}")
        Files.write(path, bytes)
        return DocumentFile(path.toString(), displayName(uploadedName, type), type.contentType, bytes.size.toLong())
    }

    fun read(file: DocumentFile): ByteArray? = Path.of(file.path).takeIf { Files.isRegularFile(it) }?.let(Files::readAllBytes)

    fun delete(file: DocumentFile?) {
        if (file == null || file.path.isBlank()) return
        runCatching { Files.deleteIfExists(Path.of(file.path)) }
    }

    private fun supplierDir(slug: String, supplierId: ObjectId): Path = Path.of(root(), slug, "suppliers", supplierId.toHexString())

    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        private const val MAX_NAME = 120

        /**
         * The name the dashboard shows and the download carries: what the person called the file, without any folder,
         * control character or quote, cut to [MAX_NAME] characters; or `document.<ext>` when it had none.
         */
        fun displayName(uploaded: String?, type: DocumentFileType): String {
            val base = uploaded.orEmpty().substringAfterLast('/').substringAfterLast('\\')
                .filter { !it.isISOControl() && it != '"' }.trim()
            if (base.isEmpty() || base.all { it == '.' }) return "document.${type.extension}"
            return if (base.length <= MAX_NAME) base else {
                val dot = base.lastIndexOf('.')
                val extension = if (dot > 0 && base.length - dot <= 8) base.substring(dot) else ""
                base.take(MAX_NAME - extension.length) + extension
            }
        }
    }
}
