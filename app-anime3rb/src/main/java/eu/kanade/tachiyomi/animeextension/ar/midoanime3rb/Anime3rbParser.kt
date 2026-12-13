package eu.kanade.tachiyomi.animeextension.ar.midoanime3rb

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Pure HTML parsing for anime3rb.com, written from observed page structure:
 *  - title pages:   /titles/<slug>   (poster on images.anime3rb.com,
 *    Arabic synopsis, status/studio table, episode cards)
 *  - episode pages: /episode/<slug>/<number>  (subtitle-group sections,
 *    signed direct-download links /download/<uuid>?expires&signature,
 *    full episode list)
 *  - homepage cards link to /titles/<slug> with poster + genres + score.
 *
 * Returns plain data classes so it can be unit-tested without the app.
 */
object Anime3rbParser {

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

    private val TITLE_PATH = Regex("^/titles/[^/]+/?$")
    private val EPISODE_PATH = Regex("^/episode/([^/]+)/([0-9]+(?:\\.[0-9]+)?)/?$")
    private val DOWNLOAD_PATH = Regex("^/download/[^/]+")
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

    private fun cleanCardTitle(raw: String): String {
        var text = raw.replace(Regex("\\s+"), " ").trim()
        // Card text: "<Title> <genres...> <season year> <score> <n> حلقة <synopsis>"
        // Keep only up to the first Arabic genre/season marker when present.
        val cut = Regex(
            "\\s+(?:أكشن|مغامرة|كوميدي|دراما|خيال|رومانسي|رعب|غموض|شونين|سينين|شوجو|جوسي|رياضة|مدرسي|تاريخي|بوليسي|نفسي|تشويق|أساطير|إيسيكاي|ربيع|صيف|خريف|شتاء)\\b",
        ).find(text)
        if (cut != null && cut.range.first > 0) text = text.substring(0, cut.range.first).trim()
        return text.removePrefix("بوستر ").trim()
    }

