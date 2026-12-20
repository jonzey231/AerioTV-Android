package com.aeriotv.android.feature.movies

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.feature.ondemand.OnDemandViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * The collection, studio or network picked on a Movies or TV Shows tab, with the titles built for it.
 *
 * A title page pushed over the tab throws the tab's own state away. Keeping it here means coming back
 * finds the same filter, already filled, so the grid can return to where it was.
 */
@HiltViewModel
class FilterMemory @Inject constructor(private val saved: SavedStateHandle) : ViewModel() {
    private val collectionState = mutableStateOf(
        saved.get<String>(COLLECTION)?.let { name -> SeasonalCollection.entries.firstOrNull { it.name == name } },
    )
    var collection: SeasonalCollection?
        get() = collectionState.value
        set(value) {
            collectionState.value = value
            saved[COLLECTION] = value?.name
        }

    private val brandState = mutableStateOf(
        saved.get<Int>(BRAND)?.let { id ->
            (if (saved.get<Boolean>(STUDIO) == true) Brand.studios else Brand.networks).firstOrNull { it.id == id }
        },
    )
    var brand: Brand?
        get() = brandState.value
        set(value) {
            brandState.value = value
            saved[BRAND] = value?.id
            saved[STUDIO] = value?.isStudio
        }

    val collectionBuilt = mutableStateOf<Pair<SeasonalCollection, OnDemandViewModel.MediaLibrary>?>(null)
    val collectionIds = mutableStateOf<Pair<SeasonalCollection, Set<String>>?>(null)
    val collectionTagged = mutableStateOf<Pair<SeasonalCollection, Set<String>>?>(null)
    val collectionOthers = mutableStateOf<Pair<SeasonalCollection, List<MediaItem>>?>(null)
    val brandBuilt = mutableStateOf<Pair<Brand, Pair<List<MediaItem>, List<MediaItem>>>?>(null)

    /** The titles a search naming a studio or network brought in, with the search they are for. */
    val named = mutableStateOf<Pair<String, List<MediaItem>>?>(null)

    private companion object {
        const val COLLECTION = "collection"
        const val BRAND = "brand"
        const val STUDIO = "brandIsStudio"
    }
}
