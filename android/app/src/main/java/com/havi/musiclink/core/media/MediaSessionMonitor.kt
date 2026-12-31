package com.havi.musiclink.core.media

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.model.SourceFilter
import com.havi.musiclink.core.service.MediaListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Reads the phone's player through `MediaSessionManager` (which needs our notification listener
 * to be enabled) and publishes it as [nowPlaying]. Main thread only: controller callbacks are
 * delivered on a main-looper Handler and [scope] must use the main dispatcher.
 */
internal class MediaSessionMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val settings: StateFlow<AppSettings>,
    private val notificationArt: PlayerNotificationTracker,
) {
    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private val _upNext = MutableStateFlow<UpNextTrack?>(null)

    /** The next song in the followed player's queue, when the player shares its queue. */
    val upNext: StateFlow<UpNextTrack?> = _upNext.asStateFlow()

    private val _queue = MutableStateFlow(PlayerQueue.EMPTY)

    /** The followed player's whole queue and the playing entry (the watch's Up Next). */
    val queue: StateFlow<PlayerQueue> = _queue.asStateFlow()

    private val _queueArt = MutableStateFlow<Map<Long, QueueArt>>(emptyMap())

    /** The queue entries' pictures, by queue id, when the player puts them in the queue (the Web Player's Up Next). */
    val queueArt: StateFlow<Map<Long, QueueArt>> = _queueArt.asStateFlow()

    private val _playerActions = MutableStateFlow<List<PlayerAction>>(emptyList())

    /** The player's own extra buttons (love, shuffle, repeat…), as it names them in its PlaybackState. */
    val playerActions: StateFlow<List<PlayerAction>> = _playerActions.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private val sessionManager: MediaSessionManager? = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MediaListenerService::class.java)
    private val loader = ArtworkLoader(context, log)
    private val labels = HashMap<String, String>()
    private val positionCheck = Runnable { checkPosition() }

    private var listening = false
    private val tracked = LinkedHashMap<MediaSession.Token, Tracked>()

    /** Session tokens in the system's priority order (most recently active first). */
    private var order: List<MediaSession.Token> = emptyList()
    private var selected: Tracked? = null
    private var art = ArtState(trackKey = null, startedAt = 0L)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        updateControllers(controllers.orEmpty())
    }

    /** One candidate session we listen to (every candidate, so a player starting elsewhere is noticed). */
    private inner class Tracked(val controller: MediaController) : MediaController.Callback() {
        val token: MediaSession.Token = controller.sessionToken
        val packageName: String = controller.packageName

        // Cached from callbacks: the controller getters are binder calls that unparcel a fresh
        // copy (artwork bitmap included) every time.
        var metadata: MediaMetadata? = controller.metadata
        var playbackState: PlaybackState? = controller.playbackState
        var queue: List<QueueEntry> = readQueue(controller.queue)
        var queueArt: Map<Long, QueueArt> = readQueueArt(controller.queue)

        var lastStatus: PlaybackStatus? = null
        var sampledState: PlaybackState? = null
        var sampledAt: Long = 0L

        val isActive: Boolean get() = isActiveState(playbackState?.state ?: PlaybackState.STATE_NONE)

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            this.metadata = metadata
            select()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            playbackState = state
            select()
        }

        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) {
            this.queue = readQueue(queue)
            this.queueArt = readQueueArt(queue)
            if (this === selected) rebuild()
        }

        override fun onSessionDestroyed() {
            sessionGone(this)
        }
    }

    private enum class ArtSource { NOTIFICATION, URI, METADATA } // ascending preference

    /** Artwork for one track (players often deliver it after the text, or via a URI/notification). */
    private class ArtState(val trackKey: String?, val startedAt: Long) {
        var bitmap: Bitmap? = null
        var source: ArtSource? = null
        var lastMetadataBitmap: Bitmap? = null
        var uri: String? = null
        var uriJob: Job? = null
    }

    init {
        scope.launch {
            settings.map { it.sourceFilter }.distinctUntilChanged().drop(1).collect { filter ->
                val what = if (filter == SourceFilter.APPLE_MUSIC) "Apple Music only" else "any player"
                log.i(TAG, "Following $what")
                if (listening) refresh()
            }
        }
        scope.launch {
            notificationArt.entries.collect { if (selected != null) rebuild() }
        }
    }

    /** Starts (or refreshes) session tracking. Safe to call repeatedly; needs notification access. */
    fun start() {
        val manager = sessionManager ?: return
        if (!listening) {
            try {
                manager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
                listening = true
                log.i(TAG, "Watching media sessions")
            } catch (e: SecurityException) {
                log.w(TAG, "No notification access, can't see the player")
                clear()
                return
            }
        }
        refresh()
    }

    fun stop() {
        if (listening) {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
            listening = false
        }
        clear()
    }

    fun execute(command: MediaCommand) {
        val target = selected
        if (target == null) {
            dispatchMediaKey(command)
            return
        }
        val controls = target.controller.transportControls
        when (command) {
            MediaCommand.PLAY -> controls.play()
            MediaCommand.PAUSE -> controls.pause()
            MediaCommand.TOGGLE -> {
                // The controller's live state: the published NowPlaying can lag, or be null when
                // the session has no metadata.
                val state = target.controller.playbackState?.state ?: PlaybackState.STATE_NONE
                val status = mapStatus(state, target.lastStatus)
                val playing = status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING
                if (playing) controls.pause() else controls.play()
            }
            MediaCommand.NEXT -> controls.skipToNext()
            MediaCommand.PREVIOUS -> controls.skipToPrevious()
        }
    }

    /** Jumps to one entry of the player's queue (players that don't allow it ignore the call). */
    fun skipToQueueItem(id: Long) {
        val target = selected ?: return
        target.controller.transportControls.skipToQueueItem(id)
    }

    /** Presses one of the player's own extra buttons ([playerActions]). */
    fun runPlayerAction(action: String) {
        val target = selected ?: return
        target.controller.transportControls.sendCustomAction(action, null)
    }

    fun seekTo(positionMs: Long) {
        val target = selected ?: run {
            log.w(TAG, "No player session to seek")
            return
        }
        target.controller.transportControls.seekTo(positionMs.coerceAtLeast(0))
    }

    /**
     * No session to talk to (e.g. Apple Music's session ended after a long pause): a media key
     * still reaches the last active player, so the ESP32's buttons can resume it.
     */
    private fun dispatchMediaKey(command: MediaCommand) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val keyCode = when (command) {
            MediaCommand.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaCommand.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaCommand.TOGGLE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaCommand.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaCommand.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        log.i(TAG, "No player session; sending a media key for $command")
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun refresh() {
        val manager = sessionManager ?: return
        val controllers = try {
            manager.getActiveSessions(listenerComponent)
        } catch (e: SecurityException) {
            log.w(TAG, "Notification access was revoked")
            stop()
            return
        }
        updateControllers(controllers)
    }

    private fun updateControllers(controllers: List<MediaController>) {
        val filter = settings.value.sourceFilter
        val candidates = controllers.filter {
            filter == SourceFilter.ANY_PLAYER || it.packageName == APPLE_MUSIC_PACKAGE
        }
        val tokens = candidates.map { it.sessionToken }

        val iterator = tracked.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in tokens) {
                entry.value.controller.unregisterCallback(entry.value)
                iterator.remove()
            }
        }
        for (controller in candidates) {
            if (controller.sessionToken !in tracked) {
                val session = Tracked(controller)
                controller.registerCallback(session, handler)
                tracked[session.token] = session
            }
        }
        order = tokens
        select()
    }

    private fun sessionGone(session: Tracked) {
        session.controller.unregisterCallback(session)
        tracked.remove(session.token)
        order = order - session.token
        select()
    }

    /** Picks the session to follow: keep the current one while it plays, else a playing one, else the first. */
    private fun select() {
        val ordered = order.mapNotNull { tracked[it] }
        val current = selected?.takeIf { it in ordered }
        val chosen = current?.takeIf { it.isActive }
            ?: ordered.firstOrNull { it.isActive }
            ?: current
            ?: ordered.firstOrNull()
        if (chosen !== selected) {
            selected = chosen
            log.i(TAG, if (chosen == null) "No player session" else "Following ${appLabel(chosen.packageName)}")
        }
        rebuild()
    }

    private fun rebuild() {
        handler.removeCallbacks(positionCheck)
        val session = selected
        val metadata = session?.metadata
        if (session == null || metadata == null) {
            _nowPlaying.value = null
            _upNext.value = null
            _queue.value = PlayerQueue.EMPTY
            _queueArt.value = emptyMap()
            _playerActions.value = emptyList()
            return
        }
        val title = metadata.text(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = metadata.text(
            MediaMetadata.METADATA_KEY_ARTIST,
            MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
            MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
        )
        val album = metadata.text(MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)
        if (title.isEmpty() && artist.isEmpty() && album.isEmpty()) {
            _nowPlaying.value = null
            _upNext.value = null
            _queue.value = PlayerQueue.EMPTY
            _queueArt.value = emptyMap()
            _playerActions.value = emptyList()
            return
        }

        val state = session.playbackState
        _upNext.value = UpNext.pick(session.queue, state?.activeQueueItemId ?: UpNext.NO_ID, title, artist)
        _queue.value = PlayerQueue(session.queue, state?.activeQueueItemId ?: UpNext.NO_ID)
        _queueArt.value = session.queueArt
        _playerActions.value = state?.customActions.orEmpty().map { PlayerAction(it.action, it.name?.toString().orEmpty()) }
        val status = mapStatus(state?.state ?: PlaybackState.STATE_NONE, session.lastStatus)
        session.lastStatus = status

        val positionMs: Long
        val positionUpdatedAt: Long
        if (state == null) {
            positionMs = 0
            positionUpdatedAt = 0
        } else {
            positionMs = state.position.coerceAtLeast(0)
            positionUpdatedAt = state.lastPositionUpdateTime.takeIf { it > 0 } ?: run {
                // No timestamp from the player: sample once per PlaybackState so rebuilds stay stable.
                if (session.sampledState !== state) {
                    session.sampledState = state
                    session.sampledAt = SystemClock.elapsedRealtime()
                }
                session.sampledAt
            }
        }
        val reportedSpeed = state?.playbackSpeed ?: 0f
        val speed = if (status == PlaybackStatus.PLAYING && reportedSpeed <= 0f) 1f else reportedSpeed

        val packageName = session.packageName
        _nowPlaying.value = NowPlaying(
            packageName = packageName,
            appLabel = appLabel(packageName),
            title = title,
            artist = artist,
            album = album,
            durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
            artwork = resolveArtwork(packageName, title, artist, album, metadata),
            status = status,
            positionMs = positionMs,
            positionUpdatedAt = positionUpdatedAt,
            playbackSpeed = speed,
            actions = mapActions(state?.actions ?: 0L),
        )
        if (listening && status == PlaybackStatus.PLAYING) handler.postDelayed(positionCheck, PositionDrift.CHECK_MS)
    }

    /**
     * While a song plays, re-reads the player's position once a second: some players only report
     * it on play, pause and seek, then drift. A read that disagrees with the published one by
     * [PositionDrift.RESYNC_MS] or more replaces it, so the display's lyrics stay on the music.
     */
    private fun checkPosition() {
        val session = selected ?: return
        val cached = session.playbackState
        val fresh = session.controller.playbackState
        if (cached != null && fresh != null && fresh.state == cached.state) {
            val now = SystemClock.elapsedRealtime()
            val cachedAt = cached.lastPositionUpdateTime.takeIf { it > 0 } ?: session.sampledAt
            val drift = PositionDrift.needsResync(
                cachedPositionMs = cached.position.coerceAtLeast(0),
                cachedUpdatedAt = cachedAt,
                cachedSpeed = cached.playbackSpeed.takeIf { it > 0f } ?: 1f,
                freshPositionMs = fresh.position.coerceAtLeast(0),
                freshUpdatedAt = fresh.lastPositionUpdateTime,
                freshSpeed = fresh.playbackSpeed.takeIf { it > 0f } ?: 1f,
                now = now,
            )
            if (!drift) {
                handler.postDelayed(positionCheck, PositionDrift.CHECK_MS)
                return
            }
        }
        // Drifted, or the state changed without a callback: take the fresh read.
        session.playbackState = fresh
        if (fresh?.state != cached?.state) select() else rebuild()
    }

    /** Artwork chain: metadata bitmaps → artwork URIs (async) → the player's notification large icon. */
    private fun resolveArtwork(
        packageName: String,
        title: String,
        artist: String,
        album: String,
        metadata: MediaMetadata,
    ): Bitmap? {
        val key = "$packageName\u0000$title\u0000$artist\u0000$album"
        if (art.trackKey != key) {
            art.uriJob?.cancel()
            art = ArtState(trackKey = key, startedAt = System.currentTimeMillis())
        }
        val state = art

        val raw = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (raw != null && raw !== state.lastMetadataBitmap) {
            state.lastMetadataBitmap = raw
            Bitmaps.normalize(raw)?.let { offer(state, it, ArtSource.METADATA) }
        }

        if (state.source != ArtSource.METADATA) {
            val uri = URI_KEYS.firstNotNullOfOrNull { k -> metadata.getString(k)?.takeIf { it.isNotBlank() } }
            if (uri != null && uri != state.uri) {
                state.uri = uri
                state.uriJob?.cancel()
                state.uriJob = scope.launch {
                    val loaded = loader.load(uri)
                    // Late art: only if we're still on the same track.
                    if (loaded != null && art === state && offer(state, loaded, ArtSource.URI)) rebuild()
                }
            }
        }

        if (state.source == null || state.source == ArtSource.NOTIFICATION) {
            val entry = notificationArt.entries.value[packageName]
            if (entry != null && notificationMatches(entry, title, state)) {
                offer(state, entry.largeIcon, ArtSource.NOTIFICATION)
            }
        }
        return state.bitmap
    }

    /** Adopts [candidate] unless a better source already gave art; returns true if the artwork changed. */
    private fun offer(state: ArtState, candidate: Bitmap, source: ArtSource): Boolean {
        val currentSource = state.source
        if (currentSource != null && currentSource > source) return false
        state.source = source
        val old = state.bitmap
        // Same pixels: keep the old instance so downstream identity checks see "no change".
        if (old != null && (old === candidate || old.sameAs(candidate))) return false
        state.bitmap = candidate
        return true
    }

    /**
     * A notification's large icon is only trusted for the current track if its title matches,
     * or (no title) it was posted after the track started: right after a skip the notification
     * may still show the previous song.
     */
    private fun notificationMatches(entry: PlayerNotificationTracker.Entry, title: String, state: ArtState): Boolean {
        val notificationTitle = entry.title?.trim()
        return if (!notificationTitle.isNullOrEmpty()) {
            notificationTitle.equals(title, ignoreCase = true)
        } else {
            entry.postTime >= state.startedAt
        }
    }

    private fun clear() {
        handler.removeCallbacks(positionCheck)
        for (session in tracked.values) session.controller.unregisterCallback(session)
        tracked.clear()
        order = emptyList()
        selected = null
        art.uriJob?.cancel()
        art = ArtState(trackKey = null, startedAt = 0L)
        _nowPlaying.value = null
        _upNext.value = null
        // (as rebuild() does without a session: the watch must not keep the last player's queue and buttons)
        _queue.value = PlayerQueue.EMPTY
        _queueArt.value = emptyMap()
        _playerActions.value = emptyList()
    }

    private fun appLabel(packageName: String): String = labels.getOrPut(packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(applicationInfo(pm, packageName)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            if (packageName == APPLE_MUSIC_PACKAGE) "Apple Music" else packageName
        }
    }

    private companion object {
        const val TAG = "Media"

        val URI_KEYS = listOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
            MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
        )

        /** The queue as plain entries (title, artist and album from each item's description). */
        fun readQueue(items: List<MediaSession.QueueItem>?): List<QueueEntry> = items.orEmpty().map { item ->
            val d = item.description
            val extras = d.extras
            QueueEntry(
                id = item.queueId,
                track = UpNextTrack(
                    title = d.title?.toString()?.trim().orEmpty(),
                    artist = d.subtitle?.toString()?.trim().orEmpty(),
                    album = d.description?.toString()?.trim().orEmpty(),
                    // (some players put the length in the extras; LRCLIB matches better with it)
                    durationMs = runCatching { extras?.getLong(MediaMetadata.METADATA_KEY_DURATION, 0L) }.getOrNull()?.coerceAtLeast(0) ?: 0L,
                ),
            )
        }

        /** Each queue entry's picture, when the player gives one: a bitmap, or a web address. */
        fun readQueueArt(items: List<MediaSession.QueueItem>?): Map<Long, QueueArt> = items.orEmpty().mapNotNull { item ->
            val d = item.description
            val bitmap = runCatching { d.iconBitmap }.getOrNull()?.takeIf { !it.isRecycled }
            val url = d.iconUri?.toString()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            if (bitmap == null && url == null) null else item.queueId to QueueArt(bitmap, url)
        }.toMap()

        fun MediaMetadata.text(vararg keys: String): String =
            keys.firstNotNullOfOrNull { key -> getString(key)?.trim()?.takeIf { it.isNotEmpty() } }.orEmpty()

        fun isActiveState(state: Int): Boolean = when (state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
            -> true
            else -> false
        }

        fun mapStatus(state: Int, previous: PlaybackStatus?): PlaybackStatus = when (state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            -> PlaybackStatus.PLAYING
            PlaybackState.STATE_PAUSED -> PlaybackStatus.PAUSED
            PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> PlaybackStatus.BUFFERING
            // Transitional: a skip keeps playing unless the player was paused.
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
            -> if (previous == PlaybackStatus.PAUSED) PlaybackStatus.PAUSED else PlaybackStatus.PLAYING
            else -> PlaybackStatus.STOPPED // NONE, STOPPED, ERROR
        }

        fun mapActions(actions: Long): MediaActions {
            fun has(mask: Long) = actions and mask != 0L
            return MediaActions(
                play = has(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE),
                pause = has(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE),
                next = has(PlaybackState.ACTION_SKIP_TO_NEXT),
                previous = has(PlaybackState.ACTION_SKIP_TO_PREVIOUS),
                seek = has(PlaybackState.ACTION_SEEK_TO),
            )
        }

        @Suppress("DEPRECATION")
        fun applicationInfo(pm: PackageManager, packageName: String): ApplicationInfo =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                pm.getApplicationInfo(packageName, 0)
            }
    }
}

/** A queue entry's picture from the player: a bitmap, or a web address the browser can load itself. */
internal data class QueueArt(val bitmap: Bitmap?, val url: String?)
