package app.anixtune

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.morideobfuscator.youtubei.YoutubeiFailureKind
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal enum class TrackRepeat { Off, All, One }

@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalPlayer(private val context: Context) {
    private val library = MusicLibrary(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val streamResolver by lazy { MusicStreamResolver(context) }
    private val networkClient = PlaybackHttpClient(context, OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build())
    private var player: ExoPlayer? = null
    private var unrecordedSong: SongItem? = null
    private var request: Job? = null
    private var sleepTimer: Job? = null
    private var requestSequence = 0
    private var originalQueue = emptyList<SongItem>()

    var queue by mutableStateOf(emptyList<SongItem>())
        private set
    var queueIndex by mutableIntStateOf(-1)
        private set
    var resolving by mutableStateOf<String?>(null)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableStateOf(TrackRepeat.Off)
        private set
    var liked by mutableStateOf(library.likedSongs())
        private set
    var sleepMinutes by mutableIntStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var historyRevision by mutableIntStateOf(0)
        private set
    var title by mutableStateOf("")
        private set
    var source by mutableStateOf("")
        private set
    var playing by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var duration by mutableIntStateOf(0)
        private set
    var position by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val song: SongItem? get() = queue.getOrNull(queueIndex)
    val canNext: Boolean get() = queueIndex < queue.lastIndex || (queue.size > 1 && repeat == TrackRepeat.All)

    fun playNext(track: SongItem) {
        if (title.isBlank()) {
            play(track, listOf(track))
            return
        }
        val current = song?.id
        val reordered = insertAfterPlaying(queue, current, track)
        if (reordered == queue) return
        originalQueue = insertAfterPlaying(originalQueue, current, track)
        queue = reordered
        queueIndex = current?.let { id -> queue.indexOfFirst { it.id == id } } ?: -1
        if (repeat == TrackRepeat.All && canNext) player?.repeatMode = Player.REPEAT_MODE_OFF
    }

    fun play(song: SongItem, playlist: List<SongItem>) {
        MusicPlaybackService.start(context)
        originalQueue = (playlist + song).distinctBy { it.id }
        queue = if (shuffle) listOf(song) + originalQueue.filter { it.id != song.id }.shuffled() else originalQueue
        playAt(queue.indexOfFirst { it.id == song.id })
    }

    fun playAt(index: Int) {
        val selected = queue.getOrNull(index) ?: return
        val sequence = ++requestSequence
        request?.cancel()
        releasePlayback()
        queueIndex = index
        title = selected.title
        source = selected.artists.joinToString { it.name }
        resolving = selected.id
        error = null
        request = scope.launch {
            try {
                val started = withTimeoutOrNull(48_000) {
                    streamResolver.streams(selected.id).firstOrNull { stream -> tryStream(selected, stream) } != null
                } ?: false
                if (!started) error = "Не удалось запустить аудио YouTube Music."
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = when ((failure as? MusicStreamFailure)?.reason) {
                    YoutubeiFailureKind.NETWORK, YoutubeiFailureKind.TIMEOUT -> "Нет соединения с сервером аудио YouTube Music."
                    YoutubeiFailureKind.LOGIN_REQUIRED -> "YouTube Music запросил вход для этого трека."
                    YoutubeiFailureKind.NO_FORMAT, YoutubeiFailureKind.UNAVAILABLE ->
                        "YouTube Music не предоставил аудиодорожку для этого трека."
                    else -> "Не удалось запустить аудио YouTube Music."
                }
            } finally {
                if (sequence == requestSequence) resolving = null
            }
        }
    }

    fun next() {
        if (canNext) playAt(if (queueIndex == queue.lastIndex) 0 else queueIndex + 1)
    }

    fun previous() {
        when {
            position > 3_000 || queueIndex <= 0 -> seek(0)
            else -> playAt(queueIndex - 1)
        }
    }

    fun toggleShuffle() {
        val selected = song ?: return
        shuffle = !shuffle
        queue = if (shuffle) listOf(selected) + originalQueue.filter { it.id != selected.id }.shuffled() else originalQueue
        queueIndex = queue.indexOfFirst { it.id == selected.id }
    }

    fun cycleRepeat() {
        repeat = TrackRepeat.entries[(repeat.ordinal + 1) % TrackRepeat.entries.size]
        player?.repeatMode = if (repeat == TrackRepeat.One || (repeat == TrackRepeat.All && queue.size <= 1 && !canNext)) {
            Player.REPEAT_MODE_ONE
        } else Player.REPEAT_MODE_OFF
    }

    fun toggleLiked(song: SongItem) { liked = library.toggleLiked(song) }

    fun sleepAfter(minutes: Int) {
        sleepTimer?.cancel()
        sleepMinutes = minutes
        if (minutes > 0) sleepTimer = scope.launch {
            delay(minutes * 60_000L)
            sleepMinutes = 0
            pause()
        }
    }

    fun changeSpeed(value: Float) {
        speed = value
        player?.setPlaybackSpeed(value)
    }

    fun open(uri: Uri): String {
        MusicPlaybackService.start(context)
        requestSequence++
        request?.cancel()
        resolving = null
        originalQueue = emptyList()
        queue = emptyList()
        queueIndex = -1
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.substringBeforeLast('.') ?: "Аудиофайл"
        prepare(name, "Аудиофайл с устройства", null, null) { setMediaItem(MediaItem.fromUri(uri)) }
        return name
    }

    private suspend fun tryStream(song: SongItem, stream: Stream): Boolean {
        var attempt: ExoPlayer? = null
        var successful = false
        try {
            successful = withTimeoutOrNull(9_000) {
                suspendCancellableCoroutine { waiter ->
                    attempt = prepare(song.title, song.artists.joinToString { it.name }, song, {
                        if (waiter.isActive) waiter.resume(it)
                    }) {
                        val source = OkHttpDataSource.Factory(networkClient).setDefaultRequestProperties(stream.headers)
                        val item = MediaItem.Builder().setUri(stream.url).setMimeType(stream.mimeType).build()
                        setMediaSource(ProgressiveMediaSource.Factory(source).createMediaSource(item))
                    }
                }
            } ?: false
            return successful
        } finally {
            if (!successful && attempt != null && player === attempt && !playing) releasePlayback()
        }
    }

    private fun prepare(
        name: String, subtitle: String, song: SongItem?, result: ((Boolean) -> Unit)?, configure: ExoPlayer.() -> Unit,
    ): ExoPlayer {
        releasePlayback()
        error = null
        title = name
        source = subtitle
        unrecordedSong = song
        val active = ExoPlayer.Builder(context).build()
        player = active
        var started = false
        fun fail() {
            if (player !== active) return
            if (!started && result != null) {
                result(false)
            } else {
                releasePlayback()
                error = if (song == null) "Не удалось воспроизвести аудиофайл." else "Аудиопоток прервался."
            }
        }
        try {
            active.setAudioAttributes(AudioAttributes.DEFAULT, true)
            active.setPlaybackSpeed(speed)
            active.setHandleAudioBecomingNoisy(true)
            if (repeat == TrackRepeat.One || (repeat == TrackRepeat.All && queue.size <= 1 && !canNext)) {
                active.repeatMode = Player.REPEAT_MODE_ONE
            }
            active.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (player !== active) return
                    ready = state == Player.STATE_READY || state == Player.STATE_ENDED || started
                    duration = active.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                    if (state == Player.STATE_ENDED) {
                        position = duration
                        scope.launch { if (player === active) next() }
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (player !== active) return
                    playing = isPlaying
                    if (isPlaying && !started) {
                        started = true
                        unrecordedSong?.let {
                            library.recordPlayed(it)
                            unrecordedSong = null
                            historyRevision++
                        }
                        result?.invoke(true)
                    }
                }

                override fun onPlayerError(failure: PlaybackException) {
                    android.util.Log.d("AnixTune", "Audio transport: ${failure.errorCodeName}")
                    fail()
                }
            })
            active.configure()
            active.prepare()
            active.play()
        } catch (_: Exception) {
            fail()
        }
        return active
    }

    fun refresh() {
        if (playing) position = player?.currentPosition?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0
    }

    fun seek(value: Int) {
        if (duration <= 0) return
        position = value.coerceIn(0, duration)
        player?.seekTo(position.toLong())
    }

    fun toggle() {
        val active = player ?: return
        if (active.playWhenReady && active.playbackState != Player.STATE_ENDED) {
            pause()
        } else {
            resume()
        }
    }

    fun pause() {
        refresh()
        player?.pause()
    }

    fun resume() {
        val active = player ?: return
        if (active.playbackState == Player.STATE_ENDED) active.seekTo(0)
        active.play()
    }

    fun stop() {
        sleepAfter(0)
        requestSequence++
        request?.cancel()
        releasePlayback()
        title = ""
        source = ""
        error = null
        resolving = null
        queue = emptyList()
        queueIndex = -1
        originalQueue = emptyList()
    }

    private fun releasePlayback() {
        val active = player
        player = null
        active?.release()
        unrecordedSong = null
        playing = false
        ready = false
        duration = 0
        position = 0
    }
}

internal fun insertAfterPlaying(queue: List<SongItem>, currentId: String?, next: SongItem): List<SongItem> {
    if (next.id == currentId) return queue
    val other = queue.filterNot { it.id == next.id }
    val insertion = other.indexOfFirst { it.id == currentId } + 1
    return other.take(insertion) + next + other.drop(insertion)
}
