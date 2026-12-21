package com.aeriotv.android.feature.settings

import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.onFocusChanged
import com.aeriotv.android.ui.settings.settingsPaneTopEdge
import com.aeriotv.android.ui.scale.subtext
import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.pip.findActivity
import com.aeriotv.android.core.sync.DriveSyncManager
import com.aeriotv.android.core.sync.SyncCategory
import com.aeriotv.android.core.sync.SyncItemCatalog
import com.aeriotv.android.core.sync.SyncScope
import com.aeriotv.android.core.sync.SyncConfig
import com.aeriotv.android.ui.settings.settingsFormWidth
import com.aeriotv.android.ui.settings.SettingsDetailTopBar
import com.aeriotv.android.ui.settings.SettingsDialogTextButton
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsPickerRow
import com.aeriotv.android.ui.settings.SettingsPickerOption
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.SettingsSectionFooter
import com.aeriotv.android.ui.settings.dpadFocusRing
import com.aeriotv.android.ui.settings.settingsRowCard
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import com.aeriotv.android.ui.settings.SettingsRowContainer
import com.aeriotv.android.ui.settings.SettingsToggleAffordance
import com.aeriotv.android.ui.settings.rememberIsTvDevice
import com.aeriotv.android.ui.settings.settingsFootnoteStyle
import com.aeriotv.android.ui.settings.settingsRowTitleStyle
import com.aeriotv.android.ui.theme.textAccent
import kotlinx.coroutines.launch
import com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset

