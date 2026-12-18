package eu.kanade.tachiyomi.extension.es.olympusscanlation

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import rx.Observable
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Olympus Scanlation (https://olympusxyz.com).
 *
 * The site changes the slug of its series every day, so a saved series is found again by its title.
 * Since December 2026 the API returns covers as relative paths ("/img/240/...").
 *
 * Manga url: /series/<type>-<slug> ; chapter url: /capitulo/<id>/<type>-<slug> (kept from older versions).
 */
class OlympusScanlation : HttpSource() {

    override val id = 4384315126107049412L

    override val name = "Olympus Scanlation"

    override val baseUrl = "https://olympusxyz.com"

    override val lang = "es"

    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().add("Referer", "$baseUrl/series")

    // =============================== Lists ================================

    override fun popularMangaRequest(page: Int): Request = GET("$baseUrl/api/rankings?page=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage = parseList(response)

    override fun latestUpdatesRequest(page: Int): Request = GET("$baseUrl/api/new-chapters?page=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage = parseList(response)

    private fun parseList(response: Response): MangasPage {
        val root = JSONObject(response.body.string())
        val paginator = root.optJSONObject("data")?.optJSONObject("series") ?: root
        val mangas = paginator.optJSONArray("data").objects().map(::toManga).distinctBy { it.url }
        val meta = paginator.optJSONObject("meta") ?: paginator
        return MangasPage(mangas, meta.optInt("current_page") < meta.optInt("last_page"))
    }

    private fun toManga(item: JSONObject): SManga = SManga.create().apply {
        val type = item.optString("type").ifBlank { "comic" }
        url = "/series/$type-${item.getString("slug")}"
        title = item.optString("name").trim()
        thumbnail_url = cover(item.optString("cover"))
    }

    private fun cover(path: String): String? = when {
        path.isBlank() || path == "null" -> null
        path.startsWith("http") -> path
        // The number is the width of the picture: ask for a sharp one
        else -> baseUrl + path.replace(Regex("^/img/\\d+/"), "/img/480/")
    }

    // =============================== Search ===============================

    override fun fetchSearchManga(page: Int, query: String, filters: FilterList): Observable<MangasPage> =
        Observable.fromCallable {
            val type = filters.filterIsInstance<TypeFilter>().firstOrNull()?.value.orEmpty()
            val wanted = normalize(query)
            val found = catalog()
                .filter { wanted.isEmpty() || wanted in normalize(it.title) }
                .filter { type.isEmpty() || it.url.startsWith("/series/$type-") }
            val from = (page - 1) * PAGE_SIZE
            MangasPage(found.drop(from).take(PAGE_SIZE), from + PAGE_SIZE < found.size)
        }

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request =
        throw UnsupportedOperationException()

    override fun searchMangaParse(response: Response): MangasPage = throw UnsupportedOperationException()

    private var catalogCache: List<SManga> = emptyList()
    private var catalogTime = 0L

    /** Every series of the site, with its slug of today. */
    @Synchronized
    private fun catalog(): List<SManga> {
        if (catalogCache.isEmpty() || System.currentTimeMillis() - catalogTime > CACHE_MS) {
            catalogCache = client.newCall(GET("$baseUrl/api/series/list", headers)).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                JSONObject(response.body.string()).optJSONArray("data").objects().map(::toManga)
            }.distinctBy { it.url }
            catalogTime = System.currentTimeMillis()
        }
        return catalogCache
    }

    // ================================ Slugs ===============================

    private fun typeOf(url: String): String {
        val last = url.trimEnd('/').substringAfterLast('/')
        return TYPES.firstOrNull { last.startsWith("$it-") } ?: "comic"
    }

    private fun slugOf(url: String): String =
        url.trimEnd('/').substringAfterLast('/').removePrefix("${typeOf(url)}-")

    private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        .lowercase()
        .replace(Regex("[^a-z0-9]"), "")

    private fun currentSlug(manga: SManga): String {
        val saved = slugOf(manga.url)
        val series = runCatching { catalog() }.getOrDefault(emptyList())
        val title = runCatching { normalize(manga.title) }.getOrDefault("")
        val match = series.firstOrNull { slugOf(it.url) == saved }
            ?: series.filter { title.isNotEmpty() && normalize(it.title) == title }
                .let { same -> same.firstOrNull { typeOf(it.url) == typeOf(manga.url) } ?: same.firstOrNull() }
        return match?.let { slugOf(it.url) } ?: saved
    }

    // =============================== Details ==============================

    override fun fetchMangaDetails(manga: SManga): Observable<SManga> = Observable.fromCallable {
        val url = "$baseUrl/api/series/${currentSlug(manga)}?type=${typeOf(manga.url)}"
        client.newCall(GET(url, headers)).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            mangaDetailsParse(response)
        }.apply {
            if (runCatching { title }.getOrDefault("").isBlank()) title = manga.title
            thumbnail_url = thumbnail_url ?: manga.thumbnail_url
        }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/series/${typeOf(manga.url)}-${slugOf(manga.url)}"

    override fun mangaDetailsParse(response: Response): SManga {
        val data = JSONObject(response.body.string()).getJSONObject("data")
        return SManga.create().apply {
            title = data.optString("name").trim()
            thumbnail_url = cover(data.optString("cover"))
            description = data.optString("summary").takeIf { it.isNotBlank() && it != "null" }
            genre = data.optJSONArray("genres").objects()
                .map { it.optString("name") }.filter { it.isNotBlank() }.joinToString().ifEmpty { null }
            val state = data.optJSONObject("status")?.optString("name").orEmpty()
            status = when {
                state.startsWith("Activo") -> SManga.ONGOING
                state.startsWith("Finalizado") -> SManga.COMPLETED
                state.startsWith("Pausado") -> SManga.ON_HIATUS
                state.startsWith("Abandonado") -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    // ============================== Chapters ==============================

    override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> = Observable.fromCallable {
        val slug = currentSlug(manga)
        val type = typeOf(manga.url)
        val chapters = mutableListOf<SChapter>()
        var page = 1
        do {
            val url = "$baseUrl/api/series/$slug/chapters?page=$page&direction=desc&type=$type"
            val root = client.newCall(GET(url, headers)).execute().use { response ->
                check(response.isSuccessful) { "No se pudieron cargar los capítulos de Olympus (HTTP ${response.code})" }
                JSONObject(response.body.string())
            }
            chapters += root.optJSONArray("data").objects().map { toChapter(it, type, slug) }
            val last = root.optJSONObject("meta")?.optInt("last_page") ?: root.optInt("last_page")
        } while (page++ < last)
        chapters.sortedByDescending { it.chapter_number }
    }

    private fun toChapter(item: JSONObject, type: String, slug: String): SChapter = SChapter.create().apply {
        val number = item.optString("name").trim()
        url = "/capitulo/${item.getString("id")}/$type-$slug"
        name = if (number.startsWith("Cap", ignoreCase = true)) number else "Capítulo $number"
        chapter_number = NUMBER.find(number)?.value?.toFloatOrNull() ?: -1f
        date_upload = runCatching { dateFormat().parse(item.optString("published_at").take(19))!!.time }.getOrDefault(0L)
    }

    private fun dateFormat() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    override fun chapterListParse(response: Response): List<SChapter> = throw UnsupportedOperationException()

    // ================================ Pages ===============================

    override fun pageListParse(response: Response): List<Page> {
        val images = response.asJsoup().select("img[src*=/comics/]")
            .map { it.attr("abs:src") }
            .filterNot { "/covers/" in it || "logo" in it }
            .distinct()
        return images.mapIndexed { index, url -> Page(index, imageUrl = url) }
    }

    override fun imageUrlParse(response: Response): String = throw UnsupportedOperationException()

    // =============================== Filters ==============================

    override fun getFilterList() = FilterList(TypeFilter())

    private class TypeFilter : Filter.Select<String>("Tipo", arrayOf("Todos", "Cómic", "Novela")) {
        val value get() = listOf("", "comic", "novel")[state]
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private companion object {
        const val PAGE_SIZE = 24
        const val CACHE_MS = 10 * 60 * 1000L
        val TYPES = listOf("comic", "novel", "manga")
        val NUMBER = Regex("""\d+(\.\d+)?""")
    }
}
