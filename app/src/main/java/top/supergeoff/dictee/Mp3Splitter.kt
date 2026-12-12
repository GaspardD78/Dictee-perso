package top.supergeoff.dictee

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Partie d'un MP3 : [offset] et [length] en octets dans le fichier d'origine, [index] à partir de 1. */
data class Mp3Part(val index: Int, val offset: Long, val length: Long, val durationSeconds: Double)

/**
 * Coupe un MP3 couche III entre deux trames, sans le ré-encoder : coller les parties dans l'ordre redonne les trames d'origine.
 * Les balises ID3 et les octets parasites hors des parties sont laissés de côté. Sans dépendance Android.
 */
object Mp3Splitter {
    /** Au-dessus de cette taille, Claude ne peut plus importer le MP3 d'un seul bloc (limite de 10 Mo). */
    const val SINGLE_FILE_LIMIT_BYTES = 9_000_000L

    /** Durée visée d'une partie. */
    const val PART_SECONDS = 600

    /** Plafond d'octets d'une partie, pour un MP3 à gros débit. */
    const val PART_MAX_BYTES = 8_000_000L

    fun needsSplit(size: Long): Boolean = size > SINGLE_FILE_LIMIT_BYTES

    /**
     * Les parties de [open] : chacune se ferme dès que [partSeconds] sont atteintes ou que la trame suivante dépasserait [maxBytes].
     * Lève [IllegalArgumentException] si le flux ne contient aucune trame couche III.
     */
    fun plan(open: () -> InputStream, partSeconds: Int = PART_SECONDS, maxBytes: Long = PART_MAX_BYTES): List<Mp3Part> {
        val parts = mutableListOf<Mp3Part>()
        var start = -1L
        var end = 0L
        var seconds = 0.0
        fun close() {
            if (start >= 0) parts += Mp3Part(parts.size + 1, start, end - start, seconds)
            start = -1L
            seconds = 0.0
        }
        open().use { input ->
            val source = Source(input)
            skipId3v2(source)
            while (source.ensure(HEADER_SIZE)) {
                val frame = FrameHeader.parse(source) ?: run { source.skip(1); continue }
                val offset = source.position
                if (source.skip(frame.length.toLong()) != frame.length.toLong()) break
                if (start >= 0 && (seconds >= partSeconds || source.position - start > maxBytes)) close()
                if (start < 0) start = offset
                end = source.position
                seconds += frame.seconds
            }
            close()
        }
        require(parts.isNotEmpty()) { "Aucune trame MP3 trouvée" }
        return parts
    }

    /** Écrit dans [out] les octets de [part] lus dans [open]. Lève [IOException] si le fichier est plus court que la partie. */
    fun copy(open: () -> InputStream, part: Mp3Part, out: OutputStream) {
        open().use { input ->
            skipFully(input, part.offset)
            val buffer = ByteArray(BLOCK)
            var left = part.length
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) throw IOException("MP3 plus court que prévu")
                out.write(buffer, 0, read)
                left -= read
            }
        }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val scratch = ByteArray(BLOCK)
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) { left -= skipped; continue }
            val read = input.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (read < 0) throw IOException("MP3 plus court que prévu")
            left -= read
        }
    }

    /** Saute la balise ID3v2 du début : « ID3 », version, drapeaux, taille sur 4 octets de 7 bits (+ 10 octets de pied si le drapeau le dit). */
    private fun skipId3v2(source: Source) {
        if (!source.ensure(ID3_HEADER) || source.at(0) != 'I'.code || source.at(1) != 'D'.code || source.at(2) != '3'.code) return
        val size = (source.at(6) shl 21) or (source.at(7) shl 14) or (source.at(8) shl 7) or source.at(9)
        val footer = if (source.at(5) and 0x10 != 0) ID3_HEADER else 0
        source.skip((ID3_HEADER + size + footer).toLong())
    }

    /** En-tête d'une trame couche III valide : sa longueur en octets et sa durée. */
    private class FrameHeader(val length: Int, val seconds: Double) {
        companion object {
            private val BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
            private val BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
            private val RATES_V1 = intArrayOf(44100, 48000, 32000)

            fun parse(source: Source): FrameHeader? {
                val b1 = source.at(1)
                if (source.at(0) != 0xFF || b1 and 0xE0 != 0xE0) return null
                val version = (b1 shr 3) and 3
                val layer = (b1 shr 1) and 3
                if (version == 1 || layer != 1) return null
                val bitrateIndex = source.at(2) shr 4
                val rateIndex = (source.at(2) shr 2) and 3
                if (bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) return null
                val mpeg1 = version == 3
                // Version 2 : moitié des fréquences de la version 1 ; version 2.5 : le quart.
                val rate = RATES_V1[rateIndex] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
                val bitrate = (if (mpeg1) BITRATES_V1[bitrateIndex] else BITRATES_V2[bitrateIndex]) * 1000
                val samples = if (mpeg1) 1152 else 576
                val padding = (source.at(2) shr 1) and 1
                return FrameHeader(samples / 8 * bitrate / rate + padding, samples.toDouble() / rate)
            }
        }
    }

    /** Lecture tamponnée avec position absolue et lecture en avance des octets nécessaires. */
    private class Source(private val input: InputStream) {
        private val buffer = ByteArray(BLOCK)
        private var from = 0
        private var to = 0
        var position = 0L
            private set

        /** Garantit [count] octets lisibles avec [at] ; faux si le flux se termine avant. */
        fun ensure(count: Int): Boolean {
            while (to - from < count) {
                if (from > 0) { System.arraycopy(buffer, from, buffer, 0, to - from); to -= from; from = 0 }
                val read = input.read(buffer, to, buffer.size - to)
                if (read < 0) return false
                to += read
            }
            return true
        }

        fun at(index: Int): Int = buffer[from + index].toInt() and 0xFF

        /** Avance de [count] octets au plus ; rend le nombre d'octets sautés, moins si le flux se termine. */
        fun skip(count: Long): Long {
            var left = count
            while (left > 0) {
                if (to == from && !ensure(1)) break
                val take = minOf(left, (to - from).toLong()).toInt()
                from += take
                position += take
                left -= take
            }
            return count - left
        }
    }

    private const val HEADER_SIZE = 4
    private const val ID3_HEADER = 10
    private const val BLOCK = 64 * 1024
}
