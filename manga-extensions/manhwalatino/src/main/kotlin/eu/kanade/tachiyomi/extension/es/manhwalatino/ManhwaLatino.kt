package eu.kanade.tachiyomi.extension.es.manhwalatino

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.interceptor.rateLimitHost
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Manhwa Latino (manhwalatino.lat). The library is `/biblioteca/` (cards `.mdd-card`), series pages live at
 * `/manga/{slug}/` and list their chapters as links to `/leer/{slug}-capitulo-N/`.
 */
class ManhwaLatino : HttpSource() {

    override val name = "Manhwa Latino"

    override val baseUrl = "https://manhwalatino.lat"

    override val lang = "es"

    override val supportsLatest = true

    override val client: OkHttpClient = network.cloudflareClient.newBuilder()
        .rateLimitHost(baseUrl.toHttpUrl(), 4, 1)
        .build()

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/")

    private fun libraryUrl(page: Int) =
        (if (page > 1) "$baseUrl/biblioteca/page/$page/" else "$baseUrl/biblioteca/").toHttpUrl().newBuilder()

    override fun popularMangaRequest(page: Int): Request = GET(libraryUrl(page).build(), headers)

    override fun popularMangaParse(response: Response): MangasPage {
        val document = response.asJsoup()
        val mangas = document.select("article.mdd-card a.mdd-card-cover").map { link ->
            val image = link.selectFirst("img")
            SManga.create().apply {
                setUrlWithoutDomain(link.attr("abs:href"))
                title = image?.attr("alt").orEmpty()
                thumbnail_url = image?.attr("abs:src")
            }
        }.filter { it.title.isNotBlank() }.distinctBy { it.url }
        val page = response.request.url.pathSegments.let { it.getOrNull(it.indexOf("page") + 1) }
            ?.toIntOrNull() ?: 1
        val hasNext = document.select("a[href*='/biblioteca/page/${page + 1}/']").isNotEmpty()
        return MangasPage(mangas, hasNext)
    }

    override fun latestUpdatesRequest(page: Int): Request = GET(
        libraryUrl(page).addQueryParameter("mdd_sort", "date").addQueryParameter("mdd_direction", "DESC").build(),
        headers,
    )

    override fun latestUpdatesParse(response: Response) = popularMangaParse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val url = libraryUrl(page)
        if (query.isNotBlank()) url.addQueryParameter("mdd_q", query.trim())
        return GET(url.build(), headers)
    }

    override fun searchMangaParse(response: Response) = popularMangaParse(response)

    override fun mangaDetailsParse(response: Response): SManga {
        val document = response.asJsoup()
        return SManga.create().apply {
            title = document.selectFirst("h1.mdd-entry-title")?.text().orEmpty()
            thumbnail_url = document.selectFirst(".mdd-poster-image img")?.attr("abs:src")
            description = document.selectFirst("#mddSynopsisText")?.text()
            genre = document.select("a.mdd-pill[href*='/genero/']").eachText().distinct().joinToString()
        }
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val document = response.asJsoup()
        return document.select("a[href*='/leer/']")
            .mapNotNull { link ->
                val url = link.attr("abs:href")
                val number = CHAPTER_NUMBER.find(url)?.groupValues?.get(1)?.replace('-', '.')?.toFloatOrNull()
                number?.let { url to it }
            }
            .distinctBy { it.first }
            .sortedByDescending { it.second }
            .map { (url, number) ->
                SChapter.create().apply {
                    setUrlWithoutDomain(url)
                    name = "Capítulo ${number.toString().removeSuffix(".0")}"
                    chapter_number = number
                }
            }
    }

    override fun pageListParse(response: Response): List<Page> {
        val document = response.asJsoup()
        return document.select("img.mdd-popunder-area, img[src*='cdn.manhwalatino.lat/mangas/']")
            .map { it.attr("abs:src") }
            .filter { it.isNotBlank() }
            .distinct()
            .mapIndexed { index, url -> Page(index, imageUrl = url) }
    }

    override fun imageUrlParse(response: Response): String = throw UnsupportedOperationException()

    private companion object {
        val CHAPTER_NUMBER = Regex("-capitulo-(\\d+(?:-\\d+)?)/?$")
    }
}
