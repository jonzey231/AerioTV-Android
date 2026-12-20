package com.aeriotv.android.feature.movies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.core.network.BrowseArt
import com.aeriotv.android.core.network.BrowseArtParse
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Holds each Browse tile's art as it arrives, so a tile shows its color first and its art after. */
@HiltViewModel
class BrowseArtViewModel @Inject constructor(private val art: BrowseArt) : ViewModel() {
    private val _urls = MutableStateFlow<Map<String, String>>(emptyMap())
    val urls: StateFlow<Map<String, String>> = _urls
    private val asked = HashSet<String>()

    fun want(key: String, fetch: suspend BrowseArt.() -> String?) {
        if (!asked.add(key)) return
        art.cached(key)?.let { url -> _urls.update { it + (key to url) }; return }
        viewModelScope.launch {
            val url = runCatching { art.fetch() }.getOrNull() ?: run { asked.remove(key); return@launch }
            _urls.update { it + (key to url) }
        }
    }
}

/** The tile's art for a studio or network: its logo. */
@Composable
fun rememberBrandArt(brand: Brand): String? = rememberArt(BrowseArtParse.key(brand)) { brandLogo(brand) }

/** The tile's art for a holiday collection: a backdrop from its most popular movie. */
@Composable
fun rememberCollectionArt(collection: SeasonalCollection): String? =
    rememberArt(BrowseArtParse.key(collection)) { collectionBackdrop(collection) }

@Composable
private fun rememberArt(key: String, fetch: suspend BrowseArt.() -> String?): String? {
    val vm = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<BrowseArtViewModel>()
    val urls by vm.urls.collectAsState()
    LaunchedEffect(key) { vm.want(key, fetch) }
    return urls[key]
}
