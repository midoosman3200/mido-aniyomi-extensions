package eu.kanade.tachiyomi.animeextension.ar.midoanime4up

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Pure HTML parsing for Anime4Up (WordPress), from observed structure:
 * anime4up.bond is a landing page linking to the live mirror; anime
 * pages are /anime/<slug>/ with wp-content/uploads posters, homepage
 * sections "الأنميات المثبتة / أخر الحلقات المضافة / أحدث الأنميات".
 * Episode/watch markup could not be confirmed from fetched text, so
 * episode and hoster extraction is pattern-based (episode links with
 * الحلقة <n>, embed iframes, direct m3u8/mp4, server buttons).
 */
object Anime4UpParser {

    const val STATUS_UNKNOWN = 0
    const val STATUS_ONGOING = 1
    const val STATUS_COMPLETED = 2

    data class AnimeEntry(val url: String, val title: String, val thumbnailUrl: String?)
    data class AnimeDetails(
        val title: String,
        val thumbnailUrl: String?,
        val description: String?,
        val genre: String?,
        val status: Int,
        val author: String?,
    )
    data class EpisodeEntry(val url: String, val name: String, val number: Float)
    data class StreamEntry(val url: String, val title: String, val quality: Int?)
    data class HosterEntry(
        val name: String,
        val url: String,
        val streams: List<StreamEntry>,
        val lazy: Boolean,
    )
    data class PageResult(val entries: List<AnimeEntry>, val hasNextPage: Boolean)

    private val ANIME_PATH = Regex("^/anime/[^/]+/?$")
    private val EPISODE_NUM = Regex("الحلقة\\s*([0-9]+(?:\\.[0-9]+)?)")
    private val STREAM_URL = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val QUALITY = Regex("""(2160|1440|1080|720|480|360|240)\s*p""", RegexOption.IGNORE_CASE)

    fun pathOf(url: String): String = try {
        URI(url).path ?: url
    } catch (e: Exception) {
        url.substringBefore('?')
    }

    fun absoluteUrl(href: String, baseUrl: String): String {
        val clean = href.trim().replace("&amp;", "&")
        if (clean.isEmpty()) return clean
        return try {
            URI(baseUrl.trimEnd('/') + "/").resolve(clean).toString()
        } catch (e: Exception) {
            clean
        }
    }

    private fun imageUrl(element: Element, baseUrl: String): String? {
        val img = element.selectFirst("img") ?: return null
        for (attr in listOf("data-src", "data-lazy-src", "srcset", "src")) {
            val raw = img.attr(attr).trim()
            if (raw.isBlank() || raw.startsWith("data:")) continue
            val first = raw.substringBefore(',').trim().substringBefore(' ')
            if (first.isNotBlank()) return absoluteUrl(first, baseUrl)
        }
        return null
    }

