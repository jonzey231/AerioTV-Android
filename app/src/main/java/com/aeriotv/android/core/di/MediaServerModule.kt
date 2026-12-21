package com.aeriotv.android.core.di

import com.aeriotv.android.core.media.jellyfin.JellyfinFinder
import com.aeriotv.android.core.media.jellyfin.UdpJellyfinFinder
import com.aeriotv.android.core.media.server.KtorServerTransport
import com.aeriotv.android.core.media.server.ServerTransport
import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.plex.KtorPlexTransport
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexTransport
import com.aeriotv.android.core.media.seerr.KtorSeerrTransport
import com.aeriotv.android.core.media.seerr.SeerrTransport
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object MediaServerModule {
    @Provides
    @Singleton
    fun plexTransport(transport: KtorPlexTransport): PlexTransport = transport

    @Provides
    @Singleton
    fun serverTransport(transport: KtorServerTransport): ServerTransport = transport

    @Provides
    @Singleton
    fun embyFinder(finder: com.aeriotv.android.core.media.emby.UdpEmbyFinder): com.aeriotv.android.core.media.emby.EmbyFinder = finder

    @Provides
    @Singleton
    fun jellyfinFinder(finder: UdpJellyfinFinder): JellyfinFinder = finder

    @Provides
    @Singleton
    fun seerrTransport(transport: KtorSeerrTransport): SeerrTransport = transport

    @Provides
    fun plexEndpoints(): PlexEndpoints = PlexEndpoints(BuildConfig.PLEX_ACCOUNT_URL, BuildConfig.PLEX_RESOURCES_URL, BuildConfig.PLEX_DISCOVER_URL)
}
