package eu.kanade.tachiyomi.animeextension.ar.midowitanime

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder

/**
 * Pure HTML parsing for witanime.site, written from observed page structure.
 *
 * The parser deliberately avoids relying on CSS class names (unknown and
 * liable to change). It works from link patterns (/anime/, /movie/,
 * /watch/), section headings in Arabic, image URL patterns
 * (/posters/ vs /banners/) and label/value metadata text.
 *
 * It returns plain data classes instead of extensions-lib models so the
 * logic can be unit-tested locally: the stub SAnime.create() /
 * SEpisode.create() in extensions-lib throw, the real implementations
 * only exist inside the host app.
 */
object WitAnimeParser {

    const val STATUS_UNKNOWN = 0
    const val STATUS_ONGOING = 1
    const val STATUS_COMPLETED = 2

    data class AnimeEntry(
        val url: String,
        val title: String,
        val thumbnailUrl: String?,
    )

    data class AnimeDetails(
        val title: String,
        val thumbnailUrl: String?,
        val description: String?,
        val genre: String?,
        val status: Int,
        val author: String?,
    )

    data class EpisodeEntry(
        val url: String,
        val name: String,
        val number: Float,
        val filler: Boolean,
    )

    data class StreamEntry(
        val url: String,
        val title: String,
        val quality: Int?,
    )

    data class HosterEntry(
        val name: String,
        val url: String,
        val streams: List<StreamEntry>,
        val lazy: Boolean,
    )

    data class PageResult(
        val entries: List<AnimeEntry>,
        val hasNextPage: Boolean,
    )

    // ------------------------------------------------------------------
    // URL helpers
    // ------------------------------------------------------------------

    fun absoluteUrl(href: String, baseUrl: String): String {
        val clean = href.trim().replace("&amp;", "&")
        if (clean.isEmpty()) return clean
        return try {
            URI(baseUrl.trimEnd('/') + "/").resolve(clean).toString()
        } catch (e: Exception) {
            clean
        }
    }

    fun pathOf(url: String): String {
        return try {
            URI(url).path ?: url
        } catch (e: Exception) {
            url.substringBefore('?').substringBefore('#')
        }
    }

    private val animePathRegex = Regex("^/anime/([^/]+)/?$")
    private val moviePathRegex = Regex("^/movie/([^/]+)/?$")
    private val watchPathRegex = Regex("^/watch/([^/]+)/([0-9]+(?:\\.[0-9]+)?)/?$")
    private val watchMoviePathRegex = Regex("^/watch/movie/([^/]+)/?$")

    fun animeSlug(path: String): String? = animePathRegex.find(path)?.groupValues?.get(1)
    fun movieSlug(path: String): String? = moviePathRegex.find(path)?.groupValues?.get(1)

    fun isPoster(url: String?): Boolean = url != null && url.contains("/posters/")
    fun isBanner(url: String?): Boolean = url != null && url.contains("/banners/")

    /** A cover must be a portrait poster, never a wide hero banner. */
    fun acceptableCover(url: String?): String? =
        url?.takeIf { it.isNotBlank() && !isBanner(it) }

    fun slugify(query: String): String {
        return query.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
    }

    // ------------------------------------------------------------------
    // Title cleaning
    // ------------------------------------------------------------------

    fun cleanCardTitle(raw: String): String {
        var title = raw.replace(Regex("\\s+"), " ").trim()
        // Leading rank number, e.g. "1 One Piece" or "#1 One Piece".
        title = title.replace(Regex("^#?\\d{1,3}[.)\\-]?\\s+"), "")
        // Trailing score, e.g. "One Piece 9.10".
        title = title.replace(Regex("\\s+\\d{1,2}\\.\\d{1,2}$"), "")
        return title.trim()
    }

