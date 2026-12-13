package eu.kanade.tachiyomi.animeextension.ar.midoanime4up

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Anime4UpParserTest {

    private val base = "https://animee4up.com"

    private fun doc(html: String) = Jsoup.parse(html, base)

    @Test
    fun homepageCards() {
        val html = """
            <html><body>
            <h3>أخر الحلقات المضافة</h3>
            <a href="/anime/black-clover-2nd-season/">
              <img src="https://animee4up.com/wp-content/uploads/2026/01/bc.jpg" alt="Black Clover 2nd Season">
            </a>
            <h3><a href="https://animee4up.com/anime/black-clover-2nd-season/">Black Clover 2nd Season</a></h3>
            <a href="/anime/ranma-2024/">TV</a>
            <h3><a href="/anime/ranma-2024/">Ranma ½ (2024) 3rd Season</a></h3>
            </body></html>
        """.trimIndent()
        val entries = Anime4UpParser.parseCards(doc(html), base)
        assertEquals(2, entries.size)
        assertEquals("/anime/black-clover-2nd-season/", entries[0].url)
        assertEquals("Black Clover 2nd Season", entries[0].title)
        assertTrue(entries[0].thumbnailUrl!!.contains("wp-content/uploads"))
    }

    @Test
    fun detailsAndEpisodes() {
        val html = """
            <html><head><meta property="og:image" content="https://animee4up.com/wp-content/uploads/poster.jpg"></head>
            <body>
            <h1>انمي Black Clover مترجم</h1>
            <p>قصة طويلة بالعربية عن فتى بلا سحر في عالم مليء بالسحرة، يسعى ليصبح إمبراطور السحر رغم كل الصعاب التي تواجهه في طريقه الطويل والمليء بالمغامرات والأصدقاء.</p>
            <span>الحالة: مستمر</span>
            <a href="/episode/black-clover-episode-1/">الحلقة 1</a>
            <a href="/episode/black-clover-episode-2/">الحلقة 2</a>
            <a href="/anime/black-clover/">Black Clover</a>
            </body></html>
        """.trimIndent()
        val details = Anime4UpParser.parseDetails(doc(html), base)
        assertEquals("Black Clover", details.title)
        assertEquals(Anime4UpParser.STATUS_ONGOING, details.status)
        val episodes = Anime4UpParser.parseEpisodes(doc(html), base)
        assertEquals(2, episodes.size)
        assertEquals(2f, episodes[0].number)
    }

    @Test
    fun hostersEmbedsAndStreams() {
        val html = """
            <html><body>
            <button data-embed="https://player.example.com/embed/9">سيرفر 1</button>
            <iframe src="https://vidhide.example.com/e/abc"></iframe>
            <iframe src="https://www.youtube.com/embed/xyz"></iframe>
            <script>var f="https:\/\/cdn.example.com\/ep\/1080p.m3u8";</script>
            </body></html>
        """.trimIndent()
        val hosters = Anime4UpParser.parseHosters(doc(html), base, html)
        assertTrue(hosters.any { !it.lazy && it.streams[0].quality == 1080 })
        assertTrue(hosters.any { it.lazy && it.name == "سيرفر 1" })
        assertTrue(hosters.any { it.lazy && it.url.contains("vidhide") })
        assertTrue(hosters.none { it.url.contains("youtube") })
    }

    @Test
    fun streamsFromEmbed() {
        val streams = Anime4UpParser.parseStreams(
            """sources:[{file:"https://cdn.example.com/v/720p.mp4"}]""",
        )
        assertEquals(1, streams.size)
        assertEquals(720, streams[0].quality)
    }
}
