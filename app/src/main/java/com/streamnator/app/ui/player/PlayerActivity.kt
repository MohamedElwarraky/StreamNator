package com.streamnator.app.ui.player

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnator.app.R
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.data.repository.ChannelRepository
import com.streamnator.app.download.Downloads
import com.streamnator.app.history.History
import com.streamnator.app.parental.ParentalPrompt
import com.streamnator.app.sync.Sync
import com.streamnator.app.ui.main.EntryAdapter
import com.streamnator.app.ui.main.Kind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerActivity : AppCompatActivity(), PlayerGestures.Listener {

    private var player: ExoPlayer? = null
    private var playlistId = -1L
    private var items = emptyList<PlayerQueue.Item>()
    private var index = 0
    private var live = true
    private var autoNext = false
    private var seeking = false
    private var playingDownload = false
    private var started = false // The current item has actually played
    private var drawerOpen = false
    private var resumeDialog: AlertDialog? = null

    private lateinit var controls: View
    private lateinit var drawer: View
    private lateinit var drawerList: RecyclerView
    private lateinit var titleView: TextView
    private lateinit var messageView: TextView
    private lateinit var playButton: TextView
    private lateinit var favoriteButton: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var timeView: TextView
    private lateinit var offlineBadge: View
    private lateinit var hintView: TextView
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var swipeFrom = 0f
    private var swipeSeekFrom = -1L
    private var swipeSeekTo = -1L
    private var skipped = 0L
    private val hideHint = Runnable { hintView.visibility = View.GONE; skipped = 0 }
    private val drawerAdapter = EntryAdapter { closeDrawer(); choose(it) }

    private val channels by lazy {
        with((application as StreamNatorApp).database) {
            ChannelRepository(channelDao(), favoriteDao(), recentlyWatchedDao())
        }
    }
    private val hideControls = Runnable { setControlsVisible(false) }
    private val updateProgress = object : Runnable {
        override fun run() {
            showProgress()
            controls.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readRequest()
        if (savedInstanceState != null) index = savedInstanceState.getInt("index", index)
        val selected = items.getOrNull(index)
        if (selected == null) {
            finish()
            return
        }
        val app = application as StreamNatorApp
        val active = app.prefs.getActivePlaylistId()
        if (active > 0) app.parental.activate(active)
        val session = app.parental
        val kind = if (live) Kind.LIVE else if (autoNext) Kind.SERIES else Kind.MOVIE
        if (session.itemRequiresPin(playlistId, kind, selected)) {
            ParentalPrompt.unlock(this) { allowed ->
                if (allowed) initializePlayer(savedInstanceState) else finish()
            }
        } else initializePlayer(savedInstanceState)
    }

    private fun initializePlayer(savedInstanceState: Bundle?) {
        val session = (application as StreamNatorApp).parental
        val kind = if (live) Kind.LIVE else if (autoNext) Kind.SERIES else Kind.MOVIE
        val selected = index
        val allowed = items.withIndex().filter { !session.itemRequiresPin(playlistId, kind, it.value) }
        val position = allowed.indexOfFirst { it.index == selected }
        if (position < 0) {
            finish()
            return
        }
        items = allowed.map { it.value }
        index = position
        PlayerQueue.set(items, index, live, autoNext, PlayerQueue.resume)
        setContentView(R.layout.activity_player)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        bindViews()
        session.changed.observe(this) {
            if (session.locked && items.any { item -> session.itemRequiresPin(playlistId, kind, item) }) {
                finish()
            }
        }

        val playerView = findViewById<PlayerView>(R.id.player_view)
        lifecycleScope.launch {
            val playlist = (application as StreamNatorApp).database.playlistDao().getById(playlistId)
            lifecycle.withStarted {
                createPlayer(playerView, playlist?.userAgent ?: "StreamNator/1.0")
                when {
                    savedInstanceState != null -> play(index)
                    PlayerQueue.resume -> play(index)
                    else -> choose(index)
                }
            }
        }
        val television = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
            Configuration.UI_MODE_TYPE_TELEVISION
        onBackPressedDispatcher.addCallback(this) {
            when {
                drawerOpen -> closeDrawer()
                // On TV, Back first hides the controls so Left and Right skip again
                television && controls.visibility == View.VISIBLE && player?.playerError == null ->
                    setControlsVisible(false)
                else -> finish()
            }
        }
        lifecycleScope.launch {
            while (true) {
                delay(HISTORY_MS)
                if (player?.isPlaying == true) saveHistory()
            }
        }
    }

    /** Other screens pass a single channel as extras; the main screen passes a queue. */
    private fun readRequest() {
        playlistId = intent.getLongExtra("playlist_id", -1)
        val url = intent.getStringExtra("channel_url")
        if (url == null) {
            items = PlayerQueue.items
            index = PlayerQueue.index
            live = PlayerQueue.live
            autoNext = PlayerQueue.autoNext
        } else {
            val name = intent.getStringExtra("channel_name").orEmpty()
            items = listOf(PlayerQueue.Item(name, "", null, url, intent.getLongExtra("channel_id", -1)))
        }
        if (items.isEmpty()) finish() // The process was restarted and the queue is gone
    }

    private fun bindViews() {
        controls = findViewById(R.id.player_controls)
        drawer = findViewById(R.id.player_drawer)
        drawerList = findViewById(R.id.player_list)
        titleView = findViewById(R.id.player_title)
        messageView = findViewById(R.id.player_message)
        playButton = findViewById(R.id.btn_play_pause)
        favoriteButton = findViewById(R.id.btn_fav)
        seekBar = findViewById(R.id.player_seek)
        timeView = findViewById(R.id.player_time)

        offlineBadge = findViewById(R.id.player_offline)
        hintView = findViewById(R.id.player_hint)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_playback_options).setOnClickListener { showPlaybackOptions() }
        findViewById<View>(R.id.player_touch).apply {
            setOnClickListener {
                if (drawerOpen) closeDrawer() else setControlsVisible(controls.visibility != View.VISIBLE)
            }
            setOnTouchListener(PlayerGestures(this@PlayerActivity, this@PlayerActivity))
        }
        playButton.setOnClickListener { togglePlay() }
        favoriteButton.setOnClickListener { toggleFavorite() }
        bindButton(R.id.btn_previous, items.size > 1) { choose(index - 1) }
        bindButton(R.id.btn_next, items.size > 1) { choose(index + 1) }
        bindButton(R.id.btn_rewind, !live) { seekBy(-SKIP_MS) }
        bindButton(R.id.btn_forward, !live) { seekBy(SKIP_MS) }
        bindButton(R.id.btn_list, items.size > 1) { openDrawer() }
        findViewById<View>(R.id.player_progress).visibility = if (live) View.GONE else View.VISIBLE

        seekBar.max = SEEK_STEPS
        seekBar.keyProgressIncrement = SEEK_STEPS / 100
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && !seeking) seekTo(progress) // Remote control keys
            }
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) { seeking = false; seekTo(bar.progress) }
        })

        drawerList.layoutManager = LinearLayoutManager(this)
        drawerList.itemAnimator = null
        drawerList.adapter = drawerAdapter
        drawerAdapter.submit(items.map { EntryAdapter.Entry(it.title, it.subtitle, it.image) })
    }

    private fun bindButton(id: Int, visible: Boolean, action: () -> Unit) {
        findViewById<View>(id).apply {
            visibility = if (visible) View.VISIBLE else View.GONE
            setOnClickListener { action() }
        }
    }

    private fun showPlaybackOptions() {
        controls.removeCallbacks(hideControls)
        val options = arrayOf(
            getString(R.string.audio_tracks), getString(R.string.subtitle_tracks),
            getString(R.string.playback_speed)
        )
        AlertDialog.Builder(this).setTitle(R.string.playback_options)
            .setItems(options) { _, selected ->
                when (selected) {
                    0 -> showTracks(C.TRACK_TYPE_AUDIO, R.string.audio_tracks)
                    1 -> showTracks(C.TRACK_TYPE_TEXT, R.string.subtitle_tracks)
                    2 -> showSpeed()
                }
            }
            .setOnCancelListener { setControlsVisible(true) }
            .show()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun showTracks(type: Int, title: Int) {
        val current = player
        if (current == null || current.currentTracks.groups.none { it.type == type && it.isSupported }) {
            Toast.makeText(this, R.string.tracks_unavailable, Toast.LENGTH_SHORT).show()
            setControlsVisible(true)
            return
        }
        TrackSelectionDialogBuilder(this, getString(title), current, type).build().apply {
            setOnDismissListener { setControlsVisible(true) }
            show()
        }
    }

    private fun showSpeed() {
        val current = player ?: run { setControlsVisible(true); return }
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val labels = arrayOf("0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×")
        val selected = speeds.indexOfFirst { it == current.playbackParameters.speed }
        AlertDialog.Builder(this).setTitle(R.string.playback_speed)
            .setSingleChoiceItems(labels, selected) { dialog, choice ->
                current.setPlaybackSpeed(speeds[choice])
                dialog.dismiss()
            }
            .setOnDismissListener { setControlsVisible(true) }
            .show()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun createPlayer(playerView: PlayerView, userAgent: String) {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
        val newPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, httpFactory)))
            .build()
        newPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playButton.text = if (isPlaying) "❚❚" else "▶"
                playerView.keepScreenOn = isPlaying
                if (isPlaying) started = true else saveHistory()
            }

            override fun onPlaybackStateChanged(state: Int) {
                messageView.text = if (state == Player.STATE_BUFFERING) getString(R.string.loading) else ""
                if (state == Player.STATE_ENDED) {
                    if (autoNext && index < items.lastIndex) play(index + 1) else setControlsVisible(true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (playingDownload) { // Missing or damaged file: continue from the internet
                    playingDownload = false
                    offlineBadge.visibility = View.GONE
                    showHint("Downloaded file failed, playing online")
                    newPlayer.setMediaItem(MediaItem.fromUri(items[index].url), newPlayer.currentPosition)
                    newPlayer.prepare()
                    return
                }
                messageView.text = getString(R.string.playback_failed)
                setControlsVisible(true)
            }
        })
        player = newPlayer
        playerView.player = newPlayer
    }

    private fun resumeAt(target: Int): Long =
        if (live || items.isEmpty()) 0 else History.resumePosition(items[Math.floorMod(target, items.size)].url)

    /** Asks where to start when the video was partly watched. Automatic next episodes do not ask. */
    private fun choose(target: Int) {
        val current = player ?: return
        val position = resumeAt(target)
        if (position == 0L) {
            play(target, 0)
            return
        }
        val item = items[Math.floorMod(target, items.size)]
        val wasPlaying = current.playWhenReady
        current.pause()
        resumeDialog?.dismiss()
        resumeDialog = AlertDialog.Builder(this)
            .setTitle(item.title)
            .setMessage(History.progressText(item.url))
            .setPositiveButton(R.string.continue_watching) { _, _ -> play(target, position) }
            .setNegativeButton(R.string.start_over) { _, _ -> play(target, 0) }
            .setOnCancelListener {
                if (current.mediaItemCount == 0) finish() else if (wasPlaying) current.play()
            }
            .show()
        resumeDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun play(target: Int, position: Long = resumeAt(target)) {
        val current = player ?: return
        if (items.isEmpty()) return
        saveHistory()
        started = false
        index = Math.floorMod(target, items.size)
        val item = items[index]
        titleView.text = listOf(item.title, item.subtitle).filter { it.isNotEmpty() }.joinToString("  •  ")
        drawerAdapter.selected = index
        messageView.text = ""
        if (item.url.isNotEmpty()) {
            // Only movies are matched by title: episode titles are often just "Episode 1"
            val download = if (live) null else Downloads.find(item.url, item.title.takeIf { !autoNext })
            playingDownload = download != null
            offlineBadge.visibility = if (playingDownload) View.VISIBLE else View.GONE
            val start = if (live) C.TIME_UNSET else position
            current.setMediaItem(MediaItem.fromUri(download ?: Uri.parse(item.url)), start)
            current.prepare()
            current.playWhenReady = true
        }
        favoriteButton.visibility = if (item.channelId > 0) View.VISIBLE else View.GONE
        if (item.channelId > 0) lifecycleScope.launch {
            if (target != PlayerQueue.index) channels.addToRecentlyWatched(item.channelId, playlistId)
            showFavorite(item.channelId)
        }
        setControlsVisible(true)
    }

    private fun saveHistory() {
        val current = player ?: return
        val item = items.getOrNull(index) ?: return
        if (!started) return
        val kind = if (live) Kind.LIVE else if (autoNext) Kind.SERIES else Kind.MOVIE
        val duration = if (live || current.duration == C.TIME_UNSET) 0 else current.duration
        History.record(item, kind, playlistId, if (live) 0 else current.currentPosition, duration)
    }

    private suspend fun showFavorite(channelId: Long) {
        val favorite = channels.isFavorite(channelId, playlistId)
        favoriteButton.text = if (favorite) "★" else "☆"
    }

    private fun toggleFavorite() {
        val channelId = items.getOrNull(index)?.channelId ?: return
        lifecycleScope.launch {
            channels.toggleFavorite(channelId, playlistId)
            showFavorite(channelId)
        }
    }

    private fun togglePlay() {
        val current = player ?: return
        when {
            current.isPlaying -> current.pause()
            current.playbackState == Player.STATE_IDLE -> { current.prepare(); current.play() } // Retry
            else -> current.play()
        }
    }

    private fun seekBy(amount: Long) {
        val current = player ?: return
        val end = current.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        current.seekTo((current.currentPosition + amount).coerceIn(0, end))
        showProgress()
    }

    private fun seekTo(progress: Int) {
        val current = player ?: return
        if (current.duration != C.TIME_UNSET) current.seekTo(current.duration * progress / SEEK_STEPS)
    }

    private fun showProgress() {
        val current = player ?: return
        val duration = current.duration
        if (live || seeking || duration == C.TIME_UNSET || duration <= 0) return
        seekBar.progress = (current.currentPosition * SEEK_STEPS / duration).toInt()
        timeView.text = getString(R.string.time_format, clock(current.currentPosition), clock(duration))
    }

    private fun clock(ms: Long): String {
        val seconds = ms / 1000
        return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun setControlsVisible(visible: Boolean) {
        controls.removeCallbacks(hideControls)
        controls.removeCallbacks(updateProgress)
        controls.animate().cancel()
        if (visible) {
            val wasHidden = controls.visibility != View.VISIBLE
            controls.visibility = View.VISIBLE
            controls.animate().alpha(1f).setDuration(150).withEndAction(null).start()
            if (wasHidden || currentFocus == null) playButton.requestFocus()
            controls.post(updateProgress)
            controls.postDelayed(hideControls, HIDE_MS)
        } else if (seeking) {
            controls.postDelayed(hideControls, HIDE_MS)
        } else {
            controls.animate().alpha(0f).setDuration(200)
                .withEndAction { controls.visibility = View.INVISIBLE }.start()
        }
    }

    private fun openDrawer() {
        drawerOpen = true
        setControlsVisible(false)
        drawer.visibility = View.VISIBLE
        drawer.post {
            drawer.translationX = drawer.width.toFloat()
            drawer.animate().translationX(0f).setDuration(200).withEndAction(null).start()
        }
        (drawerList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
        drawerList.post {
            (drawerList.findViewHolderForAdapterPosition(index)?.itemView ?: drawerList).requestFocus()
        }
    }

    private fun closeDrawer() {
        drawerOpen = false
        drawer.animate().translationX(drawer.width.toFloat()).setDuration(180)
            .withEndAction { drawer.visibility = View.INVISIBLE }.start()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val code = event.keyCode
            val first = event.repeatCount == 0 // Held keys repeat; only skipping should
            when (code) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (first) choose(index + 1)
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (first) choose(index - 1)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                    if (first) { togglePlay(); setControlsVisible(true) }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { player?.play(); setControlsVisible(true); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { player?.pause(); setControlsVisible(true); return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { finish(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> { skip(SKIP_MS); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> { skip(-SKIP_MS); return true }
            }
            if (!drawerOpen && code in REMOTE_KEYS) {
                val visible = controls.visibility == View.VISIBLE
                val sideways = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                if (!live && sideways && (!visible || seekBar.isFocused)) {
                    skip(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -SKIP_MS else SKIP_MS)
                    return true
                }
                if (!visible) {
                    if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                        if (first) togglePlay()
                    }
                    setControlsVisible(true)
                    return true
                }
                setControlsVisible(true) // Restarts the hide timer
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Skips without opening hidden controls, so the next Left or Right press skips again. */
    private fun skip(amount: Long) {
        if (live) return
        seekBy(amount)
        if (controls.visibility == View.VISIBLE) {
            setControlsVisible(true)
        } else {
            skipped += amount
            showHint("${signed(skipped)}  •  ${position(player?.currentPosition ?: 0)}")
        }
    }

    private fun showHint(text: String) {
        hintView.text = text
        hintView.visibility = View.VISIBLE
        hintView.removeCallbacks(hideHint)
        hintView.postDelayed(hideHint, HINT_MS)
    }

    private fun signed(ms: Long) = (if (ms < 0) "-" else "+") + clock(abs(ms))

    private fun position(ms: Long): String {
        val duration = player?.duration ?: C.TIME_UNSET
        return if (duration == C.TIME_UNSET) clock(ms) else getString(R.string.time_format, clock(ms), clock(duration))
    }

    override fun onSwipeStart(swipe: PlayerGestures.Swipe) {
        when (swipe) {
            PlayerGestures.Swipe.SEEK -> {
                val current = player
                swipeSeekFrom = if (live || current == null || current.duration == C.TIME_UNSET) -1
                else current.currentPosition
                swipeSeekTo = -1
            }
            PlayerGestures.Swipe.VOLUME -> swipeFrom = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                .toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            PlayerGestures.Swipe.BRIGHTNESS -> {
                val own = window.attributes.screenBrightness
                swipeFrom = if (own >= 0) own
                else Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
            }
        }
    }

    override fun onSwipe(swipe: PlayerGestures.Swipe, amount: Float) {
        if (drawerOpen) return
        val level = (swipeFrom + amount).coerceIn(0f, 1f)
        when (swipe) {
            PlayerGestures.Swipe.SEEK -> {
                val duration = player?.duration ?: return
                if (swipeSeekFrom < 0 || duration == C.TIME_UNSET) return
                swipeSeekTo = (swipeSeekFrom + (amount * SWIPE_SEEK_MS).toLong()).coerceIn(0, duration)
                skipped = 0
                showHint("${signed(swipeSeekTo - swipeSeekFrom)}  •  ${position(swipeSeekTo)}")
            }
            PlayerGestures.Swipe.VOLUME -> {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).roundToInt(), 0)
                showHint("Volume: ${(level * 100).roundToInt()}%")
            }
            PlayerGestures.Swipe.BRIGHTNESS -> {
                window.attributes = window.attributes.apply { screenBrightness = level.coerceAtLeast(0.01f) }
                showHint("Brightness: ${(level * 100).roundToInt()}%")
            }
        }
    }

    override fun onSwipeEnd(swipe: PlayerGestures.Swipe, cancelled: Boolean) {
        if (swipe == PlayerGestures.Swipe.SEEK && !cancelled && swipeSeekTo >= 0) {
            player?.seekTo(swipeSeekTo)
            showProgress()
        }
        swipeSeekTo = -1
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("index", index)
    }

    override fun onStop() { super.onStop(); saveHistory(); player?.pause(); Sync.request() }

    override fun onDestroy() {
        resumeDialog?.dismiss()
        if (::controls.isInitialized) {
            controls.removeCallbacks(hideControls)
            controls.removeCallbacks(updateProgress)
        }
        if (::hintView.isInitialized) hintView.removeCallbacks(hideHint)
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private const val HIDE_MS = 4000L
        private const val HISTORY_MS = 10_000L
        private const val SKIP_MS = 10_000L
        private const val SWIPE_SEEK_MS = 120_000L // A swipe across the whole screen
        private const val HINT_MS = 1200L
        private const val SEEK_STEPS = 1000
        private val REMOTE_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT
        )

        /** Plays the current [PlayerQueue]. */
        fun start(context: Context, playlistId: Long) {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("playlist_id", playlistId))
        }
    }
}