    /** All /titles/<slug> cards on a page (homepage, catalogue, search, similar). */
    fun parseCards(doc: Document, baseUrl: String): List<AnimeEntry> {
        val seen = LinkedHashMap<String, AnimeEntry>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(absoluteUrl(a.attr("href"), baseUrl))
            if (!TITLE_PATH.matches(path)) continue
            val container = a.parents().firstOrNull { it.selectFirst("img") != null } ?: a
            val thumb = imageUrl(container, baseUrl) ?: imageUrl(a, baseUrl)
            val rawTitle = a.attr("title").ifBlank {
                a.selectFirst("img")?.attr("alt").orEmpty()
            }.ifBlank { a.text() }
            val title = cleanCardTitle(rawTitle)
            if (title.isBlank()) continue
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
            href.contains("page=${page + 1}") || href.contains("/page/${page + 1}") ||
                a.text().trim() in setOf("التالي", "Next", "›", "»")
        }
        return PageResult(entries, hasNext && entries.isNotEmpty())
    }

    fun parseDetails(doc: Document, baseUrl: String): AnimeDetails {
        val h1 = doc.selectFirst("h1")?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val title = h1
            .removePrefix("أنمي ").removePrefix("فيلم ")
            .replace(Regex("\\s*\\([^)]*\\)\\s*$"), "")
            .replace(Regex("\\s+مترجم.*$"), "")
            .trim()
        val poster = doc.select("img[src], img[data-src]")
            .mapNotNull { img ->
                val src = img.attr("data-src").ifBlank { img.attr("src") }
                if (src.contains("images.anime3rb.com") || img.attr("alt").contains("بوستر")) {
                    absoluteUrl(src, baseUrl)
                } else {
                    null
                }
            }.firstOrNull()
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.let { absoluteUrl(it, baseUrl) }

        val bodyText = doc.body()?.text()?.replace(Regex("\\s+"), " ").orEmpty()
        val status = when {
            bodyText.contains("الحالة: منتهي") || bodyText.contains("الحالة منتهي") -> STATUS_COMPLETED
            bodyText.contains("الحالة: مستمر") || bodyText.contains("الحالة مستمر") ||
                bodyText.contains("قيد العرض") -> STATUS_ONGOING
            else -> STATUS_UNKNOWN
        }
        val studio = Regex("الاستديو:\\s*([^|]+?)(?:\\s+المخرج|\\s+المشاهدة|$)").find(bodyText)
            ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it.length < 60 }

        // Synopsis: longest Arabic paragraph that is not site boilerplate.
        val description = doc.select("p, div").asSequence()
            .map { it.ownText().replace(Regex("\\s+"), " ").trim() }
            .filter { it.length > 80 && it.any { c -> c in '؀'..'ۿ' } }
            .filterNot { it.contains("Stremio") || it.contains("التلفاز") || it.contains("تحميل") }
            .maxByOrNull { it.length }

        val genres = doc.select("a[href*=/genre], a[href*=/genres], a[href*=/category]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        return AnimeDetails(
            title = title,
            thumbnailUrl = poster,
            description = description,
            genre = genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
            status = status,
            author = studio,
        )
    }

    /** Episode cards on title/episode pages: /episode/<slug>/<n>. O(n). */
    fun parseEpisodes(doc: Document, baseUrl: String, slug: String?): List<EpisodeEntry> {
        val seen = LinkedHashMap<String, EpisodeEntry>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(absoluteUrl(a.attr("href"), baseUrl))
            val match = EPISODE_PATH.find(path) ?: continue
            if (slug != null && match.groupValues[1] != slug) continue
            val number = match.groupValues[2].toFloatOrNull() ?: continue
            val text = a.text().replace(Regex("\\s+"), " ").trim()
            val epTitle = Regex("الحلقة\\s*[0-9٠-٩]+(?:\\s+الأخيرة)?\\s*(.*)$")
                .find(text)?.groupValues?.get(1)?.trim().orEmpty()
            val numLabel = if (number % 1f == 0f) number.toInt().toString() else number.toString()
            val name = if (epTitle.isNotBlank() && epTitle.length < 80) {
                "الحلقة $numLabel - $epTitle"
            } else {
                "الحلقة $numLabel"
            }
            seen.putIfAbsent(path, EpisodeEntry(path, name, number))
        }
        return seen.values.sortedByDescending { it.number }
    }

    /**
     * Hosters from an episode page:
     *  1) Signed direct-download links grouped by subtitle team
     *     ("ترجمة X" heading, quality/size in link text). The signed
     *     URL itself is the playable stream (non-lazy).
     *  2) Direct m3u8/mp4 URLs anywhere in the HTML.
     *  3) Embed iframes (lazy; resolved only when picked).
     */
    fun parseHosters(doc: Document, baseUrl: String, html: String): List<HosterEntry> {
        val hosters = mutableListOf<HosterEntry>()
        var currentGroup: String? = null
        for (element in doc.select("h2, h3, h4, a[href]")) {
            if (element.tagName() != "a") {
                val text = element.text().trim()
                if (text.startsWith("ترجمة")) currentGroup = text
                continue
            }
            val href = absoluteUrl(element.attr("href"), baseUrl)
            val path = pathOf(href)
            if (!DOWNLOAD_PATH.containsMatchIn(path)) continue
            val linkText = element.text().replace(Regex("\\s+"), " ").trim()
            val quality = QUALITY.find(linkText)?.groupValues?.get(1)?.toIntOrNull()
            val label = listOfNotNull(
                currentGroup,
                quality?.let { "${it}p" },
                linkText.takeIf { it.isNotBlank() && it.length < 40 },
            ).distinct().joinToString(" - ").ifBlank { "تحميل مباشر" }
            hosters.add(
                HosterEntry(
                    name = label,
                    url = href,
                    streams = listOf(StreamEntry(href, label, quality)),
                    lazy = false,
                ),
            )
        }
        val known = hosters.map { it.url }.toMutableSet()
        for (match in STREAM_URL.findAll(html.replace("\\/", "/"))) {
            val url = match.value
            if (url in known) continue
            known.add(url)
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
        for (iframe in doc.select("iframe[src], iframe[data-src]")) {
            val src = absoluteUrl(
                iframe.attr("data-src").ifBlank { iframe.attr("src") },
                baseUrl,
            )
            if (src.isBlank() || src in known) continue
            val host = try { URI(src).host.orEmpty() } catch (e: Exception) { "" }
            if (host.isBlank() || host.contains("anime3rb.com")) continue
            if (listOf("facebook", "twitter", "youtube.com/embed", "disqus", "google.com/recaptcha")
                    .any { host.contains(it) || src.contains(it) }
            ) continue
            known.add(src)
            hosters.add(HosterEntry(name = host, url = src, streams = emptyList(), lazy = true))
        }
        return hosters.distinctBy { it.url }.take(16)
    }

    /** Streams inside an embed page (lazy hoster resolution). */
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
