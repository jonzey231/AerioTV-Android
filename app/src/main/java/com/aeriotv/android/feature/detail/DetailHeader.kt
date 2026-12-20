package com.aeriotv.android.feature.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.feature.ondemand.TvDetailHero

/**
 * The top of a title page that has no playlist page of its own around it: the media server's
 * page and the request page. The phone gets the poster hero and the plot under the buttons;
 * TV gets the same hero the playlist pages use. [art] is any image model.
 */
@Composable
fun DetailHeader(
    isTv: Boolean,
    art: Any?,
    title: String,
    meta: List<String>,
    rating: String?,
    plot: String?,
    badges: List<String>,
    plays: List<DetailPlay>,
    status: DetailStatus?,
    actions: List<DetailAction>,
    firstFocus: FocusRequester,
    request: DetailAction? = null,
    requestHint: String? = null,
) {
    if (isTv) {
        TvDetailHero(artUrl = art, title = title, metaParts = meta, rating = rating, plot = plot, badges = badges) {
            TvDetailButtons(
                plays = plays,
                request = request,
                status = status,
                actions = actions,
                menuTitle = title,
                firstFocus = firstFocus,
            )
        }
    } else {
        Column {
            DetailPhoneHeader(
                backdrop = art,
                poster = art,
                title = title,
                meta = meta,
                rating = rating,
                ratingLabel = rating?.let { "TMDB" },
                badges = badges,
                plays = plays,
                status = status,
                actions = actions,
                request = request,
                requestHint = requestHint,
            )
            plot?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            }
        }
    }
}
