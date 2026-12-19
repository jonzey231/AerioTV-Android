// RecommendedSettingsScreen.kt
//
// Settings > Recommended Settings. Lists the suggestions DeviceRecommendations
// makes for this device, each with a checkbox (all ticked), the current and
// recommended values and the reason, then Apply Selected. Nothing changes
// until the user applies.

package com.aeriotv.android.feature.settings.recommend

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.preferences.AppPreferences
import com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset
import com.aeriotv.android.ui.scale.subtext
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsDetailTopBar
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsSubPageHost
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.rememberIsTvDevice
import com.aeriotv.android.ui.settings.settingsFormWidth
import com.aeriotv.android.ui.settings.settingsPaneTopEdge
import com.aeriotv.android.ui.settings.settingsRowValueStyle
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RecommendedSettingsUiState(
    val loading: Boolean = true,
    val recommendations: List<SettingRecommendation> = emptyList(),
    /** Ids the user has unticked. */
    val unchecked: Set<String> = emptySet(),
    /** Titles applied by the last Apply Selected, for the confirmation line. */
    val lastApplied: List<String> = emptyList(),
)

@HiltViewModel
class RecommendedSettingsViewModel @Inject constructor(
    private val prefs: AppPreferences,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(RecommendedSettingsUiState())
    val state: StateFlow<RecommendedSettingsUiState> = _state.asStateFlow()

    init {
        refresh(keepApplied = false)
    }

    fun refresh(keepApplied: Boolean = false) {
        viewModelScope.launch {
            val recs = withContext(Dispatchers.Default) {
                val isTv = (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
                    Configuration.UI_MODE_TYPE_TELEVISION
                DeviceRecommendations.recommend(DeviceProfileReader.read(context, isTv), currentSettings())
            }
            _state.update {
                it.copy(
                    loading = false,
                    recommendations = recs,
                    unchecked = emptySet(),
                    lastApplied = if (keepApplied) it.lastApplied else emptyList(),
                )
            }
        }
    }

    fun setChecked(id: String, checked: Boolean) {
        _state.update { it.copy(unchecked = if (checked) it.unchecked - id else it.unchecked + id) }
    }

    fun applySelected() {
        val s = _state.value
        val picked = s.recommendations.filter { it.id !in s.unchecked }
        if (picked.isEmpty()) return
        viewModelScope.launch {
            picked.forEach { apply(it.change) }
            _state.update { it.copy(lastApplied = picked.map { r -> r.title }) }
            // Re-check: what was applied drops off the list.
            refresh(keepApplied = true)
        }
    }

    private suspend fun currentSettings() = DeviceLocalSettings(
        matchFrameRateMode = prefs.matchFrameRateMode.first(),
        startupRefreshRate = prefs.startupRefreshRate.first(),
        audioPassthrough = prefs.audioPassthroughEnabled.first(),
        streamBufferSize = prefs.streamBufferSize.first(),
        networkTimeoutSecs = prefs.networkTimeoutSecs.first(),
        maxRetries = prefs.maxRetries.first(),
    )

    private suspend fun apply(change: RecommendedChange) = when (change) {
        is RecommendedChange.MatchFrameRate -> prefs.setMatchFrameRateMode(change.mode)
        is RecommendedChange.StartupRefreshRate -> prefs.setStartupRefreshRate(change.value)
        is RecommendedChange.AudioPassthrough -> prefs.setAudioPassthroughEnabled(change.enabled)
        is RecommendedChange.StreamBufferSize -> prefs.setStreamBufferSize(change.id)
        is RecommendedChange.NetworkTimeout -> prefs.setNetworkTimeoutSecs(change.seconds)
        is RecommendedChange.MaxRetries -> prefs.setMaxRetries(change.count)
    }
}

/** "Current → Recommended" plus where the setting lives. */
internal fun SettingRecommendation.summaryLine(): String =
    "$currentLabel \u2192 $recommendedLabel  \u00B7  $location"

@Composable
fun RecommendedSettingsScreen(
    onBack: () -> Unit,
    viewModel: RecommendedSettingsViewModel = hiltViewModel(),
) {
    val isTv = rememberIsTvDevice()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val deviceWord = if (isTv) "TV" else "device"

    SettingsSubPageHost {
        Column(modifier = Modifier.fillMaxSize()) {
            SettingsDetailTopBar(title = "Recommended Settings", onBack = onBack)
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
                    verticalArrangement = Arrangement.spacedBy(
                        com.aeriotv.android.ui.settings.settingsSectionSpacing(
                            com.aeriotv.android.ui.settings.SettingsCardMetrics.sectionSpacing,
                        ),
                    ),
                ) {
                    item("intro") {
                        Text(
                            text = "Suggestions for settings that stay on this $deviceWord, based on its display, " +
                                "audio output, memory and network. Nothing changes until you apply.",
                            style = settingsRowValueStyle().subtext(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    if (state.lastApplied.isNotEmpty()) item("applied") {
                        Text(
                            text = "Applied: ${state.lastApplied.joinToString()}.",
                            style = settingsRowValueStyle(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    when {
                        state.loading -> Unit
                        state.recommendations.isEmpty() -> item("empty") {
                            Text(
                                text = "This $deviceWord already uses the recommended settings.",
                                style = settingsRowValueStyle(),
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            )
                        }
                        else -> {
                            item("list") {
                                SettingsSection(
                                    header = "Suggestions",
                                    footer = "Checks run when you open this page. Audio checks depend on your " +
                                        "receiver or soundbar being on.",
                                ) {
                                    state.recommendations.forEach { rec ->
                                        SettingsToggleRow(
                                            title = rec.title,
                                            subtitle = rec.summaryLine() + "\n" + rec.reason,
                                            checked = rec.id !in state.unchecked,
                                            onCheckedChange = { viewModel.setChecked(rec.id, it) },
                                        )
                                    }
                                }
                            }
                            item("apply") {
                                val count = state.recommendations.count { it.id !in state.unchecked }
                                SettingsSection(header = "") {
                                    SettingsActionRow(
                                        label = if (count == 1) "Apply 1 Change" else "Apply $count Changes",
                                        leadingIcon = Icons.Filled.AutoFixHigh,
                                        onClick = viewModel::applySelected,
                                        enabled = count > 0,
                                    )
                                }
                            }
                        }
                    }
                    if (!state.loading) item("recheck") {
                        SettingsSection(header = "") {
                            SettingsActionRow(
                                label = "Check Again",
                                leadingIcon = Icons.Filled.Refresh,
                                onClick = { viewModel.refresh(keepApplied = false) },
                            )
                        }
                    }
                }
            }
        }
    }
}
