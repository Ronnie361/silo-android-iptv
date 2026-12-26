package org.siloserver.silo.iptv.di

import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.siloserver.silo.iptv.AndroidIptvCredentialStore
import org.siloserver.silo.iptv.IptvCredentialStore
import org.siloserver.silo.iptv.db.IptvDatabase
import org.siloserver.silo.iptv.player.IptvPlayerController
import org.siloserver.silo.iptv.repository.IptvRepository
import org.siloserver.silo.iptv.store.IptvSettingsStore
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel
import org.siloserver.silo.mpv.MpvSettingsStore

/**
 * Isolated Koin DI module for Live TV / IPTV & optional MPV player preferences.
 * Wired into both `SiloTvApplication` and `SiloApplication` via a single `// IPTV-HOOK:` line.
 */
val iptvModule = module {
    single { MpvSettingsStore(androidContext()) }
    single { IptvDatabase.create(androidContext()) }
    single<IptvCredentialStore> { AndroidIptvCredentialStore(androidContext()) }
    single { IptvSettingsStore(androidContext()) }
    single {
        IptvRepository(
            context = androidContext(),
            db = get(),
            credentialStore = get(),
            settingsStore = get(),
        )
    }
    single {
        IptvPlayerController(
            context = androidContext(),
            repository = get(),
            mpvSettingsStore = get(),
        )
    }
    viewModel { IptvGuideViewModel(repository = get()) }
}