    fun cleanEpisodeCardTitle(raw: String): String {
        var title = cleanCardTitle(raw)
        // Episode suffix in Arabic or English.
        title = title.replace(Regex("\\s*[-–—]?\\s*الحلقة\\s*[0-9]+(?:\\.[0-9]+)?\\s*(فيلر|الأخيرة|والأخيرة)?\\s*$"), "")
        title = title.replace(Regex("\\s*[-–—]?\\s*(?i:episode|ep\\.?)\\s*[0-9]+(?:\\.[0-9]+)?\\s*$"), "")
        return cleanCardTitle(title)
    }

    fun humanizeSlug(slug: String): String =
        slug.split('-').filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    // ------------------------------------------------------------------
    // Card extraction
    // ------------------------------------------------------------------

    private fun imageUrlOf(img: Element, baseUrl: String): String? {
        for (attr in listOf("data-src", "data-lazy-src", "data-original", "src")) {
            val value = img.attr(attr).trim()
            if (value.isNotBlank() && !value.startsWith("data:")) {
                return absoluteUrl(value, baseUrl)
            }
        }
        val srcset = img.attr("srcset").trim()
        if (srcset.isNotBlank()) {
            val first = srcset.split(',').firstOrNull()?.trim()?.substringBefore(' ')
            if (!first.isNullOrBlank()) return absoluteUrl(first, baseUrl)
        }
        return null
    }

    private fun thumbnailNear(anchor: Element, baseUrl: String): String? {
        var node: Element? = anchor
        repeat(4) {
            val current = node ?: return null
            // Only look inside a container that holds a single card;
            // otherwise we would steal a neighbouring card's poster.
            val cardLinks = current.select("a[href]").count { link ->
                val path = pathOf(link.attr("href"))
                animeSlug(path) != null || movieSlug(path) != null ||
                    watchPathRegex.containsMatchIn(path)
            }
            if (cardLinks > 1) return null
            val images = current.select("img")
            // Prefer a portrait poster anywhere in the card.
            for (img in images) {
                val url = imageUrlOf(img, baseUrl)
                if (isPoster(url)) return url
            }
            for (img in images) {
                val url = acceptableCover(imageUrlOf(img, baseUrl))
                if (url != null) return url
            }
            node = current.parent()
        }
        return null
    }

    private fun titleNear(anchor: Element, slug: String): String {
        val candidates = listOf(
            anchor.attr("title"),
            anchor.selectFirst("img")?.attr("alt").orEmpty(),
            anchor.text(),
        )
        for (candidate in candidates) {
            val cleaned = cleanEpisodeCardTitle(candidate)
            if (cleaned.isNotBlank() && !cleaned.matches(Regex("^[0-9.]+$"))) {
                return cleaned
            }
        }
        return humanizeSlug(slug)
    }

    /**
     * Collect anchors that appear after a heading containing [headingNeedle]
     * and before the next heading, in document order.
     */
    private fun sectionAnchors(doc: Document, headingNeedle: String): List<Element> {
        val result = mutableListOf<Element>()
        var inSection = false
        for (element in doc.allElements) {
            val tag = element.tagName()
            // Only top-level headings delimit homepage sections. Card titles
            // are h3/h4 inside each card; treating them as section headings
            // closed the section after the first card (1-entry bug).
            if (tag in listOf("h1", "h2")) {
                val headingText = element.text().trim()
                if (headingText.isNotEmpty()) {
                    inSection = headingText.contains(headingNeedle)
                    continue
                }
            }
            if (inSection && tag == "a" && element.hasAttr("href")) {
                result.add(element)
            }
        }
        return result
    }

