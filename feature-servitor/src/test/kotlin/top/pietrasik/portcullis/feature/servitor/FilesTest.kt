package top.pietrasik.portcullis.feature.servitor

import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.feature.servitor.models.OutboxFile
import top.pietrasik.portcullis.feature.servitor.models.Renamed
import top.pietrasik.portcullis.feature.servitor.models.SessionFileList
import top.pietrasik.portcullis.feature.servitor.models.UploadRow

class FilesTest {

    @Test
    fun `a rename maps within-area paths to agent paths`() {
        assertEquals(
            "outbox/notes/report.md" to "outbox/notes/report-v2.md",
            Renamed("notes/report.md", "notes/report-v2.md", 5).agentPaths("outbox/notes/report.md"),
        )
        assertEquals(
            "inbox/shot.png" to "inbox/shot-2.png",
            Renamed("shot.png", "shot-2.png", 42).agentPaths("uploads/shot.png"),
        )
        // `from` is the path the file actually lived under, not the URL spelling.
        assertEquals(
            "inbox/env" to "inbox/prod.env",
            Renamed("env", "prod.env", 1).agentPaths("uploads/.env"),
        )
    }

    @Test
    fun `agent paths split by area, and a delta is flagged until the next fetch`() {
        val listed = SessionFileList(
            outbox = listOf(
                OutboxFile(path = "notes/report.md", propertySize = 5, mtime = BigDecimal.ONE, sha256 = null, mime = null, stable = null),
            ),
            uploads = listOf(
                UploadRow(name = "shot.png", sha256 = "abc", propertySize = 42, mime = "image/png", ts = BigDecimal.ONE),
            ),
        )
        assertEquals(setOf("outbox/notes/report.md"), listed.outboxPaths)
        assertEquals(setOf("outbox/notes/report.md", "inbox/shot.png"), listed.agentPaths)

        val files = SessionFiles()
        assertFalse(files.delta)
        files.delta(listed)
        assertTrue(files.delta)
        files.refresh(Poll(listed))
        assertFalse(files.delta)
    }
}
