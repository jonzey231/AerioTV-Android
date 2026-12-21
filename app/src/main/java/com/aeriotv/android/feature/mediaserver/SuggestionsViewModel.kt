package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.ViewModel
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Asks the request server for titles that belong on a row beside the library's own. */
@HiltViewModel
class SuggestionsViewModel @Inject constructor(private val repository: SeerrRepository) : ViewModel() {
    private companion object {
        const val BRAND_PAGES = 5
    }

    /** What the server recommends for each of [seeds], one list per title. */
    suspend fun recommendations(seeds: List<Int>, isMovie: Boolean): List<List<SeerrTitle>> = coroutineScope {
        seeds.map { id -> async { repository.recommendations(id, isMovie)?.items.orEmpty().filter { it.isMovie == isMovie } } }
            .awaitAll()
    }

    /** The most popular titles of [brand]; null when the request server did not answer. The first page goes alone, so a lapsed sign-in is renewed once. */
    suspend fun branded(brand: Brand): List<SeerrTitle>? = coroutineScope {
        val first = repository.byBrand(brand, 1) ?: return@coroutineScope null
        val rest = (2..minOf(first.totalPages, BRAND_PAGES)).map { page -> async { repository.byBrand(brand, page) } }.awaitAll()
        (first.items + rest.flatMap { it?.items.orEmpty() }).filter { it.isMovie == brand.isStudio }.distinctBy { it.tmdbId }
    }

    /** The studio or network a search names: a built-in one, or for movies any studio the server knows. */
    suspend fun brandNamed(query: String, movies: Boolean): Brand? {
        val name = query.trim()
        if (name.length < 3) return null
        return Brand.named(name, movies)
            ?: if (movies) repository.companyId(name)?.let { Brand(it, name, true) } else null
    }

    /** Movies tagged with each of the [keywords]; a keyword the server does not know adds nothing. */
    suspend fun tagged(keywords: List<String>): List<List<SeerrTitle>> = coroutineScope {
        keywords.map { word ->
            async {
                val id = repository.keywordId(word) ?: return@async emptyList()
                repository.moviesByKeyword(id)?.items.orEmpty().filter { it.isMovie }
            }
        }.awaitAll()
    }
}