/**
 * Settings > Sync sub-screen. Mirrors iOS Settings > iCloud Sync layout.
 *
 * Sign-in is a two-step flow:
 *   1. Tap "Sign in with Google" → Credential Manager surfaces the
 *      account picker → we get the user's email + GoogleId token.
 *   2. We immediately call AuthorizationClient for the Drive AppData
 *      scope. If the user has previously granted, we get an access
 *      token directly. Otherwise we launch the consent IntentSender via
 *      an ActivityResultLauncher and parse the result on return.
 *
 * After step 2 succeeds Push / Pull / Clear unlock. The per-category
 * toggles live on the pushed [SyncCategoriesScreen], as Apple's do. The "missing OAuth config" red banner shows only when the
 * BuildConfig.GOOGLE_DRIVE_WEB_CLIENT_ID field is empty.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncSettingsScreen(
    onBack: () -> Unit,
    /** Pushes Sync Categories (Apple's NavigationLink). Defaulted so a host
     *  that has not wired the route yet still compiles. */
    onOpenSyncCategories: () -> Unit = {},
    viewModel: SyncSettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val masterEnabled by viewModel.masterEnabled.collectAsStateWithLifecycle(initialValue = false)
    val othersConnected by viewModel.othersConnected.collectAsStateWithLifecycle(initialValue = false)
    val accountEmail by viewModel.accountEmail.collectAsStateWithLifecycle(initialValue = "")
    val lastPush by viewModel.lastPushAt.collectAsStateWithLifecycle(initialValue = 0L)
    val lastPull by viewModel.lastPullAt.collectAsStateWithLifecycle(initialValue = 0L)
    val statusObj by viewModel.driveStatus.collectAsState()
    val driveNeedsSignIn by viewModel.driveNeedsSignIn.collectAsState()
    val clearStatus by viewModel.clearStatus.collectAsState()
    val pushStatus by viewModel.pushStatus.collectAsState()
    val pullStatus by viewModel.pullStatus.collectAsState()
    var pushConfirmOpen by remember { mutableStateOf(false) }
    var pullConfirmOpen by remember { mutableStateOf(false) }
    var clearConfirmOpen by remember { mutableStateOf(false) }
    val dsyncPushStatus by viewModel.dsyncPushStatus.collectAsState()
    val dsyncPullStatus by viewModel.dsyncPullStatus.collectAsState()
    val bothPushStatus by viewModel.bothPushStatus.collectAsState()
    var dsyncPushConfirmOpen by remember { mutableStateOf(false) }
    var dsyncPullConfirmOpen by remember { mutableStateOf(false) }
    var bothPushConfirmOpen by remember { mutableStateOf(false) }
    val configured = remember { SyncConfig.isConfigured() }
    val dsyncOn by viewModel.dispatcharrSyncEnabled.collectAsStateWithLifecycle(initialValue = false)
    val dsyncAvailable by viewModel.dispatcharrAvailable.collectAsStateWithLifecycle(initialValue = false)
    val dsyncUi by viewModel.dispatcharrUi.collectAsState()

    // One-time disclosure that server credentials sync to Drive in cleartext
    // (audit task #53). initialValue=true keeps the dialog from flashing before
    // the real flag loads; the flow settles well before the user can toggle.
    val credsSyncDisclosed by viewModel.credentialsSyncDisclosed
        .collectAsStateWithLifecycle(initialValue = true)
    var credsSyncDisclosureOpen by remember { mutableStateOf(false) }
    // Rule 4: turning on the SECOND provider while both hold differing data
    // asks which setup to keep first; Cancel leaves the switch off.
    val setupScope = rememberCoroutineScope()
    var setupAsk by remember { mutableStateOf<Pair<com.aeriotv.android.core.sync.SetupSourceCoordinator.Probe, Boolean>?>(null) }
    var setupProbing by remember { mutableStateOf(false) }
    // "Your backup needs an update": on Sync screen open with Drive sync on, once per app session.
    var backupUpdatePid by remember { mutableStateOf<String?>(null) }
    var backupUpdateBusy by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        backupUpdatePid = runCatching { viewModel.backupUpdateForSettings() }.getOrNull()
    }
    backupUpdatePid?.let { bpid ->
        com.aeriotv.android.feature.onboarding.BackupUpdateDialog(
            busy = backupUpdateBusy,
            onUpdate = {
                backupUpdateBusy = true
                setupScope.launch {
                    runCatching { viewModel.acceptBackupUpdate(bpid) }
                    backupUpdateBusy = false
                    backupUpdatePid = null
                }
            },
            onNotNow = {
                viewModel.declineBackupUpdate(bpid)
                backupUpdatePid = null
            },
        )
    }
    val enableSecond: (Boolean, () -> Unit) -> Unit = { enablingDrive, plain ->
        if (!setupProbing) {
            setupProbing = true
            setupScope.launch {
                val p = runCatching { viewModel.probeSetupSource() }.getOrNull()
                setupProbing = false
                when (p?.decision) {
                    is com.aeriotv.android.core.sync.SetupSourceChoice.Decision.Ask -> setupAsk = p to enablingDrive
                    com.aeriotv.android.core.sync.SetupSourceChoice.Decision.UseDrive ->
                        viewModel.applySetupSourceAndEnable(com.aeriotv.android.core.sync.SetupSourceChoice.Source.Drive, p.playlistId, enablingDrive)
                    com.aeriotv.android.core.sync.SetupSourceChoice.Decision.UseDispatcharr ->
                        viewModel.applySetupSourceAndEnable(com.aeriotv.android.core.sync.SetupSourceChoice.Source.Dispatcharr, p.playlistId, enablingDrive)
                    null -> plain()
                }
            }
        }
    }
    setupAsk?.let { (p, enablingDrive) ->
        com.aeriotv.android.feature.onboarding.SetupSourceDialog(
            drive = p.drive,
            dsync = p.dsync,
            onContinue = { source ->
                setupAsk = null
                viewModel.applySetupSourceAndEnable(source, p.playlistId, enablingDrive)
            },
            onCancel = { setupAsk = null },
        )
    }

    // Silently restore a persisted Drive session on open so the screen shows
    // signed-in (and Push/Pull work) without a manual re-login.
    LaunchedEffect(Unit) { viewModel.restoreSessionIfPossible() }
    // Unknown-Drive setup choice (section 10a): once Drive answers, the probe
    // decides here, or opens the prompt when both sides differ.
    LaunchedEffect(statusObj, dsyncOn, masterEnabled) {
        if (statusObj is DriveSyncManager.Status.SignedIn && dsyncOn && masterEnabled && viewModel.driveUnknownPending()) enableSecond(true) {}
    }

    // Action results are point-in-time feedback; don't let a stale "Synced 5
    // categories" line greet the next visit (PlaylistDetailScreen pattern).
    DisposableEffect(Unit) {
        onDispose { viewModel.clearActionStatuses() }
    }

    val inFlight by viewModel.signInInFlight.collectAsState()
    // When Sign-in with Google is tapped on a build without an OAuth client
    // ID baked in, surface an explanatory dialog instead of silently doing
    // nothing - the prior "disabled button + no feedback" UX had testers
    // believing the integration itself was broken.
    var notConfiguredDialogOpen by remember { mutableStateOf(false) }

    // Consent intent launcher for step 2 of sign-in. AuthorizationClient may
    // return either an access token outright or a pendingIntent we have to
    // launch; this catches the result of the latter path.
    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onConsentResult(result.data)
    }

    // The sign-in chain runs on the ViewModel so it survives this screen
    // leaving composition; this collector turns its one-shot events into
    // toasts and the consent launch.
    LaunchedEffect(viewModel) {
        viewModel.signInEvents.collect { event ->
            when (event) {
                is SyncSettingsViewModel.SignInEvent.Message ->
                    Toast.makeText(context, event.text, Toast.LENGTH_SHORT).show()
                is SyncSettingsViewModel.SignInEvent.LaunchConsent ->
                    consentLauncher.launch(IntentSenderRequest.Builder(event.intentSender).build())
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SettingsDetailTopBar(title = "Sync", onBack = onBack)

        androidx.compose.foundation.layout.Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = androidx.compose.ui.Alignment.TopCenter,
        ) {
        val signedIn = statusObj is DriveSyncManager.Status.SignedIn
        // Single coroutine-launching closure shared between the inline Sign-In
        // button below the account card and any future entry point that wants
        // to kick off the flow.
        val triggerSignIn = {
            val activity = context.findActivity()
            if (activity != null) viewModel.startSignIn(activity)
        }

        // Apple locks both directions (and Clear) while any one runs so a
        // double tap cannot stack operations on each other.
        val actionRunning =
            clearStatus is SyncSettingsViewModel.ActionStatus.Running ||
                pushStatus is SyncSettingsViewModel.ActionStatus.Running ||
                pullStatus is SyncSettingsViewModel.ActionStatus.Running
        // Apple shows one "Last synced" stamp; Android records the two
        // directions separately, so the newer of the two is the last sync.
        val lastSynced = maxOf(lastPush, lastPull)
        val tvRows = rememberIsTvDevice()

        val paneList = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyColumn(
            state = paneList,
            // fillMaxHeight bounds the LazyColumn so its inner viewport can
            // scroll past the first screen of content - without it, the column
            // sized to wrap its contents and Settings -> Sync was stuck on
            // whatever fit above the bottom edge.
            modifier = Modifier.settingsFormWidth().fillMaxHeight().settingsPaneTopEdge(paneList),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = LocalTabBarBottomInset.current,
            ),
            // Phones and tablets: the shared section spacing (Apple's rhythm).
            verticalArrangement = Arrangement.spacedBy(
                com.aeriotv.android.ui.settings.settingsSectionSpacing(com.aeriotv.android.ui.settings.SettingsCardMetrics.sectionSpacing),
            ),
        ) {
            // Touch only: Android TV opens on the GOOGLE DRIVE eyebrow, as
            // Apple TV opens on ICLOUD; its account row already says
            // "Sign in to start syncing across devices", with the sign-in
            // row right under it.
            if (!tvRows && !signedIn && !driveNeedsSignIn) {
                item { SignedOutWelcomeBanner() }
            }
            item {
                // Apple SyncSettingsView parity: ONE section holding the
                // toggle, Push, Pull, Sync Categories and Clear, each on a
                // tinted icon tile, with Drive in place of iCloud. The
                // account row stays first because Drive, unlike iCloud,
                // needs an in-app sign-in.
                // Apple TV (a22268e): small-caps eyebrows over standard rows,
                // as every other Settings page; ICLOUD there, GOOGLE DRIVE here.
                SettingsSection(
                    header = "Google Drive",
                    // Apple TV shows no footer under this card. A build with
                    // no OAuth client says so here on TV, under its rows.
                    footer = if (tvRows) {
                        if (!signedIn && !configured) DEVELOPER_CONFIG_HINT else null
                    } else {
                        "Playlists, preferences, and watch progress for movies, TV episodes, and recordings sync across all devices signed into the same Google account. Credentials are stored in your Drive app data, which only AerioTV can read."
                    },
                ) {
                    AccountRow(
                        signedIn = signedIn,
                        email = accountEmail,
                    )
                    // Google's own Sign in with Google button, right under
                    // the account it signs in (TV and touch alike). It stays
                    // a button, never a row: Google's branding rules.
                    if (!signedIn) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                // TV: drawn bare between the row cards, not on one.
                                .then(if (tvRows) Modifier.layoutId(com.aeriotv.android.ui.settings.SettingsFooterLayoutId) else Modifier)
                                .padding(
                                    horizontal = com.aeriotv.android.ui.settings.settingsRowInsetH(),
                                    vertical = if (tvRows) 2.dp else 10.dp,
                                ),
                        ) {
                            GoogleSignInButton(
                                // Stays enabled even without OAuth config so the
                                // tap explains why; a tap in flight is ignored
                                // (the button never changes color for it).
                                onClick = {
                                    if (inFlight) return@GoogleSignInButton
                                    if (!configured) {
                                        notConfiguredDialogOpen = true
                                    } else {
                                        triggerSignIn()
                                    }
                                },
                            )
                        }
                    }
                    SyncTileToggleRow(
                        icon = Icons.Filled.Cloud,
                        title = "Drive Sync",
                        subtitle = "Sync playlists, preferences, and watch progress",
                        checked = masterEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && dsyncOn) enableSecond(true) { viewModel.setMasterEnabled(true) }
                            else viewModel.setMasterEnabled(enabled)
                            // First time sync is turned on, disclose that server
                            // credentials are part of the Drive snapshot.
                            if (enabled && !credsSyncDisclosed) {
                                credsSyncDisclosureOpen = true
                            }
                        },
                    )
                    // Apple shows Push and Pull only while sync is on; Drive
                    // also needs a signed-in token to run either.
                    if (masterEnabled && signedIn) {
                        SyncTileActionRow(
                            icon = Icons.Filled.CloudSync,
                            title = "Push to Drive",
                            // Apple TV (a22268e): the stamp is the row's
                            // subtitle, never inline after the title.
                            subtitle = if (tvRows) {
                                if (lastSynced > 0L) "Last synced ${lastSyncedAgo(lastSynced)}" else null
                            } else if (lastSynced > 0L) {
                                "Send this device's data up  ·  Last synced ${lastSyncedAgo(lastSynced)}"
                            } else {
                                "Send this device's playlists, preferences and progress up"
                            },
                            running = pushStatus is SyncSettingsViewModel.ActionStatus.Running,
                            status = pushStatus,
                            onClick = {
                                if (inFlight || actionRunning) return@SyncTileActionRow
                                pushConfirmOpen = true
                            },
                        )
                        SyncTileActionRow(
                            icon = Icons.Filled.CloudDownload,
                            title = "Pull from Drive",
                            subtitle = if (tvRows) null else "Replace this device's data with the Drive copy",
                            running = pullStatus is SyncSettingsViewModel.ActionStatus.Running,
                            status = pullStatus,
                            onClick = {
                                if (inFlight || actionRunning) return@SyncTileActionRow
                                pullConfirmOpen = true
                            },
                        )
                    }
                    // Always offered on Apple, even with sync off. Drive needs
                    // a token to delete anything, so it waits for sign-in.
                    if (signedIn) {
                        SyncTileActionRow(
                            icon = Icons.Filled.Delete,
                            title = "Clear Drive Data",
                            subtitle = if (tvRows) null else "Wipe synced playlists, preferences, watch progress, and credentials from Drive",
                            destructive = true,
                            running = clearStatus is SyncSettingsViewModel.ActionStatus.Running,
                            status = clearStatus,
                            onClick = {
                                if (inFlight || actionRunning) return@SyncTileActionRow
                                clearConfirmOpen = true
                            },
                        )
                    }
                    // TV: Sign Out closes the Drive card as a standard row,
                    // tinted like Clear Drive Data.
                    if (tvRows && (signedIn || driveNeedsSignIn)) {
                        SyncTileActionRow(
                            icon = Icons.AutoMirrored.Filled.Logout,
                            title = "Sign Out",
                            subtitle = null,
                            destructive = true,
                            onClick = {
                                if (inFlight) return@SyncTileActionRow
                                viewModel.signOut()
                                Toast.makeText(context, "Signed out of Drive.", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                }
            }
            // Sign-in / sign-out lives in its own row below the card so the
            // button has breathing room instead of getting squeezed into the
            // right edge of a multi-line description row.
            // Drive rejected the token and a silent refresh failed: one line
            // under the Drive section, with the sign-in and Sign Out controls.
            if (driveNeedsSignIn) {
                item {
                    Text(
                        text = DRIVE_SIGN_IN_AGAIN,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            if (!tvRows) item {
                if (driveNeedsSignIn && !signedIn) {
                    SignOutButton(
                        busy = inFlight,
                        onClick = {
                            if (inFlight) return@SignOutButton
                            viewModel.signOut()
                            Toast.makeText(context, "Signed out of Drive.", Toast.LENGTH_SHORT).show()
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (signedIn) {
                    SignOutButton(
                        // Stays focusable while in flight (a disabled button
                        // drops focus, and Compose's fallback then lands on
                        // the Settings rail); the tap is guarded instead.
                        busy = inFlight,
                        onClick = {
                            if (inFlight) return@SignOutButton
                            viewModel.signOut()
                            Toast.makeText(context, "Signed out of Drive.", Toast.LENGTH_SHORT).show()
                        },
                    )
                } else if (!configured) {
                    // The sign-in button itself sits in the Google Drive card.
                    DeveloperConfigHint()
                }
            }
            // Dispatcharr Sync: independent of Drive Sync, both can be on
            // (owner decision 2026-10-29). Offered on a Dispatcharr Direct
            // Connect playlist, or while on so it can be turned off.
            if (dsyncAvailable || dsyncOn) {
                item {
                    SettingsSection(
                        header = "Dispatcharr Sync",
                        footer = when {
                            dsyncOn && masterEnabled -> "Dispatcharr Sync takes precedence for shared data on this server. Google Drive keeps a backup."
                            tvRows -> null
                            else -> dispatcharrSyncNote(othersConnected)
                        },
                    ) {
                        SyncTileToggleRow(
                            icon = Icons.Filled.CloudSync,
                            title = "Dispatcharr Sync",
                            subtitle = if (dsyncAvailable) "Store sync data on your Dispatcharr server under each profile"
                            else "Needs a Dispatcharr playlist",
                            checked = dsyncOn,
                            onCheckedChange = { on ->
                                if (on && masterEnabled) enableSecond(false) { viewModel.setDispatcharrSyncEnabled(true) }
                                else viewModel.setDispatcharrSyncEnabled(on)
                            },
                        )
                        if (dsyncOn) {
                            SyncTileActionRow(
                                icon = Icons.Filled.CloudSync,
                                title = "Sync Now",
                                subtitle = when {
                                    !dsyncAvailable -> "Needs a Dispatcharr playlist"
                                    dsyncUi.message != null -> dsyncUi.message
                                    dsyncUi.running -> "Syncing"
                                    dsyncUi.lastSyncAt > 0L -> "Last synced ${lastSyncedAgo(dsyncUi.lastSyncAt)}"
                                    else -> "Not synced yet"
                                },
                                running = dsyncUi.running,
                                status = SyncSettingsViewModel.ActionStatus.Idle,
                                onClick = { if (dsyncAvailable && !dsyncUi.running) viewModel.dispatcharrSyncNow() },
                            )
                        }
                        // Manual push and pull (section 10a, 2026-11-02): rows
                        // mirror the Drive ones; Push to both needs Drive on too.
                        val manualRows = com.aeriotv.android.core.sync.dsync.DsyncManual.rows(
                            dispatcharrOn = dsyncOn, dispatcharrPlaylist = dsyncAvailable,
                            driveOn = masterEnabled, driveSignedIn = signedIn,
                        )
                        val manualRunning = dsyncUi.running ||
                            dsyncPushStatus is SyncSettingsViewModel.ActionStatus.Running ||
                            dsyncPullStatus is SyncSettingsViewModel.ActionStatus.Running ||
                            bothPushStatus is SyncSettingsViewModel.ActionStatus.Running
                        if (manualRows.pushPullDispatcharr) {
                            val dLast = dsyncUi.lastSyncAt
                            SyncTileActionRow(
                                icon = Icons.Filled.CloudSync,
                                title = "Push to Dispatcharr",
                                subtitle = if (tvRows) {
                                    if (dLast > 0L) "Last synced ${lastSyncedAgo(dLast)}" else null
                                } else if (dLast > 0L) {
                                    "Send this device's data up  ·  Last synced ${lastSyncedAgo(dLast)}"
                                } else {
                                    "Send this device's data up"
                                },
                                running = dsyncPushStatus is SyncSettingsViewModel.ActionStatus.Running,
                                status = dsyncPushStatus,
                                onClick = { if (!manualRunning) dsyncPushConfirmOpen = true },
                            )
                            SyncTileActionRow(
                                icon = Icons.Filled.CloudDownload,
                                title = "Pull from Dispatcharr",
                                subtitle = if (tvRows) null else "Replace this device's data with the Dispatcharr copy",
                                running = dsyncPullStatus is SyncSettingsViewModel.ActionStatus.Running,
                                status = dsyncPullStatus,
                                onClick = { if (!manualRunning) dsyncPullConfirmOpen = true },
                            )
                        }
                        if (manualRows.pushToBoth) {
                            SyncTileActionRow(
                                icon = Icons.Filled.CloudSync,
                                title = "Push to both",
                                subtitle = if (tvRows) null else "Send this device's data to Dispatcharr and Google Drive",
                                running = bothPushStatus is SyncSettingsViewModel.ActionStatus.Running,
                                status = bothPushStatus,
                                onClick = { if (!manualRunning && !actionRunning) bothPushConfirmOpen = true },
                            )
                        }
                    }
                }
            }
            // One shared Sync Categories list for both Drive and Dispatcharr
            // Sync. Reachable with sync off, as Apple: the Delete actions
            // there work for stale-state cleanup.
            item {
                SettingsSection(header = "Sync Categories") {
                    SyncTileActionRow(
                        icon = Icons.Filled.Tune,
                        title = "Sync Categories",
                        subtitle = "Choose what syncs across your devices",
                        chevron = !tvRows,
                        onClick = onOpenSyncCategories,
                    )
                }
            }
        }
        }
    }

    if (pushConfirmOpen) {
        // Kept although Apple pushes without asking: a blank install once
        // overwrote a good Drive backup, so an Android push states what it
        // does. A push merges per item since 2026-11-10 (Logan-approved copy).
        // Apple's alert: Cancel left, Push right, neither preferred (no filled button).
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { pushConfirmOpen = false },
            title = "Push to Drive?",
            message = "This merges this device's changes into Google Drive.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Push") {
                    pushConfirmOpen = false
                    viewModel.runPushOnly()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { pushConfirmOpen = false },
            ),
        )
    }

    if (dsyncPushConfirmOpen) {
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { dsyncPushConfirmOpen = false },
            title = "Push to Dispatcharr?",
            message = "Replaces the shared data on your Dispatcharr server with this device's copy for the categories you sync. " +
                "Other devices receive it on their next sync.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Push") {
                    dsyncPushConfirmOpen = false
                    viewModel.runDispatcharrPush()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { dsyncPushConfirmOpen = false },
            ),
        )
    }

    if (dsyncPullConfirmOpen) {
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { dsyncPullConfirmOpen = false },
            title = "Pull from Dispatcharr?",
            message = "Replaces this device's shared data with the copy on your Dispatcharr server for the categories you sync.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Pull") {
                    dsyncPullConfirmOpen = false
                    viewModel.runDispatcharrPull()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { dsyncPullConfirmOpen = false },
            ),
        )
    }

    if (bothPushConfirmOpen) {
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { bothPushConfirmOpen = false },
            title = "Push to both?",
            message = "Replaces the shared data on your Dispatcharr server and in your Google Drive backup with this device's copy for the categories you sync.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Push") {
                    bothPushConfirmOpen = false
                    viewModel.runPushToBoth()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { bothPushConfirmOpen = false },
            ),
        )
    }

    if (pullConfirmOpen) {
        // Apple's "Pull from iCloud?" alert with Drive substituted. The pull
        // REPLACES this device's playlists and settings (Settings phase 3).
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { pullConfirmOpen = false },
            title = "Pull from Drive?",
            message = "This replaces this device's playlists and settings with the copy in Drive. " +
                "Playlists on this device that are not in Drive are removed. " +
                "If this device has the newest changes, push them up first.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Replace This Device", com.aeriotv.android.ui.settings.AlertRole.Destructive) {
                    pullConfirmOpen = false
                    viewModel.runPullOnly()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { pullConfirmOpen = false },
            ),
        )
    }

    if (clearConfirmOpen) {
        // Apple's "Clear iCloud Data?" alert, word for word with Drive in
        // place of iCloud. Clearing leaves sync on, exactly as Apple does.
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { clearConfirmOpen = false },
            title = "Clear Drive Data?",
            message = "Wipes synced playlists, preferences, watch progress, and credentials from Drive. " +
                "This device's data is preserved. Drive Sync stays enabled, so your local state " +
                "will replace whatever was on Drive the next time the app pushes.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Clear", com.aeriotv.android.ui.settings.AlertRole.Destructive) {
                    clearConfirmOpen = false
                    viewModel.runClearRemote()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { clearConfirmOpen = false },
            ),
        )
    }

    if (credsSyncDisclosureOpen) {
        com.aeriotv.android.ui.scale.AlertDialog(
            onDismissRequest = {
                credsSyncDisclosureOpen = false
                viewModel.markCredentialsSyncDisclosed()
            },
            title = { Text("Credentials sync to your Drive") },
            text = {
                Text(
                    "So your servers restore automatically on another device, AerioTV " +
                        "includes each server's sign-in details (username, password, and API " +
                        "key) in the Drive backup. These files live in your own Google Drive " +
                        "app data, are reachable only by AerioTV, and never appear in your " +
                        "Drive UI, but they are stored without an extra password. On this " +
                        "device the same credentials are encrypted at rest.\n\n" +
                        "You can turn this off any time with the Credentials toggle in Sync Categories.",
                )
            },
            confirmButton = {
                SettingsDialogTextButton(
                    label = "Got it",
                    onClick = {
                        credsSyncDisclosureOpen = false
                        viewModel.markCredentialsSyncDisclosed()
                    },
                )
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (notConfiguredDialogOpen) {
        com.aeriotv.android.ui.scale.AlertDialog(
            onDismissRequest = { notConfiguredDialogOpen = false },
            title = { Text("Drive Sync isn't set up yet") },
            text = {
                Text(
                    "This AerioTV build doesn't have a Google Cloud OAuth Web Client ID baked in, " +
                        "so the Sign in with Google sheet can't load.\n\n" +
                        "To enable Drive Sync on your own build, create an OAuth Web Client ID in " +
                        "Google Cloud Console, register the signing-cert SHA-1 of this APK as an " +
                        "Android Client in the same project, then add the line " +
                        "GOOGLE_DRIVE_WEB_CLIENT_ID=<your-id> to local.properties before rebuilding.",
                )
            },
            confirmButton = {
                SettingsDialogTextButton(
                    label = "Got it",
                    onClick = { notConfiguredDialogOpen = false },
                )
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Friendly intro banner shown while the user hasn't signed in. The OAuth
 * config check moved to its own [DeveloperConfigHint] beneath the button,
 * so this card stays user-facing copy regardless of build state.
 */
@Composable
private fun SignedOutWelcomeBanner() {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.10f))
            .border(0.5.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(16.dp).padding(top = 2.dp),
        )
        Spacer(Modifier.size(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Drive Sync isn't set up yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Select Sign in with Google below to connect your account. AerioTV will " +
                    "then keep your playlists, watch progress, reminders, and preferences in " +
                    "sync across every device signed into the same Google account.",
                style = MaterialTheme.typography.labelSmall.subtext(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Tiny dev-facing note that surfaces only when the OAuth client ID is
 * missing from BuildConfig. Sits below the disabled Sign-In button instead
 * of dominating the screen with a red error banner. End-user releases ship
 * with the ID baked in and never see this row.
 */
private const val DEVELOPER_CONFIG_HINT =
    "This build doesn't have a Google Cloud OAuth client configured, so " +
        "Sign in with Google is disabled. Add GOOGLE_DRIVE_WEB_CLIENT_ID to " +
        "local.properties and register the signing-cert SHA-1 in the same Cloud project."

@Composable
private fun DeveloperConfigHint() {
    Text(
        text = DEVELOPER_CONFIG_HINT,
        style = MaterialTheme.typography.labelSmall.subtext(),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.70f),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun AccountRow(signedIn: Boolean, email: String) {
    val tv = rememberIsTvDevice()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (tv) Modifier.heightIn(min = com.aeriotv.android.ui.settings.TvSettingsMetrics.paneRowMinHeight) else Modifier)
            // Apple TV: a standard row, not a focus stop (Select would do
            // nothing on it).
            .settingsRowCard(focused = false)
            .padding(horizontal = com.aeriotv.android.ui.settings.settingsRowInsetH(), vertical = if (tv) com.aeriotv.android.ui.settings.TvSettingsMetrics.paneRowPaddingV else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Apple TV's account row is a SettingsRow: the person glyph in the
        // shared tile, then the row's title and subtitle sizes.
        if (tv) {
            com.aeriotv.android.ui.settings.SettingsIconTile(
                icon = if (signedIn) androidx.compose.material.icons.Icons.Filled.AccountCircle
                else androidx.compose.material.icons.Icons.Outlined.AccountCircle,
            )
            Spacer(Modifier.size(com.aeriotv.android.ui.settings.TvSettingsMetrics.iconTileGap))
        } else Box(
            modifier = Modifier
                .size(36.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(
                    if (signedIn) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                    else MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (signedIn)
                    androidx.compose.material.icons.Icons.Filled.AccountCircle
                else
                    androidx.compose.material.icons.Icons.Outlined.AccountCircle,
                contentDescription = null,
                tint = if (signedIn) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (!tv) Spacer(Modifier.size(12.dp))
        // TV: the standard row's 2 dp between title and subtitle.
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (tv) 2.dp else 0.dp)) {
            Text(
                text = if (signedIn) "Signed in to Drive" else "Not signed in",
                style = if (tv) settingsRowTitleStyle() else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = if (tv) FontWeight.Normal else FontWeight.Medium,
            )
            Text(
                text = when {
                    signedIn && email.isNotBlank() -> email
                    signedIn -> "Account connected"
                    else -> "Sign in to start syncing across devices"
                },
                style = (if (tv) com.aeriotv.android.ui.settings.settingsRowSubtitleStyle() else MaterialTheme.typography.bodySmall).subtext(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Full-width Sign-Out CTA on touch (TV draws Sign Out as a row)
 * (same rounded-pill height and stretch). Renders below the account card
 * when signed in so the destructive action has space to breathe.
 */
@Composable
private fun SignOutButton(busy: Boolean, onClick: () -> Unit) {
    val enabled = !busy
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .border(0.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f), RoundedCornerShape(50))
            .dpadFocusRing(RoundedCornerShape(50), washTint = MaterialTheme.colorScheme.error)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "Sign Out",
            color = if (enabled) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.error.copy(alpha = 0.5f),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Google's Sign in with Google button, as its branding guidelines define it
 * (developers.google.com/identity/branding-guidelines), on every device:
 * - the dark theme exactly: fill #131314, a 1 dp #8E918F stroke inside the
 *   edge, text #E3E3E3, never recolored by AerioTV's accent;
 * - Google's full-color G, unmodified, straight on the #131314 fill;
 * - the text "Sign in with Google", medium, 14/20;
 * - the pill shape, 12 dp before the G, 10 dp after it, 12 dp after the
 *   text, 40 dp tall at its natural width (never stretched).
 * Google Sans is not bundled with Android or this app; the guidelines name no
 * fallback, and Google's own Android SignInButton draws its label in the
 * system font, so this uses the system sans-serif (Roboto) in medium.
 * On TV, focus draws AerioTV's ring around the button, outside it, and the
 * button's own colors never change; on touch a press shows the standard
 * ripple. The one Google sign-in button: Settings > Sync and the onboarding
 * Drive offer (DriveBackupOfferStepScreen) both draw this.
 */
@Composable
internal fun GoogleSignInButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tv = rememberIsTvDevice()
    var focused by remember { mutableStateOf(false) }
    val pill = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, pill) else Modifier,
            )
            // Room for the ring, always reserved so focus never moves the button.
            .padding(3.dp),
    ) {
        Row(
            modifier = Modifier
                .height(40.dp)
                .clip(pill)
                .background(GoogleButtonFill)
                .border(1.dp, GoogleButtonStroke, pill)
                .onFocusChanged { focused = it.isFocused }
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    // TV: no focus or press tint on Google's colors.
                    indication = if (tv) null else androidx.compose.material3.ripple(),
                    onClick = onClick,
                )
                .padding(start = 12.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = com.aeriotv.android.R.drawable.ic_google_g),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "Sign in with Google",
                color = GoogleButtonText,
                fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.25.sp,
                maxLines = 1,
            )
        }
    }
}

/** Google's dark-theme button colors (branding guidelines). */
private val GoogleButtonFill = Color(0xFF131314)
private val GoogleButtonStroke = Color(0xFF8E918F)
private val GoogleButtonText = Color(0xFFE3E3E3)

// Phase 61b: removed the inline GoogleGMark approximation - the button now
// renders the official four-color brand mark from res/drawable/ic_google_g.xml.


// MARK: - Apple-style tiled rows
//
// Apple's Sync rows are SettingsRow: a 32pt rounded tile in the icon color at
// 20% with the glyph in full color. The shared Android rows draw a bare
// glyph, so this page builds on SettingsRowContainer instead of changing
// every other page's rows.

@Composable
private fun SyncIconTile(icon: ImageVector, color: Color) {
    // Apple TV draws these with the shared tvOS tile (48 pt, halved).
    if (rememberIsTvDevice()) {
        com.aeriotv.android.ui.settings.SettingsIconTile(icon = icon, tint = color)
        return
    }
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(color.copy(alpha = 0.20f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SyncRowText(
    title: String,
    subtitle: String?,
    titleColor: Color,
    statusLine: String? = null,
    statusIsError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // Apple TV's SettingsRow: a regular-weight title and a bodySmall
        // subtitle (tvOS 24 / 22 pt). Touch keeps its medium title and
        // footnote subtitle.
        val tv = rememberIsTvDevice()
        Text(
            text = title,
            style = settingsRowTitleStyle(),
            color = titleColor,
            fontWeight = if (tv) FontWeight.Normal else FontWeight.Medium,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = (if (tv) com.aeriotv.android.ui.settings.settingsRowSubtitleStyle() else settingsFootnoteStyle()).subtext(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (statusLine != null) {
            Text(
                text = statusLine,
                style = settingsFootnoteStyle(),
                color = if (statusIsError) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.textAccent,
            )
        }
    }
}

@Composable
private fun SyncTileToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingsRowContainer(
        onClick = { if (enabled) onCheckedChange(!checked) },
        // Apple dims disabled category rows to 50% rather than hiding them.
        modifier = Modifier.alpha(if (enabled) 1f else 0.5f),
        pressFeedback = enabled,
    ) {
        SyncIconTile(icon, MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(syncTileGap()))
        SyncRowText(
            title = title,
            subtitle = subtitle,
            titleColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        SettingsToggleAffordance(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/**
 * Tiled action row. While [running] the click is swallowed rather than the
 * row disabled, so it stays in D-pad traversal (SettingsActionRow's rule).
 */
@Composable
private fun SyncTileActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    destructive: Boolean = false,
    running: Boolean = false,
    status: SyncSettingsViewModel.ActionStatus = SyncSettingsViewModel.ActionStatus.Idle,
    chevron: Boolean = false,
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    SettingsRowContainer(onClick = { if (!running) onClick() }, pressFeedback = !running) {
        SyncIconTile(icon, tint)
        Spacer(Modifier.width(syncTileGap()))
        SyncRowText(
            title = title,
            subtitle = subtitle,
            titleColor = if (destructive) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onBackground,
            statusLine = when (status) {
                is SyncSettingsViewModel.ActionStatus.Success -> status.message
                is SyncSettingsViewModel.ActionStatus.Failure -> status.message
                else -> null
            },
            statusIsError = status is SyncSettingsViewModel.ActionStatus.Failure,
            modifier = Modifier.weight(1f),
        )
        if (running) {
            Spacer(Modifier.width(12.dp))
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        if (chevron) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Tile-to-text gap: tvOS 14 pt (7 dp) on TV, the phone's 14 dp on touch. */
@Composable
private fun syncTileGap() =
    if (rememberIsTvDevice()) com.aeriotv.android.ui.settings.TvSettingsMetrics.iconTileGap else 14.dp

/** Apple's lastSyncedString: "just now", "5m ago", "3h ago", "2d ago". */
private fun lastSyncedAgo(millis: Long): String {
    val secs = (System.currentTimeMillis() - millis) / 1000
    return when {
        secs < 60 -> "just now"
        secs < 3600 -> "${secs / 60}m ago"
        secs < 86400 -> "${secs / 3600}h ago"
        else -> "${secs / 86400}d ago"
    }
}

// MARK: - Sync Categories copy
//
// Settings-page titles and subtitles, kept here rather than on SyncCategory
// because the onboarding chooser reads the enum's shorter copy (Apple splits
// the two the same way: subtitle vs briefSubtitle). Where Apple has the
// category its wording is used with Drive in place of iCloud; a clause that
// is false on Android is dropped instead of copied.

/** Row title on the Sync Categories page; also names a category in results. */
internal fun settingsCategoryTitle(category: SyncCategory): String = when (category) {
    SyncCategory.WatchProgress -> "Watch Progress"
    else -> category.displayName
}

private fun settingsCategorySubtitle(category: SyncCategory): String = when (category) {
    // Apple adds "and reorder positions": Android's snapshot carries no order.
    SyncCategory.Playlists -> "Server configurations, playlist URLs, and per-server toggles."
    SyncCategory.WatchProgress -> "Resume points and last-watched timestamps for movies, TV episodes, and recordings."
    SyncCategory.Reminders -> "Upcoming-program reminders you scheduled from the EPG."
    SyncCategory.Favorites -> "Favorite channels and your manual order."
    SyncCategory.Watchlist -> "Movies and TV shows you saved for later, and titles you hid."
    SyncCategory.Preferences -> "Theme, appearance mode, accent color, default tab, hidden groups, and palette overrides."
    SyncCategory.Credentials -> "Server passwords and API keys, stored in your Drive app data."
}

private fun settingsCategoryIcon(category: SyncCategory): ImageVector = when (category) {
    SyncCategory.Playlists -> Icons.Filled.Inbox
    SyncCategory.WatchProgress -> Icons.Filled.PlayCircle
    SyncCategory.Reminders -> Icons.Filled.NotificationsActive
    SyncCategory.Favorites -> Icons.Filled.Star
    SyncCategory.Watchlist -> Icons.Filled.Bookmark
    SyncCategory.Preferences -> Icons.Filled.Settings
    SyncCategory.Credentials -> Icons.Filled.Key
}

/**
 * Settings > Sync > Sync Categories. Apple SyncCategoriesSettingsView: one
 * toggle per category plus a destructive "Delete from Drive" per category.
 * Touch pairs each toggle with its Delete button (iOS); TV lists the toggles,
 * then a "Delete from Drive" section of "Delete <category>" rows (tvOS),
 * because a small inline button is a poor D-pad target.
 */
@Composable
fun SyncCategoriesScreen(
    onBack: () -> Unit,
    viewModel: SyncSettingsViewModel = hiltViewModel(),
) {
    val isTv = rememberIsTvDevice()
    val driveEnabled by viewModel.masterEnabled.collectAsStateWithLifecycle(initialValue = false)
    val dsyncOn by viewModel.dispatcharrSyncEnabled.collectAsStateWithLifecycle(initialValue = false)
    // One shared list for both providers. Dispatcharr Sync reuses these
    // toggles; Playlists and Credentials never sync through Dispatcharr, and
    // the per-category Delete is Drive only, so Drive-only rows hide only
    // while Dispatcharr Sync is the sole provider on.
    val dsync = dsyncOn && !driveEnabled
    val masterEnabled = driveEnabled || dsyncOn
    val categories = if (dsync) SyncCategory.entries.filter { it != SyncCategory.Playlists && it != SyncCategory.Credentials } else SyncCategory.entries
    val clearStatuses by viewModel.categoryClearStatus.collectAsState()
    val scopes by viewModel.syncScopes.collectAsStateWithLifecycle(initialValue = emptyMap())
    var pendingDelete by remember { mutableStateOf<SyncCategory?>(null) }

    // Delete needs a live token; restore it silently as the Sync page does.
    LaunchedEffect(Unit) { viewModel.restoreSessionIfPossible() }
    DisposableEffect(Unit) { onDispose { viewModel.clearCategoryStatuses() } }

    // Apple's footer with Drive in place of iCloud. Apple's "sent a few
    // seconds later" and "toggle states sync across your devices" are not
    // true on Android (DriveSyncWorker runs every 6 hours; the toggles are
    // per-device), so those sentences state what Android actually does.
    val footer = if (dsync) {
        "Each choice controls whether this device sends and receives that item through your Dispatcharr server: on all devices, only on devices like this one, or not at all. The choices apply to this device only."
    } else if (driveEnabled) {
        "Syncing is automatic: AerioTV syncs about every 6 hours while you are on Wi-Fi and the battery is not low. Push to Drive on the previous screen just forces that round trip immediately.\n\n" +
            "Each choice controls whether this device pushes and pulls that item: on all devices, only on devices like this one, or not at all. The choices apply to this device only. Use the Delete buttons to remove a category's cloud copy without affecting local data."
    } else {
        "Drive Sync is off. Per-category toggles take effect when you re-enable Sync at the top. The Delete buttons still work: useful for scrubbing stale Drive state before re-enabling Sync."
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SettingsDetailTopBar(title = "Sync Categories", onBack = onBack)
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.settingsFormWidth().fillMaxHeight(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = LocalTabBarBottomInset.current,
                ),
                // Phones and tablets: the shared section spacing (Apple's rhythm).
                verticalArrangement = Arrangement.spacedBy(
                    com.aeriotv.android.ui.settings.settingsSectionSpacing(com.aeriotv.android.ui.settings.SettingsCardMetrics.sectionSpacing),
                ),
            ) {
                // Every synced option is its own row (owner decision 2026-10-27).
                // Settings rows take a scope from this device's class only
                // (All devices, TVs only or Phones and tablets only, Off); a group
                // row sets its whole group and reads "Mixed" when rows differ.
                // Data rows are plain on/off toggles.
                val choices = SyncScope.choices(viewModel.syncDeviceIsTv)
                val scopeOptions = choices.map { SettingsPickerOption(it, it.title) }
                // Apple (iOS and tvOS): a settings group lists only its
                // settings, and Your Data lists every data item in catalog
                // order, so Remote Button Map (filed under Remote Control)
                // leads Your Data.
                val allDataItems = SyncItemCatalog.groups.flatMap { g -> g.items.filter { it.isData } }
                SyncItemCatalog.groups.forEach { group ->
                    val groupItems = if (group.id == "data") allDataItems else group.items.filterNot { it.isData }
                    val items = groupItems.filter { (!dsync || !it.driveOnly) && (dsyncOn || !it.dsyncOnly) }
                    if (items.isEmpty()) return@forEach
                    item(key = "sync-group-${group.id}") {
                        SettingsSection(header = group.title, titleHeader = true) {
                            val settingsItems = items.filterNot { it.isData }
                            if (settingsItems.size > 1) {
                                val values = settingsItems.map { scopes[it.id] ?: SyncScope.All }.distinct()
                                SettingsPickerRow(
                                    title = "All ${group.title} Settings",
                                    options = scopeOptions,
                                    selected = values.singleOrNull() ?: SyncScope.All,
                                    onSelect = { sc -> viewModel.setSyncScope(settingsItems.map { it.id }, sc) },
                                    pageKey = "sync-group-${group.id}",
                                    choiceSheet = true,
                                    summaryOverride = if (values.size > 1) "Mixed" else null,
                                )
                            }
                            items.forEach { syncItem ->
                                val sc = scopes[syncItem.id] ?: SyncScope.All
                                if (syncItem.isData) {
                                    SettingsToggleRow(
                                        title = syncItem.label,
                                        checked = sc != SyncScope.Off,
                                        onCheckedChange = { on -> viewModel.setSyncScope(listOf(syncItem.id), if (on) SyncScope.All else SyncScope.Off) },
                                        enabled = masterEnabled,
                                    )
                                } else {
                                    SettingsPickerRow(
                                        title = syncItem.label,
                                        options = scopeOptions,
                                        selected = sc,
                                        onSelect = { v -> viewModel.setSyncScope(listOf(syncItem.id), v) },
                                        pageKey = "sync-item-${syncItem.id}",
                                        choiceSheet = true,
                                    )
                                }
                            }
                        }
                    }
                }
                if (!dsync) {
                    item {
                        SettingsSection(header = "Delete from Drive", footer = footer, titleHeader = true) {
                            SyncCategory.entries.forEach { category ->
                                val status = clearStatuses[category]
                                SyncTileActionRow(
                                    icon = Icons.Filled.CloudOff,
                                    title = "Delete ${settingsCategoryTitle(category)}",
                                    subtitle = null,
                                    destructive = true,
                                    running = status is SyncSettingsViewModel.ActionStatus.Running,
                                    status = status ?: SyncSettingsViewModel.ActionStatus.Idle,
                                    onClick = { pendingDelete = category },
                                )
                            }
                        }
                    }
                } else {
                    // Its own item after the last group: on phones and tablets it
                    // draws a section spacing higher, at a footer's distance
                    // below that group's card.
                    item {
                        SettingsSectionFooter(
                            footer,
                            if (isTv) Modifier else Modifier.offset(y = -com.aeriotv.android.ui.settings.SettingsCardMetrics.sectionSpacing),
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { category ->
        val name = settingsCategoryTitle(category)
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { pendingDelete = null },
            title = "Remove $name from Drive?",
            message = "This will remove your $name from Drive. Other devices will keep their local copy.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Delete", com.aeriotv.android.ui.settings.AlertRole.Destructive) {
                    pendingDelete = null
                    viewModel.runClearRemoteCategory(category)
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { pendingDelete = null },
            ),
        )
    }
}

/**
 * iOS's trailing red bordered "Delete from iCloud" button under each toggle,
 * with the result line where Apple shows its toast.
 */
@Composable
private fun CategoryDeleteButton(
    status: SyncSettingsViewModel.ActionStatus?,
    onClick: () -> Unit,
) {
    val error = MaterialTheme.colorScheme.error
    val running = status is SyncSettingsViewModel.ActionStatus.Running
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        val line = when (status) {
            is SyncSettingsViewModel.ActionStatus.Success -> status.message
            is SyncSettingsViewModel.ActionStatus.Failure -> status.message
            else -> null
        }
        if (line != null) {
            Text(
                text = line,
                style = settingsFootnoteStyle(),
                color = if (status is SyncSettingsViewModel.ActionStatus.Failure) error
                else MaterialTheme.colorScheme.textAccent,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(error.copy(alpha = 0.15f))
                .dpadFocusRing(RoundedCornerShape(8.dp), washTint = error)
                .clickable { if (!running) onClick() }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = error)
            } else {
                Icon(Icons.Filled.CloudOff, contentDescription = null, tint = error, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Delete from Drive",
                style = settingsFootnoteStyle(),
                color = error,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** One-line notice under the Drive section when Drive needs the user to sign in again. */
const val DRIVE_SIGN_IN_AGAIN = "Sign in to Google Drive again"

/** What Dispatcharr Sync carries. The same words on Apple. */
internal fun dispatcharrSyncNote(othersConnected: Boolean) =
    "Each profile syncs as its own Dispatcharr user. Playlists never sync here. " +
        (if (othersConnected) "Your media server sign-ins do" else "Your Plex sign-in does") +
        ". Admins on your Dispatcharr server can view synced data."
