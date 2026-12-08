package top.supergeoff.dictee

import java.security.MessageDigest

/** Empreintes SHA-256 des fichiers du téléphone. */
object Hashing {
    /** Calculée en flux pour ne pas charger un long enregistrement en mémoire. */
    fun sha256(store: PhoneStore, fileName: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        store.open(fileName).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
