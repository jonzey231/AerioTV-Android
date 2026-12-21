package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsInfoRow
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsTextField
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.rememberIsTvDevice

/**
 * The Seerr block on the Media Server Integration page. Shown once any server is signed in. It signs
 * in with Plex when that is set up; with another server, or once the request server says it uses
 * another one, with that account, asking for its password each time.
 */
@Composable
fun SeerrSettingsSection(viewModel: SeerrSettingsViewModel = hiltViewModel()) {
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val notify by viewModel.notify.collectAsStateWithLifecycle()
    var address by rememberSaveable { mutableStateOf("") }
    var localAddress by rememberSaveable { mutableStateOf("") }
    val passwordKind by viewModel.passwordKind.collectAsStateWithLifecycle()
    val via = passwordKind
    // Held only while on screen; never saved or logged.
    var password by remember { mutableStateOf("") }
    val connected = setup != null
    // TV: connecting or disconnecting replaces the row that had focus; follow to its replacement.
    val isTv = rememberIsTvDevice()
    var following by remember { mutableStateOf(false) }
    val connectRow = remember { FocusRequester() }
    val disconnectRow = remember { FocusRequester() }
    LaunchedEffect(following, connected, ui.busy) {
        if (!isTv || !following) return@LaunchedEffect
        withFrameNanos {}
        runCatching { (if (connected) disconnectRow else connectRow).requestFocus() }
        if (!ui.busy) following = false
    }

    SettingsSection(
        header = "Seerr",
        footer = ui.error ?: when {
            connected -> null
            via != null -> "Find and request movies and shows. Signs in with your ${via.label} account; asks for its password once and never keeps it. At home, the home network address is tried first."
            else -> "Find and request movies and shows. Signs in with your Plex account. At home, the home network address is tried first."
        },
    ) {
        if (connected) {
            SettingsInfoRow(label = "Status", value = if (setup?.session != null) "Connected" else "Sign-in needed")
            SettingsToggleRow(
                title = "Notify Me When Ready",
                checked = notify,
                onCheckedChange = viewModel::setNotify,
                subtitle = "Says so when something you requested arrives.",
            )
            if (via != null && setup?.session == null) {
                ServerPassword(via, password) { password = it }
                SettingsActionRow(
                    label = "Sign In with ${via.label}",
                    leadingIcon = Icons.AutoMirrored.Filled.Login,
                    onClick = { viewModel.renewWithPassword(via, password).also { password = "" } },
                    running = ui.busy,
                )
            }
            SettingsActionRow(
                label = "Disconnect",
                leadingIcon = Icons.AutoMirrored.Filled.Logout,
                onClick = {
                    following = true
                    viewModel.disconnect()
                },
                destructive = true,
                modifier = Modifier.focusRequester(disconnectRow),
            )
        } else {
            SettingsTextField(
                label = "Server Address",
                value = address,
                onValueChange = { address = it },
                placeholder = "https://requests.example.com",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SettingsTextField(
                label = "Home Network Address (Optional)",
                value = localAddress,
                onValueChange = { localAddress = it },
                placeholder = "http://192.168.1.10:5055",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (via != null) ServerPassword(via, password) { password = it }
            SettingsActionRow(
                label = if (via != null) "Sign In with ${via.label}" else "Connect",
                leadingIcon = Icons.AutoMirrored.Filled.Login,
                onClick = {
                    following = true
                    if (via != null) {
                        viewModel.connectWithPassword(via, address, localAddress, password)
                        password = ""
                    } else {
                        viewModel.connect(address, localAddress)
                    }
                },
                running = ui.busy,
                modifier = Modifier.focusRequester(connectRow),
            )
        }
    }
}

@Composable
private fun ServerPassword(kind: ServerKind, value: String, onChange: (String) -> Unit) {
    SettingsTextField(
        label = "${kind.label} Password",
        value = value,
        onValueChange = onChange,
        secure = true,
        secureLabel = "password",
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
