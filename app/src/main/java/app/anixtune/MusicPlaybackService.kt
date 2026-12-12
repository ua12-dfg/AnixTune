package app.anixtune

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MusicPlaybackService : Service() {
    companion object {
        private const val CHANNEL = "music_playback"
        private const val NOTICE = 104
        private const val TOGGLE = "app.anixtune.MUSIC_TOGGLE"
        private const val NEXT = "app.anixtune.MUSIC_NEXT"
        private const val STOP = "app.anixtune.MUSIC_STOP"
        private var music: LocalPlayer? = null

        internal fun playback(context: Context): LocalPlayer =
            music ?: LocalPlayer(context.applicationContext).also { music = it }

        internal fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MusicPlaybackService::class.java)) }
                .onFailure { android.util.Log.w("AnixTune", "Music notification service could not start", it) }
        }
    }

    private val player by lazy { playback(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Воспроизведение музыки", NotificationManager.IMPORTANCE_LOW),
        )
        session = MediaSession(this, "AnixTune").apply {
            setSessionActivity(PendingIntent.getActivity(this@MusicPlaybackService, 0,
                Intent(this@MusicPlaybackService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE))
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = player.resume()
                override fun onPause() = player.pause()
                override fun onSkipToNext() = player.next()
                override fun onSkipToPrevious() = player.previous()
                override fun onSeekTo(pos: Long) {
                    player.seek(pos.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
                    publish()
                }
                override fun onStop() { stopSelf() }
            })
            isActive = true
        }
        scope.launch {
            snapshotFlow {
                listOf(player.title, player.source, player.ready, player.playing, player.resolving,
                    player.error, player.duration, player.canNext, player.queueIndex, player.speed)
            }.collect {
                publish()
            }
        }
        scope.launch {
            snapshotFlow { player.playing }.collectLatest { playing ->
                if (!playing) return@collectLatest
                while (true) {
                    player.refresh()
                    delay(300)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTICE, notification())
        when (intent?.action) {
            TOGGLE -> player.toggle()
            NEXT -> player.next()
            STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun publish() {
        val state = when {
            player.resolving != null -> PlaybackState.STATE_BUFFERING
            player.playing -> PlaybackState.STATE_PLAYING
            player.ready -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_NONE
        }
        var actions = PlaybackState.ACTION_STOP
        if (player.ready) actions = actions or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (player.canNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, player.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, player.source)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, player.duration.toLong()).build())
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(state, player.position.toLong(), if (state == PlaybackState.STATE_PLAYING) player.speed else 0f)
            .build())
        getSystemService(NotificationManager::class.java).notify(NOTICE, notification())
    }

    private fun notification(): Notification {
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_anixtune)
            .setContentTitle(player.title.ifBlank { "AnixTune" })
            .setContentText(player.source).setContentIntent(session.controller.sessionActivity)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true)
        val media = Notification.MediaStyle().setMediaSession(session.sessionToken)
        if (player.ready) {
            builder.addAction(action(
                if (player.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (player.playing) "Пауза" else "Воспроизвести", TOGGLE,
            ))
            media.setShowActionsInCompactView(0)
        }
        if (player.canNext) builder.addAction(action(android.R.drawable.ic_media_next, "Следующий", NEXT))
        builder.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", STOP))
        return builder.setStyle(media).build()
    }

    private fun action(icon: Int, title: String, action: String) = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(this, icon), title, PendingIntent.getService(
            this, 0, Intent(this, MusicPlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        ),
    ).build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        session.release()
        player.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
