package top.supergeoff.dictee

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

class Mp3SplitterTest {
    /** Trame MPEG-2 couche III, 32 kbit/s, 16 kHz : 144 octets pour 576 échantillons, soit 36 ms (le débit du boîtier, 4000 octets par seconde). */
    private fun frame(marker: Int = 0): ByteArray =
        ByteArray(144).also { it[0] = 0xFF.toByte(); it[1] = 0xF3.toByte(); it[2] = 0x48; it[3] = 0x00; it[4] = marker.toByte() }

    /** Trame MPEG-1 couche III, 128 kbit/s, 44,1 kHz, sans bourrage : 417 octets pour 1152 échantillons. */
    private fun bigFrame(): ByteArray =
        ByteArray(417).also { it[0] = 0xFF.toByte(); it[1] = 0xFB.toByte(); it[2] = 0x90.toByte(); it[3] = 0x00 }

    private fun frames(count: Int): ByteArray = ByteArrayOutputStream().also { out -> repeat(count) { out.write(frame(it)) } }.toByteArray()

    private fun open(bytes: ByteArray): () -> InputStream = { ByteArrayInputStream(bytes) }

    /** Flux qui ne rend qu'un octet par lecture : le découpeur ne doit pas supposer des lectures complètes. */
    private fun trickle(bytes: ByteArray): () -> InputStream = {
        object : InputStream() {
            private val inner = ByteArrayInputStream(bytes)
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else inner.read(b, off, 1)
        }
    }

    private fun joined(bytes: ByteArray, parts: List<Mp3Part>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { Mp3Splitter.copy(open(bytes), it, out) }
        return out.toByteArray()
    }

    @Test
    fun `un MP3 se coupe entre deux trames en parties de la duree demandee`() {
        val bytes = frames(1000)
        val parts = Mp3Splitter.plan(open(bytes), partSeconds = 10)
        // 278 trames font 10,008 s : la partie se ferme dès que 10 s sont atteintes.
        assertEquals(listOf(278 * 144L, 278 * 144L, 278 * 144L, 166 * 144L), parts.map { it.length })
        assertEquals(listOf(1, 2, 3, 4), parts.map { it.index })
        assertEquals(listOf(0L, 278 * 144L, 556 * 144L, 834 * 144L), parts.map { it.offset })
        assertEquals(10.008, parts.first().durationSeconds, 1e-6)
        assertEquals(36.0, parts.sumOf { it.durationSeconds }, 1e-6)
    }

    @Test
    fun `recoller les parties redonne exactement le MP3`() {
        val bytes = frames(1000)
        assertArrayEquals(bytes, joined(bytes, Mp3Splitter.plan(open(bytes), partSeconds = 10)))
    }

    @Test
    fun `un MP3 plus court qu'une partie reste en une seule partie`() {
        val bytes = frames(50)
        val parts = Mp3Splitter.plan(open(bytes), partSeconds = 600)
        assertEquals(1, parts.size)
        assertEquals(bytes.size.toLong(), parts.single().length)
    }

    @Test
    fun `la balise ID3v2 du debut et la balise ID3v1 de la fin ne font partie d'aucune partie`() {
        val id3v2 = ByteArray(10 + 300).also {
            "ID3".toByteArray().copyInto(it); it[3] = 3
            // Taille codée sur 4 octets de 7 bits : 300 = 2 * 128 + 44.
            it[8] = 2; it[9] = 44
        }
        val id3v1 = ByteArray(128).also { "TAG".toByteArray().copyInto(it) }
        val audio = frames(100)
        val bytes = id3v2 + audio + id3v1
        val parts = Mp3Splitter.plan(open(bytes), partSeconds = 1)
        assertEquals(310L, parts.first().offset)
        assertEquals(audio.size.toLong(), parts.sumOf { it.length })
        assertArrayEquals(audio, joined(bytes, parts))
    }

    @Test
    fun `des octets parasites entre deux trames sont sautes et une trame tronquee en fin est abandonnee`() {
        val junk = byteArrayOf(0x00, 0x12, 0x34)
        val bytes = frame(1) + junk + frame(2) + frame(3).copyOf(100)
        val parts = Mp3Splitter.plan(open(bytes), partSeconds = 600)
        assertEquals(1, parts.size)
        assertEquals(0L, parts.single().offset)
        assertEquals(144L + 3 + 144, parts.single().length)
    }

    @Test
    fun `un plafond d'octets ferme la partie avant la duree demandee`() {
        val big = ByteArrayOutputStream().also { out -> repeat(100) { out.write(bigFrame()) } }.toByteArray()
        val parts = Mp3Splitter.plan(open(big), partSeconds = 600, maxBytes = 1000)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 1000 && it.length % 417 == 0L })
        assertArrayEquals(big, joined(big, parts))
    }

    @Test
    fun `la lecture octet par octet donne les memes parties`() {
        val bytes = frames(300)
        assertEquals(Mp3Splitter.plan(open(bytes), partSeconds = 3), Mp3Splitter.plan(trickle(bytes), partSeconds = 3))
        val parts = Mp3Splitter.plan(trickle(bytes), partSeconds = 3)
        val out = ByteArrayOutputStream()
        parts.forEach { Mp3Splitter.copy(trickle(bytes), it, out) }
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test
    fun `un fichier sans trame MP3 est refuse`() {
        assertThrows(IllegalArgumentException::class.java) { Mp3Splitter.plan(open(ByteArray(5000)), partSeconds = 10) }
        assertThrows(IllegalArgumentException::class.java) { Mp3Splitter.plan(open(ByteArray(0)), partSeconds = 10) }
    }

    @Test
    fun `copier une partie dont le fichier est trop court leve une erreur`() {
        val bytes = frames(10)
        val part = Mp3Part(1, 0, bytes.size + 100L, 1.0)
        assertThrows(java.io.IOException::class.java) { Mp3Splitter.copy(open(bytes), part, ByteArrayOutputStream()) }
    }

    @Test
    fun `un MP3 se decoupe au dela de neuf millions d'octets seulement`() {
        assertEquals(false, Mp3Splitter.needsSplit(9_000_000))
        assertEquals(true, Mp3Splitter.needsSplit(9_000_001))
    }

    @Test
    fun `soixante-huit minutes du boitier font sept parties de dix minutes`() {
        // 4000 octets par seconde : 68 min = 16 320 000 octets.
        val bytes = frames((68 * 60 * 4000) / 144)
        val parts = Mp3Splitter.plan(open(bytes))
        assertEquals(7, parts.size)
        assertTrue(parts.all { it.length < 3_000_000 })
        assertEquals(bytes.size.toLong(), parts.sumOf { it.length })
    }

    @Test
    fun `les noms des parties et de leur dossier suivent celui de l'enregistrement`() {
        assertEquals("Call-20261212114722_03.mp3", RecordName.partFileName(RecordType.CALL, "20261212114722", 3, 7))
        assertEquals("Call-20261212114722_003.mp3", RecordName.partFileName(RecordType.CALL, "20261212114722", 3, 120))
        assertEquals("Note-20261212114722.parties", RecordName.partsFolderName(RecordType.NOTE, "20261212114722"))
        assertEquals(null, RecordName.parse("Call-20261212114722_03.mp3"))
        assertEquals(null, RecordName.parse("Note-20261212114722.parties"))
    }
}
