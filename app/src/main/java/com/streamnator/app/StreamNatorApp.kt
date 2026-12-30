package com.streamnator.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.streamnator.app.data.db.AppDatabase
import com.streamnator.app.data.db.PlaylistEntity
import com.streamnator.app.data.prefs.PreferencesHelper
import com.streamnator.app.data.repository.PlaylistRepository
import com.streamnator.app.download.Downloads
import com.streamnator.app.history.History
import com.streamnator.app.parental.ParentalSession
import com.streamnator.app.sync.Sync
import com.streamnator.app.ui.epg.GuideReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

class StreamNatorApp : Application(), ImageLoaderFactory {
    lateinit var database: AppDatabase
    lateinit var prefs: PreferencesHelper
    lateinit var parental: ParentalSession

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        prefs = PreferencesHelper(this)
        parental = ParentalSession(this)
        Downloads.init(this)
        History.init(this)
        Sync.init(this)
        GuideReminders.init(this)

        // Seed default playlist only once
        CoroutineScope(Dispatchers.IO).launch {
            seedDefaultPlaylist()
        }
    }

    /** Artwork usually comes from a single host, which OkHttp limits to 5 requests by default. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = 12 }).build()
        }
        .respectCacheHeaders(false)
        .build()

    private suspend fun seedDefaultPlaylist() {
        if (BuildConfig.DEFAULT_XTREAM_HOST.isBlank()) return // Not configured

        // A flag rather than a row count, so existing installs also get the playlist
        val seedPrefs = getSharedPreferences("default_playlist", MODE_PRIVATE)
        if (seedPrefs.getBoolean("xtream_seeded", false)) return

        val repo = PlaylistRepository(database)
        val defaultPlaylist = PlaylistEntity(
            name = BuildConfig.DEFAULT_XTREAM_NAME,
            type = "xtream",
            xtreamHost = BuildConfig.DEFAULT_XTREAM_HOST,
            xtreamUser = BuildConfig.DEFAULT_XTREAM_USER,
            xtreamPass = BuildConfig.DEFAULT_XTREAM_PASS,
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36",
            autoRefresh = false
        )
        val id = repo.insertPlaylist(defaultPlaylist)
        prefs.setActivePlaylistId(id)
        seedPrefs.edit().putBoolean("xtream_seeded", true).apply()

        try {
            repo.refreshPlaylist(defaultPlaylist.copy(id = id))
        } catch (_: Exception) { }
    }
}