    private fun entriesFromAnchors(
        anchors: List<Element>,
        baseUrl: String,
        watchToAnime: Boolean,
    ): List<AnimeEntry> {
        val byUrl = LinkedHashMap<String, AnimeEntry>()
        for (anchor in anchors) {
            val href = anchor.attr("href").trim()
            if (href.isBlank() || href.startsWith("#") || href.startsWith("javascript:")) continue
            val path = pathOf(absoluteUrl(href, baseUrl))
            val entryUrl: String
            val slug: String
            val aSlug = animeSlug(path)
            val mSlug = movieSlug(path)
            val watch = watchPathRegex.find(path)
            when {
                aSlug != null -> { entryUrl = "/anime/$aSlug"; slug = aSlug }
                mSlug != null -> { entryUrl = "/movie/$mSlug"; slug = mSlug }
                watchToAnime && watch != null && watch.groupValues[1] != "movie" -> {
                    slug = watch.groupValues[1]
                    entryUrl = "/anime/$slug"
                }
                else -> continue
            }
            val existing = byUrl[entryUrl]
            val title = titleNear(anchor, slug)
            val thumb = thumbnailNear(anchor, baseUrl)
            if (existing == null) {
                byUrl[entryUrl] = AnimeEntry(entryUrl, title, thumb)
            } else {
                // Keep the better title / thumbnail when a card repeats.
                byUrl[entryUrl] = existing.copy(
                    title = if (existing.title == humanizeSlug(slug) && title != existing.title) title else existing.title,
                    thumbnailUrl = existing.thumbnailUrl ?: thumb,
                )
            }
        }
        return byUrl.values.toList()
    }

    // ------------------------------------------------------------------
    // Homepage sections
    // ------------------------------------------------------------------

    /**
     * Popular = "أكثر الأنميات مشاهدة" (most watched anime of all time)
     * section on the homepage, /anime/ links only.
     */
    fun parsePopular(doc: Document, baseUrl: String): List<AnimeEntry> {
        val section = sectionAnchors(doc, "أكثر الأنميات مشاهدة")
        val entries = entriesFromAnchors(section, baseUrl, watchToAnime = false)
            .filter { it.url.startsWith("/anime/") }
        if (entries.isNotEmpty()) return entries
        // Fallback: every /anime/ card on the page.
        return entriesFromAnchors(doc.select("a[href]"), baseUrl, watchToAnime = false)
            .filter { it.url.startsWith("/anime/") }
            .take(20)
    }

    /**
     * Latest = "أحدث الحلقات" (latest episodes) section; each
     * /watch/<slug>/<num> link maps back to its /anime/<slug> entry.
     */
    fun parseLatest(doc: Document, baseUrl: String): List<AnimeEntry> {
        val section = sectionAnchors(doc, "أحدث الحلقات")
        val entries = entriesFromAnchors(section, baseUrl, watchToAnime = true)
            .filter { it.url.startsWith("/anime/") }
        if (entries.isNotEmpty()) return entries
        return entriesFromAnchors(doc.select("a[href]"), baseUrl, watchToAnime = true)
            .filter { it.url.startsWith("/anime/") }
            .take(20)
    }

    // ------------------------------------------------------------------
    // Browse / search result pages
    // ------------------------------------------------------------------

    fun parseBrowsePage(doc: Document, baseUrl: String, currentPage: Int): PageResult {
        val entries = entriesFromAnchors(doc.select("a[href]"), baseUrl, watchToAnime = false)
        var hasNext = false
        val pageRegex = Regex("/browse/page/(\\d+)")
        for (anchor in doc.select("a[href]")) {
            val href = anchor.attr("href")
            val match = pageRegex.find(href)
            if (match != null && match.groupValues[1].toInt() > currentPage) {
                hasNext = true
                break
            }
            val text = anchor.text().trim()
            if (text == "التالي" || text.equals("next", ignoreCase = true)) {
                // A "next" link pointing at an earlier page is not a next page.
                val target = match?.groupValues?.get(1)?.toIntOrNull()
                if (target == null || target > currentPage) {
                    hasNext = true
                    break
                }
            }
        }
        return PageResult(entries, hasNext)
    }

