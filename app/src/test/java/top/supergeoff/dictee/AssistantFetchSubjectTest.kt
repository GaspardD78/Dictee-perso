package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Le titre `# …` du MD récupéré devient le sujet de l'enregistrement ; sans titre, le sujet en place ne change pas. */
class AssistantFetchSubjectTest {
    private val name = "20260101120000"
    private val mdName = "Note-$name.md"
    private val recording = Recording(name, RecordType.NOTE, 480_000, false,
        mapOf(FileKind.MP3 to PhoneFile("Note-$name.mp3", 480_000)), DisplayState.Recovered)
    private val destination = DriveDestination("account", "folder")
    private fun apply(local: LocalState, vararg files: FetchedFile) =
        AssistantFetch.apply(local, recording, null, FetchOutcome(files.toList(), emptyList(), emptyList()), destination)

    @Test fun aFetchedMdWithATitleSetsTheSubject() {
        val after = apply(LocalState(), FetchedFile(FileKind.MD, mdName, "m", "sha", subject = "Réunion budget"))
        assertEquals("Réunion budget", after.recordingSubjects[name])
    }

    @Test fun aNewTitleReplacesTheOldSubject() {
        val local = LocalState(recordingSubjects = mapOf(name to "Ancien"))
        assertEquals("Nouveau", apply(local, FetchedFile(FileKind.MD, mdName, "m", "sha", subject = "Nouveau")).recordingSubjects[name])
    }

    @Test fun withoutATitleTheSubjectIsLeftAlone() {
        val none = apply(LocalState(), FetchedFile(FileKind.MD, mdName, "m", "sha"))
        assertNull(none.recordingSubjects[name])
        val kept = apply(LocalState(recordingSubjects = mapOf(name to "Ancien")), FetchedFile(FileKind.MD, mdName, "m", "sha"))
        assertEquals("Ancien", kept.recordingSubjects[name])
    }

    @Test fun aVttNeverSetsTheSubject() {
        assertNull(apply(LocalState(), FetchedFile(FileKind.VTT, "Note-$name.vtt", "v", "sha", subject = "Faux")).recordingSubjects[name])
    }
}
