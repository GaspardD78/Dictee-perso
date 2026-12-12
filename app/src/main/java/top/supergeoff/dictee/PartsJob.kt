package top.supergeoff.dictee

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Dossier Drive des parties d'un MP3 long et ses fichiers, dans l'ordre des parties. */
data class PartsFolder(val folder: DriveFolder, val files: List<DriveFile>) {
    val link: String get() = "https://drive.google.com/drive/folders/${folder.id}"

    /** Une ligne `- <nom> : <lien>` par partie. */
    val fileList: String get() = files.joinToString("\n") { "- ${it.name} : ${AssistantMessage.driveLink(it.id)}" }
}

/**
 * Dépose les parties d'un MP3 long dans un dossier `<type>-<nom>.parties` du dossier Drive choisi, créé au besoin.
 * Une partie déjà présente avec la bonne taille n'est pas renvoyée : relancer après une coupure reprend où elle s'est arrêtée.
 */
class PartsJob(private val drive: DriveClient, private val log: Log) {

    /**
     * [open] lit le MP3 complet ; [onProgress] reçoit le nombre de parties en place et leur total, avant chaque partie puis à la fin.
     * Une erreur de Drive ou une taille différente de celle de la partie lève [DriveException].
     */
    fun run(
        parentId: String, type: RecordType, name: String, parts: List<Mp3Part>, open: () -> InputStream,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): PartsFolder {
        val folderName = RecordName.partsFolderName(type, name)
        val folder = drive.findFolder(folderName, parentId) ?: drive.createFolder(folderName, parentId)
        val existing = drive.listEntries(folder.id).groupBy { it.name }
        val files = mutableListOf<DriveFile>()
        parts.forEachIndexed { position, part ->
            onProgress(position, parts.size)
            val fileName = RecordName.partFileName(type, name, part.index, parts.size)
            val same = existing[fileName].orEmpty()
            if (same.size > 1) throw DriveException(0, "Plusieurs fichiers « $fileName » dans « $folderName »")
            val found = same.singleOrNull()
            if (found != null && found.size == part.length) {
                files += found
                return@forEachIndexed
            }
            val bytes = ByteArrayOutputStream(part.length.toInt()).also { Mp3Splitter.copy(open, part, it) }.toByteArray()
            val stored = drive.storeFile(folder.id, fileName, FileKind.MP3.mime, bytes.size.toLong(), { ByteArrayInputStream(bytes) }, found?.id)
            if (stored.size != part.length) throw DriveException(0, "$fileName : taille Drive ${stored.size} au lieu de ${part.length}")
            log.add(Source.DRIVE, "$fileName déposé dans $folderName")
            files += stored
        }
        onProgress(parts.size, parts.size)
        return PartsFolder(folder, files)
    }
}
