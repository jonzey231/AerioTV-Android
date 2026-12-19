// SettingsSearchScreen.kt
//
// Settings > Search. A field at the top, results below; picking a result
// opens the page that setting lives on. On a phone it is pushed from the
// search row at the top of the Settings root; on a tablet and Android TV it
// is the first entry in the sidebar / rail.

package com.aeriotv.android.feature.settings.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.feature.settings.SettingsRoute
import com.aeriotv.android.feature.settings.allowedFor
import com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset
import com.aeriotv.android.ui.scale.subtext
import com.aeriotv.android.ui.settings.SettingsCard
import com.aeriotv.android.ui.settings.SettingsDetailTopBar
import com.aeriotv.android.ui.settings.SettingsNavRow
import com.aeriotv.android.ui.settings.SettingsTextField
import com.aeriotv.android.ui.settings.rememberIsTvDevice
import com.aeriotv.android.ui.settings.settingsFormWidth
import com.aeriotv.android.ui.settings.settingsPaneTopEdge
import com.aeriotv.android.ui.settings.settingsRowValueStyle

@Composable
fun SettingsSearchScreen(
    onBack: () -> Unit,
    onOpen: (SettingsRoute) -> Unit,
    /** Which pages this device shows (updater channel, form factor). */
    pageVisible: (SettingsRoute) -> Boolean = { true },
    /** Phone: the field takes focus and raises the keyboard on open. */
    autoFocus: Boolean = false,
) {
    val isTv = rememberIsTvDevice()
    val role by com.aeriotv.android.core.profiles.ProfileRoles.active.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(query, isTv, role) {
        SettingsSearchIndex.search(query, isTv, visible = { it.allowedFor(role) && pageVisible(it) })
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val fieldFocus = remember { FocusRequester() }
    if (autoFocus && !isTv) {
        LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SettingsDetailTopBar(title = "Search Settings", onBack = onBack)
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val list = rememberLazyListState()
            LazyColumn(
                state = list,
                modifier = Modifier.settingsFormWidth().fillMaxSize().settingsPaneTopEdge(list),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = LocalTabBarBottomInset.current,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item("field") {
                    SettingsTextField(
                        label = "Search",
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "Try \u201Cbuffer\u201D, \u201Crefresh rate\u201D or \u201Ctheme\u201D",
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.focusRequester(fieldFocus),
                    )
                }
                when {
                    query.isBlank() -> item("hint") {
                        Text(
                            text = "Search every setting by name or by what it does.",
                            style = settingsRowValueStyle().subtext(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    results.isEmpty() -> item("none") {
                        Text(
                            text = "No settings match \u201C${query.trim()}\u201D.",
                            style = settingsRowValueStyle(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                    else -> item("results") {
                        SettingsCard {
                            results.forEach { entry ->
                                SettingsNavRow(
                                    title = entry.title,
                                    subtitle = entry.location,
                                    icon = Icons.Filled.Search,
                                    onClick = {
                                        keyboard?.hide()
                                        onOpen(entry.target)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