    private fun normalizeForMatch(text: String): String =
        text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun matchesQuery(entry: AnimeEntry, query: String): Boolean {
        val q = normalizeForMatch(query)
        if (q.isBlank()) return false
        val title = normalizeForMatch(entry.title)
        val slug = normalizeForMatch(entry.url.substringAfterLast('/').replace('-', ' '))
        if (title.contains(q) || slug.contains(q)) return true
        val tokens = q.split(' ').filter { it.length >= 2 }
        return tokens.isNotEmpty() && tokens.all { title.contains(it) || slug.contains(it) }
    }

    /** All cards from the confirmed /search?q= results page. */
    fun parseSearchPage(doc: Document, baseUrl: String): List<AnimeEntry> =
        entriesFromAnchors(doc.select("a[href]"), baseUrl, watchToAnime = false)

    /** Parse a candidate search response; only query-matching results count. */
    fun parseSearchResults(doc: Document, baseUrl: String, query: String): List<AnimeEntry> {
        val entries = entriesFromAnchors(doc.select("a[href]"), baseUrl, watchToAnime = true)
        return entries.filter { matchesQuery(it, query) }
    }

    // ------------------------------------------------------------------
    // Details page
    // ------------------------------------------------------------------

    private val metadataLabels = listOf(
        "الاستوديو", "البلد", "المصدر", "الحلقات", "السنة", "الموسم",
        "المدة", "التصنيف العمري", "الأنواع", "النوع", "التصنيف", "الحالة",
    )

