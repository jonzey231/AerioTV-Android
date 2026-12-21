package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.feature.mediaserver.JellyfinViewModel.Step
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsInfoRow
import com.aeriotv.android.ui.settings.SettingsSection

/**
 * The Jellyfin part of Settings > Media Server Integration, below Emby's and laid out like it. The
 * server comes first (found on the home network, or a typed address), then a Quick Connect code
 * when the server offers one, with a user and password always a press away. The page holding it
 * cancels a sign-in left unfinished: this section also goes when it is scrolled off the screen.
 */
@Composable
fun JellyfinSettingsSection(viewModel: JellyfinViewModel) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val step = ui.step
    val signedIn = setup
    val first = rememberStepFocus(step::class, idle = step is Step.Idle, signedIn = signedIn != null)
    LaunchedEffect(signedIn?.server?.id) { if (signedIn != null) viewModel.refresh() }

    Column {
        SettingsSection(header = "Jellyfin", footer = ui.error ?: footer(step, signedIn != null)) {
            when (step) {
                Step.Idle -> if (signedIn == null) {
                    SettingsActionRow(
                        label = "Sign In to Jellyfin",
                        leadingIcon = Icons.AutoMirrored.Filled.Login,
                        onClick = viewModel::start,
                        running = ui.busy,
                        modifier = Modifier.focusRequester(first),
                    )
                } else {
                    SignedInRows(signedIn.userName, first, viewModel::signOut)
                }
                is Step.Choosing -> {
                    FoundServerRows(step.found, step.searching, ui.busy, first, viewModel::choose)
                    SettingsActionRow(
                        label = "Enter Server Address",
                        leadingIcon = Icons.Filled.Keyboard,
                        onClick = viewModel::typeAddress,
                        modifier = if (step.found.isEmpty()) Modifier.focusRequester(first) else Modifier,
                    )
                    CancelRow(viewModel::cancel)
                }
                Step.Address -> ServerAddressRows(ui.busy, first, viewModel::submitAddress, viewModel::cancel)
                is Step.Code -> {
                    SettingsInfoRow(label = "Server", value = step.server.name)
                    // Two groups of three are easier to read across a room.
                    SignInCode(step.code.chunked(3).joinToString(" "))
                    SettingsActionRow(
                        label = "Use a Password Instead",
                        leadingIcon = Icons.Filled.Lock,
                        onClick = { viewModel.usePassword(step.server) },
                        running = ui.busy,
                        modifier = Modifier.focusRequester(first),
                    )
                    CancelRow(viewModel::cancel)
                }
                is Step.Users -> ServerUserRows(
                    users = step.users,
                    busy = ui.busy,
                    first = first,
                    onPick = { viewModel.pick(step.server, it) },
                    onAnother = { viewModel.anotherUser(step.server) },
                    onCancel = viewModel::cancel,
                )
                is Step.Password -> ServerPasswordRows(
                    step = step,
                    userName = step.userName,
                    busy = ui.busy,
                    first = first,
                    onSignIn = { name, password -> viewModel.signIn(step.server, name, password) },
                    onCancel = viewModel::cancel,
                )
            }
        }

        if (signedIn != null && step is Step.Idle) {
            SignedInServerSections(
                kind = ServerKind.JELLYFIN,
                setup = signedIn,
                route = viewModel.route(signedIn),
                libraries = ui.libraries,
                busy = ui.busy || ui.reading,
                onReconnect = { viewModel.refresh() },
                onChange = { viewModel.start() },
                onToggleLibrary = { viewModel.toggleLibrary(it) },
            )
        }
    }
}

/** What to do on this step, under its rows. */
private fun footer(step: Step, signedIn: Boolean): String? = when (step) {
    Step.Idle -> if (signedIn) null else "Browse and play your Jellyfin libraries in AerioTV."
    is Step.Choosing -> when {
        step.found.isNotEmpty() -> "Pick your server, or enter its address if it is away from home."
        step.searching -> null
        else -> "No Jellyfin server answered on your network. Enter its address instead."
    }
    Step.Address -> "For example 192.168.1.20 or https://jellyfin.example.com. Port 8096 is used when none is given."
    is Step.Code -> "In a Jellyfin app you are signed in to, open Quick Connect from your user menu and enter this code."
    is Step.Users -> "A user with no password signs in at once. Otherwise the password is asked for once and never kept."
    is Step.Password -> "The password is sent to your server once and never kept."
}
