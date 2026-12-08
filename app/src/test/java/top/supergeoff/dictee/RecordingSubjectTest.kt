package top.supergeoff.dictee

import org.junit.Assert.*
import org.junit.Test

class RecordingSubjectTest {
    @Test fun takesTheTitleOfTheFirstLine() {
        assertEquals("Budget de l'équipe produit", RecordingSubject.fromMarkdown("# Budget de l'équipe produit\n\n## Résumé\nTexte"))
    }

    @Test fun skipsLeadingBlankLinesAndByteOrderMark() {
        assertEquals("Point de lancement", RecordingSubject.fromMarkdown("﻿\n\n  \n# Point de lancement\nSuite"))
    }

    @Test fun handlesWindowsLineEndings() {
        assertEquals("Revue du planning", RecordingSubject.fromMarkdown("# Revue du planning\r\n\r\n## Résumé\r\n"))
    }

    @Test fun trimsSpacesQuotesAndTrailingPunctuation() {
        assertEquals("Réunion client", RecordingSubject.fromMarkdown("#   « Réunion client. »   \nTexte"))
        assertEquals("Réunion client", RecordingSubject.fromMarkdown("# \"Réunion client\"\n"))
    }

    @Test fun onlyTheFirstNonBlankLineCounts() {
        assertNull(RecordingSubject.fromMarkdown("Résumé\n# Titre plus bas\n"))
        assertNull(RecordingSubject.fromMarkdown("## Résumé\n# Titre plus bas\n"))
    }

    @Test fun aSectionHeadingIsNotATitle() {
        assertNull(RecordingSubject.fromMarkdown("## Résumé\nTexte"))
        assertNull(RecordingSubject.fromMarkdown("#Résumé collé\n"))
    }

    @Test fun refusesTitlesOutsideTheLengthLimits() {
        assertNull(RecordingSubject.fromMarkdown("# ab\n"))
        assertEquals("abc", RecordingSubject.fromMarkdown("# abc\n"))
        assertEquals("x".repeat(80), RecordingSubject.fromMarkdown("# " + "x".repeat(80)))
        assertNull(RecordingSubject.fromMarkdown("# " + "x".repeat(81)))
    }

    @Test fun refusesAnEmptyDocumentAndAnEmptyHeading() {
        assertNull(RecordingSubject.fromMarkdown(""))
        assertNull(RecordingSubject.fromMarkdown("\n\n"))
        assertNull(RecordingSubject.fromMarkdown("#\nTexte"))
        assertNull(RecordingSubject.fromMarkdown("# « »\nTexte"))
    }

    @Test fun readsOnlyTheStartOfBytes() {
        val md = ("# Sujet en tête\n" + "x".repeat(2_000_000)).toByteArray()
        assertEquals("Sujet en tête", RecordingSubject.fromBytes(md))
        assertNull(RecordingSubject.fromBytes(byteArrayOf(0xC3.toByte(), 0x28)))
    }
}
