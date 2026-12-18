package eu.kanade.tachiyomi.extension.es.manhwaweb

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.interceptor.rateLimitHost
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * ManhwaWeb (manhwaweb.com). The site is a web app fed by a JSON server at api.manhwaweb.com.
 *
 * Addresses kept in the library: series `/manhwa/see/{id}`, chapters `/leer/{id}-{number}_{version}`.
 */
class ManhwaWeb : HttpSource() {

    override val name = "ManhwaWeb"

    override val baseUrl = "https://manhwaweb.com"

    private val apiUrl = "https://api.manhwaweb.com"

    override val lang = "es"

    override val supportsLatest = true

    override val client: OkHttpClient = network.cloudflareClient.newBuilder()
        .rateLimitHost(apiUrl.toHttpUrl(), 4, 1)
        .build()

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Origin", baseUrl)

    // ---------------------------------------------------------------- lists

    private fun libraryUrl(page: Int) = "$apiUrl/manhwa/library".toHttpUrl().newBuilder()
        .addQueryParameter("page", (page - 1).toString())

    override fun popularMangaRequest(page: Int): Request = GET(
        libraryUrl(page)
            .addQueryParameter("order_item", "views")
            .addQueryParameter("order_dir", "desc")
            .build(),
        headers,
    )

    override fun popularMangaParse(response: Response): MangasPage {
        val body = response.json()
        val mangas = body.optJSONArray("data").objects().mapNotNull { it.toManga() }
        return MangasPage(mangas, body.optBoolean("next"))
    }

    override fun latestUpdatesRequest(page: Int): Request = GET("$apiUrl/latest/new-manhwa", headers)

    override fun latestUpdatesParse(response: Response): MangasPage {
        val lists = response.json().optJSONObject("manhwas") ?: JSONObject()
        val mangas = (lists.optJSONArray("manhwas_esp").objects() + lists.optJSONArray("_manhwas").objects())
            .sortedByDescending { it.optLong("create") }
            .mapNotNull { it.toManga() }
            .distinctBy { it.url }
        return MangasPage(mangas, false)
    }

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request = GET(
        libraryUrl(page).addQueryParameter("buscar", query.trim()).build(),
        headers,
    )

    override fun searchMangaParse(response: Response) = popularMangaParse(response)

    private fun JSONObject.toManga(): SManga? {
        val id = firstOf("real_id", "id_manhwa", "id_rel", "_id") ?: return null
        val name = firstOf("the_real_name", "name_manhwa", "name_esp") ?: return null
        return SManga.create().apply {
            url = "$SERIES_PATH$id"
            title = name
            thumbnail_url = firstOf("_imagen", "img")
        }
    }

    // ---------------------------------------------------------------- details

    override fun mangaDetailsRequest(manga: SManga): Request = GET("$apiUrl$SERIES_PATH${manga.id()}", headers)

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/manhwa/${manga.id()}"

    override fun mangaDetailsParse(response: Response): SManga {
        val body = response.json()
        val extras = body.optJSONObject("_extras")
        return SManga.create().apply {
            title = body.firstOf("the_real_name", "name_esp").orEmpty()
            thumbnail_url = body.firstOf("_imagen")
            description = body.firstOf("_sinopsis")
            // `autor` and `artista` are lists of {_id, name}; older entries only have `_extras.autores`
            author = body.optJSONArray("autor").names()
                .ifEmpty { extras?.optJSONArray("autores").strings().joinToString() }
                .ifEmpty { null }
            artist = body.optJSONArray("artista").names().ifEmpty { null }
            genre = body.optJSONArray("_categoris").objects()
                .flatMap { category -> category.keys().asSequence().map { category.optString(it) }.toList() }
                .filter { it.isNotBlank() }
                .joinToString()
                .ifEmpty { null }
            status = when (body.optString("_status")) {
                "publicandose" -> SManga.ONGOING
                "finalizado" -> SManga.COMPLETED
                "pausado" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    // ---------------------------------------------------------------- chapters

    override fun chapterListRequest(manga: SManga): Request = mangaDetailsRequest(manga)

    override fun chapterListParse(response: Response): List<SChapter> =
        response.json().optJSONArray("chapters").objects()
            .flatMap { chapter ->
                val number = chapter.optDouble("num_chapter", chapter.optDouble("chapter", -1.0)).toFloat()
                val versions = chapter.optJSONArray("versions").objects().ifEmpty { listOf(chapter) }
                versions.mapNotNull { version ->
                    val link = version.firstOf("link") ?: chapter.firstOf("link") ?: return@mapNotNull null
                    SChapter.create().apply {
                        url = "/leer/" + link.trimEnd('/').substringAfterLast('/')
                        name = "Capítulo " + number.toString().removeSuffix(".0")
                        chapter_number = number
                        date_upload = version.optLong("create", chapter.optLong("create"))
                        scanlator = version.optJSONArray("joint")?.optJSONObject(0)?.firstOf("name") ?: this@ManhwaWeb.name
                    }
                }
            }
            .sortedByDescending { it.chapter_number }

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl${chapter.url}"

    // ---------------------------------------------------------------- pages

    // `see_new` is what the website uses. The older `see` route answers 404 for recently uploaded chapters.
    override fun pageListRequest(chapter: SChapter): Request =
        GET("$apiUrl/chapters/see_new/${chapter.url.substringAfterLast('/')}", headers)

    override fun pageListParse(response: Response): List<Page> {
        val body = response.json()
        val images = (body.optJSONArray("img") ?: body.optJSONObject("chapter")?.optJSONArray("img"))
            .strings()
            .map { if (it.startsWith("//")) "https:$it" else it }
        // Old uploads that only lived in ImageShack were deleted there
        val alive = images.filterNot { "imageshack" in it || "imagizer" in it }
        if (alive.isEmpty() && images.isNotEmpty()) {
            throw Exception("Las imágenes de este capítulo fueron borradas del servidor original")
        }
        return alive.mapIndexed { index, url -> Page(index, imageUrl = url) }
    }

    override fun imageUrlParse(response: Response): String = throw UnsupportedOperationException()

    // ---------------------------------------------------------------- helpers

    private fun SManga.id() = url.trimEnd('/').substringAfterLast('/')

    private fun Response.json() = use { JSONObject(it.body.string()) }

    private fun JSONObject.firstOf(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key -> if (isNull(key)) null else optString(key).trim().ifEmpty { null } }

    private fun JSONArray?.names(): String = objects().mapNotNull { it.firstOf("name") }.joinToString()

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it).trim() }.filter { it.isNotEmpty() }

    private companion object {
        const val SERIES_PATH = "/manhwa/see/"
    }
}
