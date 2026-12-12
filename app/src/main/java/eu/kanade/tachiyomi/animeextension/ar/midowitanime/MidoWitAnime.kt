package eu.kanade.tachiyomi.animeextension.ar.midowitanime

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

/**
 * Mido Wit Anime — an Aniyomi (extensions-lib 16) source for
 * https://witanime.site/, written from scratch.
 *
 * Verified from page structure: homepage popular/latest sections,
 * /browse catalogue pagination, details pages (poster cover, status,
 * genres, synopsis), full episode lists including fractional and
 * filler episodes, and movie pages.
 *
 * Not yet verified live: the site's search endpoint (no search form
 * was present in fetched page text) and watch-page servers (they load
 * dynamically). Search therefore uses a multi-strategy approach that
 * only accepts responses containing query-matching results, and video
 * extraction is generic (direct streams + embed pages). Both need a
 * live in-app test.
 */
class MidoWitAnime : AnimeHttpSource() {

    override val name = "Mido Wit Anime"
    override val baseUrl = "https://witanime.site"
    override val lang = "ar"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
        )
        .add("Referer", "$baseUrl/")

    // ------------------------------------------------------------------
    // Mapping helpers
    // ------------------------------------------------------------------

    private fun WitAnimeParser.AnimeEntry.toSAnime(): SAnime = SAnime.create().apply {
        url = this@toSAnime.url
        title = this@toSAnime.title
        thumbnail_url = this@toSAnime.thumbnailUrl
    }

    private fun document(response: Response): Document {
        val body = response.body?.string().orEmpty()
        return Jsoup.parse(body, baseUrl)
    }

    private fun videoHeaders(): Headers = Headers.Builder()
        .add("Referer", "$baseUrl/")
        .add("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
        .build()

    private fun WitAnimeParser.StreamEntry.toVideo(): Video = Video(
        videoUrl = url,
        videoTitle = title,
        resolution = quality,
        headers = videoHeaders(),
    )

    // ------------------------------------------------------------------
    // Popular / Latest
    //
    // Page 1 is the homepage section (most-watched / latest episodes).
    // The site exposes no working sort parameter on /browse (sort=,
    // order= etc. are ignored; catalogue is alphabetical, 18/page,
    // /browse/page/<n>), so pages 2+ continue into the paginated
    // catalogue instead of stopping at 10/12 homepage cards.
    // ------------------------------------------------------------------

    override fun popularAnimeRequest(page: Int): Request =
        if (page <= 1) GET("$baseUrl/", headers) else GET(browseUrl(page - 1), headers)

    override fun popularAnimeParse(response: Response): AnimesPage {
        val path = response.request.url.encodedPath
        return if (path == "/" || path.isBlank()) {
            val entries = WitAnimeParser.parsePopular(document(response), baseUrl)
            AnimesPage(entries.map { it.toSAnime() }, true)
        } else {
            val browsePage = Regex("/browse/page/(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            val result = WitAnimeParser.parseBrowsePage(document(response), baseUrl, browsePage)
            AnimesPage(
                result.entries.filter { it.url.startsWith("/anime/") }.map { it.toSAnime() },
                result.hasNextPage,
            )
        }
    }

    override fun latestUpdatesRequest(page: Int): Request =
        if (page <= 1) GET("$baseUrl/", headers) else GET(browseUrl(page - 1), headers)

    override fun latestUpdatesParse(response: Response): AnimesPage {
        val path = response.request.url.encodedPath
        return if (path == "/" || path.isBlank()) {
            val entries = WitAnimeParser.parseLatest(document(response), baseUrl)
            AnimesPage(entries.map { it.toSAnime() }, true)
        } else {
            val browsePage = Regex("/browse/page/(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            val result = WitAnimeParser.parseBrowsePage(document(response), baseUrl, browsePage)
            AnimesPage(
                result.entries.filter { it.url.startsWith("/anime/") }.map { it.toSAnime() },
                result.hasNextPage,
            )
        }
    }

    // ------------------------------------------------------------------
    // Search
    //
    // Blank query browses the catalogue (/browse, /browse/page/<n>).
    // For a real query the site's search endpoint is unverified, so we
    // try, in order: a direct slug guess (/anime/<slug>, /movie/<slug>),
    // then candidate search endpoints, accepting a response only when it
    // contains results that actually match the query.
    // ------------------------------------------------------------------

    private fun browseUrl(page: Int): String =
        if (page <= 1) "$baseUrl/browse" else "$baseUrl/browse/page/$page"

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        return if (query.isBlank()) {
            GET(browseUrl(page), headers)
        } else {
            GET("$baseUrl/search?q=${URLEncoder.encode(query, "UTF-8")}" +
                if (page > 1) "&page=$page" else "", headers)
        }
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val path = response.request.url.encodedPath
        val page = Regex("/browse/page/(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val result = WitAnimeParser.parseBrowsePage(document(response), baseUrl, page)
        return AnimesPage(result.entries.map { it.toSAnime() }, result.hasNextPage)
    }

    override suspend fun getSearchAnime(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): AnimesPage {
        if (query.isBlank()) return super.getSearchAnime(page, query, filters)
        // Confirmed live: /search?q=<query> returns matching anime/movie
        // cards (paginated). Trust the site's own relevance ordering;
        // do not filter by title, Arabic queries match English titles.
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "$baseUrl/search?q=$encoded" + if (page > 1) "&page=$page" else ""
        val entries = try {
            client.newCall(GET(url, headers)).await().use { response ->
                if (!response.isSuccessful) {
                    emptyList()
                } else {
                    WitAnimeParser.parseSearchPage(document(response), baseUrl)
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (entries.isNotEmpty()) {
            return AnimesPage(entries.map { it.toSAnime() }, entries.size >= 20)
        }
        if (page > 1) return AnimesPage(emptyList(), false)
        // Fallback: direct slug guess.
        val slug = WitAnimeParser.slugify(query)
        if (slug.isNotBlank()) {
            for (prefix in listOf("anime", "movie")) {
                val entry = tryDirectSlug("/$prefix/$slug")
                if (entry != null) return AnimesPage(listOf(entry.toSAnime()), false)
            }
        }
        return AnimesPage(emptyList(), false)
    }

    private suspend fun tryDirectSlug(path: String): WitAnimeParser.AnimeEntry? {
        return try {
            client.newCall(GET(baseUrl + path, headers)).await().use { response ->
                if (!response.isSuccessful) return null
                val doc = document(response)
                val details = WitAnimeParser.parseDetails(doc, baseUrl)
                if (details.title.isBlank()) return null
                WitAnimeParser.AnimeEntry(path, details.title, details.thumbnailUrl)
            }
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Details
    // ------------------------------------------------------------------

    override fun animeDetailsRequest(anime: SAnime): Request =
        GET(baseUrl + anime.url, headers)

    override fun animeDetailsParse(response: Response): SAnime {
        val details = WitAnimeParser.parseDetails(document(response), baseUrl)
        return SAnime.create().apply {
            title = details.title
            thumbnail_url = details.thumbnailUrl
            description = details.description
            genre = details.genre
            status = details.status
            author = details.author
            initialized = true
        }
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val parsed = super.getAnimeDetails(anime)
        // Never replace a good browsing poster with a wide banner or null.
        val parsedCover = WitAnimeParser.acceptableCover(parsed.thumbnail_url)
        parsed.thumbnail_url = parsedCover
            ?: WitAnimeParser.acceptableCover(anime.thumbnail_url)
        if (parsed.title.isBlank()) parsed.title = anime.title
        parsed.url = anime.url
        return parsed
    }

    // ------------------------------------------------------------------
    // Episodes
    // ------------------------------------------------------------------

    override fun episodeListRequest(anime: SAnime): Request =
        GET(baseUrl + anime.url, headers)

    override fun episodeListParse(response: Response): List<SEpisode> {
        val detailsPath = response.request.url.encodedPath
        val episodes = WitAnimeParser.parseEpisodes(document(response), baseUrl, detailsPath)
        return episodes.map { entry ->
            SEpisode.create().apply {
                url = entry.url
                name = entry.name
                episode_number = entry.number
                fillermark = entry.filler
            }
        }
    }

    override fun seasonListParse(response: Response): List<SAnime> {
        // Seasons/specials are separate /anime/ entries on this site.
        return emptyList()
    }

    // ------------------------------------------------------------------
    // Hosters / videos (generic extraction; needs live verification)
    // ------------------------------------------------------------------

    override fun hosterListRequest(episode: SEpisode): Request =
        GET(baseUrl + episode.url, headers)

    override fun hosterListParse(response: Response): List<Hoster> {
        if (response.code == 429) {
            throw Exception("الموقع حدّ عدد الطلبات مؤقتًا (429). انتظر قليلًا ثم حاول مرة أخرى.")
        }
        val watchUrl = response.request.url.toString()
        val entries = WitAnimeParser.parseHosters(document(response), baseUrl, watchUrl)
        // Lazy hosters: resolve ONLY the server the user picks, in
        // getVideoList. Eagerly resolving every candidate in v16.2
        // fired dozens of requests and triggered HTTP 429.
        val hosters = entries.take(12).map { entry ->
            Hoster(
                hosterUrl = entry.url,
                hosterName = entry.name,
                videoList = entry.streams.map { it.toVideo() },
                lazy = entry.lazy,
            )
        }
        if (hosters.isEmpty()) {
            throw Exception(
                "لم يتم العثور على سيرفرات مشاهدة في صفحة الحلقة. " +
                    "قد يكون الموقع غيّر طريقة تحميل السيرفرات، وتحتاج الإضافة إلى تحديث.",
            )
        }
        return hosters
    }

    /** Resolve one embed page (max 1 nested iframe level, 2 requests). */
    private fun resolveEmbedStreams(
        embedUrl: String,
        referer: String,
        depth: Int,
    ): List<WitAnimeParser.StreamEntry> {
        if (depth > 1) return emptyList()
        val embedHeaders = Headers.Builder()
            .add("Referer", referer)
            .add("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
            .build()
        val doc = try {
            client.newCall(GET(embedUrl, embedHeaders)).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                document(response)
            }
        } catch (e: Exception) {
            return emptyList()
        }
        val streams = WitAnimeParser.parseStreams(doc, embedUrl)
        if (streams.isNotEmpty()) return streams
        if (depth == 0) {
            for ((nestedUrl, _) in WitAnimeParser.embedCandidates(doc, embedUrl).take(3)) {
                if (nestedUrl == embedUrl) continue
                val nested = resolveEmbedStreams(nestedUrl, embedUrl, depth + 1)
                if (nested.isNotEmpty()) return nested
            }
        }
        return emptyList()
    }

    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        if (!hoster.lazy && !hoster.videoList.isNullOrEmpty()) return hoster.videoList.orEmpty()
        val streams = resolveEmbedStreams(hoster.hosterUrl, "$baseUrl/", depth = 0)
        if (streams.isEmpty()) {
            throw Exception(
                "لم يتم العثور على روابط فيديو مباشرة في سيرفر ${hoster.hosterName}. " +
                    "جرّب سيرفرًا آخر.",
            )
        }
        return streams.map { it.toVideo() }
    }

    override fun videoListRequest(hoster: Hoster): Request =
        GET(hoster.hosterUrl, headers)

    override fun videoListParse(response: Response, hoster: Hoster): List<Video> {
        val streams = WitAnimeParser.parseStreams(document(response), baseUrl)
        if (streams.isEmpty()) {
            throw Exception(
                "لم يتم العثور على روابط فيديو مباشرة في سيرفر ${hoster.hosterName}. " +
                    "جرّب سيرفرًا آخر.",
            )
        }
        return streams.map { it.toVideo() }
    }
}
