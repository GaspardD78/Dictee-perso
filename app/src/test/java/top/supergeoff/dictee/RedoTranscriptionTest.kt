package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** « Refaire la transcription » : Claude relit l'audio ; les anciens VTT et MD ne sont remplacés que par des fichiers Drive nouveaux. */
class RedoTranscriptionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "20260101120000"
    private val vttName = "Note-$name.vtt"
    private val mdName = "Note-$name.md"
    private val enabled = LocalState(driveEnabled = true, driveAccount = "account", chosenFolderId = "folder")
    private val recording = Recording(
        name, RecordType.NOTE, 480_000, false,
        mapOf(FileKind.MP3 to PhoneFile("Note-$name.mp3", 480_000), FileKind.VTT to PhoneFile(vttName, 10), FileKind.MD to PhoneFile(mdName, 10)),
        DisplayState.Recovered,
    )
    private val mp3 = DriveFile("mp3", "Note-$name.mp3", 480_000)
    private fun listing(vararg files: DriveFile) = DriveListing(files.associate { it.name to it.size }, files.toList())
    private fun file(id: String, n: String, md5: String = "m-$id") = DriveFile(id, n, 10, "text/plain", md5)

    private fun plan(assistant: Assistant? = Assistant.CLAUDE, local: LocalState = enabled, drive: DriveListing? = listing(mp3), rec: Recording = recording) =
        AssistantFlow.plan(rec, local, drive, connected = true, busy = false, assistant = assistant, redoTranscription = true)

    @Test fun aTreatedRecordingIsProcessedAgainFromItsAudio() {
        assertEquals(FlowPlan.Run(listOf(FlowStep.LAUNCH), MessageKind.COMPLETE), plan())
    }

    @Test fun theMp3IsSentAgainWhenDriveNoLongerHasIt() {
        assertEquals(FlowPlan.Run(listOf(FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), MessageKind.COMPLETE), plan(drive = listing()))
    }

    @Test fun geminiCannotReadTheAudio() {
        assertTrue(plan(assistant = Assistant.GEMINI) is FlowPlan.Refused)
    }

    @Test fun aPendingRequestStillBlocksIt() {
        val waiting = enabled.withAssistantRequest(AssistantRequest(name, Assistant.CLAUDE, 1L))
        assertEquals(FlowPlan.Refused("En attente de Claude."), plan(local = waiting))
    }

    private val request = AssistantRequest(
        name, Assistant.CLAUDE, 1L, replaceMd = listOf(DriveFileRef("oldmd", "m-oldmd")), replaceVtt = listOf(DriveFileRef("oldvtt", "m-oldvtt")),
    )
    private fun items(remote: List<DriveFile>, req: AssistantRequest = request) = AssistantFetch.plan(recording, remote, emptyList(), req).associateBy { it.kind }

    @Test fun onlyNewFilesReplaceTheLocalVttAndMd() {
        val old = listOf(file("oldvtt", vttName), file("oldmd", mdName))
        assertEquals(FetchAction.MISSING, items(old).getValue(FileKind.VTT).action)
        assertEquals(FetchAction.MISSING, items(old).getValue(FileKind.MD).action)
        val both = items(old + file("newvtt", vttName) + file("newmd", mdName))
        assertEquals("newvtt", both.getValue(FileKind.VTT).file?.id)
        assertTrue(both.getValue(FileKind.VTT).replace)
        assertTrue(both.getValue(FileKind.MD).replace)
    }

    @Test fun theSnapshotCoversTheVttToo() {
        val remote = listOf(file("a", vttName, "ma"), file("b", mdName), file("c", "Note-other.vtt"))
        assertEquals(listOf(DriveFileRef("a", "ma")), AssistantFetch.snapshotOf(recording, remote, FileKind.VTT))
    }

    @Test fun theRequestStaysOpenUntilBothNewFilesArrived() {
        val local = enabled.withAssistantRequest(request)
        val destination = DriveDestination("account", "folder")
        val md = FetchOutcome(listOf(FetchedFile(FileKind.MD, mdName, "newmd", "s1")), emptyList(), emptyList())
        val afterMd = AssistantFetch.apply(local, recording, request, md, destination)
        assertEquals(1, afterMd.assistantRequests.size)
        val vtt = FetchOutcome(listOf(FetchedFile(FileKind.VTT, vttName, "newvtt", "s2")), emptyList(), emptyList())
        assertTrue(AssistantFetch.apply(afterMd, recording, request, vtt, destination).assistantRequests.isEmpty())
    }

    @Test fun aCompleteRecordingDoesNotCloseARedoRequest() {
        val local = enabled.withAssistantRequest(request)
        assertEquals(1, local.withoutCompletedAssistantRequests(listOf(recording)).assistantRequests.size)
    }

    @Test fun theVttSnapshotSurvivesTheStoredState() {
        val state = enabled.withAssistantRequest(request)
        val store = LocalStateStore(File(tmp.root, "state.json"))
        store.save(state)
        assertEquals(request, store.load().assistantRequests.single())
    }
}
