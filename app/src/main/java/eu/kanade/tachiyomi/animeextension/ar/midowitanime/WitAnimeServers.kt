package eu.kanade.tachiyomi.animeextension.ar.midowitanime

import java.net.URI

/**
 * Server extraction from embedded JSON / RSC payloads and API
 * responses, plus hoster-specific stream helpers.
 *
 * Why this exists: the WitAnime watch page loads quality+server
 * buttons asynchronously (observed live: mega, yonaplay, google,
 * yourupload, hgcloud, videa, mail). The static HTML contains no
 * server buttons/iframes with embed URLs, so button/iframe scraping
 * returned an empty hoster list ("no servers" in-app). The server
 * data must come from embedded JSON in the page or an API call;
 * these helpers mine both shapes generically.
 */
object WitAnimeServers {

    /** Undo JSON/RSC string escaping so URLs become scannable. */
    fun unescapePayload(text: String): String {
        var out = text
            .replace("\\u0026", "&").replace("\\u003c", "<")
            .replace("\\u003e", ">").replace("\\u002F", "/")
            .replace("\\/", "/").replace("\\\"", "\"")
            .replace("&amp;", "&")
        out = Regex("\\\\u([0-9a-fA-F]{4})").replace(out) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
        return out
    }

    private val jsonNameRegex = Regex(
        """"(?:name|server|serverName|host|hoster|title|label|provider)"\s*:\s*"([^"]{1,40})"""",
        RegexOption.IGNORE_CASE,
    )
    private val jsonUrlRegex = Regex(
        """"(?:url|embed|embedUrl|embed_url|link|src|file|source|videoUrl|watchUrl|href)"\s*:\s*"((?:https?:)?//[^"]+|/[^"]+)"""",
        RegexOption.IGNORE_CASE,
    )
    private val jsonQualityRegex = Regex(
        """"(?:quality|resolution)"\s*:\s*"?(FHD|HD|SD|\d{3,4}p?)"?""",
        RegexOption.IGNORE_CASE,
    )

    private fun plausible(url: String, baseUrl: String, name: String): Boolean {
        val lower = url.lowercase()
        if (Regex("\\.(jpg|png|webp|gif|svg|css|js|woff2?|ico|vtt|srt)(\\?|$)").containsMatchIn(lower)) return false
        if (lower.contains("images.witanime") || lower.contains("facebook.") ||
            lower.contains("twitter.") || lower.contains("instagram.") ||
            lower.contains("telegram") || lower.contains("a-ads")
        ) return false
        if (lower.contains(".m3u8") || lower.contains(".mp4")) return true
        if (WitAnimeParser.isKnownHoster(url)) return true
        if (WitAnimeParser.siteServerNames.any { name.equals(it, ignoreCase = true) }) return true
        val path = try { URI(url).path.orEmpty().lowercase() } catch (e: Exception) { "" }
        val host = try { URI(url).host.orEmpty().lowercase() } catch (e: Exception) { "" }
        val baseHost = try { URI(baseUrl).host.orEmpty().lowercase() } catch (e: Exception) { "" }
        if (host == baseHost) {
            return listOf("/embed", "/player", "/stream").any { path.contains(it) }
        }
        return path.contains("/embed") || path.contains("/player") ||
            path.contains("/preview") || path.contains("/file/d/") ||
            path.contains("/video/") ||
            Regex("^/e/[A-Za-z0-9_-]+").containsMatchIn(path)
    }

    /**
     * Server entries from raw JSON/HTML text (embedded payload or an
     * API response). Pairs each URL field with the name/quality fields
     * of the same object; bare known-hoster URLs are also accepted.
     */
    fun parseServersFromText(
        rawText: String,
        baseUrl: String,
        watchUrl: String,
    ): List<WitAnimeParser.HosterEntry> {
        val text = unescapePayload(rawText)
        val hosters = LinkedHashMap<String, WitAnimeParser.HosterEntry>()
        fun add(name: String, rawUrl: String, qualityText: String) {
            if (hosters.size >= 16) return
            var url = rawUrl.trim()
            if (url.startsWith("//")) url = "https:$url"
            if (url.startsWith("/")) url = WitAnimeParser.absoluteUrl(url, baseUrl)
            if (!url.startsWith("http")) return
            if (!plausible(url, baseUrl, name)) return
            val quality = WitAnimeParser.qualityOf(qualityText + " " + url)
            val lower = url.lowercase()
            val isStream = lower.contains(".m3u8") || lower.contains(".mp4")
            val display = buildString {
                append(
                    name.ifBlank { WitAnimeParser.hostLabel(url) }
                        .replaceFirstChar { it.uppercase() },
                )
                if (quality != null) append(" - ${quality}p")
            }
            val key = display.lowercase() + "|" + url
            if (key in hosters) return
            hosters[key] = if (isStream) {
                WitAnimeParser.HosterEntry(
                    display, watchUrl,
                    listOf(WitAnimeParser.StreamEntry(url, display, quality)),
                    lazy = false,
                )
            } else {
                WitAnimeParser.HosterEntry(display, url, emptyList(), lazy = true)
            }
        }
        for (chunk in text.split('{')) {
            if (chunk.length > 2000) continue
            val urlMatch = jsonUrlRegex.find(chunk) ?: continue
            val name = jsonNameRegex.find(chunk)?.groupValues?.get(1).orEmpty()
            val quality = jsonQualityRegex.find(chunk)?.groupValues?.get(1).orEmpty()
            add(name, urlMatch.groupValues[1], quality)
        }
        for (match in Regex("""https?://[^\s"'<>\\]+""").findAll(text)) {
            val url = match.value.trimEnd('"', '\'', ',', ';', ')')
            if (WitAnimeParser.isKnownHoster(url) || url.lowercase().contains(".m3u8")) {
                add("", url, "")
            }
        }
        return hosters.values.toList()
    }

