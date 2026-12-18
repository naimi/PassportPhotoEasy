package com.example.passportphoto

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** For image processing. */
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class DefaultDispatcher

/** For reading and writing files. */
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class IoDispatcher

/** Which implementation the app uses for each interface. */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppModule {
    @Binds abstract fun images(impl: AndroidImageRepository): ImageRepository
    @Binds abstract fun settings(impl: PrefsSettingsRepository): SettingsRepository
    @Binds abstract fun processor(impl: MlKitPhotoProcessor): PhotoProcessor

    companion object {
        @Provides @DefaultDispatcher fun defaultDispatcher(): CoroutineDispatcher = Dispatchers.Default
        @Provides @IoDispatcher fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO
    }
}
