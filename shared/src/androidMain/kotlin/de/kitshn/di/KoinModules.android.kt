package de.kitshn.di

import de.kitshn.AppDatabase
import de.kitshn.getDatabaseBuilder
import de.kitshn.getOfflineCacheDatabaseBuilder
import de.kitshn.offline.OfflineCacheDatabase
import de.kitshn.offline.buildOfflineCacheDatabase
import de.kitshn.getRoomDatabase
import de.kitshn.session.NetworkObserver
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

actual val platformModule: Module = module {
    single<AppDatabase> { getRoomDatabase(getDatabaseBuilder(androidContext())) }
    single<OfflineCacheDatabase> { buildOfflineCacheDatabase(getOfflineCacheDatabaseBuilder(androidContext())) }
    single { NetworkObserver(androidContext()) }
}