    fun parseCards(doc: Document, baseUrl: String): List<AnimeEntry> {
        val seen = LinkedHashMap<String, AnimeEntry>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(absoluteUrl(a.attr("href"), baseUrl))
            if (!ANIME_PATH.matches(path)) continue
            val container = a.parents().firstOrNull { it.selectFirst("img") != null } ?: a
            val thumb = imageUrl(container, baseUrl) ?: imageUrl(a, baseUrl)
            val title = a.attr("title").ifBlank {
                a.selectFirst("img")?.attr("alt").orEmpty()
            }.ifBlank { a.text() }.replace(Regex("\\s+"), " ").trim()
                .removePrefix("انمي ").removePrefix("أنمي ")
                .replace(Regex("\\s+مترجم.*$"), "").trim()
            if (title.isBlank() || title in setOf("TV", "ONA", "Movie", "OVA")) continue
            val existing = seen[path]
            if (existing == null || (existing.thumbnailUrl == null && thumb != null)) {
                seen[path] = AnimeEntry(path, title, thumb ?: existing?.thumbnailUrl)
            }
        }
        return seen.values.toList()
    }

    fun parsePage(doc: Document, baseUrl: String, page: Int): PageResult {
        val entries = parseCards(doc, baseUrl)
        val hasNext = doc.select("a[href]").any { a ->
            val href = a.attr("href")
            href.contains("/page/${page + 1}") || href.contains("paged=${page + 1}") ||
                a.text().trim() in setOf("التالي", "Next", "›", "»")
        }
        return PageResult(entries, hasNext && entries.isNotEmpty())
    }

    fun parseDetails(doc: Document, baseUrl: String): AnimeDetails {
        val title = doc.selectFirst("h1")?.text()?.replace(Regex("\\s+"), " ")?.trim()
            ?.removePrefix("انمي ")?.removePrefix("أنمي ")
            ?.replace(Regex("\\s+مترجم.*$"), "")?.trim().orEmpty()
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.let { absoluteUrl(it, baseUrl) }
            ?: doc.select("img[src], img[data-src]").firstOrNull {
                val src = it.attr("data-src").ifBlank { it.attr("src") }
                src.contains("wp-content/uploads")
            }?.let { absoluteUrl(it.attr("data-src").ifBlank { it.attr("src") }, baseUrl) }
        val bodyText = doc.body()?.text()?.replace(Regex("\\s+"), " ").orEmpty()
        val status = when {
            bodyText.contains("منتهي") || bodyText.contains("مكتمل") -> STATUS_COMPLETED
            bodyText.contains("مستمر") || bodyText.contains("قيد العرض") -> STATUS_ONGOING
            else -> STATUS_UNKNOWN
        }
        val description = doc.select("p, div").asSequence()
            .map { it.ownText().replace(Regex("\\s+"), " ").trim() }
            .filter { it.length > 80 && it.any { c -> c in '؀'..'ۿ' } }
            .filterNot { it.contains("المواسم") || it.contains("الأعمال والمواسم") }
            .maxByOrNull { it.length }
        val genres = doc.select("a[href*=/genre], a[href*=/category], a[href*=/tag]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        return AnimeDetails(
            title = title,
            thumbnailUrl = poster,
            description = description,
            genre = genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
            status = status,
            author = null,
        )
    }

    fun parseEpisodes(doc: Document, baseUrl: String): List<EpisodeEntry> {
        val seen = LinkedHashMap<String, EpisodeEntry>()
        for (a in doc.select("a[href]")) {
            val href = absoluteUrl(a.attr("href"), baseUrl)
            val path = pathOf(href)
            if (ANIME_PATH.matches(path)) continue
            val text = a.text().replace(Regex("\\s+"), " ").trim()
            val number = EPISODE_NUM.find(text)?.groupValues?.get(1)?.toFloatOrNull()
                ?: Regex("episode[-_/]([0-9]+(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE)
                    .find(path)?.groupValues?.get(1)?.toFloatOrNull()
                ?: continue
            if (!path.contains("episode") && !text.contains("الحلقة")) continue
            val numLabel = if (number % 1f == 0f) number.toInt().toString() else number.toString()
            seen.putIfAbsent(path, EpisodeEntry(path, "الحلقة $numLabel", number))
        }
        return seen.values.sortedByDescending { it.number }
    }

    fun parseHosters(doc: Document, baseUrl: String, html: String): List<HosterEntry> {
        val hosters = mutableListOf<HosterEntry>()
        val known = mutableSetOf<String>()
        for (match in STREAM_URL.findAll(html.replace("\\/", "/"))) {
            val url = match.value
            if (!known.add(url)) continue
            val quality = QUALITY.find(url)?.groupValues?.get(1)?.toIntOrNull()
            hosters.add(
                HosterEntry(
                    name = quality?.let { "مباشر ${it}p" } ?: "مباشر",
                    url = url,
                    streams = listOf(StreamEntry(url, "مباشر", quality)),
                    lazy = false,
                ),
            )
        }
        // Server buttons carrying embed URLs in data attributes.
        for (element in doc.select("[data-embed], [data-src], [data-link], [data-url], [data-server]")) {
            for (attr in listOf("data-embed", "data-src", "data-link", "data-url")) {
                val raw = element.attr(attr).trim()
                if (!raw.startsWith("http")) continue
                val url = absoluteUrl(raw, baseUrl)
                if (!known.add(url)) continue
                val name = element.text().replace(Regex("\\s+"), " ").trim()
                    .ifBlank { try { URI(url).host.orEmpty() } catch (e: Exception) { "سيرفر" } }
                hosters.add(HosterEntry(name = name, url = url, streams = emptyList(), lazy = true))
            }
        }
        for (iframe in doc.select("iframe[src], iframe[data-src]")) {
            val src = absoluteUrl(iframe.attr("data-src").ifBlank { iframe.attr("src") }, baseUrl)
            if (src.isBlank() || !known.add(src)) continue
            val host = try { URI(src).host.orEmpty() } catch (e: Exception) { "" }
            if (host.isBlank()) continue
            if (listOf("facebook", "twitter", "youtube.com/embed", "disqus", "recaptcha")
                    .any { host.contains(it) || src.contains(it) }
            ) continue
            hosters.add(HosterEntry(name = host, url = src, streams = emptyList(), lazy = true))
        }
        return hosters.distinctBy { it.url }.take(16)
    }

    fun parseStreams(html: String): List<StreamEntry> {
        val clean = html.replace("\\/", "/")
        return STREAM_URL.findAll(clean).map { it.value }.distinct().map { url ->
            val quality = QUALITY.find(url)?.groupValues?.get(1)?.toIntOrNull()
            StreamEntry(url, quality?.let { "${it}p" } ?: "فيديو", quality)
        }.toList()
    }

    fun slugify(query: String): String = query.lowercase().trim()
        .replace(Regex("[^a-z0-9]+"), "-").trim('-')
}
