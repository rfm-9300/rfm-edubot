package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.DossierItem
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One file of the dossier's ZIP: where it goes in it, and how to read it when its turn comes. */
class DossierZipEntry(val path: String, val read: () -> ByteArray?)

/**
 * The final dossier as a ZIP: an index PDF first and then every file kept, in a folder for each kind of paper
 * (`03-Certificates/01-Fire safety.pdf`). The papers that have no file are in the index only. Each file is read when its
 * turn comes and written straight out, so a large dossier is never held in memory all at once.
 */
object DossierZip {
    /** The index's name inside the ZIP: first in any listing. */
    const val INDEX = "00-index.pdf"

    /** The files of [items] that have one, in the dossier's order, named for their kind of paper and title. */
    fun entries(items: List<DossierItem>, locale: String, read: (DocumentFile) -> ByteArray?): List<DossierZipEntry> =
        items.filter { it.file != null }.groupBy { it.category }.flatMap { (category, group) ->
            val folder = "${(category.ordinal + 1).toString().padStart(2, '0')}-${safeName(BuildingCopy.t(locale, "pdf.dossierCategory.${category.name}"))}"
            group.mapIndexedNotNull { index, item ->
                val file = item.file ?: return@mapIndexedNotNull null
                val extension = DocumentFileType.entries.firstOrNull { it.contentType == file.contentType }?.extension ?: "bin"
                DossierZipEntry("$folder/${(index + 1).toString().padStart(2, '0')}-${safeName(item.title)}.$extension") { read(file) }
            }
        }

    /** Writes [indexPdf] and [entries] as a ZIP to [out], which is closed. A file that can't be read any more is left out. */
    fun write(out: OutputStream, indexPdf: ByteArray, entries: List<DossierZipEntry>) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(INDEX))
            zip.write(indexPdf)
            zip.closeEntry()
            for (entry in entries) {
                val bytes = entry.read() ?: continue
                zip.putNextEntry(ZipEntry(entry.path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /** [value] as one file or folder name: no separators, control characters or characters Windows refuses, one space at a time, at most [max] long. */
    internal fun safeName(value: String, max: Int = 80): String {
        val cleaned = value.map { if (it.isISOControl() || it in "\\/:*?\"<>|") '-' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().trim('.', '-', ' ')
        return cleaned.take(max).trim().ifEmpty { "file" }
    }
}
