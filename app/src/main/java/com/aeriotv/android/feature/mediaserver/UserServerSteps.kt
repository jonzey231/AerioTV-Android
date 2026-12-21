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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.media.plex.PlexAccess
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsInfoRow
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsTextField
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.rememberIsTvDevice

private const val SIGNED_IN = "in"
private const val SIGNED_OUT = "out"

/*
 * The rows of Settings > Media Server Integration that every server with users of its own shares
 * (Emby, Jellyfin), so they look and move alike. What only one of them has stays in its section.
 */

/**
 * The first row of the step on screen. On TV every change of [step], and signing in or out here,
 * puts the remote there, as the row it was on has gone. Opening the page leaves the remote where it
 * was, also when the stored sign-in is read only after the page shows. What it was on is saved, so
 * scrolling the section off the screen and back does not count as a change.
 */
@Composable
internal fun rememberStepFocus(step: Any, idle: Boolean, signedIn: Boolean): FocusRequester {
    val isTv = rememberIsTvDevice()
    val first = remember { FocusRequester() }
    var acted by rememberSaveable { mutableStateOf(false) }
    var last by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(step, signedIn) {
        val now = if (!idle) step.toString() else if (signedIn) SIGNED_IN else SIGNED_OUT
        if (!idle || (last == SIGNED_IN && !signedIn)) acted = true
        val changed = now != last
        last = now
        if (!isTv || !acted || !changed) return@LaunchedEffect
        withFrameNanos {}
        runCatching { first.requestFocus() }
    }
    return first
}

@Composable
internal fun FoundServerRows(
    found: List<UserServer>,
    searching: Boolean,
    busy: Boolean,
    first: FocusRequester,
    onChoose: (UserServer) -> Unit,
) {
    found.forEachIndexed { index, server ->
        SettingsActionRow(
            label = server.name,
            subtitle = "Found on your network",
            leadingIcon = Icons.Filled.Dns,
            onClick = { onChoose(server) },
            running = busy,
            modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
        )
    }
    if (searching) SettingsInfoRow(label = "Looking on your network...", value = "")
}

@Composable
internal fun ServerAddressRows(busy: Boolean, first: FocusRequester, onConnect: (String) -> Unit, onCancel: () -> Unit) {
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
        onClick = { onConnect(address) },
        running = busy,
    )
    CancelRow(onCancel)
}

@Composable
internal fun ServerUserRows(
    users: List<ServerUser>,
    busy: Boolean,
    first: FocusRequester,
    onPick: (ServerUser) -> Unit,
    onAnother: () -> Unit,
    onCancel: () -> Unit,
) {
    users.forEachIndexed { index, user ->
        SettingsActionRow(
            label = user.name,
            subtitle = if (user.hasPassword) "Password needed" else "No password",
            leadingIcon = Icons.Filled.Person,
            onClick = { onPick(user) },
            running = busy,
            modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
        )
    }
    SettingsActionRow(label = "Another User", leadingIcon = Icons.Filled.Keyboard, onClick = onAnother)
    CancelRow(onCancel)
}

/** [step] is what is asked for: a new one starts empty. A null [userName] asks for the name too. */
@Composable
internal fun ServerPasswordRows(
    step: Any,
    userName: String?,
    busy: Boolean,
    first: FocusRequester,
    onSignIn: (name: String, password: String) -> Unit,
    onCancel: () -> Unit,
) {
    var name by rememberSaveable(step) { mutableStateOf(userName.orEmpty()) }
    // Held only while this step is on screen; never saved or logged.
    var password by remember(step) { mutableStateOf("") }
    if (userName == null) {
        SettingsTextField(
            label = "User Name",
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(first),
        )
    } else {
        SettingsInfoRow(label = "User", value = userName)
    }
    SettingsTextField(
        label = "Password",
        value = password,
        onValueChange = { password = it },
        secure = true,
        secureLabel = "password",
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            .let { if (userName != null) it.focusRequester(first) else it },
    )
    SettingsActionRow(
        label = "Sign In",
        leadingIcon = Icons.AutoMirrored.Filled.Login,
        onClick = { onSignIn(name, password) },
        running = busy,
    )
    CancelRow(onCancel)
}

/** The code to enter on another device, large enough to read from the couch. */
@Composable
internal fun SignInCode(code: String) {
    Text(
        text = code,
        fontSize = 40.sp,
        letterSpacing = 8.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
internal fun CancelRow(onCancel: () -> Unit, modifier: Modifier = Modifier) {
    SettingsActionRow(label = "Cancel", leadingIcon = Icons.Filled.Close, onClick = onCancel, modifier = modifier)
}

@Composable
internal fun SignedInRows(userName: String, first: FocusRequester, onSignOut: () -> Unit) {
    SettingsInfoRow(label = "Signed in as", value = userName)
    SettingsActionRow(
        label = "Sign Out",
        leadingIcon = Icons.AutoMirrored.Filled.Logout,
        onClick = onSignOut,
        destructive = true,
        modifier = Modifier.focusRequester(first),
    )
}

/** Below a sign-in: the server, how it is reached, and which libraries to show. */
@Composable
internal fun SignedInServerSections(
    kind: ServerKind,
    setup: UserServerSetup,
    route: ServerRoute,
    libraries: List<ServerLibrary>,
    busy: Boolean,
    onReconnect: () -> Unit,
    onChange: () -> Unit,
    onToggleLibrary: (String) -> Unit,
) {
    Column {
        Spacer(Modifier.height(16.dp))
        SettingsSection(header = "${kind.label} Server") {
            SettingsInfoRow(label = setup.server.name, value = PlexAccess.routeLabel(route))
            SettingsActionRow(label = "Reconnect", leadingIcon = Icons.Filled.Refresh, onClick = onReconnect, running = busy)
            SettingsActionRow(label = "Change Server", leadingIcon = Icons.Filled.Dns, onClick = onChange)
        }
        if (libraries.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            SettingsSection(header = "${kind.label} Libraries") {
                libraries.forEach { library ->
                    SettingsToggleRow(
                        title = library.title,
                        checked = setup.libraryKeys?.contains(library.key) ?: true,
                        onCheckedChange = { onToggleLibrary(library.key) },
                    )
                }
            }
        }
    }
}
