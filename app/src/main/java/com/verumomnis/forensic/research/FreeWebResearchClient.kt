package com.verumomnis.forensic.research

import com.verumomnis.forensic.seal.SealHasher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ResearchHttpResponse(
    val statusCode: Int,
    val body: String,
    val contentType: String = "",
    val finalUrl: String = ""
) {
    val isSuccessful: Boolean get() = statusCode in 200..299
}

fun interface ResearchHttpClient {
    fun get(url: String): ResearchHttpResponse
}

/**
 * Free, no-key public web research client (Option A1):
 *   - DuckDuckGo HTML search
 *   - Wikipedia MediaWiki public search API
 *   - GDELT DOC 2.0 public news API
 *   - Open legal databases (CourtListener public REST API / SAFLII / BAILII)
 *
 * Merge point: once branch `legal-brain-citation-check` merges, legal citation
 * verification in [DeepResearchPipeline] can also invoke `CitationCheckService.checkAll`.
 */
class FreeWebResearchClient(
    private val http: ResearchHttpClient = defaultHttpClient(),
    private val nowProvider: () -> Instant = { Instant.now() }
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val MAX_BODY_CHARS = 300_000
        private const val USER_AGENT = "VerumOmnis-DeepResearch/1.0 (+https://verumglobal.foundation)"
        private val SAST_ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")
        private val SAST_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM uuuu HH:mm 'SAST'", Locale.ENGLISH)
        private val UTC_FMT: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

        fun defaultHttpClient(): ResearchHttpClient {
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(18, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
            return ResearchHttpClient { url ->
                if (!isSafePublicHttpsUrl(url)) {
                    return@ResearchHttpClient ResearchHttpResponse(0, "", "", url)
                }
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "application/json, text/html, text/plain, */*")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val finalUrl = resp.request.url.toString()
                        if (!isSafePublicHttpsUrl(finalUrl)) {
                            return@use ResearchHttpResponse(0, "", "", finalUrl)
                        }
                        val body = resp.body?.string()?.take(MAX_BODY_CHARS).orEmpty()
                        ResearchHttpResponse(
                            statusCode = resp.code,
                            body = body,
                            contentType = resp.header("Content-Type").orEmpty(),
                            finalUrl = finalUrl
                        )
                    }
                } catch (_: Exception) {
                    ResearchHttpResponse(0, "", "", url)
                }
            }
        }

        /** Only allow public HTTPS URLs; block localhost, loopback, link-local, and private networks. */
        fun isSafePublicHttpsUrl(rawUrl: String): Boolean {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase(Locale.US)?.trim().orEmpty()
            if (host.isBlank() || host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
                return false
            }
            // Reject raw private/loopback IP literals without forcing DNS resolution in unit tests.
            if (host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
                host.startsWith("169.254.") || host == "0.0.0.0" || host == "::1" || host == "[::1]"
            ) return false
            if (Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\.").containsMatchIn(host)) return false
            // If literal IP, validate via InetAddress.
            if (Regex("^[0-9.:\\[\\]]+$").matches(host)) {
                val addr = runCatching { InetAddress.getByName(host.trim('[', ']')) }.getOrNull() ?: return false
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress) {
                    return false
                }
            }
            return true
        }

        private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

        fun stripHtml(html: String): String =
            html.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        fun hostOf(url: String): String =
            runCatching { URI(url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
    }

    fun searchAllFreeSources(query: String, maxPerProvider: Int = 4): Pair<List<SearchHit>, List<String>> {
        val hits = mutableListOf<SearchHit>()
        val providers = mutableListOf<String>()

        val ddg = searchDuckDuckGo(query, maxPerProvider)
        if (ddg.isNotEmpty()) { hits += ddg; providers += "DuckDuckGo" }

        val wiki = searchWikipedia(query, maxPerProvider.coerceAtMost(3))
        if (wiki.isNotEmpty()) { hits += wiki; providers += "Wikipedia" }

        val gdelt = searchGdelt(query, maxPerProvider.coerceAtMost(3))
        if (gdelt.isNotEmpty()) { hits += gdelt; providers += "GDELT" }

        val legal = searchCourtListener(query, maxPerProvider.coerceAtMost(2))
        if (legal.isNotEmpty()) { hits += legal; providers += "CourtListener" }

        return hits.distinctBy { it.url } to providers.distinct()
    }

    fun searchDuckDuckGo(query: String, max: Int = 4): List<SearchHit> {
        val url = "https://html.duckduckgo.com/html/?q=${encode(query)}"
        val resp = http.get(url)
        if (!resp.isSuccessful || resp.body.isBlank()) return emptyList()
        val out = mutableListOf<SearchHit>()
        val regex = Regex(
            """<a[^>]*class="result__a"[^>]*href="([^"]*)"[^>]*>(.*?)</a>(?:.*?<a[^>]*class="result__snippet"[^>]*>(.*?)</a>)?""",
            RegexOption.DOT_MATCHES_ALL
        )
        regex.findAll(resp.body).take(max).forEach { m ->
            val rawHref = m.groupValues[1]
            val realUrl = extractDuckDuckGoUrl(rawHref)
            if (isSafePublicHttpsUrl(realUrl)) {
                out += SearchHit(
                    provider = "DuckDuckGo",
                    title = stripHtml(m.groupValues[2]).ifBlank { hostOf(realUrl) },
                    url = realUrl,
                    snippet = stripHtml(m.groupValues[3])
                )
            }
        }
        return out
    }

    fun searchWikipedia(query: String, max: Int = 3): List<SearchHit> {
        val url = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encode(query)}&format=json&srlimit=$max"
        val resp = http.get(url)
        if (!resp.isSuccessful || resp.body.isBlank()) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(resp.body).jsonObject
            val arr = root["query"]?.jsonObject?.get("search")?.jsonArray ?: return@runCatching emptyList()
            arr.take(max).mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (title.isBlank()) return@mapNotNull null
                val slug = encode(title.replace(' ', '_'))
                val snippet = stripHtml(obj["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty())
                val ts = obj["timestamp"]?.jsonPrimitive?.contentOrNull?.take(10) ?: "publication date not stated"
                SearchHit(
                    provider = "Wikipedia",
                    title = title,
                    url = "https://en.wikipedia.org/wiki/$slug",
                    snippet = snippet,
                    publishedDate = ts
                )
            }
        }.getOrDefault(emptyList())
    }

    fun searchGdelt(query: String, max: Int = 3): List<SearchHit> {
        val url = "https://api.gdeltproject.org/api/v2/doc/doc?query=${encode(query)}&mode=artlist&maxrecords=$max&format=json"
        val resp = http.get(url)
        if (!resp.isSuccessful || resp.body.isBlank()) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(resp.body).jsonObject
            val arr = root["articles"] as? JsonArray ?: return@runCatching emptyList()
            arr.take(max).mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val articleUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (!isSafePublicHttpsUrl(articleUrl)) return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { hostOf(articleUrl) }
                val domain = obj["domain"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val seen = obj["seendate"]?.jsonPrimitive?.contentOrNull?.take(8)?.let {
                    if (it.length == 8) "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}" else it
                } ?: "publication date not stated"
                SearchHit(
                    provider = "GDELT",
                    title = title,
                    url = articleUrl,
                    snippet = if (domain.isNotBlank()) "News report on $domain: $title" else title,
                    publishedDate = seen
                )
            }
        }.getOrDefault(emptyList())
    }

    fun searchCourtListener(query: String, max: Int = 2): List<SearchHit> {
        val url = "https://www.courtlistener.com/api/rest/v3/search/?q=${encode(query)}&type=o"
        val resp = http.get(url)
        if (!resp.isSuccessful || resp.body.isBlank()) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(resp.body).jsonObject
            val arr = root["results"] as? JsonArray ?: return@runCatching emptyList()
            arr.take(max).mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val absUrl = obj["absolute_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val fullUrl = if (absUrl.startsWith("https://")) absUrl else if (absUrl.startsWith("/")) "https://www.courtlistener.com$absUrl" else ""
                if (!isSafePublicHttpsUrl(fullUrl)) return@mapNotNull null
                val caseName = obj["caseName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Judicial decision" }
                val snippet = stripHtml(obj["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty())
                val dateFiled = obj["dateFiled"]?.jsonPrimitive?.contentOrNull?.take(10) ?: "publication date not stated"
                SearchHit(
                    provider = "CourtListener",
                    title = caseName,
                    url = fullUrl,
                    snippet = snippet,
                    publishedDate = dateFiled
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Fetch and hash one external web source; falls back honestly to snippet-only or failed. */
    fun fetchSource(sourceId: String, hit: SearchHit): RetrievedSource {
        val now = nowProvider()
        val utc = UTC_FMT.format(now)
        val sast = SAST_FMT.format(now.atZone(SAST_ZONE))
        val publisher = hostOf(hit.url).ifBlank { hit.provider }

        if (!isSafePublicHttpsUrl(hit.url)) {
            return RetrievedSource(
                sourceId = sourceId, kind = SourceKind.EXTERNAL_WEB, title = hit.title,
                publisher = publisher, authorOrRole = "author not stated", url = hit.url,
                publishedDate = hit.publishedDate, retrievedUtc = utc, retrievedSast = sast,
                sha512 = SealHasher.sha512Hex(hit.snippet.toByteArray()),
                locatorNote = "blocked non-HTTPS or private URL",
                fullText = "", fetchStatus = SourceFetchStatus.FAILED
            )
        }

        val resp = http.get(hit.url)
        if (!resp.isSuccessful || resp.body.isBlank()) {
            val status = if (resp.statusCode == 402 || resp.statusCode == 403) SourceFetchStatus.PAYWALLED
            else if (hit.snippet.isNotBlank()) SourceFetchStatus.SNIPPET_ONLY
            else SourceFetchStatus.FAILED
            val fallbackText = if (status == SourceFetchStatus.SNIPPET_ONLY) hit.snippet else ""
            return RetrievedSource(
                sourceId = sourceId, kind = SourceKind.EXTERNAL_WEB, title = hit.title,
                publisher = publisher, authorOrRole = "author not stated", url = hit.url,
                publishedDate = hit.publishedDate, retrievedUtc = utc, retrievedSast = sast,
                sha512 = SealHasher.sha512Hex(fallbackText.toByteArray()),
                locatorNote = if (status == SourceFetchStatus.SNIPPET_ONLY) "search snippet only (HTTP ${resp.statusCode})" else "unavailable (HTTP ${resp.statusCode})",
                fullText = fallbackText, fetchStatus = status
            )
        }

        val sha512 = SealHasher.sha512Hex(resp.body.toByteArray(Charsets.UTF_8))
        val extractedTitle = extractMeta(resp.body, "<title[^>]*>(.*?)</title>")?.takeIf { it.isNotBlank() } ?: hit.title
        val extractedAuthor = extractMeta(resp.body, """<meta[^>]+name=["']author["'][^>]+content=["']([^"']+)["']""")
            ?.takeIf { it.isNotBlank() } ?: publisher
        val extractedDate = extractMeta(resp.body, """<meta[^>]+(?:property|name)=["'](?:article:published_time|date|pubdate)["'][^>]+content=["']([^"']+)["']""")
            ?.take(10)?.takeIf { it.isNotBlank() } ?: hit.publishedDate
        val cleanText = stripHtml(resp.body).take(12_000)

        val paywallMarkers = listOf("subscribe to continue reading", "paywall", "sign in to read the full article")
        val isPaywalled = cleanText.length < 300 && paywallMarkers.any { cleanText.contains(it, ignoreCase = true) }
        val status = if (isPaywalled) SourceFetchStatus.PAYWALLED else SourceFetchStatus.READ_FULL

        return RetrievedSource(
            sourceId = sourceId,
            kind = SourceKind.EXTERNAL_WEB,
            title = extractedTitle,
            publisher = publisher,
            authorOrRole = extractedAuthor,
            url = resp.finalUrl.ifBlank { hit.url },
            publishedDate = extractedDate,
            retrievedUtc = utc,
            retrievedSast = sast,
            sha512 = sha512,
            locatorNote = if (status == SourceFetchStatus.READ_FULL) "saved web extract, para 1" else "paywalled/restricted",
            fullText = cleanText,
            fetchStatus = status
        )
    }

    private fun extractMeta(html: String, pattern: String): String? =
        Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)?.let { stripHtml(it) }

    private fun extractDuckDuckGoUrl(raw: String): String {
        val match = Regex("uddg=([^&]+)").find(raw)
        return if (match != null) runCatching { URLDecoder.decode(match.groupValues[1], "UTF-8") }.getOrDefault(raw)
        else if (raw.startsWith("//")) "https:$raw"
        else raw
    }
}