    fun parseMetadata(doc: Document): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        // "label: value" or "label value" inside a single element.
        for (element in doc.allElements) {
            if (element.children().size > 3) continue
            // Skip containers wrapping the episode list etc.: aggregating
            // their text is O(n^2) on 1200-episode pages. Metadata rows
            // are leaf-ish (label + value), never deep trees.
            if (element.children().any { it.children().size > 3 }) continue
            val text = element.text().replace(Regex("\\s+"), " ").trim()
            if (text.length > 160) continue
            for (label in metadataLabels) {
                if (label in result) continue
                if (text.startsWith(label)) {
                    val value = text.removePrefix(label)
                        .trim().trimStart(':', '：', '-', '–').trim()
                    if (value.isNotBlank() && value != label && !metadataLabels.any { value.startsWith(it) }) {
                        result[label] = value
                    }
                }
            }
            // Label element followed by a value sibling.
            val own = element.ownText().trim().trimEnd(':', '：')
            if (own in metadataLabels && own !in result) {
                val sibling = element.nextElementSibling()
                val value = sibling?.text()?.trim().orEmpty()
                if (value.isNotBlank() && value.length <= 160) {
                    result[own] = value
                }
            }
        }
        return result
    }

    fun parseStatus(doc: Document, metadata: Map<String, String>): Int {
        val fromMetadata = metadata["الحالة"]
        if (fromMetadata != null) {
            if (fromMetadata.contains("مستمر")) return STATUS_ONGOING
            if (fromMetadata.contains("مكتمل")) return STATUS_COMPLETED
        }
        // Observed line shape: "TV مستمر 9.10" / "TV مكتمل 7.80".
        val lineRegex = Regex("(TV|Movie|فيلم|OVA|ONA|Special|مسلسل)\\s+(مستمر|مكتمل)")
        for (element in doc.allElements) {
            if (element.children().size > 4) continue
            val match = lineRegex.find(element.text()) ?: continue
            return if (match.groupValues[2] == "مستمر") STATUS_ONGOING else STATUS_COMPLETED
        }
        return STATUS_UNKNOWN
    }

    fun parseGenres(doc: Document, metadata: Map<String, String>): String? {
        val fromLinks = doc.select("a[href]").filter { anchor ->
            val href = anchor.attr("href").lowercase()
            (href.contains("/genre") || href.contains("genre=") || href.contains("/tag/")) &&
                anchor.text().trim().length in 2..40
        }.map { it.text().trim() }.distinct()
        if (fromLinks.isNotEmpty()) return fromLinks.joinToString(", ")
        for (label in listOf("الأنواع", "النوع", "التصنيف")) {
            val value = metadata[label] ?: continue
            if (label == "التصنيف" && value.any { it.isDigit() } && value.length <= 6) continue
            val parts = value.split('،', ',', '/', '|').map { it.trim() }.filter { it.isNotBlank() }
            if (parts.isNotEmpty()) return parts.joinToString(", ")
        }
        return null
    }

    fun parseSynopsis(doc: Document): String? {
        val arabic = Regex("[\\u0600-\\u06FF]")
        val candidates = doc.select("p").map { it.text().replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 40 }
            .filter { arabic.containsMatchIn(it) }
            .filter { text -> metadataLabels.none { text.startsWith(it) } }
        val longest = candidates.maxByOrNull { it.length }
        if (longest != null) return longest
        val meta = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
        return meta?.takeIf { it.length >= 20 }
    }

    fun parseDetails(doc: Document, baseUrl: String): AnimeDetails {
        val title = doc.selectFirst("h1")?.text()?.trim().orEmpty()
            .ifBlank { doc.title().substringBefore('|').substringBefore('-').trim() }
        var poster: String? = null
        var fallbackCover: String? = null
        for (img in doc.select("img")) {
            val url = imageUrlOf(img, baseUrl) ?: continue
            if (isPoster(url)) { poster = url; break }
            if (fallbackCover == null) fallbackCover = acceptableCover(url)
        }
        val metadata = parseMetadata(doc)
        val studio = metadata["الاستوديو"]?.takeIf { it.length in 2..60 }
        return AnimeDetails(
            title = title,
            thumbnailUrl = poster ?: fallbackCover,
            description = parseSynopsis(doc),
            genre = parseGenres(doc, metadata),
            status = parseStatus(doc, metadata),
            author = studio,
        )
    }

    // ------------------------------------------------------------------
    // Episodes
    // ------------------------------------------------------------------

    fun formatEpisodeNumber(number: Float): String {
        return if (number % 1f == 0f) number.toInt().toString()
        else number.toString().trimEnd('0').trimEnd('.')
    }

    /**
     * Episodes from a details page. The site lists every episode at once
     * (1000+ for long series) and duplicates the list in the DOM, so we
     * dedupe by href. Fractional numbers (1022.5) and the filler suffix
     * (فيلر) are preserved. Result is in descending order.
     */
    fun parseEpisodes(doc: Document, baseUrl: String, detailsPath: String): List<EpisodeEntry> {
        val mSlug = movieSlug(detailsPath)
        if (mSlug != null) {
            return listOf(
                EpisodeEntry(
                    url = "/watch/movie/$mSlug",
                    name = "الفيلم",
                    number = 1f,
                    filler = false,
                ),
            )
        }
        val slug = animeSlug(detailsPath)
        val byUrl = LinkedHashMap<String, EpisodeEntry>()
        for (anchor in doc.select("a[href]")) {
            val path = pathOf(absoluteUrl(anchor.attr("href").trim(), baseUrl))
            val match = watchPathRegex.find(path) ?: continue
            val epSlug = match.groupValues[1]
            if (epSlug == "movie") continue
            if (slug != null && epSlug != slug) continue
            if (path in byUrl) continue
            val number = match.groupValues[2].toFloatOrNull() ?: continue
            // Filler marker is inside the anchor text itself
            // ("الحلقة 54 فيلر"). Do NOT scan the parent container:
            // long series put 1200+ anchors in one container, so a
            // per-episode parent scan is O(n^2) and timed out in-app,
            // showing no episodes at all for e.g. One Piece.
            val filler = (anchor.text() + " " + anchor.attr("title")).contains("فيلر")
            val name = buildString {
                append("الحلقة ")
                append(formatEpisodeNumber(number))
                if (filler) append(" فيلر")
            }
            byUrl[path] = EpisodeEntry(path, name, number, filler)
        }
        return byUrl.values.sortedByDescending { it.number }
    }

    // ------------------------------------------------------------------
    // Watch page: hosters and streams (generic extraction, unverified live)
    // ------------------------------------------------------------------

    private val streamUrlRegex = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )

    fun qualityOf(text: String): Int? {
        val lower = text.lowercase()
        for (q in listOf(2160, 1440, 1080, 720, 480, 360, 240)) {
            if (lower.contains("${q}p") || lower.contains("_$q") ||
                lower.contains("-$q") || lower.contains("/$q/") || lower.contains("${q}x")
            ) return q
        }
        return when {
            lower.contains("fhd") || lower.contains("full hd") -> 1080
            lower.contains("hd") -> 720
            lower.contains("sd") -> 480
            else -> null
        }
    }

    fun hostLabel(url: String): String {
        val host = try {
            URI(url).host ?: url
        } catch (e: Exception) {
            url
        }
        return host.removePrefix("www.").substringBefore('.')
            .replaceFirstChar { it.uppercase() }
    }

    private fun cleanStreamUrl(raw: String): String =
        raw.replace("\\/", "/").replace("&amp;", "&").trim().trimEnd('"', '\'', ',', ';', ')')

    fun extractDirectStreams(html: String, baseUrl: String): List<StreamEntry> {
        val unescaped = html.replace("\\/", "/")
        val urls = LinkedHashSet<String>()
        for (match in streamUrlRegex.findAll(unescaped)) {
            urls.add(cleanStreamUrl(match.value))
        }
        // Relative stream paths inside attributes.
        val relativeRegex = Regex("""["'](/[^"'\s<>]+?\.(?:m3u8|mp4)(?:\?[^"'\s<>]*)?)["']""", RegexOption.IGNORE_CASE)
        for (match in relativeRegex.findAll(unescaped)) {
            urls.add(absoluteUrl(cleanStreamUrl(match.groupValues[1]), baseUrl))
        }
        return urls.map { url ->
            val quality = qualityOf(url)
            val label = hostLabel(url)
            StreamEntry(
                url = url,
                title = if (quality != null) "$label - ${quality}p" else label,
                quality = quality,
            )
        }.sortedByDescending { it.quality ?: 0 }
    }

    private fun decodeMaybeBase64(value: String): String? {
        val clean = value.trim()
        if (clean.length < 16 || clean.length % 4 != 0) return null
        if (!clean.matches(Regex("[A-Za-z0-9+/=_-]+"))) return null
        return try {
            val decoded = String(
                java.util.Base64.getMimeDecoder().decode(clean.replace('-', '+').replace('_', '/')),
                Charsets.UTF_8,
            )
            decoded.takeIf { it.contains("http") }
        } catch (e: Exception) {
            null
        }
    }

    private fun urlsInText(text: String): List<String> {
        val unescaped = text.replace("\\/", "/").replace("&amp;", "&")
        return Regex("""https?://[^\s"'<>\\]+""").findAll(unescaped)
            .map { cleanStreamUrl(it.value) }
            .toList()
    }

    /** Hosts that actually serve embeds on Arabic anime sites. */
    private val knownHosterHints = listOf(
        "streamwish", "filemoon", "vidhide", "dood", "mp4upload", "ok.ru",
        "vk.com", "vkvideo", "sibnet", "uqload", "voe", "streamtape",
        "mixdrop", "upstream", "fembed", "vidcloud", "rabbitstream",
        "megacloud", "mycloud", "luluvid", "lulustream", "earnvid",
        "vidmoly", "dropload", "vidoza", "netu", "hqq", "yourupload",
        "sendvid", "filelions", "vidguard", "supervideo", "waaw",
        "wolfstream", "streamvid", "vidhidepro", "filefactory", "gofile",
        "streamhub", "vidstream", "embedsito", "playhydrax", "abyss",
        "yonaplay", "dotplay", "hgcloud", "hglink", "videa",
        "mediafire", "wtsrv", "okcdn",
        "mega" + ".nz", "mega" + ".io", "drive" + ".google",
        "docs" + ".google", "mail" + ".ru",
    )

    val siteServerNames = listOf(
        "mega", "yonaplay", "google", "yourupload", "hgcloud", "videa",
        "videas", "mail", "mediafire", "wtsrv", "dotplay",
    )

    fun isKnownHoster(url: String): Boolean {
        val host = try { URI(url).host.orEmpty().lowercase() } catch (e: Exception) { "" }
        return knownHosterHints.any { host.contains(it) }
    }

    private fun isPlausibleEmbed(url: String, baseUrl: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".mkv")) return false
        if (Regex("\\.(jpg|png|webp|gif|svg|css|js|woff2?|ico)(\\?|$)").containsMatchIn(lower)) return false
        val host = try { URI(url).host.orEmpty().lowercase() } catch (e: Exception) { "" }
        val baseHost = try { URI(baseUrl).host.orEmpty().lowercase() } catch (e: Exception) { "" }
        if (host.isBlank()) return false
        if (host == baseHost || host.endsWith(".$baseHost")) {
            return listOf("/embed", "/player", "/stream", "/video").any { lower.contains(it) } &&
                !watchPathRegex.containsMatchIn(pathOf(url)) && !watchMoviePathRegex.containsMatchIn(pathOf(url))
        }
        // Targeted only: known video hosters, or an obvious embed path.
        // The previous any-URL sweep resolved dozens of junk links
        // eagerly and triggered HTTP 429 from the site/hosters.
        if (isKnownHoster(url)) return true
        val path = pathOf(url).lowercase()
        return path.contains("/embed") || path.contains("/player") ||
            Regex("^/e/[A-Za-z0-9_-]+").containsMatchIn(path) ||
            path.contains("/videoembed") || path.contains("/preview") ||
            path.contains("/file/d/") || path.contains("/video/")
    }

    private val serverAttrKeys = setOf(
        "src", "href", "data-link", "data-embed", "data-embed-url",
        "data-url", "data-src", "data-video", "data-server", "value",
        "onclick", "data-href",
    )

    fun embedCandidates(doc: Document, baseUrl: String): List<Pair<String, String>> {
        val result = LinkedHashMap<String, String>()
        fun add(raw: String, label: String) {
            if (result.size >= 12) return
            val decoded = try {
                URLDecoder.decode(raw.trim(), "UTF-8")
            } catch (e: Exception) {
                raw.trim()
            }
            val candidates = mutableListOf(decoded)
            decodeMaybeBase64(decoded)?.let { candidates.addAll(urlsInText(it)) }
            candidates.addAll(urlsInText(decoded))
            for (candidate in candidates) {
                if (result.size >= 12) return
                val value = when {
                    candidate.startsWith("//") -> "https:$candidate"
                    candidate.startsWith("/") -> absoluteUrl(candidate, baseUrl)
                    candidate.startsWith("http") -> candidate
                    else -> continue
                }
                if (isPlausibleEmbed(value, baseUrl)) {
                    result.putIfAbsent(value, label)
                }
            }
        }
        // Iframes and server buttons only — not every element/attribute.
        for (element in doc.select("iframe[src], iframe[data-src], button, a[href], [data-link], [data-embed], [data-embed-url], [data-url], [data-video], [data-server]")) {
            val label = element.attr("title").ifBlank {
                element.ownText().trim().take(60)
            }
            for (attr in element.attributes()) {
                val key = attr.key.lowercase()
                if (key !in serverAttrKeys) continue
                val value = attr.value.trim()
                if (value.isBlank()) continue
                add(value, label)
            }
        }
        // Script/JSON blobs: only known-hoster or embed-shaped URLs.
        for (script in doc.select("script")) {
            if (result.size >= 12) break
            val unescaped = script.html().replace("\\u003c", "<").replace("\\u003e", ">")
                .replace("\\\"", "\"").replace("\\/", "/")
            for (url in urlsInText(unescaped)) {
                if (isPlausibleEmbed(url, baseUrl)) {
                    result.putIfAbsent(url, "")
                    if (result.size >= 12) break
                }
            }
        }
        return result.entries.map { it.key to it.value }
    }

    /**
     * Generic watch-page extraction. Server names on the live site load
     * dynamically and were not present in fetched page text, so this is
     * intentionally defensive: direct .m3u8/.mp4 streams become ready
     * hosters, embed/iframe URLs become lazy hosters whose page is
     * fetched again for direct streams.
     */
    fun parseHosters(doc: Document, baseUrl: String, watchUrl: String): List<HosterEntry> {
        val hosters = mutableListOf<HosterEntry>()
        val direct = extractDirectStreams(doc.html(), baseUrl)
        val directByHost = direct.groupBy { hostLabel(it.url) }
        for ((label, streams) in directByHost) {
            hosters.add(
                HosterEntry(
                    name = label,
                    url = watchUrl,
                    streams = streams,
                    lazy = false,
                ),
            )
        }
        for ((embedUrl, label) in embedCandidates(doc, baseUrl)) {
            val quality = qualityOf(label + " " + embedUrl)
            val name = buildString {
                append(hostLabel(embedUrl))
                if (quality != null) append(" - ${quality}p")
            }
            hosters.add(
                HosterEntry(
                    name = name,
                    url = embedUrl,
                    streams = emptyList(),
                    lazy = true,
                ),
            )
        }
        // Download links to media files.
        for (anchor in doc.select("a[href]")) {
            val href = absoluteUrl(anchor.attr("href").trim(), baseUrl)
            val lower = href.lowercase()
            if (lower.contains(".mp4") || lower.contains(".mkv") || lower.contains(".m3u8")) {
                if (direct.any { it.url == href }) continue
                val quality = qualityOf(anchor.text() + " " + href)
                val label = hostLabel(href)
                hosters.add(
                    HosterEntry(
                        name = if (quality != null) "$label - ${quality}p" else label,
                        url = watchUrl,
                        streams = listOf(
                            StreamEntry(
                                url = href,
                                title = if (quality != null) "$label - ${quality}p" else label,
                                quality = quality,
                            ),
                        ),
                        lazy = false,
                    ),
                )
            }
        }
        return hosters.distinctBy { it.name + "|" + it.url + "|" + it.streams.size }
    }

    /** Direct streams from an embed/player page. */
    fun parseStreams(doc: Document, baseUrl: String): List<StreamEntry> {
        val streams = extractDirectStreams(doc.html(), baseUrl).toMutableList()
        if (streams.isEmpty()) {
            // vidhide/hgcloud/streamwish/filemoon family hides the
            // stream inside Dean Edwards packed JS.
            WitAnimeServers.unpackPackedJs(doc.html())?.let { unpacked ->
                streams.addAll(extractDirectStreams(unpacked, baseUrl))
            }
        }
        // Some hosters hide the stream URL in a base64 blob.
        if (streams.isEmpty()) {
            for (blob in Regex("[A-Za-z0-9+/=_-]{40,}").findAll(doc.html())) {
                val decoded = decodeMaybeBase64(blob.value) ?: continue
                streams.addAll(extractDirectStreams(decoded, baseUrl))
                if (streams.isNotEmpty()) break
            }
        }
        for (element in doc.select("video[src], video source[src], source[src]")) {
            val src = element.attr("src").trim()
            if (src.isBlank()) continue
            val url = absoluteUrl(src, baseUrl)
            if (streams.none { it.url == url }) {
                val quality = qualityOf(url)
                streams.add(
                    StreamEntry(
                        url = url,
                        title = if (quality != null) "${hostLabel(url)} - ${quality}p" else hostLabel(url),
                        quality = quality,
                    ),
                )
            }
        }
        return streams.sortedByDescending { it.quality ?: 0 }
    }
}
