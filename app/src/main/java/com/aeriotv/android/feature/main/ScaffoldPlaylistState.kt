package com.aeriotv.android.feature.main

import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import com.aeriotv.android.core.data.EPGProgramme
import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.feature.playlist.PlaylistViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The part of the playlist state the app shell reads in composition: the
 * channel list, the active playlist row and the two loading flags.
 *
 * Why (review 2026-12-22): the shell collected the whole
 * [PlaylistViewModel.UiState], so every change to it (a guide batch landing,
 * a group change, a search key, a refresh status) recomposed the shell and
 * offered everything under it for recomposition, on the same main thread a
 * D-pad press in the guide needs. The shell now collects this, which changes
 * only when one of its own fields does.
 *
 * Equality is by identity for the channel list: the view model publishes a
 * new list when the channels change, and comparing 7,800 channels element by
 * element on every state change is the cost this class exists to avoid.
 */
internal class ScaffoldPlaylistState(
    val channels: List<M3UChannel>,
    val playlist: PlaylistEntity?,
    val isLoading: Boolean,
    val isEpgLoading: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        other is ScaffoldPlaylistState &&
            channels === other.channels &&
            isLoading == other.isLoading &&
            isEpgLoading == other.isEpgLoading &&
            playlist == other.playlist

    override fun hashCode(): Int =
        (System.identityHashCode(channels) * 31 + playlist.hashCode()) * 4 +
            (if (isLoading) 2 else 0) + (if (isEpgLoading) 1 else 0)

    companion object {
        fun of(state: PlaylistViewModel.UiState) =
            ScaffoldPlaylistState(state.channels, state.playlist, state.isLoading, state.isEpgLoading)

        /** [source] narrowed to the shell's fields; silent while none of them changes. */
        fun flow(source: Flow<PlaylistViewModel.UiState>): Flow<ScaffoldPlaylistState> =
            source.map { of(it) }.distinctUntilChanged()
    }
}

/**
 * The guide's programs for the shell, compared by identity: a new catalog
 * arrives with every guide batch at launch, and the shell reads it only when
 * something asks what is on now (a dock card, the companion notification).
 */
internal class ScaffoldGuideRef(val epgByChannel: Map<String, List<EPGProgramme>>) {
    override fun equals(other: Any?): Boolean = other is ScaffoldGuideRef && epgByChannel === other.epgByChannel
    override fun hashCode(): Int = System.identityHashCode(epgByChannel)

    companion object {
        fun of(state: PlaylistViewModel.UiState) = ScaffoldGuideRef(state.epgByChannel)

        fun flow(source: Flow<PlaylistViewModel.UiState>): Flow<ScaffoldGuideRef> =
            source.map { of(it) }.distinctUntilChanged()
    }
}

/**
 * What the shell calls `state`: the same field names as
 * [PlaylistViewModel.UiState], each read from the narrow state behind it at
 * the moment of use. A read in composition subscribes the reader to that one
 * source, so a guide batch reaches only a reader of [epgByChannel].
 */
@Stable
internal class ScaffoldPlaylistView(
    private val core: State<ScaffoldPlaylistState>,
    private val guide: State<ScaffoldGuideRef>,
) {
    val channels: List<M3UChannel> get() = core.value.channels
    val playlist: PlaylistEntity? get() = core.value.playlist
    val isLoading: Boolean get() = core.value.isLoading
    val isEpgLoading: Boolean get() = core.value.isEpgLoading
    val epgByChannel: Map<String, List<EPGProgramme>> get() = guide.value.epgByChannel
}
