package eu.kanade.tachiyomi.animeextension.ar.midoanime3rb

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
 * Mido Anime3rb — an Aniyomi (extensions-lib 16) source for
 * https://anime3rb.com/, written from scratch from public pages.
 *
 * Observed structure: homepage /titles/<slug> cards, title pages with
 * poster/synopsis/status/studio and /episode/<slug>/<n> cards, episode
 * pages with subtitle-group sections and signed direct-download links
 * (/download/<uuid>?expires&signature) plus a player.
 *
 * Catalogue/search endpoints could not be confirmed from fetched text,
 * so search tries a small set of conventional shapes and only accepts
 * responses containing /titles/ cards; blank search and popular/latest
 * page 1 use the homepage, later pages try /titles?page=<n>.
 * Playback uses the signed direct links as streams; embed iframes are
 * lazy and resolved only when picked (minimal requests, avoids 429).
 */
class MidoAnime3rb : AnimeHttpSource() {

    override val name = "Mido Anime3rb"
    override val baseUrl = "https://anime3rb.com"
    override val lang = "ar"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
        )
        .add("Referer", "$baseUrl/")

    private fun Anime3rbParser.AnimeEntry.toSAnime(): SAnime = SAnime.create().apply {
        url = this@toSAnime.url
        title = this@toSAnime.title
        thumbnail_url = this@toSAnime.thumbnailUrl
    }

    private fun document(response: Response): Document =
        Jsoup.parse(response.body?.string().orEmpty(), baseUrl)

    private fun videoHeaders(): Headers = Headers.Builder()
        .add("Referer", "$baseUrl/")
        .add("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
        .build()

    private fun Anime3rbParser.StreamEntry.toVideo(): Video = Video(
        videoUrl = url,
        videoTitle = title,
        resolution = quality,
        headers = videoHeaders(),
    )

    // Popular / Latest: homepage cards first, then catalogue pages.
    private fun listRequest(page: Int): Request =
        if (page <= 1) GET("$baseUrl/", headers) else GET("$baseUrl/titles?page=$page", headers)

    private fun listParse(response: Response): AnimesPage {
        val page = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val result = Anime3rbParser.parsePage(document(response), baseUrl, page)
        return AnimesPage(result.entries.map { it.toSAnime() }, page == 1 || result.hasNextPage)
    }

    override fun popularAnimeRequest(page: Int): Request = listRequest(page)
    override fun popularAnimeParse(response: Response): AnimesPage = listParse(response)
    override fun latestUpdatesRequest(page: Int): Request = listRequest(page)
    override fun latestUpdatesParse(response: Response): AnimesPage = listParse(response)

    // Search
    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request =
        if (query.isBlank()) {
            listRequest(page)
        } else {
            GET("$baseUrl/titles?search=${URLEncoder.encode(query, "UTF-8")}&page=$page", headers)
        }

    override fun searchAnimeParse(response: Response): AnimesPage = listParse(response)

    override suspend fun getSearchAnime(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): AnimesPage {
        if (query.isBlank()) return super.getSearchAnime(page, query, filters)
        val encoded = URLEncoder.encode(query, "UTF-8")
        val candidates = listOf(
            "$baseUrl/titles?search=$encoded&page=$page",
            "$baseUrl/search?q=$encoded&page=$page",
            "$baseUrl/titles?q=$encoded&page=$page",
            "$baseUrl/search?query=$encoded&page=$page",
        )
        for (url in candidates) {
            val entries = try {
                client.newCall(GET(url, headers)).await().use { response ->
                    if (!response.isSuccessful) {
                        emptyList()
                    } else {
                        Anime3rbParser.parseCards(document(response), baseUrl)
                    }
                }
            } catch (e: Exception) {
                emptyList()
            }
            if (entries.isNotEmpty()) {
                return AnimesPage(entries.map { it.toSAnime() }, entries.size >= 20)
            }
        }
        if (page > 1) return AnimesPage(emptyList(), false)
        // Fallback: direct slug guess /titles/<slug>.
        val slug = Anime3rbParser.slugify(query)
        if (slug.isNotBlank()) {
            val path = "/titles/$slug"
            try {
                client.newCall(GET(baseUrl + path, headers)).await().use { response ->
                    if (response.isSuccessful) {
                        val details = Anime3rbParser.parseDetails(document(response), baseUrl)
                        if (details.title.isNotBlank()) {
                            val entry = Anime3rbParser.AnimeEntry(path, details.title, details.thumbnailUrl)
                            return AnimesPage(listOf(entry.toSAnime()), false)
                        }
                    }
                }
            } catch (e: Exception) {
                // fall through to empty
            }
        }
        return AnimesPage(emptyList(), false)
    }

    // Details
    override fun animeDetailsRequest(anime: SAnime): Request =
        GET(baseUrl + anime.url, headers)

    override fun animeDetailsParse(response: Response): SAnime {
        val details = Anime3rbParser.parseDetails(document(response), baseUrl)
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
        if (parsed.thumbnail_url.isNullOrBlank()) parsed.thumbnail_url = anime.thumbnail_url
        if (parsed.title.isBlank()) parsed.title = anime.title
        parsed.url = anime.url
        return parsed
    }

    // Episodes
    override fun episodeListRequest(anime: SAnime): Request =
        GET(baseUrl + anime.url, headers)

    override fun episodeListParse(response: Response): List<SEpisode> {
        val slug = response.request.url.encodedPath
            .removePrefix("/titles/").substringBefore('/').ifBlank { null }
        return Anime3rbParser.parseEpisodes(document(response), baseUrl, slug).map { entry ->
            SEpisode.create().apply {
                url = entry.url
                name = entry.name
                episode_number = entry.number
            }
        }
    }

    override fun seasonListParse(response: Response): List<SAnime> = emptyList()

    // Hosters / videos
    override fun hosterListRequest(episode: SEpisode): Request =
        GET(baseUrl + episode.url, headers)

    override fun hosterListParse(response: Response): List<Hoster> {
        if (response.code == 429) {
            throw Exception("الموقع حدّ عدد الطلبات مؤقتًا (429). انتظر قليلًا ثم حاول مرة أخرى.")
        }
        val body = response.body?.string().orEmpty()
        val doc = Jsoup.parse(body, baseUrl)
        val entries = Anime3rbParser.parseHosters(doc, baseUrl, body)
        if (entries.isEmpty()) {
            throw Exception(
                "لم يتم العثور على سيرفرات مشاهدة في صفحة الحلقة. " +
                    "قد يكون الموقع غيّر طريقة تحميل السيرفرات، وتحتاج الإضافة إلى تحديث.",
            )
        }
        return entries.map { entry ->
            Hoster(
                hosterUrl = entry.url,
                hosterName = entry.name,
                videoList = entry.streams.map { it.toVideo() },
                lazy = entry.lazy,
            )
        }
    }

    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        if (!hoster.lazy && !hoster.videoList.isNullOrEmpty()) return hoster.videoList.orEmpty()
        val streams = try {
            val embedHeaders = Headers.Builder()
                .add("Referer", "$baseUrl/")
                .add("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
                .build()
            client.newCall(GET(hoster.hosterUrl, embedHeaders)).execute().use { response ->
                if (!response.isSuccessful) {
                    emptyList()
                } else {
                    Anime3rbParser.parseStreams(response.body?.string().orEmpty())
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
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
        val streams = Anime3rbParser.parseStreams(response.body?.string().orEmpty())
        if (streams.isEmpty()) {
            throw Exception(
                "لم يتم العثور على روابط فيديو مباشرة في سيرفر ${hoster.hosterName}. " +
                    "جرّب سيرفرًا آخر.",
            )
        }
        return streams.map { it.toVideo() }
    }
}
