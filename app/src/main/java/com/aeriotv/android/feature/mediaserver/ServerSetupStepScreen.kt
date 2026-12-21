package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.ui.scale.subtext
import com.aeriotv.android.ui.settings.dpadFocusRing
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.ui.settings.SettingsTextField
import com.aeriotv.android.ui.settings.rememberIsTvDevice

/**
 * Setup, after Add Profiles and before Home: "Movies and TV from your own servers". A sign-in to
 * one server (Plex's code comes with a QR code on TV), then the request server is looked for on the
 * home network. The finished screen offers the servers not signed in to yet, so all can be set up here.
 * Skip for Now is always there. Calls [onDone] at once when the step does not apply.
 */
@Composable
fun ServerSetupStepScreen(
    playlistId: String,
    childOnly: Boolean,
    onDone: () -> Unit,
    plexVm: MediaServerViewModel = hiltViewModel(),
    vm: ServerSetupViewModel = hiltViewModel(),
    embyVm: EmbyViewModel = hiltViewModel(),
    jellyfinVm: JellyfinViewModel = hiltViewModel(),
) {
    val embyUi by embyVm.ui.collectAsStateWithLifecycle()
    val embySetup by embyVm.setup.collectAsStateWithLifecycle()
    val jellyfinUi by jellyfinVm.ui.collectAsStateWithLifecycle()
    val jellyfinSetup by jellyfinVm.setup.collectAsStateWithLifecycle()
    val opening by vm.opening.collectAsStateWithLifecycle()
    val setup by plexVm.setup.collectAsStateWithLifecycle()
    val ui by plexVm.ui.collectAsStateWithLifecycle()
    val find by vm.find.collectAsStateWithLifecycle()
    val findError by vm.error.collectAsStateWithLifecycle()
    val perProfile by vm.perProfile.collectAsStateWithLifecycle()
    val passwordKind by vm.passwordKind.collectAsStateWithLifecycle()
    val isTv = rememberIsTvDevice()
    var finished by remember { mutableStateOf(false) }
    val done = { if (!finished) { finished = true; plexVm.cancelSignIn(); onDone() } }

    LaunchedEffect(playlistId) { vm.open(playlistId, childOnly) }
    val open = opening
    LaunchedEffect(open?.kind) { if (open?.kind == ServerStepKind.Hidden) done() }
    DisposableEffect(Unit) {
        onDispose {
            plexVm.cancelSignIn()
            embyVm.cancel()
            jellyfinVm.cancel()
        }
    }

    val server = setup?.server
    val signedIn = server != null || embySetup != null || jellyfinSetup != null
    LaunchedEffect(server?.id, embySetup?.server?.id, jellyfinSetup?.server?.id) { if (signedIn) vm.findRequests(playlistId) }

    val primary = remember { FocusRequester() }
    val stage = when {
        open == null || open.kind == ServerStepKind.Hidden -> null
        ui.code != null -> "code"
        ui.servers.isNotEmpty() -> "servers"
        embyUi.step !is EmbyViewModel.Step.Idle -> "emby"
        jellyfinUi.step !is JellyfinViewModel.Step.Idle -> "jellyfin"
        signedIn -> "done"
        else -> "intro"
    }
    val passwordFocus = remember { FocusRequester() }
    LaunchedEffect(stage, find, passwordKind) {
        if (stage == null) return@LaunchedEffect
        withFrameNanos {}
        // On a TV the remote starts where something has to be typed; a phone's keyboard stays down.
        val typeFirst = isTv && stage == "done" && find is RequestFind.Found && passwordKind != null
        runCatching { (if (typeFirst) passwordFocus else primary).requestFocus() }
    }

    if (open == null || stage == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }

    val vp = com.aeriotv.android.ui.adaptive.rememberViewport()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = vp.gutter, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = if (isTv) 900.dp else 560.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (stage) {
                "intro" -> {
                    val finish = open.kind == ServerStepKind.Finish
                    Title(if (finish) ServerSetupCopy.FINISH_TITLE else ServerSetupCopy.TITLE)
                    Body(if (finish) ServerSetupCopy.finishBody(open.sharedServerName) else ServerSetupCopy.BODY)
                    ui.error?.let { Body(it, error = true) }
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(ServerSetupCopy.SIGN_IN, primary, busy = ui.busy) { if (!ui.busy) plexVm.signIn() }
                    if (!finish) {
                        SecondaryButton(ServerSetupCopy.SIGN_IN_EMBY) { embyVm.start() }
                        SecondaryButton(ServerSetupCopy.SIGN_IN_JELLYFIN) { jellyfinVm.start() }
                    }
                    SecondaryButton(ServerSetupCopy.SKIP) { done() }
                }
                "emby" -> {
                    // The same Emby sign-in as Settings: found servers, an address, or an Emby Connect code.
                    EmbySettingsSection(embyVm)
                    SecondaryButton(ServerSetupCopy.SKIP) { done() }
                }
                "jellyfin" -> {
                    JellyfinSettingsSection(jellyfinVm)
                    SecondaryButton(ServerSetupCopy.SKIP) { done() }
                }
                "code" -> {
                    Title(ServerSetupCopy.SIGN_IN)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(ui.code.orEmpty(), fontSize = 44.sp, letterSpacing = 8.sp, fontWeight = FontWeight.SemiBold)
                            Body(ServerSetupCopy.CODE_HINT)
                        }
                        if (isTv) PlexLinkQr()
                    }
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(ServerSetupCopy.CANCEL, primary) { plexVm.cancelSignIn() }
                    SecondaryButton(ServerSetupCopy.SKIP) { done() }
                }
                "servers" -> {
                    Title(ServerSetupCopy.CHOOSE_SERVER)
                    ui.servers.forEachIndexed { index, choice ->
                        OutlinedButton(
                            onClick = { plexVm.pick(choice) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                                .then(if (index == 0) Modifier.focusRequester(primary) else Modifier)
                                .dpadFocusRing(RoundedCornerShape(50)),
                        ) { Text(choice.name + if (choice.owned) "" else "  (shared with you)") }
                    }
                    SecondaryButton(ServerSetupCopy.SKIP) { done() }
                }
                else -> {
                    Title(ServerSetupCopy.DONE_TITLE)
                    server?.let { Body("Plex: ${it.name}") }
                    embySetup?.let { Body("Emby: ${it.server.name}") }
                    jellyfinSetup?.let { Body("Jellyfin: ${it.server.name}") }
                    ui.error?.let { Body(it, error = true) }
                    MoreServers(
                        listOfNotNull(
                            MoreServer(ServerKind.PLEX, busy = ui.busy) { plexVm.signIn() }.takeIf { server == null },
                            MoreServer(ServerKind.EMBY) { embyVm.start() }.takeIf { embySetup == null },
                            MoreServer(ServerKind.JELLYFIN) { jellyfinVm.start() }.takeIf { jellyfinSetup == null },
                        ),
                        sideBySide = isTv,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(ServerSetupCopy.REQUESTS, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    RequestsPart(find, findError, isTv, passwordKind, primary, passwordFocus, onConnect = vm::connect)
                    if (open.asksAboutAccounts) {
                        Spacer(Modifier.height(4.dp))
                        Text(ServerSetupCopy.accountsQuestion(others = embySetup != null || jellyfinSetup != null), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ChoiceButton(ServerSetupCopy.SAME, selected = !perProfile) { vm.setPerProfile(false) }
                            ChoiceButton(ServerSetupCopy.EACH_OWN, selected = perProfile) { vm.setPerProfile(true) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val doneFocus = if (find is RequestFind.Found) Modifier else Modifier.focusRequester(primary)
                    Button(
                        onClick = done,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).then(doneFocus).dpadFocusRing(RoundedCornerShape(50)),
                    ) { Text(ServerSetupCopy.DONE, style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

/** A server that can still be signed in to; [busy] while its sign-in is getting ready. */
private class MoreServer(val kind: ServerKind, val busy: Boolean = false, val signIn: () -> Unit)

/** A button for each of [servers]: side by side on a TV, where height is short, else stacked. */
@Composable
private fun MoreServers(servers: List<MoreServer>, sideBySide: Boolean) {
    if (servers.isEmpty()) return
    val button: @Composable (MoreServer, Modifier) -> Unit = { server, modifier ->
        SecondaryButton(ServerSetupCopy.signInAlso(server.kind.label), modifier) { if (!server.busy) server.signIn() }
    }
    if (sideBySide) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { servers.forEach { button(it, Modifier.weight(1f)) } }
    } else {
        servers.forEach { button(it, Modifier) }
    }
}

@Composable
private fun RequestsPart(
    find: RequestFind,
    error: String?,
    isTv: Boolean,
    /** The server whose password signing in takes; null with Plex, which needs none. */
    via: ServerKind?,
    primary: FocusRequester,
    passwordFocus: FocusRequester,
    onConnect: (address: String, password: String) -> Unit,
) {
    // Held only while on screen; never saved or logged.
    var password by remember(via) { mutableStateOf("") }
    // Kept while a sign-in is tried, so a mistyped password does not cost the address too.
    var address by rememberSaveable { mutableStateOf("") }
    val passwordField: @Composable () -> Unit = {
        if (via != null) {
            Body(ServerSetupCopy.passwordNote(via.label))
            SettingsTextField(
                label = ServerSetupCopy.password(via.label),
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.focusRequester(passwordFocus),
                secure = true,
                secureLabel = "password",
            )
        }
    }
    when (find) {
        RequestFind.Idle, RequestFind.Looking -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Body(ServerSetupCopy.LOOKING)
            }
        }
        is RequestFind.Found -> {
            Body(ServerSetupCopy.found(find.url))
            passwordField()
            PrimaryButton(ServerSetupCopy.USE_IT, primary) { onConnect(find.url, password) }
        }
        RequestFind.Connected -> Body(ServerSetupCopy.connected((via ?: ServerKind.PLEX).label))
        RequestFind.NotFound -> {
            if (isTv) {
                Body(ServerSetupCopy.NOT_FOUND_TV)
            } else {
                Body(ServerSetupCopy.NOT_FOUND_PHONE)
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(ServerSetupCopy.ADDRESS) },
                    placeholder = { Text("http://192.168.1.10:5055") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                passwordField()
                OutlinedButton(
                    onClick = { if (address.isNotBlank()) onConnect(address, password) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).dpadFocusRing(RoundedCornerShape(50)),
                ) { Text(ServerSetupCopy.CONNECT) }
            }
        }
    }
    error?.let { Body(it, error = true) }
}

/** Opens plex.tv/link on a phone; the code stays on the TV to type there. */
@Composable
private fun PlexLinkQr() {
    val bitmap = remember { com.aeriotv.android.core.tv.qrCodeBitmap("https://plex.tv/link") }
    if (bitmap != null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Image(bitmap.asImageBitmap(), contentDescription = "QR code for plex.tv/link", modifier = Modifier.size(160.dp))
            Text(
                ServerSetupCopy.QR_HINT,
                style = MaterialTheme.typography.bodySmall.subtext(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 200.dp),
            )
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleLarge,
    fontWeight = FontWeight.SemiBold,
    color = MaterialTheme.colorScheme.onBackground,
    textAlign = TextAlign.Center,
)

@Composable
private fun Body(text: String, error: Boolean = false) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium.subtext(),
    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
)

@Composable
private fun PrimaryButton(label: String, focus: FocusRequester, busy: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).focusRequester(focus).dpadFocusRing(RoundedCornerShape(50)),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
        else Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SecondaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 54.dp).dpadFocusRing(RoundedCornerShape(50)),
    ) { Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
}

@Composable
private fun ChoiceButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    if (selected) {
        Button(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).dpadFocusRing(shape)) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).dpadFocusRing(shape)) { Text(label) }
    }
}
