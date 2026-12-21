package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.emby.EmbyConnect
import com.aeriotv.android.core.media.plex.PlexAccess
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsInfoRow
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsTextField
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.rememberIsTvDevice

private const val SIGNED_IN = "in"
private const val SIGNED_OUT = "out"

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
    // TV: each step puts the remote on its first row, so a step change never leaves focus behind.
    val isTv = rememberIsTvDevice()
    val first = remember { FocusRequester() }
    // Opening the page leaves focus where it was, also when the stored sign-in is read only after the
    // page shows. A step, or signing in or out here, moves it to the new first row, as the old one has
    // gone. Both are saved, so scrolling back to this section does not count as a change.
    var acted by rememberSaveable { mutableStateOf(false) }
    var last by rememberSaveable { mutableStateOf("") }
    val signedInNow = setup != null
    LaunchedEffect(step::class, signedInNow) {
        val idle = step is EmbyViewModel.Step.Idle
        val now = if (!idle) step::class.java.name else if (signedInNow) SIGNED_IN else SIGNED_OUT
        if (!idle || (last == SIGNED_IN && !signedInNow)) acted = true
        val changed = now != last
        last = now
        if (!isTv || !acted || !changed) return@LaunchedEffect
        withFrameNanos {}
        runCatching { first.requestFocus() }
    }
    LaunchedEffect(setup?.server?.id) { if (setup != null) viewModel.refresh() }

    Column {
        SettingsSection(
            header = "Emby",
            footer = ui.error ?: when (step) {
                EmbyViewModel.Step.Idle -> if (setup == null) "Browse and play your Emby libraries in AerioTV." else null
                is EmbyViewModel.Step.Choosing ->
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
                step is EmbyViewModel.Step.Idle && signedIn != null -> {
                    SettingsInfoRow(label = "Signed in as", value = signedIn.userName)
                    SettingsActionRow(
                        label = "Sign Out",
                        leadingIcon = Icons.AutoMirrored.Filled.Logout,
                        onClick = viewModel::signOut,
                        destructive = true,
                        modifier = Modifier.focusRequester(first),
                    )
                }
                step is EmbyViewModel.Step.Choosing -> {
                    step.found.forEachIndexed { index, server ->
                        SettingsActionRow(
                            label = server.name,
                            subtitle = "Found on your network",
                            leadingIcon = Icons.Filled.Dns,
                            onClick = { viewModel.choose(server) },
                            running = ui.busy,
                            modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                        )
                    }
                    if (step.searching) SettingsInfoRow(label = "Looking on your network...", value = "")
                    SettingsActionRow(
                        label = "Sign In with Emby Connect",
                        leadingIcon = Icons.Filled.Public,
                        onClick = viewModel::startConnect,
                        running = ui.busy,
                        modifier = if (step.found.isEmpty()) Modifier.focusRequester(first) else Modifier,
                    )
                    SettingsActionRow(label = "Enter Server Address", leadingIcon = Icons.Filled.Keyboard, onClick = viewModel::typeAddress)
                    CancelRow(viewModel)
                }
                step is EmbyViewModel.Step.Address -> {
                    var address by rememberSaveable { mutableStateOf("") }
                    SettingsTextField(
                        label = "Server Address",
                        value = address,
                        onValueChange = { address = it },
                        placeholder = "http://192.168.1.20:8096",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(first),
                    )
                    SettingsActionRow(
                        label = "Connect",
                        leadingIcon = Icons.AutoMirrored.Filled.Login,
                        onClick = { viewModel.submitAddress(address) },
                        running = ui.busy,
                    )
                    CancelRow(viewModel)
                }
                step is EmbyViewModel.Step.Users -> {
                    step.users.forEachIndexed { index, user ->
                        SettingsActionRow(
                            label = user.name,
                            subtitle = if (user.hasPassword) "Password needed" else "No password",
                            leadingIcon = Icons.Filled.Person,
                            onClick = { viewModel.pick(step.server, user) },
                            running = ui.busy,
                            modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                        )
                    }
                    SettingsActionRow(label = "Another User", leadingIcon = Icons.Filled.Keyboard, onClick = { viewModel.anotherUser(step.server) })
                    CancelRow(viewModel)
                }
                step is EmbyViewModel.Step.Password -> {
                    var name by rememberSaveable(step) { mutableStateOf(step.userName.orEmpty()) }
                    // Held only while this step is on screen; never saved or logged.
                    var password by remember(step) { mutableStateOf("") }
                    if (step.userName == null) {
                        SettingsTextField(
                            label = "User Name",
                            value = name,
                            onValueChange = { name = it },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(first),
                        )
                    } else {
                        SettingsInfoRow(label = "User", value = step.userName)
                    }
                    SettingsTextField(
                        label = "Password",
                        value = password,
                        onValueChange = { password = it },
                        secure = true,
                        secureLabel = "password",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            .let { if (step.userName != null) it.focusRequester(first) else it },
                    )
                    SettingsActionRow(
                        label = "Sign In",
                        leadingIcon = Icons.AutoMirrored.Filled.Login,
                        onClick = { viewModel.signIn(step.server, name, password) },
                        running = ui.busy,
                    )
                    CancelRow(viewModel)
                }
                step is EmbyViewModel.Step.Code -> {
                    Text(
                        text = step.code,
                        fontSize = 40.sp,
                        letterSpacing = 8.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                    CancelRow(viewModel, Modifier.focusRequester(first))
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
                    CancelRow(viewModel)
                }
            }
        }

        val signedIn = setup
        if (signedIn != null && step is EmbyViewModel.Step.Idle) {
            Spacer(Modifier.height(16.dp))
            SettingsSection(header = "Emby Server") {
                SettingsInfoRow(label = signedIn.server.name, value = PlexAccess.routeLabel(viewModel.route(signedIn)))
                SettingsActionRow(label = "Reconnect", leadingIcon = Icons.Filled.Refresh, onClick = viewModel::refresh, running = ui.busy)
                SettingsActionRow(label = "Change Server", leadingIcon = Icons.Filled.Dns, onClick = viewModel::start)
            }
            if (ui.libraries.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SettingsSection(header = "Emby Libraries") {
                    ui.libraries.forEach { library ->
                        SettingsToggleRow(
                            title = library.title,
                            checked = signedIn.libraryKeys?.contains(library.key) ?: true,
                            onCheckedChange = { viewModel.toggleLibrary(library.key) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CancelRow(viewModel: EmbyViewModel, modifier: Modifier = Modifier) {
    SettingsActionRow(label = "Cancel", leadingIcon = Icons.Filled.Close, onClick = viewModel::cancel, modifier = modifier)
}
