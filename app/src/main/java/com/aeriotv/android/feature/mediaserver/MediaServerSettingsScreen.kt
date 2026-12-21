package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.plex.PlexAccess
import com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsCardMetrics
import com.aeriotv.android.ui.settings.SettingsDetailTopBar
import com.aeriotv.android.ui.settings.SettingsInfoRow
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsSubPageHost
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.rememberIsTvDevice
import com.aeriotv.android.ui.settings.settingsFormWidth
import com.aeriotv.android.ui.settings.settingsPaneTopEdge
import com.aeriotv.android.ui.settings.settingsSectionSpacing

/** Settings > Media Server Integration. Plex sign-in, server and library choice. */
@Composable
fun MediaServerSettingsScreen(
    onBack: () -> Unit,
    viewModel: MediaServerViewModel = hiltViewModel(),
) {
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val waiting by viewModel.waitingForSignIn.collectAsStateWithLifecycle()
    val playlistWatch by viewModel.playlistWatch.collectAsStateWithLifecycle()
    val perProfile by viewModel.perProfile.collectAsStateWithLifecycle()
    val hasOtherProfiles by viewModel.hasOtherProfiles.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val emby: EmbyViewModel = hiltViewModel()
    val embySetup by emby.setup.collectAsStateWithLifecycle()
    val jellyfin: JellyfinViewModel = hiltViewModel()
    val jellyfinSetup by jellyfin.setup.collectAsStateWithLifecycle()
    val others = embySetup != null || jellyfinSetup != null
    val openLibrary = LocalOpenServerLibrary.current
    val server = setup?.server

    LaunchedEffect(server?.id) { if (server != null) viewModel.refresh() }
    // TV: signing in or out replaces the row that had focus, which would drop the remote onto the
    // tab bar. While that is happening, focus follows to the row that took its place. Only then:
    // opening the page leaves focus on the rail.
    val isTv = rememberIsTvDevice()
    var following by remember { mutableStateOf(false) }
    val signInRow = remember { FocusRequester() }
    val cancelRow = remember { FocusRequester() }
    val serverRow = remember { FocusRequester() }
    val reconnectRow = remember { FocusRequester() }
    LaunchedEffect(following, ui.code, ui.servers, ui.busy, setup == null, server?.id) {
        if (!isTv || !following) return@LaunchedEffect
        withFrameNanos {}
        val target = when {
            ui.code != null -> cancelRow
            setup == null -> signInRow
            ui.servers.isNotEmpty() -> serverRow
            server != null -> reconnectRow
            else -> return@LaunchedEffect
        }
        runCatching { target.requestFocus() }
        if (target == reconnectRow && !ui.busy) following = false
    }
    // Leaving the page stops waiting for a code.
    DisposableEffect(Unit) {
        onDispose {
            viewModel.cancelSignIn()
            emby.cancel()
            jellyfin.cancel()
        }
    }

    SettingsSubPageHost {
        Column(modifier = Modifier.fillMaxSize()) {
            SettingsDetailTopBar(title = "Media Server Integration", onBack = onBack)
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                val list = rememberLazyListState()
                LazyColumn(
                    state = list,
                    modifier = Modifier.settingsFormWidth().settingsPaneTopEdge(list),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = LocalTabBarBottomInset.current,
                    ),
                    verticalArrangement = Arrangement.spacedBy(settingsSectionSpacing(SettingsCardMetrics.sectionSpacing)),
                ) {
                    item("account") {
                        SettingsSection(
                            header = "Plex",
                            footer = when {
                                ui.error != null -> ui.error
                                ui.code != null -> "On a phone or computer, go to plex.tv/link and enter this code."
                                setup == null && waiting ->
                                    "Your other devices use Plex. Sign in to finish setting this one up."
                                setup == null -> "Browse and play your Plex libraries in AerioTV."
                                else -> null
                            },
                        ) {
                            val signedIn = setup
                            when {
                                ui.code != null -> {
                                    Text(
                                        text = ui.code.orEmpty(),
                                        fontSize = 40.sp,
                                        letterSpacing = 8.sp,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    )
                                    SettingsActionRow(
                                        label = "Cancel",
                                        leadingIcon = Icons.Filled.Close,
                                        onClick = viewModel::cancelSignIn,
                                        modifier = Modifier.focusRequester(cancelRow),
                                    )
                                }
                                signedIn == null -> SettingsActionRow(
                                    label = "Sign In to Plex",
                                    leadingIcon = Icons.AutoMirrored.Filled.Login,
                                    onClick = {
                                        following = true
                                        viewModel.signIn()
                                    },
                                    running = ui.busy,
                                    modifier = Modifier.focusRequester(signInRow),
                                )
                                else -> {
                                    SettingsInfoRow(label = "Signed in as", value = signedIn.accountName)
                                    SettingsActionRow(
                                        label = "Sign Out",
                                        leadingIcon = Icons.AutoMirrored.Filled.Logout,
                                        onClick = {
                                            following = true
                                            viewModel.signOut()
                                        },
                                        destructive = true,
                                    )
                                }
                            }
                        }
                    }

                    if (setup != null) {
                        item("server") {
                            SettingsSection(
                                header = "Server",
                                footer = if (server != null && ui.route != null) {
                                    PlexAccess.awayFromHomeNote(ui.serverHasPass, setup?.accountHasPass == true)
                                } else {
                                    null
                                },
                            ) {
                                if (server != null) {
                                    SettingsInfoRow(label = server.name, value = ui.route?.let(PlexAccess::routeLabel).orEmpty())
                                    SettingsActionRow(
                                        label = "Reconnect",
                                        leadingIcon = Icons.Filled.Refresh,
                                        onClick = viewModel::refresh,
                                        running = ui.busy,
                                        modifier = Modifier.focusRequester(reconnectRow),
                                    )
                                }
                                if (ui.servers.isEmpty()) {
                                    SettingsActionRow(
                                        label = if (server == null) "Choose Server" else "Change Server",
                                        leadingIcon = Icons.Filled.Dns,
                                        onClick = viewModel::chooseServer,
                                        running = ui.busy && server == null,
                                    )
                                } else {
                                    ui.servers.forEachIndexed { index, choice ->
                                        SettingsActionRow(
                                            label = choice.name,
                                            subtitle = if (choice.owned) "Your server" else "Shared with you",
                                            leadingIcon = Icons.Filled.Dns,
                                            onClick = {
                                                following = true
                                                viewModel.pick(choice)
                                            },
                                            modifier = if (index == 0) Modifier.focusRequester(serverRow) else Modifier,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item("emby") { EmbySettingsSection(emby) }

                    item("jellyfin") { JellyfinSettingsSection(jellyfin) }

                    if (server != null || others) {
                        item("seerr") { SeerrSettingsSection() }
                    }

                    if (hasOtherProfiles) {
                        item("profiles") {
                            SettingsSection(
                                header = "Profiles",
                                footer = ProfileAccountsText.note(perProfile, others),
                            ) {
                                SettingsToggleRow(
                                    title = ProfileAccountsText.title(others),
                                    checked = perProfile,
                                    onCheckedChange = viewModel::setPerProfile,
                                )
                                if (perProfile && setup != null) {
                                    SettingsActionRow(
                                        label = "Apply to All Profiles",
                                        leadingIcon = Icons.Filled.Person,
                                        onClick = viewModel::applyToAllProfiles,
                                    )
                                }
                            }
                        }
                    }

                    if (server != null && ui.libraries.isNotEmpty()) {
                        item("libraries") {
                            SettingsSection(header = "Libraries") {
                                ui.libraries.forEach { library ->
                                    SettingsToggleRow(
                                        title = library.title,
                                        checked = setup?.libraryKeys?.contains(library.key) ?: true,
                                        onCheckedChange = { viewModel.toggleLibrary(library.key) },
                                    )
                                }
                                SettingsToggleRow(
                                    title = "Update Plex from playlist playback",
                                    checked = playlistWatch,
                                    onCheckedChange = viewModel::setPlaylistWatch,
                                )
                                SettingsActionRow(
                                    label = "Browse Libraries",
                                    leadingIcon = Icons.Filled.VideoLibrary,
                                    onClick = openLibrary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
