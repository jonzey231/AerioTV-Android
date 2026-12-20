package com.aeriotv.android.core.network

import android.content.Context
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.core.preferences.AppPreferences
import com.aeriotv.android.feature.movies.SeasonalCollection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** What a Browse tile shows: a studio's or network's logo, or a collection's backdrop. */
object BrowseArtParse {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    const val LOGO_BASE = "https://image.tmdb.org/t/p/w300"
    const val BACKDROP_BASE = "https://image.tmdb.org/t/p/w780"

    /** The tile's key: "brand:studio:2", "brand:network:213" or "collection:christmas". */
    fun key(brand: Brand): String = "brand:${if (brand.isStudio) "studio" else "network"}:${brand.id}"
    fun key(collection: SeasonalCollection): String = "collection:${collection.id}"

    /** Logos whose letters are cut out of a solid shape (the Warner Bros. shield, the ABC disc):
     *  drawn in white they become a blank shape, so they keep their own colors. */
    private val solidLogos = setOf("brand:studio:174", "brand:network:2")
    fun drawsWhite(brand: Brand): Boolean = key(brand) !in solidLogos

    /** TMDB's /company/{id} or /network/{id}: the logo, or null when it has none. */
    fun logoUrl(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["logo_path"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf { it.startsWith("/") }?.let { LOGO_BASE + it }

    /** The id of the keyword named exactly [name] in a /search/keyword answer. */
    fun keywordId(body: String, name: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["results"]?.jsonArray.orEmpty()
            .firstOrNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.equals(name, ignoreCase = true) }
            ?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** The first backdrop in a /discover/movie answer, most popular first. */
    fun backdropUrl(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["results"]?.jsonArray.orEmpty()
            .firstNotNullOfOrNull { it.jsonObject["backdrop_path"]?.jsonPrimitive?.contentOrNull?.takeIf { p -> p.startsWith("/") } }
    }.getOrNull()?.let { BACKDROP_BASE + it }
}

/**
 * Art for the Browse tiles from TMDB, read once per tile and kept on disk: art for a studio
 * or a holiday rarely changes. A miss (no key, offline, nothing found) is not kept, so it
 * tries again next time. TMDB's terms allow its images in apps that credit it, which the
 * Movies and TV Shows pages already do; logos only name the studio or network on its tile.
 */
@Singleton
class BrowseArt @Inject constructor(
    @ApplicationContext context: Context,
    private val tmdb: TMDBService,
    private val prefs: AppPreferences,
) {
    private val disk = context.getSharedPreferences("browse_art", Context.MODE_PRIVATE)
    private val memory = ConcurrentHashMap<String, String>()

    fun cached(key: String): String? = memory[key] ?: disk.getString(key, null)?.also { memory[key] = it }

    suspend fun brandLogo(brand: Brand): String? = load(BrowseArtParse.key(brand)) { key ->
        val kind = if (brand.isStudio) "company" else "network"
        tmdb.getJsonOrNull("/$kind/${brand.id}", "", key)?.let(BrowseArtParse::logoUrl)
    }

    suspend fun collectionBackdrop(collection: SeasonalCollection): String? = load(BrowseArtParse.key(collection)) { key ->
        val ids = collection.tmdbKeywords.mapNotNull { name ->
            tmdb.getJsonOrNull("/search/keyword", "query=${java.net.URLEncoder.encode(name, "UTF-8")}", key)
                ?.let { BrowseArtParse.keywordId(it, name) }
        }
        if (ids.isEmpty()) return@load null
        tmdb.getJsonOrNull(
            "/discover/movie",
            "with_keywords=${ids.joinToString("%7C")}&include_adult=false&sort_by=popularity.desc&page=1",
            key,
        )?.let(BrowseArtParse::backdropUrl)
    }

    private suspend fun load(tileKey: String, fetch: suspend (String) -> String?): String? {
        cached(tileKey)?.let { return it }
        val apiKey = prefs.tmdbApiKey.first().trim().takeIf { it.isNotEmpty() } ?: return null
        val url = fetch(apiKey) ?: return null
        memory[tileKey] = url
        disk.edit().putString(tileKey, url).apply()
        return url
    }
}
