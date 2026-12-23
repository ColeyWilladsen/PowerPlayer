package com.powerplayer.android

import android.app.Application
import com.powerplayer.android.library.MusicLibraryRepository

class PowerPlayerApplication : Application() {
    val musicLibraryRepository: MusicLibraryRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MusicLibraryRepository(this)
    }
}
