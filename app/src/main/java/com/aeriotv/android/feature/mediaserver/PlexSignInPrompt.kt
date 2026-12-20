package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.share.SharedSetup
import com.aeriotv.android.core.profiles.ProfileManager
import com.aeriotv.android.core.profiles.ProfileRole
import com.aeriotv.android.core.profiles.ProfileScope
import com.aeriotv.android.feature.movies.tv.TvShelf
import com.aeriotv.android.ui.tv.TvPill
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** When to ask a profile to sign in to Plex: the household uses it and this profile has not yet. */
object PlexPromptRule {
    fun show(householdHasPlex: Boolean, signedIn: Boolean, isChild: Boolean, dismissed: Boolean): Boolean =
        householdHasPlex && !signedIn && !isChild && !dismissed

    const val MESSAGE = "Sign in to Plex to watch your library and see your own history."
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlexPromptViewModel @Inject constructor(
    private val plex: MediaServerRepository,
    share: MediaServerShare,
    private val profiles: ProfileManager,
    private val playlists: PlaylistDao,
) : ViewModel() {
    val show = combine(share.document, plex.store.plex, plex.store.promptDismissed, ProfileScope.token) { _, setup, dismissed, _ ->
        setup to dismissed
    }.mapLatest { (setup, dismissed) ->
        val household = SharedSetup.plexOf(share.current()) != null || plex.store.defaultSignedIn()
        val role = playlists.firstActive()?.id?.let(profiles::activeRole)
        PlexPromptRule.show(household, setup != null, role == ProfileRole.Child, dismissed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun notNow() {
        viewModelScope.launch { plex.store.dismissPrompt() }
    }
}

/** The card on phones. */
@Composable
fun PlexSignInCard(onSignIn: () -> Unit, onNotNow: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(PlexPromptRule.MESSAGE, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSignIn) { Text("Sign In") }
            TextButton(onClick = onNotNow) { Text("Not Now") }
        }
    }
}

/** The same choice on TV, as a shelf so the D-pad reaches it like any other row. */
fun plexSignInShelf(onSignIn: () -> Unit, onNotNow: () -> Unit): TvShelf<String> = TvShelf(
    title = PlexPromptRule.MESSAGE,
    items = listOf("Sign In", "Not Now"),
    key = { it },
    cardWidth = 150.dp,
) { label, modifier ->
    TvPill(label, false, onClick = { if (label == "Sign In") onSignIn() else onNotNow() }, modifier = modifier)
}

/** The Media Server screen over the tab, where the sign-in is. */
@Composable
fun PlexSignInDialog(onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface { MediaServerSettingsScreen(onBack = onClose) }
    }
}

@Composable
fun plexPromptViewModel(): PlexPromptViewModel = hiltViewModel()
