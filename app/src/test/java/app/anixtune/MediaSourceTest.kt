package app.anixtune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceTest {
    @Test
    fun kodikUsesTheExactApprovedPlayerOriginAndEscapesTheEpisodeUrl() {
        val url = "https://kodikplayer.com/seria/1211977/d5a209e95d68094e346175d7357ef0c7/720p?first=1&second=2"
        assertEquals("https://kodikplayer.com", kodikOrigin(url))
        assertNull(kodikOrigin("https://kodikplayer.com.attacker.test/seria/reference"))
        assertNull(kodikOrigin("https://kodikplayer.com:444/seria/reference"))
        val document = kodikDocument(url, 42_500)
        assertTrue(document.contains("first=1&amp;second=2"))
        assertTrue(document.contains("let resume = 42.5"))
        assertTrue(document.contains("event.source !== frame.contentWindow"))
    }

    @Test
    fun libriaPlayerLinkKeepsEpisodeOrdinal() {
        assertEquals(LibriaEpisode(9542, 12.5),
            libriaEpisode("https://anixart.libria.fun/public/iframe.php?ep=12.5&id=9542"))
        assertNull(libriaEpisode("https://anixart.libria.fun.example.org/public/iframe.php?id=9542&ep=1"))
        assertNull(libriaEpisode("https://anixart.libria.fun/public/iframe.php?id=9542&ep=NaN"))
    }

    @Test
    fun chartParsesBothLinkFormatsAndKeepsOneCardPerVideo() {
        val shelf = parsePublicYouTubeChart("""
            <a href="video/Ddm7VUgw5Vw.html">Outside the chart</a>
            <table><tbody>
                <tr><td class="text"><a href="video/Ddm7VUgw5Vw.html">First &amp; second</a></td></tr>
                <tr><td class="text"><a href="https://www.youtube.com/watch?v=aAkMkVFwAoo">Another track</a></td></tr>
                <tr><td class="text"><a href="https://www.youtube.com/watch?v=Ddm7VUgw5Vw">Duplicate</a></td></tr>
                <tr><td class="text"><a href="https://example.org/youtube/video/AAAAAAAAAAA.html">Unrelated link</a></td></tr>
            </tbody></table>
        """.trimIndent())
        assertEquals(listOf("Ddm7VUgw5Vw", "aAkMkVFwAoo"), shelf?.songs?.map { it.id })
        assertEquals("First & second", shelf?.songs?.firstOrNull()?.title)
    }
}
