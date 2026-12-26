package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.ReleaseNotes
import pl.mzych.noxoairlog.data.isNewerVersion
import pl.mzych.noxoairlog.data.notesToShow
import pl.mzych.noxoairlog.data.parseReleases
import pl.mzych.noxoairlog.data.whatsChangedDue
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

class UpdatesTest {
    @Test fun comparesDottedVersions() {
        assertTrue(isNewerVersion("1.1", "1.0"))
        assertTrue(isNewerVersion("1.10", "1.9"))
        assertTrue(isNewerVersion("1.0.1", "1.0"))
        assertTrue(isNewerVersion("2.0", "1.9.9"))
        assertFalse(isNewerVersion("1.0", "1.0"))
        assertFalse(isNewerVersion("1.0", "1.0.0"))
        assertFalse(isNewerVersion("1.0", "1.1"))
    }

    private fun notes(vararg versions: String) = versions.map { ReleaseNotes(it, "- $it") }
    private fun shown(installed: String, vararg published: String) = notesToShow(notes(*published), installed).map { it.version }

    @Test fun whatsChangedOpensAfterAnUpdateOnly() {
        assertFalse(whatsChangedDue(seen = null, installed = "1.3", freshInstall = true))
        assertTrue(whatsChangedDue(seen = null, installed = "1.3", freshInstall = false))   // updated from 1.2.1 or older
        assertTrue(whatsChangedDue(seen = "1.3", installed = "1.4", freshInstall = false))
        assertTrue(whatsChangedDue(seen = "1.3", installed = "1.4", freshInstall = true))   // settings restored on a new phone
        assertFalse(whatsChangedDue(seen = "1.4", installed = "1.4", freshInstall = false))
        assertFalse(whatsChangedDue(seen = "1.4", installed = "1.3", freshInstall = false))
    }

    @Test fun showsEveryVersionUpToTheInstalledOneNewestFirst() {
        assertEquals(listOf("1.10", "1.9", "1.8"), shown("1.10", "1.8", "1.9", "1.10", "1.11"))
        assertEquals(emptyList<String>(), shown("1.4", "1.3", "1.2.1"))   // 1.4 not published yet: wait for it
    }

    @Test fun readsPublishedReleases() {
        val json = """[
            {"tag_name": "v1.4", "draft": false, "prerelease": true, "body": "- beta"},
            {"tag_name": "v1.3", "draft": false, "prerelease": false, "body": "**New**\r\n- a"},
            {"tag_name": "v1.2", "draft": false, "prerelease": false, "body": null}]"""
        assertEquals(listOf(ReleaseNotes("1.3", "**New**\r\n- a")), parseReleases(json))
    }

    @Test fun showsBoldAndLinksWithoutMarkdownSigns() {
        val t = noteText("**Update too** (see [the guide](https://example.com/a#b)): 2 * 3")
        assertEquals("Update too (see the guide): 2 * 3", t.text)
        val bold = t.spanStyles.first { it.item.fontWeight == FontWeight.Bold }
        assertEquals("Update too", t.text.substring(bold.start, bold.end))
        val link = t.getLinkAnnotations(0, t.length).single()
        assertEquals("the guide", t.text.substring(link.start, link.end))
        assertEquals("https://example.com/a#b", (link.item as LinkAnnotation.Url).url)
    }

    @Test fun showsItalicLines() {
        val t = noteText("_Please **report** bugs._")
        assertEquals("Please report bugs.", t.text)
        assertTrue(t.spanStyles.any { it.item.fontStyle == FontStyle.Italic && it.start == 0 && it.end == t.length })
    }
}