    /** API-ish endpoint strings present in the page, for probing. */
    fun apiEndpointsIn(text: String, baseUrl: String): List<String> {
        val unescaped = unescapePayload(text)
        val found = LinkedHashSet<String>()
        for (match in Regex("""["']((?:https?://[^"'\s]+)?/api/[^"'\s<>]+)["']""").findAll(unescaped)) {
            var url = match.groupValues[1]
            if (url.startsWith("/")) url = WitAnimeParser.absoluteUrl(url, baseUrl)
            if (url.contains("\${") || url.contains("{")) continue
            found.add(url.trimEnd(',', ';', ')'))
            if (found.size >= 6) break
        }
        return found.toList()
    }

    /** Next.js buildId from embedded data, for /_next/data probing. */
    fun nextBuildId(text: String): String? =
        Regex(""""buildId"\s*:\s*"([^"]+)"""").find(unescapePayload(text))
            ?.groupValues?.get(1)

    /** Google Drive file id from share/preview/embed URLs. */
    fun driveFileId(url: String): String? {
        Regex("""/file/d/([A-Za-z0-9_-]{10,})""").find(url)?.let { return it.groupValues[1] }
        Regex("""[?&]id=([A-Za-z0-9_-]{10,})""").find(url)?.let { return it.groupValues[1] }
        return null
    }

    fun isDrive(url: String): Boolean =
        url.contains("drive" + ".google") || url.contains("docs" + ".google")

    fun isMail(url: String): Boolean = url.contains("mail" + ".ru")

    fun isMega(url: String): Boolean =
        url.contains("mega" + ".nz") || url.contains("mega" + ".io")

    /** mail embed pages expose a metadata JSON URL with mp4 variants. */
    fun mailMetadataUrl(html: String): String? {
        val text = unescapePayload(html)
        return Regex(""""metadataUrl"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
            ?: Regex("""https?://[^"'\s]+/video/meta/[^"'\s]+""").find(text)?.value
    }

    /** Streams from mail metadata JSON (videos[].url with quality key). */
    fun parseMailMetadata(json: String): List<WitAnimeParser.StreamEntry> {
        val text = unescapePayload(json)
        val streams = mutableListOf<WitAnimeParser.StreamEntry>()
        for (chunk in text.split('{')) {
            val url = Regex(""""url"\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""")
                .find(chunk)?.groupValues?.get(1) ?: continue
            val key = Regex(""""key"\s*:\s*"([^"]+)"""").find(chunk)
                ?.groupValues?.get(1).orEmpty()
            val quality = WitAnimeParser.qualityOf(key + " " + url)
            streams.add(
                WitAnimeParser.StreamEntry(
                    url,
                    if (quality != null) "Mail - ${quality}p" else "Mail",
                    quality,
                ),
            )
        }
        return streams.distinctBy { it.url }.sortedByDescending { it.quality ?: 0 }
    }

    /** Drive get_video_info response -> fmt_stream_map mp4 variants. */
    fun parseDriveVideoInfo(body: String): List<WitAnimeParser.StreamEntry> {
        val decoded = try {
            java.net.URLDecoder.decode(body, "UTF-8")
        } catch (e: Exception) {
            body
        }
        val streams = mutableListOf<WitAnimeParser.StreamEntry>()
        val map = Regex("""fmt_stream_map=([^&]+)""").find(decoded)
            ?.groupValues?.get(1) ?: return streams
        for (part in map.split(',')) {
            val bits = part.split('|', limit = 2)
            if (bits.size < 2) continue
            val itag = bits[0].trim()
            val url = bits[1].trim()
            if (!url.startsWith("http")) continue
            val quality = when (itag) {
                "37" -> 1080; "22" -> 720; "59" -> 480; "18" -> 360
                else -> WitAnimeParser.qualityOf(url)
            }
            streams.add(
                WitAnimeParser.StreamEntry(
                    url,
                    if (quality != null) "Google - ${quality}p" else "Google",
                    quality,
                ),
            )
        }
        return streams.sortedByDescending { it.quality ?: 0 }
    }

    /**
     * Unpack Dean Edwards packed JS (eval(function(p,a,c,k,e,d)...)),
     * used by vidhide/hgcloud/streamwish/filemoon-family embed pages
     * to hide the m3u8 URL. Returns unpacked text or null.
     */
    fun unpackPackedJs(html: String): String? {
        val match = Regex(
            """eval\(function\(p,a,c,k,e,[dr]\)\{.*?\}\('((?:[^'\\]|\\.)*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:[^'\\]|\\.)*)'\.split\('\|'\)""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html) ?: return null
        var payload = match.groupValues[1]
            .replace("\\'", "'").replace("\\\\", "\\")
        val radix = match.groupValues[2].toIntOrNull() ?: return null
        val count = match.groupValues[3].toIntOrNull() ?: return null
        val words = match.groupValues[4].split('|')
        fun encode(n: Int): String {
            val digits =
                "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
            if (n == 0) return "0"
            var value = n
            val sb = StringBuilder()
            while (value > 0) {
                sb.append(digits[value % radix])
                value /= radix
            }
            return sb.reverse().toString()
        }
        val replacements = (0 until minOf(count, words.size))
            .filter { words[it].isNotEmpty() }
            .map { encode(it) to words[it] }
            .sortedByDescending { it.first.length }
        for ((token, word) in replacements) {
            payload = Regex("\\b" + Regex.escape(token) + "\\b")
                .replace(payload) { word }
        }
        return payload
    }
}
