package eu.kanade.tachiyomi.animeextension.ar.midoanime3rb

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Anime3rbParserTest {

    private val base = "https://anime3rb.com"

    private fun doc(html: String) = Jsoup.parse(html, base)

    @Test
    fun homepageCards() {
        val html = """
            <html><body>
            <a href="/titles/onigiri"><img src="https://images.anime3rb.com/1.jpg" alt="بوستر Onigiri">
            Onigiri أكشن خيال ربيع 2016 5.39 13 حلقة قصة طويلة</a>
            <a href="/titles/onigiri">Onigiri</a>
            <a href="/titles/blade"><img data-src="https://images.anime3rb.com/2.jpg" alt="بوستر Blade">
            Blade أكشن صيف 2011 6.38 12 حلقة</a>
            <a href="/episode/onigiri/1">الحلقة 1</a>
            </body></html>
        """.trimIndent()
        val entries = Anime3rbParser.parseCards(doc(html), base)
        assertEquals(2, entries.size)
        assertEquals("/titles/onigiri", entries[0].url)
        assertEquals("Onigiri", entries[0].title)
        assertEquals("https://images.anime3rb.com/1.jpg", entries[0].thumbnailUrl)
        assertEquals("Blade", entries[1].title)
    }

    @Test
    fun detailsPage() {
        val html = """
            <html><head><meta property="og:image" content="https://images.anime3rb.com/og.jpg"></head>
            <body>
            <h1>Onigiri ( مسلسل )</h1>
            <img src="https://images.anime3rb.com/poster.jpg" alt="بوستر Onigiri">
            <p>تتعرض اليابان القديمة لهجوم كائنات قوية تُدعى كاميكوي، وينهض لمواجهتها الأوني جين مع فرقته المؤلفة من ثماني محاربات، فيتشاركن القتال إلى جانب جين لإيقاف ضباب الظلام الذي يجتاح البلاد.</p>
            <table><tr><td>الحالة:</td><td>منتهي</td></tr>
            <tr><td>إصدار:</td><td>ربيع 2016</td></tr>
            <tr><td>الاستديو:</td><td><a href="/studios/pierrot-plus">Pierrot Plus</a></td></tr>
            <tr><td>المخرج:</td><td>yamamoto</td></tr></table>
            </body></html>
        """.trimIndent()
        val details = Anime3rbParser.parseDetails(doc(html), base)
        assertEquals("Onigiri", details.title)
        assertEquals("https://images.anime3rb.com/poster.jpg", details.thumbnailUrl)
        assertEquals(Anime3rbParser.STATUS_COMPLETED, details.status)
        assertEquals("Pierrot Plus", details.author)
        assertTrue(details.description!!.contains("اليابان القديمة"))
    }

    @Test
    fun episodesList() {
        val html = """
            <html><body>
            <a href="/episode/onigiri/1"><img alt="بوستر Onigiri">03:34 الحلقة 1 يرتفع الستار</a>
            <a href="/episode/onigiri/2">03:34 الحلقة 2 صندوق باندورا</a>
            <a href="/episode/onigiri/13">03:34 الحلقة 13 الأخيرة أونيغيري: النهاية</a>
            <a href="/episode/other/1">الحلقة 1 أخرى</a>
            <a href="/titles/onigiri">العودة</a>
            </body></html>
        """.trimIndent()
        val episodes = Anime3rbParser.parseEpisodes(doc(html), base, "onigiri")
        assertEquals(3, episodes.size)
        assertEquals(13f, episodes[0].number)
        assertEquals("/episode/onigiri/1", episodes[2].url)
        assertTrue(episodes[2].name.contains("يرتفع الستار"))
    }

    @Test
    fun hostersFromDownloadGroups() {
        val html = """
            <html><body>
            <h2>تحميل مباشر</h2>
            <h3>ترجمة Kaede</h3>
            <a href="/download/9a8b2093-f96f-4765-9d64-f21175321ed4?expires=1797148314&amp;signature=abc">
            تحميل مباشر 1080p [58.01 ميغابايت]</a>
            <h3>ترجمة Mugi</h3>
            <a href="/download/11111111-2222-3333-4444-555555555555?expires=1&amp;signature=def">
            تحميل مباشر 720p [40 ميغابايت]</a>
            <iframe src="https://www.youtube.com/embed/xyz"></iframe>
            <iframe src="https://player.example.com/embed/42"></iframe>
            <script>var s = "https:\/\/cdn.example.com\/v\/ep1.m3u8";</script>
            </body></html>
        """.trimIndent()
        val hosters = Anime3rbParser.parseHosters(doc(html), base, html)
        val downloads = hosters.filter { !it.lazy }
        assertEquals(3, downloads.size)
        assertTrue(downloads[0].name.contains("Kaede"))
        assertEquals(1080, downloads[0].streams[0].quality)
        assertTrue(downloads[0].streams[0].url.contains("signature=abc"))
        assertTrue(downloads[1].name.contains("Mugi"))
        assertTrue(hosters.any { it.lazy && it.url.contains("player.example.com") })
        assertTrue(hosters.none { it.url.contains("youtube") })
    }

    @Test
    fun streamsFromEmbed() {
        val streams = Anime3rbParser.parseStreams(
            """{"file":"https://cdn.example.com/a/720p.mp4","alt":"https://cdn.example.com/a/master.m3u8"}""",
        )
        assertEquals(2, streams.size)
        assertEquals(720, streams[0].quality)
    }

    @Test
    fun paginationDetection() {
        val html = """
            <html><body>
            <a href="/titles/blade">Blade</a>
            <a href="/titles?page=2">التالي</a>
            </body></html>
        """.trimIndent()
        val page = Anime3rbParser.parsePage(doc(html), base, 1)
        assertEquals(1, page.entries.size)
        assertTrue(page.hasNextPage)
    }
}
