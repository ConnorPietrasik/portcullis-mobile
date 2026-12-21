package top.pietrasik.portcullis.feature.servitor

import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.KeepRow

/** The shelf card's meters: human size, a date, and the mime — as the web shelf shows them. */
class ShelvesTest {

    @Test
    fun `bytes stay whole under a kilobyte and round above it`() {
        assertEquals("0 B", fmtBytes(0))
        assertEquals("613 B", fmtBytes(613))
        assertEquals("1.0 KB", fmtBytes(1024))
        assertEquals("12.3 KB", fmtBytes(12600))
        assertEquals("100 KB", fmtBytes(102400))
        assertEquals("1.2 MB", fmtBytes(1258291))
    }

    private fun row(path: String, mtime: String) =
        KeepRow(path, 1, BigDecimal(mtime), null, "text/plain")

    // Only immediate subfolders, alphabetical, carrying everything underneath them:
    // a nested folder is reached by opening its parent, not listed beside it.
    @Test
    fun `folders in a folder are only its immediate subfolders`() {
        val rows = listOf(
            row("jobs/apply/resume/cv.md", "3"),
            row("jobs/apply/README.md", "2"),
            row("jobs/apply/resume/cover.md", "4"),
            row("jobs/other.md", "1"),
            row("loose.txt", "5"),
        )

        val root = foldersIn(rows, "", { it.path })
        assertEquals(listOf("jobs"), root.map { it.name })
        assertEquals(4, root.single().rows.size)
        val jobs = foldersIn(rows, "jobs", { it.path })
        assertEquals(listOf("apply"), jobs.map { it.name })
        assertEquals("jobs/apply", jobs.single().path)
        assertEquals(3, jobs.single().rows.size)
    }

    // Files in a folder are only the ones directly in it, newest first.
    @Test
    fun `files in a folder are only its direct files, newest first`() {
        val rows = listOf(
            row("jobs/apply/resume/cv.md", "3"),
            row("jobs/apply/README.md", "2"),
            row("jobs/apply/answers.md", "4"),
            row("jobs/other.md", "1"),
        )

        assertEquals(
            listOf("jobs/apply/answers.md", "jobs/apply/README.md"),
            filesIn(rows, "jobs/apply", { it.path }, { it.mtime }).map { it.path },
        )
        assertEquals(listOf("jobs/other.md"), filesIn(rows, "jobs", { it.path }, { it.mtime }).map { it.path })
    }

    @Test
    fun `meters name the size, the date and the mime`() {
        val meters = shelfMeters(2660, BigDecimal("1797051234.5"), "text/plain")
        assertEquals("2.6 KB", meters.substringBefore(" · "))
        assertTrue(meters.endsWith(" · text/plain"), meters)
        assertEquals(3, meters.split(" · ").size)
    }
}
