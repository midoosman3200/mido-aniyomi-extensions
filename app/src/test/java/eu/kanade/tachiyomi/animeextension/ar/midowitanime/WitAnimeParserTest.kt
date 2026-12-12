package eu.kanade.tachiyomi.animeextension.ar.midowitanime

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WitAnimeParserTest {

    private val base = "https://witanime.site"

    private fun doc(html: String) = Jsoup.parse(html, base)

    private val homepage = """
        <html><body>
        <div class="hero">
          <a href="/anime/hero-show"><img src="https://images.witanime.site/banners/hero.jpg" alt="Hero Show"></a>
        </div>
        <h1>الأكثر مشاهدة</h1>
        <div>
          <a href="/watch/one-piece/1180"><img src="https://images.witanime.site/posters/one-piece.jpg" alt="One Piece">One Piece الحلقة 1180</a>
          <a href="/watch/naruto/220"><img src="https://images.witanime.site/posters/naruto.jpg" alt="Naruto">Naruto الحلقة 220</a>
        </div>
        <h1>أحدث الحلقات</h1>
        <div>
          <a href="/watch/one-piece/1180"><img src="https://images.witanime.site/posters/one-piece.jpg" alt="One Piece"><h3>One Piece</h3>1 One Piece الحلقة 1180 9.10</a>
          <a href="/watch/jujutsu-kaisen/47"><img src="https://images.witanime.site/posters/jjk.jpg" alt="Jujutsu Kaisen"><h3>Jujutsu Kaisen</h3>Jujutsu Kaisen الحلقة 47</a>
          <a href="/watch/one-piece/1179"><img src="https://images.witanime.site/posters/one-piece.jpg" alt="One Piece">One Piece الحلقة 1179</a>
        </div>
        <h1>أحدث الأفلام</h1>
        <div>
          <a href="/movie/some-movie"><img src="https://images.witanime.site/posters/movie.jpg" alt="Some Movie">Some Movie</a>
        </div>
        <h1>أكثر الأنميات مشاهدة</h1>
        <div>
          <a href="/anime/one-piece"><img src="https://images.witanime.site/posters/one-piece.jpg" alt="One Piece"><h3>One Piece</h3>1 One Piece 9.10</a>
          <a href="/anime/naruto"><img src="https://images.witanime.site/banners/naruto-wide.jpg" alt="Naruto"><h3>Naruto</h3>2 Naruto 8.50</a>
          <a href="/anime/bleach"><img data-src="https://images.witanime.site/posters/bleach.jpg" alt="Bleach"><h3>Bleach</h3>3 Bleach</a>
        </div>
        <h1>أكثر الأفلام مشاهدة</h1>
        <div>
          <a href="/movie/popular-movie"><img src="https://images.witanime.site/posters/pm.jpg" alt="Popular Movie">Popular Movie</a>
        </div>
        </body></html>
    """.trimIndent()

    @Test
    fun `popular comes from most watched anime section and rejects banners`() {
        val entries = WitAnimeParser.parsePopular(doc(homepage), base)
        assertEquals(listOf("/anime/one-piece", "/anime/naruto", "/anime/bleach"), entries.map { it.url })
        assertEquals("One Piece", entries[0].title)
        assertEquals("https://images.witanime.site/posters/one-piece.jpg", entries[0].thumbnailUrl)
        // Naruto card only has a wide banner: cover must be null, not the banner.
        assertNull(entries[1].thumbnailUrl)
        // Lazy-loaded poster via data-src is picked up.
        assertEquals("https://images.witanime.site/posters/bleach.jpg", entries[2].thumbnailUrl)
    }

    @Test
    fun `latest maps watch links to anime entries deduped by slug`() {
        val entries = WitAnimeParser.parseLatest(doc(homepage), base)
        assertEquals(listOf("/anime/one-piece", "/anime/jujutsu-kaisen"), entries.map { it.url })
        assertEquals("One Piece", entries[0].title)
        assertEquals("Jujutsu Kaisen", entries[1].title)
    }

    private val detailsPage = """
        <html><head><title>One Piece | WitAnime</title></head><body>
        <div class="hero"><img src="https://images.witanime.site/banners/one-piece-wide.jpg"></div>
        <img src="https://images.witanime.site/posters/one-piece.jpg" alt="One Piece">
        <h1>One Piece</h1>
        <div>One Piece: Wan Pisu</div>
        <div>TV مستمر 9.10</div>
        <p>قصة قصيرة.</p>
        <p>يبحر مونكي دي لوفي مع طاقمه في البحار بحثًا عن الكنز الأسطوري ون بيس ليصبح ملك القراصنة،
        ويواجهون في طريقهم أعداء أقوياء وجزرًا غريبة ومغامرات لا تنتهي في عالم واسع مليء بالأسرار.</p>
        <div><span>الاستوديو</span><span>Toei Animation</span></div>
        <div><span>البلد</span><span>اليابان</span></div>
        <div><span>المصدر</span><span>مانجا</span></div>
        <div><span>الحلقات</span><span>1180</span></div>
        <div><span>السنة</span><span>1999</span></div>
        <div>الأنواع: أكشن، مغامرات، كوميديا</div>
        <div>التصنيف العمري: +13</div>
        <div class="episodes">
          <a href="/watch/one-piece/1">الحلقة 1</a>
          <a href="/watch/one-piece/2">الحلقة 2 فيلر</a>
          <a href="/watch/one-piece/1022.5">الحلقة 1022.5</a>
          <a href="/watch/one-piece/1180">الحلقة 1180</a>
        </div>
        <div class="episodes-duplicate">
          <a href="/watch/one-piece/1">1</a>
          <a href="/watch/one-piece/2">2</a>
          <a href="/watch/one-piece/1022.5">1022.5</a>
          <a href="/watch/one-piece/1180">1180</a>
        </div>
        </body></html>
    """.trimIndent()

    @Test
    fun `details prefer poster over banner and parse status genres synopsis`() {
        val details = WitAnimeParser.parseDetails(doc(detailsPage), base)
        assertEquals("One Piece", details.title)
        assertEquals("https://images.witanime.site/posters/one-piece.jpg", details.thumbnailUrl)
        assertEquals(WitAnimeParser.STATUS_ONGOING, details.status)
        assertEquals("أكشن, مغامرات, كوميديا", details.genre)
        assertEquals("Toei Animation", details.author)
        assertTrue(details.description!!.contains("مونكي دي لوفي"))
    }

    @Test
    fun `completed status is parsed`() {
        val html = detailsPage.replace("TV مستمر 9.10", "TV مكتمل 7.80")
        val details = WitAnimeParser.parseDetails(doc(html), base)
        assertEquals(WitAnimeParser.STATUS_COMPLETED, details.status)
    }

    @Test
    fun `episodes dedupe by href keep fractional and filler descending`() {
        val episodes = WitAnimeParser.parseEpisodes(doc(detailsPage), base, "/anime/one-piece")
        assertEquals(4, episodes.size)
        assertEquals(listOf(1180f, 1022.5f, 2f, 1f), episodes.map { it.number })
        assertEquals("الحلقة 1022.5", episodes[1].name)
        assertTrue(episodes[2].filler)
        assertEquals("الحلقة 2 فيلر", episodes[2].name)
        assertFalse(episodes[0].filler)
    }

    @Test
    fun `episodes handle 1200 duplicated entries`() {
        val links = StringBuilder()
        for (i in 1..1201) {
            links.append("""<a href="/watch/big-show/$i">الحلقة $i</a>""")
        }
        for (i in 1..1201) {
            links.append("""<a href="/watch/big-show/$i">$i</a>""")
        }
        val html = "<html><body><h1>Big Show</h1>$links</body></html>"
        val episodes = WitAnimeParser.parseEpisodes(doc(html), base, "/anime/big-show")
        assertEquals(1201, episodes.size)
        assertEquals(1201f, episodes.first().number)
        assertEquals(1f, episodes.last().number)
    }

    @Test
    fun `movie details produce a single movie episode`() {
        val episodes = WitAnimeParser.parseEpisodes(doc(detailsPage), base, "/movie/some-movie")
        assertEquals(1, episodes.size)
        assertEquals("/watch/movie/some-movie", episodes[0].url)
        assertEquals("الفيلم", episodes[0].name)
    }

    @Test
    fun `browse page parses entries and next page`() {
        val cards = (1..18).joinToString("") { i ->
            """<a href="/anime/show-$i"><img src="https://images.witanime.site/posters/$i.jpg" alt="Show $i">Show $i</a>"""
        }
        val html = """
            <html><body>$cards
            <nav>
              <a href="/browse/page/1">1</a>
              <a href="/browse/page/2">2</a>
              <a href="/browse/page/115">115</a>
              <a href="/browse/page/2">التالي</a>
            </nav></body></html>
        """.trimIndent()
        val page1 = WitAnimeParser.parseBrowsePage(doc(html), base, 1)
        assertEquals(18, page1.entries.size)
        assertTrue(page1.hasNextPage)
        val last = WitAnimeParser.parseBrowsePage(doc(html), base, 115)
        assertFalse(last.hasNextPage)
    }

    @Test
    fun `slugify and search matching`() {
        assertEquals("one-piece", WitAnimeParser.slugify("One Piece"))
        assertEquals("jujutsu-kaisen-2nd-season", WitAnimeParser.slugify("  Jujutsu Kaisen: 2nd Season! "))
        assertEquals("", WitAnimeParser.slugify("ون بيس"))

        val html = """
            <html><body>
            <a href="/anime/one-piece"><img src="https://images.witanime.site/posters/op.jpg" alt="One Piece">One Piece</a>
            <a href="/anime/naruto"><img src="https://images.witanime.site/posters/n.jpg" alt="Naruto">Naruto</a>
            </body></html>
        """.trimIndent()
        val results = WitAnimeParser.parseSearchResults(doc(html), base, "one piece")
        assertEquals(listOf("/anime/one-piece"), results.map { it.url })
        // A response with no matching results must be rejected entirely.
        assertTrue(WitAnimeParser.parseSearchResults(doc(html), base, "bleach").isEmpty())
    }

    @Test
    fun `watch page extracts direct streams and embed hosters`() {
        val html = """
            <html><body>
            <h1>One Piece الحلقة 1180</h1>
            <iframe src="https://streamwish.to/e/abc123" title="Server 1"></iframe>
            <div data-embed="https://filemoon.sx/e/xyz">سيرفر 720p</div>
            <script>
              var sources = [
                {file: "https://cdn.example.com/hls/one-piece-1180-1080p.m3u8"},
                {file: "https:\/\/cdn.example.com\/hls\/one-piece-1180-720p.m3u8?token=abc"}
              ];
            </script>
            <a href="https://dl.example.com/files/ep1180-480p.mp4">تحميل 480p</a>
            </body></html>
        """.trimIndent()
        val hosters = WitAnimeParser.parseHosters(doc(html), base, "$base/watch/one-piece/1180")

        val direct = hosters.first { it.streams.any { s -> s.url.endsWith("1080p.m3u8") } }
        assertFalse(direct.lazy)
        assertEquals(listOf(1080, 720), direct.streams.map { it.quality })
        assertTrue(direct.streams[1].url.contains("token=abc"))

        val embeds = hosters.filter { it.lazy }
        assertEquals(2, embeds.size)
        assertTrue(embeds.any { it.url == "https://streamwish.to/e/abc123" })
        assertTrue(embeds.any { it.url == "https://filemoon.sx/e/xyz" })

        val download = hosters.first { it.streams.any { s -> s.url.endsWith(".mp4") } }
        assertEquals(480, download.streams[0].quality)
    }

    @Test
    fun `embed page streams are extracted with quality`() {
        val html = """
            <html><body>
            <video src="https://cdn2.example.com/v/movie-720p.mp4"></video>
            <script>var u = "https://cdn2.example.com/v/movie-1080p.m3u8";</script>
            </body></html>
        """.trimIndent()
        val streams = WitAnimeParser.parseStreams(doc(html), base)
        assertEquals(listOf(1080, 720), streams.map { it.quality })
    }

    @Test
    fun `cover acceptance rejects banners`() {
        assertNull(WitAnimeParser.acceptableCover("https://images.witanime.site/banners/x.jpg"))
        assertEquals(
            "https://images.witanime.site/posters/x.jpg",
            WitAnimeParser.acceptableCover("https://images.witanime.site/posters/x.jpg"),
        )
        assertNull(WitAnimeParser.acceptableCover(null))
    }

    @Test
    fun `search page returns all result cards including movies`() {
        val html = """
            <html><body><h1>بحث: one piece</h1>
            <a href="/anime/one-piece"><img src="https://images.witanime.site/posters/op.jpg" alt="One Piece"><h3>One Piece</h3>TV One Piece 1999 9.1</a>
            <a href="/movie/one-piece-film-red"><img src="https://images.witanime.site/posters/red.jpg" alt="One Piece Film Red"><h3>One Piece Film Red</h3>فيلم 2022 8.1</a>
            </body></html>
        """.trimIndent()
        val results = WitAnimeParser.parseSearchPage(doc(html), base)
        assertEquals(listOf("/anime/one-piece", "/movie/one-piece-film-red"), results.map { it.url })
    }

    @Test
    fun `watch page finds servers in buttons onclick base64 and script json`() {
        val b64 = java.util.Base64.getEncoder()
            .encodeToString("https://vidhide.com/embed/xyz789".toByteArray())
        val html = """
            <html><body>
            <h1>One Piece الحلقة 1180</h1>
            <button data-link="https://streamwish.to/e/abc" >سيرفر 1</button>
            <button onclick="playVideo('https://doodstream.com/e/def456')">سيرفر 2</button>
            <div data-embed-url="$b64">سيرفر 3</div>
            <script>
              window.__servers = [{"name":"S4","url":"https:\/\/filemoon.sx\/e\/ghi789"}];
            </script>
            <a href="https://facebook.com/witanime">فيسبوك</a>
            <img src="https://images.witanime.site/posters/op.jpg">
            </body></html>
        """.trimIndent()
        val hosters = WitAnimeParser.parseHosters(doc(html), base, "$base/watch/one-piece/1180")
        val urls = hosters.map { it.url }
        assertTrue(urls.contains("https://streamwish.to/e/abc"))
        assertTrue(urls.contains("https://doodstream.com/e/def456"))
        assertTrue(urls.contains("https://vidhide.com/embed/xyz789"))
        assertTrue(urls.contains("https://filemoon.sx/e/ghi789"))
        assertFalse(urls.any { it.contains("facebook") || it.contains("images.witanime") })
    }

    @Test
    fun `junk urls are not treated as servers`() {
        val html = """
            <html><body>
            <a href="https://example.com/about">حول</a>
            <div data-link="https://ads.example.net/banner">إعلان</div>
            <script>var x = "https://tracker.example.org/pixel";</script>
            <button data-link="https://uqload.com/embed-abc.html">سيرفر</button>
            </body></html>
        """.trimIndent()
        val hosters = WitAnimeParser.parseHosters(doc(html), base, "$base/watch/one-piece/1")
        assertEquals(listOf("https://uqload.com/embed-abc.html"), hosters.map { it.url })
    }

    @Test
    fun `known hoster detection`() {
        assertTrue(WitAnimeParser.isKnownHoster("https://streamwish.to/e/abc"))
        assertTrue(WitAnimeParser.isKnownHoster("https://ok.ru/videoembed/123"))
        assertFalse(WitAnimeParser.isKnownHoster("https://example.com/e/abc"))
        // Servers observed on the live watch page.
        assertTrue(WitAnimeParser.isKnownHoster("https://hgcloud.to/e/abc"))
        assertTrue(WitAnimeParser.isKnownHoster("https://videa.hu/player?v=abc"))
        assertTrue(WitAnimeParser.isKnownHoster("https://yourupload.com/embed/abc"))
    }

    @Test
    fun `embedded json servers are extracted with names and quality`() {
        val html = """
            <html><body><div>السيرفر:</div>
            <script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"servers":[
              {"name":"mega","quality":"FHD","url":"https://mega.example/embed/aaa"},
              {"name":"google","quality":"FHD","embed":"https://drive.example/file/d/FILEID123456/preview"},
              {"name":"hgcloud","url":"https://hgcloud.to/e/bbb"},
              {"name":"videa","link":"https://videa.hu/player?v=ccc"},
              {"name":"mail","src":"https://my.mail.example/video/embed/ddd"}
            ],"poster":"https://images.witanime.site/posters/op.jpg"}}}
            </script></body></html>
        """.trimIndent()
        val hosters = WitAnimeServers.parseServersFromText(html, base, "$base/watch/one-piece/1")
        assertEquals(
            listOf("Mega - 1080p", "Google - 1080p", "Hgcloud", "Videa", "Mail"),
            hosters.map { it.name },
        )
        assertTrue(hosters.all { it.lazy })
    }

    @Test
    fun `rsc escaped payload servers are extracted`() {
        val payload = """self.__next_f.push([1,"{\"servers\":[{\"name\":\"yonaplay\",\"url\":\"https:\/\/yonaplay.example\/embed\/xyz\"},{\"name\":\"yourupload\",\"url\":\"https:\/\/yourupload.com\/embed\/abc\"}]}"])"""
        val hosters = WitAnimeServers.parseServersFromText(payload, base, "$base/watch/one-piece/1")
        assertEquals(listOf("Yonaplay", "Yourupload"), hosters.map { it.name })
        assertEquals("https://yonaplay.example/embed/xyz", hosters[0].url)
    }

    @Test
    fun `api json response servers are extracted`() {
        val json = """{"episode":{"qualities":[{"quality":"HD","servers":[
            {"server":"hgcloud","embedUrl":"https://hgcloud.to/e/zzz"},
            {"server":"google","embedUrl":"https://drive.example/file/d/FILEID123456/preview"}
        ]}]}}"""
        val hosters = WitAnimeServers.parseServersFromText(json, base, "$base/watch/one-piece/1180")
        assertEquals(2, hosters.size)
        assertTrue(hosters[0].name.startsWith("Hgcloud"))
    }

    @Test
    fun `packed js stream is unpacked`() {
        // payload words: file https://cdn.example.com/v/1080p.m3u8
        val html = """<script>eval(function(p,a,c,k,e,d){}('0:"1"',2,2,'file|https://cdn.example.com/v/1080p.m3u8'.split('|')))</script>"""
        val unpacked = WitAnimeServers.unpackPackedJs(html)
        assertTrue(unpacked!!.contains("https://cdn.example.com/v/1080p.m3u8"))
        val streams = WitAnimeParser.parseStreams(doc(html), base)
        assertEquals(1, streams.size)
        assertEquals(1080, streams[0].quality)
    }

    @Test
    fun `drive id and video info parsing`() {
        assertEquals(
            "FILEID123456",
            WitAnimeServers.driveFileId("https://drive.example/file/d/FILEID123456/preview"),
        )
        val body = "status=ok&fmt_stream_map=" +
            java.net.URLEncoder.encode(
                "22|https://cdn.example.com/v720.mp4,18|https://cdn.example.com/v360.mp4",
                "UTF-8",
            )
        val streams = WitAnimeServers.parseDriveVideoInfo(body)
        assertEquals(listOf(720, 360), streams.map { it.quality })
    }

    @Test
    fun `mail metadata parsing`() {
        val json = """{"videos":[{"key":"hd","url":"https://cdn.example.com/m720.mp4"},
            {"key":"sd","url":"https://cdn.example.com/m480.mp4"}]}"""
        val streams = WitAnimeServers.parseMailMetadata(json)
        assertEquals(listOf(720, 480), streams.map { it.quality })
        val meta = WitAnimeServers.mailMetadataUrl(
            """<script>var c={"metadataUrl":"https://my.mail.example/video/meta/123"}</script>""",
        )
        assertEquals("https://my.mail.example/video/meta/123", meta)
    }

    @Test
    fun `api endpoints and build id discovery`() {
        val html = """<script>fetch("/api/watch/servers");var b={"buildId":"abc123"}</script>"""
        assertEquals(listOf("$base/api/watch/servers"), WitAnimeServers.apiEndpointsIn(html, base))
        assertEquals("abc123", WitAnimeServers.nextBuildId(html))
    }
}
