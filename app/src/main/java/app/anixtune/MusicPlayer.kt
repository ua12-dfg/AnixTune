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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.innertube.models.SongItem
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalPlayer(private val context: Context) {
    private val library = MusicLibrary(context)
    private val streamResolver by lazy { MusicStreamResolver(context) }
    private val networkClient = PlaybackHttpClient(context, OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build())
    private var player: ExoPlayer? = null
    private var unrecordedSong: SongItem? = null

    var failedStream by mutableStateOf<SongItem?>(null)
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

    fun candidateStreams(id: String) = streamResolver.streams(id)

    fun open(uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.substringBeforeLast('.') ?: "Аудиофайл"
        prepare(name, "Аудиофайл с устройства", null, null) { setMediaItem(MediaItem.fromUri(uri)) }
        return name
    }

    suspend fun tryStream(song: SongItem, stream: Stream): Boolean {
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
            if (!successful && player === attempt && !playing) close()
        }
    }

    private fun prepare(
        name: String, subtitle: String, song: SongItem?, result: ((Boolean) -> Unit)?, configure: ExoPlayer.() -> Unit,
    ): ExoPlayer {
        close()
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
                close()
                failedStream = song
                error = if (song == null) "Не удалось воспроизвести аудиофайл." else "Аудиопоток прервался."
            }
        }
        try {
            active.setAudioAttributes(AudioAttributes.DEFAULT, true)
            active.setHandleAudioBecomingNoisy(true)
            active.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (player !== active) return
                    ready = state == Player.STATE_READY || state == Player.STATE_ENDED || started
                    duration = active.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                    if (state == Player.STATE_ENDED) position = 0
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
        if (playing) position = player?.currentPosition?.toInt() ?: 0
    }

    fun seek(value: Int) {
        if (duration <= 0) return
        position = value.coerceIn(0, duration)
        player?.seekTo(position.toLong())
    }

    fun toggle() {
        val active = player ?: return
        if (active.playWhenReady && active.playbackState != Player.STATE_ENDED) {
            active.pause()
        } else {
            if (active.playbackState == Player.STATE_ENDED) active.seekTo(0)
            active.play()
        }
    }

    fun close() {
        val active = player
        player = null
        active?.release()
        unrecordedSong = null
        failedStream = null
        error = null
        playing = false
        ready = false
        duration = 0
        position = 0
    }
}
