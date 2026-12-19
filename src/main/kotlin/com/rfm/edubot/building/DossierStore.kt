package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import org.bson.types.ObjectId
import java.nio.file.Files
import java.nio.file.Path

/**
 * The papers of a project's final dossier on disk, in the project's own folder on the PDF volume: `<root>/<slug>/building/<projectId>/dossier/`.
 * That is inside the folder the project's photos are in, so deleting the project takes its dossier with it. A file is
 * told apart by its first bytes ([DocumentFileType]), kept under a name of its own, and limited to [MAX_BYTES].
 */
class DossierStore(private val root: () -> String) {
    fun write(slug: String, projectId: ObjectId, bytes: ByteArray, type: DocumentFileType, uploadedName: String?): DocumentFile {
        val dir = dossierDir(slug, projectId)
        Files.createDirectories(dir)
        val path = dir.resolve("${ObjectId().toHexString()}.${type.extension}")
        Files.write(path, bytes)
        return DocumentFile(path.toString(), SupplierDocumentStore.displayName(uploadedName, type), type.contentType, bytes.size.toLong())
    }

    fun read(file: DocumentFile): ByteArray? = Path.of(file.path).takeIf { Files.isRegularFile(it) }?.let(Files::readAllBytes)

    fun delete(file: DocumentFile?) {
        if (file == null || file.path.isBlank()) return
        runCatching { Files.deleteIfExists(Path.of(file.path)) }
    }

    private fun dossierDir(slug: String, projectId: ObjectId): Path = Path.of(root(), slug, "building", projectId.toHexString(), "dossier")

    companion object {
        const val MAX_BYTES = SupplierDocumentStore.MAX_BYTES
    }
}
