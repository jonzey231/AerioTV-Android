package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Public
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.emby.EmbyConnect
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsSection

/**
 * The Emby part of Settings > Media Server Integration, below Plex's and laid out like it: sign in,
 * then the server and its libraries. Signing in goes through a server found on the home network, a
 * typed address, or an Emby Connect code. The page holding it cancels a sign-in left unfinished: this
 * section also goes when it is scrolled off the screen.
 */
@Composable
fun EmbySettingsSection(viewModel: EmbyViewModel) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val step = ui.step
    val first = rememberStepFocus(step::class, idle = step is EmbyViewModel.Step.Idle, signedIn = setup != null)
    LaunchedEffect(setup?.server?.id) { if (setup != null) viewModel.refresh() }

    Column {
        SettingsSection(
            header = "Emby",
            footer = ui.error ?: when (step) {
                EmbyViewModel.Step.Idle -> if (setup == null) "Browse and play your Emby libraries in AerioTV." else null
                is EmbyViewModel.Step.Choosing -> (if (step.found.isEmpty() && !step.searching) "No Emby server answered on your network. " else "") +
                    "Emby Connect finds your servers through your emby.media account, including servers away from home."
                EmbyViewModel.Step.Address -> "For example 192.168.1.20 or https://emby.example.com. Port 8096 is used when none is given."
                is EmbyViewModel.Step.Users -> "A user with no password signs in at once. Otherwise the password is asked for once and never kept."
                is EmbyViewModel.Step.Password -> "The password is sent to your server once and never kept."
                is EmbyViewModel.Step.Code -> "On a phone or computer, go to ${EmbyConnect.PIN_PAGE} and enter this code."
                is EmbyViewModel.Step.ConnectServers -> null
            },
        ) {
            val signedIn = setup
            when {
                step is EmbyViewModel.Step.Idle && signedIn == null -> SettingsActionRow(
                    label = "Sign In to Emby",
                    leadingIcon = Icons.AutoMirrored.Filled.Login,
                    onClick = viewModel::start,
                    running = ui.busy,
                    modifier = Modifier.focusRequester(first),
                )
                step is EmbyViewModel.Step.Idle && signedIn != null -> SignedInRows(signedIn.userName, first, viewModel::signOut)
                step is EmbyViewModel.Step.Choosing -> {
                    FoundServerRows(step.found, step.searching, ui.busy, first, viewModel::choose)
                    SettingsActionRow(
                        label = "Sign In with Emby Connect",
                        leadingIcon = Icons.Filled.Public,
                        onClick = viewModel::startConnect,
                        running = ui.busy,
                        modifier = if (step.found.isEmpty()) Modifier.focusRequester(first) else Modifier,
                    )
                    SettingsActionRow(label = "Enter Server Address", leadingIcon = Icons.Filled.Keyboard, onClick = viewModel::typeAddress)
                    CancelRow(viewModel::cancel)
                }
                step is EmbyViewModel.Step.Address -> ServerAddressRows(ui.busy, first, viewModel::submitAddress, viewModel::cancel)
                step is EmbyViewModel.Step.Users -> ServerUserRows(
                    users = step.users,
                    busy = ui.busy,
                    first = first,
                    onPick = { viewModel.pick(step.server, it) },
                    onAnother = { viewModel.anotherUser(step.server) },
                    onCancel = viewModel::cancel,
                )
                step is EmbyViewModel.Step.Password -> ServerPasswordRows(
                    step = step,
                    userName = step.userName,
                    busy = ui.busy,
                    first = first,
                    onSignIn = { name, password -> viewModel.signIn(step.server, name, password) },
                    onCancel = viewModel::cancel,
                )
                step is EmbyViewModel.Step.Code -> {
                    SignInCode(step.code)
                    CancelRow(viewModel::cancel, Modifier.focusRequester(first))
                }
                step is EmbyViewModel.Step.ConnectServers -> {
                    step.servers.forEachIndexed { index, server ->
                        SettingsActionRow(
                            label = server.name,
                            leadingIcon = Icons.Filled.Dns,
                            onClick = { viewModel.pickConnectServer(server) },
                            running = ui.busy,
                            modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                        )
                    }
                    CancelRow(viewModel::cancel)
                }
            }
        }

        val signedIn = setup
        if (signedIn != null && step is EmbyViewModel.Step.Idle) {
            SignedInServerSections(
                kind = ServerKind.EMBY,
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
