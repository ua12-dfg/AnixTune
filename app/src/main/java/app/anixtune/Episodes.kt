package app.anixtune

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceResponse
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

private data class EmbeddedFullscreen(val view: View, val close: () -> Unit)
private enum class EpisodePicker { Voice, Source }

private suspend fun loadEpisodeOptions(path: String, group: String): List<EpisodeOption> = withContext(Dispatchers.IO) {
    val entries = requestAnixart(path).getJSONArray(group)
    val options = (0 until entries.length()).mapNotNull { index ->
        val entry = entries.optJSONObject(index) ?: return@mapNotNull null
        val name = entry.string("name")
        if (group == "episodes") {
            val position = entry.optLong("position")
            val url = entry.string("url").let { if (it.startsWith("//")) "https:$it" else it }
            if (!isVideoLink(url)) return@mapNotNull null
            EpisodeOption(position, name.ifBlank { "Серия $position" }, url = url, iframe = entry.optBoolean("iframe"))
        } else {
            val count = entry.optInt("episodes_count")
            val detail = listOfNotNull("Субтитры".takeIf { entry.optBoolean("is_sub") },
                "Серий: $count".takeIf { count > 0 }).joinToString(" · ")
            EpisodeOption(entry.getLong("id"), name, detail, icon = entry.string("icon"))
        }
    }.distinctBy { it.id }
    if (group == "episodes") options.sortedBy { it.id } else options
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeBrowser(
    releaseId: Long, title: String, resume: WatchProgress?, lastWatched: WatchProgress?,
    openAtResume: Boolean, openFirstUnseen: Boolean, watchedIds: Set<Long>,
    markWatched: (Long, Boolean) -> Unit, save: (WatchProgress) -> Unit, close: () -> Unit,
) {
    val initial = remember { resume }
    var voice by remember { mutableStateOf<EpisodeOption?>(null) }
    var source by remember { mutableStateOf<EpisodeOption?>(null) }
    var preferredPlayer by remember { mutableStateOf(initial?.sourceName) }
    var episode by remember { mutableStateOf<EpisodeOption?>(null) }
    var pending by remember { mutableStateOf(initial.takeIf { openAtResume }) }
    var pendingUnseen by remember { mutableStateOf(openFirstUnseen) }
    var opened by remember { mutableStateOf<WatchProgress?>(null) }
    var voices by remember { mutableStateOf<List<EpisodeOption>?>(null) }
    var sources by remember { mutableStateOf<List<EpisodeOption>?>(null) }
    var episodes by remember { mutableStateOf<List<EpisodeOption>?>(null) }
    var voiceFailed by remember { mutableStateOf(false) }
    var sourceFailed by remember { mutableStateOf(false) }
    var episodeFailed by remember { mutableStateOf(false) }
    var voiceAttempt by remember { mutableIntStateOf(0) }
    var sourceAttempt by remember { mutableIntStateOf(0) }
    var episodeAttempt by remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<EpisodePicker?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var fullscreen by remember { mutableStateOf<EmbeddedFullscreen?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val activeVoice = voice
    val activeSource = source
    val activeEpisode = episode
    val latestProgress by rememberUpdatedState(lastWatched)
    val activity = LocalContext.current as? Activity
    val immersive = expanded || fullscreen != null

    fun openEpisode(item: EpisodeOption, dubbing: EpisodeOption, player: EpisodeOption) {
        expanded = false
        notice = null
        val previous = (latestProgress ?: initial)?.takeIf { it.releaseId == releaseId && it.episodeId == item.id }
        val progress = WatchProgress(releaseId, title, dubbing.id, dubbing.name,
            player.id, player.name, item.id, item.name, previous?.positionMs ?: 0)
        opened = progress
        save(progress)
        episode = item
    }

    fun rememberPlayingEpisode() {
        if (episode != null) pending = latestProgress ?: opened
        episode = null
        notice = null
    }

    fun pickVoice(option: EpisodeOption) {
        picker = null
        if (voice?.id == option.id) return
        rememberPlayingEpisode()
        sources = null
        episodes = null
        source = null
        voice = option
    }

    fun pickSource(option: EpisodeOption) {
        picker = null
        preferredPlayer = option.name
        if (source?.id == option.id) return
        rememberPlayingEpisode()
        episodes = null
        source = option
    }

    fun back() {
        fullscreen?.let { it.close(); return }
        if (expanded) { expanded = false; return }
        if (picker != null) { picker = null; return }
        if (episode != null) { episode = null; return }
        close()
    }

    LaunchedEffect(releaseId, voiceAttempt) {
        voiceFailed = false
        try {
            val options = loadEpisodeOptions("/episode/$releaseId", "types")
            voices = options
            if (voice == null) voice = options.firstOrNull { it.id == initial?.voiceId } ?: options.firstOrNull()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            voiceFailed = true
        }
    }

    LaunchedEffect(activeVoice?.id, sourceAttempt) {
        val chosen = activeVoice ?: return@LaunchedEffect
        sourceFailed = false
        try {
            val options = loadEpisodeOptions("/episode/$releaseId/${chosen.id}", "sources")
            sources = options
            if (source == null) {
                source = options.firstOrNull { it.name.equals(preferredPlayer, true) }
                    ?: options.firstOrNull { it.name.equals("Libria", true) } ?: options.firstOrNull()
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            sourceFailed = true
        }
    }

    LaunchedEffect(activeVoice?.id, activeSource?.id, episodeAttempt) {
        val dubbing = activeVoice ?: return@LaunchedEffect
        val player = activeSource ?: return@LaunchedEffect
        episodeFailed = false
        try {
            val options = loadEpisodeOptions("/episode/$releaseId/${dubbing.id}/${player.id}", "episodes")
            episodes = options
            if (pendingUnseen) {
                pendingUnseen = false
                pending = null
                val next = firstUnwatched(options, watchedIds)
                if (next != null) openEpisode(next, dubbing, player)
                else notice = "В этой озвучке и плеере нет непросмотренных серий."
            } else pending?.let { previous ->
                pending = null
                val match = options.firstOrNull { it.id == previous.episodeId }
                if (match != null) openEpisode(match, dubbing, player)
                else notice = "${previous.episodeName} недоступна в этом плеере. Выбери другую серию или плеер."
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            episodeFailed = true
        }
    }

    Dialog(onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        EpisodeFullscreen(immersive, activity)
        Box(Modifier.fillMaxSize().background(Ink)) {
            Column(Modifier.fillMaxSize().then(if (immersive) Modifier else Modifier.safeDrawingPadding())) {
                if (!immersive) {
                    TopAppBar(
                        title = {
                            Column {
                                Text(activeEpisode?.name ?: "Серии", maxLines = 1)
                                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Ink),
                    )
                    Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                        EpisodeSelectors(voice, source, voice != null && sources == null && !sourceFailed,
                            { picker = EpisodePicker.Voice }, { picker = EpisodePicker.Source })
                    }
                }
                val progress = opened
                if (activeEpisode?.url != null && progress != null) {
                    val list = episodes.orEmpty()
                    val currentIndex = list.indexOfFirst { it.id == activeEpisode.id }
                    val next = list.getOrNull(currentIndex + 1).takeIf { currentIndex >= 0 }
                    val scroll = rememberScrollState()
                    Column(
                        Modifier.fillMaxSize().then(if (expanded) Modifier else Modifier.verticalScroll(scroll))
                            .padding(horizontal = if (expanded) 0.dp else 16.dp),
                        verticalArrangement = if (expanded) Arrangement.Center else Arrangement.spacedBy(9.dp),
                    ) {
                        key(activeEpisode.id, activeSource?.id, activeVoice?.id) {
                            EpisodePlayer(
                                activeEpisode.url, activeEpisode.iframe, progress.positionMs,
                                changeSource = { picker = EpisodePicker.Source },
                                expanded = expanded, toggleExpanded = { expanded = !expanded },
                                modifier = if (expanded) Modifier.weight(1f) else Modifier,
                                setFullscreen = { fullscreen = it },
                                onEnded = { markWatched(activeEpisode.id, true) },
                                savePosition = { positionMs ->
                                    if (latestProgress?.sameEpisode(progress) == true) {
                                        save(progress.copy(positionMs = positionMs))
                                    }
                                },
                            )
                        }
                        if (!expanded) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { episode = null }, modifier = Modifier.weight(1f)) {
                                Text("Все серии")
                            }
                            if (next != null && activeVoice != null && activeSource != null) {
                                Button(onClick = { openEpisode(next, activeVoice, activeSource) }, modifier = Modifier.weight(1f)) {
                                    Text("Следующая")
                                }
                            }
                        }
                        if (!expanded) {
                            val seen = activeEpisode.id in watchedIds
                            TextButton(onClick = { markWatched(activeEpisode.id, !seen) }) {
                                Text(if (seen) "Отметить непросмотренной" else "Отметить просмотренной")
                            }
                        }
                    }
                } else {
                    val status = when {
                        voiceFailed -> "Не удалось загрузить озвучки."
                        sourceFailed -> "Не удалось загрузить список плееров."
                        episodeFailed -> "Не удалось загрузить серии."
                        voices?.isEmpty() == true -> "Для этого тайтла пока нет озвучек."
                        sources?.isEmpty() == true -> "Для этой озвучки нет плееров."
                        else -> notice
                    }
                    val retry: (() -> Unit)? = when {
                        voiceFailed -> ({ voiceAttempt++ })
                        sourceFailed -> ({ sourceAttempt++ })
                        episodeFailed -> ({ episodeAttempt++ })
                        else -> null
                    }
                    EpisodeGrid(episodes, (latestProgress ?: initial)?.takeIf { it.releaseId == releaseId }?.episodeId,
                        status, retry, Modifier.weight(1f)) {
                        if (activeVoice != null && activeSource != null) openEpisode(it, activeVoice, activeSource)
                    }
                }
            }
            fullscreen?.let { full ->
                AndroidView(
                    factory = { context ->
                        FrameLayout(context).apply {
                            (full.view.parent as? ViewGroup)?.removeView(full.view)
                            addView(full.view, FrameLayout.LayoutParams(-1, -1))
                        }
                    },
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                    onRelease = { it.removeAllViews() },
                )
            }
        }
    }

    when (picker) {
        EpisodePicker.Voice -> EpisodeChoices("Озвучки", voices, voice, voiceFailed,
            Icons.Rounded.RecordVoiceOver, retry = { voiceAttempt++ }, close = { picker = null }, pick = ::pickVoice)
        EpisodePicker.Source -> EpisodeChoices("Плееры", if (voices?.isEmpty() == true) emptyList() else sources,
            source, sourceFailed, Icons.Rounded.OndemandVideo,
            retry = { sourceAttempt++ }, close = { picker = null }, pick = ::pickSource)
        null -> Unit
    }
}

@Composable
private fun EpisodeFullscreen(enabled: Boolean, activity: Activity?) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(enabled, activity, window) {
        if (!enabled || activity == null || window == null) return@DisposableEffect onDispose {}
        val previousOrientation = activity.requestedOrientation
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val previousBehavior = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            activity.requestedOrientation = previousOrientation
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = previousBehavior
        }
    }
}

internal fun isVideoLink(url: String): Boolean {
    val uri = Uri.parse(url)
    return uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
}

@Composable
private fun EpisodePlayer(
    url: String, iframe: Boolean, startPositionMs: Int, changeSource: () -> Unit,
    expanded: Boolean, toggleExpanded: () -> Unit,
    modifier: Modifier,
    setFullscreen: (EmbeddedFullscreen?) -> Unit, savePosition: (Int) -> Unit, onEnded: () -> Unit,
) {
    val context = LocalContext.current
    val uri = Uri.parse(url)
    val direct = uri.path.orEmpty().let { path ->
        listOf(".mp4", ".m3u8", ".webm").any { path.endsWith(it, true) }
    }
    val libria = remember(url) { libriaEpisode(url) }
    val kodik = remember(url) { kodikOrigin(url) != null }
    var attempt by remember(url) { mutableIntStateOf(0) }
    var streams by remember(url) { mutableStateOf<List<String>?>(if (direct) listOf(url) else null) }
    var failed by remember(url) { mutableStateOf(false) }
    var useWeb by remember(url) { mutableStateOf(!direct && libria == null) }
    val updatePosition by rememberUpdatedState(savePosition)
    LaunchedEffect(url, attempt) {
        if (libria != null) {
            try {
                streams = withContext(Dispatchers.IO) { loadLibriaStreams(libria) }
                if (streams.isNullOrEmpty()) useWeb = true
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                useWeb = true
            }
        }
    }
    Surface(modifier.fillMaxWidth(), color = if (expanded) Color.Black else Panel,
        shape = RoundedCornerShape(if (expanded) 0.dp else 26.dp)) {
        Column {
            key(url, attempt) {
                val available = streams
                when {
                    useWeb -> {
                        EmbeddedEpisodePlayer(url, iframe || kodik, startPositionMs,
                            savePosition = { failed = false; updatePosition(it) },
                            onEnded = onEnded,
                            setFullscreen = setFullscreen, onError = { failed = true },
                            modifier = if (expanded) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth().episodeFrame())
                        if (!expanded) IconButton(onClick = toggleExpanded, modifier = Modifier.align(Alignment.End)) {
                            Icon(Icons.Rounded.Fullscreen, "На весь экран")
                        }
                    }
                    !available.isNullOrEmpty() -> NativeEpisodePlayer(available, startPositionMs, updatePosition,
                        expanded, toggleExpanded, onEnded) { failed = true }
                    else -> Box(Modifier.fillMaxWidth().episodeFrame(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(33.dp))
                    }
                }
            }
        }
    }

    if (failed) {
        Text(if (kodik) "Поток Kodik недоступен." else "Серия не загрузилась.",
            Modifier.padding(horizontal = 20.dp), color = Muted)
    }
    if (!expanded || failed) Column {
        if (failed || kodik) {
            TextButton(onClick = {
                failed = false
                useWeb = !direct && libria == null
                streams = if (direct) listOf(url) else null
                attempt++
            }) { Text(if (kodik) "Перезагрузить Kodik" else "Повторить") }
        }
        TextButton(onClick = { context.openWeb(url) }) { Text("Открыть у источника") }
        TextButton(onClick = changeSource) { Text("Другой источник") }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun NativeEpisodePlayer(
    streams: List<String>, startPositionMs: Int, savePosition: (Int) -> Unit,
    expanded: Boolean, toggleExpanded: () -> Unit, onEnded: () -> Unit, onError: () -> Unit,
) {
    val context = LocalContext.current
    val player = remember(context, streams) {
        val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(7_000).setReadTimeoutMs(12_000)
        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(http))
            .build().apply { setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true) }
    }
    val updatePosition by rememberUpdatedState(savePosition)
    val failure by rememberUpdatedState(onError)
    val finished by rememberUpdatedState(onEnded)
    var lastPosition by remember(player) { mutableIntStateOf(startPositionMs) }
    var currentQuality by remember(player) { mutableIntStateOf(0) }
    var position by remember(player) { mutableIntStateOf(startPositionMs) }
    var duration by remember(player) { mutableIntStateOf(0) }
    var playing by remember(player) { mutableStateOf(false) }
    var state by remember(player) { mutableIntStateOf(Player.STATE_BUFFERING) }
    DisposableEffect(player) {
        fun prepare() {
            player.setMediaItem(MediaItem.fromUri(streams[currentQuality]), lastPosition.toLong())
            player.prepare()
            player.playWhenReady = true
        }
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.w("AnixTune", "Episode stream failed: ${error.errorCodeName}")
                if (currentQuality + 1 < streams.size) {
                    currentQuality++
                    prepare()
                } else {
                    failure()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                state = playbackState
                duration = player.duration.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                if (playbackState == Player.STATE_ENDED) {
                    lastPosition = 0
                    updatePosition(0)
                    finished()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        prepare()
        onDispose {
            if (player.playbackState == Player.STATE_READY && player.currentPosition > 0) {
                updatePosition(player.currentPosition.toInt())
            }
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player) {
        while (true) {
            delay(1_000)
            if (player.playbackState == Player.STATE_READY) {
                lastPosition = player.currentPosition.toInt()
                position = lastPosition
                updatePosition(lastPosition)
            }
        }
    }
    val enabled = state == Player.STATE_READY || state == Player.STATE_ENDED
    var showControls by remember(expanded) { mutableStateOf(true) }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        AnimePlayerControls(
            position, duration, playing, enabled,
            toggle = {
                if (player.isPlaying) player.pause() else {
                    if (state == Player.STATE_ENDED) player.seekTo(0)
                    player.play()
                }
            },
            seek = { requested -> position = requested; player.seekTo(requested.toLong()) },
            expanded = expanded, toggleExpanded = toggleExpanded, modifier = modifier,
        )
    }
    Box(if (expanded) Modifier.fillMaxSize() else Modifier.fillMaxWidth().episodeFrame(),
        contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    this.player = player
                    useController = false
                    keepScreenOn = true
                }
            },
            modifier = Modifier.matchParentSize().then(if (expanded) Modifier.clickable { showControls = !showControls } else Modifier),
            onRelease = { it.player = null },
        )
        if (state == Player.STATE_BUFFERING) CircularProgressIndicator(Modifier.size(32.dp))
        if (expanded && showControls) {
            controls(Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = .70f)))
        }
    }
    if (!expanded) controls(Modifier)
}

@Composable
private fun EmbeddedEpisodePlayer(
    url: String, iframe: Boolean, startPositionMs: Int, savePosition: (Int) -> Unit,
    setFullscreen: (EmbeddedFullscreen?) -> Unit, onError: () -> Unit, onEnded: () -> Unit,
    modifier: Modifier,
) {
    val uri = Uri.parse(url)
    val kodik = remember(url) { kodikOrigin(url) != null }
    val updatePosition by rememberUpdatedState(savePosition)
    val failure by rememberUpdatedState(onError)
    val finished by rememberUpdatedState(onEnded)
    val updateFullscreen by rememberUpdatedState(setFullscreen)
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var fullscreenExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(webView, loaded) {
        val activeView = webView ?: return@LaunchedEffect
        if (!loaded || (iframe && !kodik)) return@LaunchedEffect
        var restore = startPositionMs
        var ended = false
        while (true) {
            val position = if (kodik) activeView.readPosition("window.anixtuneKodikPosition")
                else activeView.videoPosition(restore)
            if (position != null) {
                if (kodik || restore == 0) updatePosition(position)
                restore = 0
                if (!ended && position == 0) {
                    val script = if (kodik) "window.anixtuneKodikEnded === true ? 1 : 0"
                        else "document.querySelector('video')?.ended ? 1 : 0"
                    if (activeView.readPosition(script) == 1) {
                        ended = true
                        finished()
                    }
                } else if (position > 0) ended = false
            }
            delay(1_000)
        }
    }
    AndroidView(
        factory = { viewContext ->
            WebView(viewContext).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                webChromeClient = object : WebChromeClient() {
                    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                        fullscreenExit?.invoke()
                        val close = {
                            fullscreenExit = null
                            updateFullscreen(null)
                            callback.onCustomViewHidden()
                        }
                        fullscreenExit = close
                        updateFullscreen(EmbeddedFullscreen(view, close))
                    }

                    override fun onHideCustomView() {
                        fullscreenExit?.invoke()
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, pageUrl: String) {
                        loaded = if (iframe) pageUrl == EMBEDDED_PLAYER_URL
                            else Uri.parse(pageUrl).host == uri.host && isVideoLink(pageUrl)
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        if (iframe) request.isForMainFrame && request.url.toString() != EMBEDDED_PLAYER_URL
                        else request.isForMainFrame && (!isVideoLink(request.url.toString()) || request.url.host != uri.host)

                    override fun onReceivedError(view: WebView, request: WebResourceRequest,
                        error: android.webkit.WebResourceError) {
                        val cdn = kodik && request.url.host?.endsWith(".solodcdn.com") == true
                        if (request.isForMainFrame || (iframe && request.url == uri) || cdn) failure()
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        if (request.isForMainFrame || (iframe && request.url == uri)) failure()
                    }
                }
                if (iframe) {
                    val document = if (kodik) kodikDocument(url, startPositionMs) else embeddedEpisodeDocument(url)
                    loadDataWithBaseURL(EMBEDDED_PLAYER_URL, document, "text/html", "UTF-8", EMBEDDED_PLAYER_URL)
                } else loadUrl(url)
                webView = this
            }
        },
        modifier = modifier,
        onRelease = {
            fullscreenExit?.invoke()
            it.stopLoading()
            it.destroy()
        },
    )
}

private suspend fun WebView.videoPosition(restoreMs: Int): Int? = readPosition(
        """
        (() => {
            const video = document.querySelector('video');
            if (!video || video.readyState < 1 || !Number.isFinite(video.duration)) return null;
            if ($restoreMs > 0) video.currentTime = Math.min($restoreMs / 1000, video.duration);
            return Math.round((video.ended ? 0 : video.currentTime) * 1000);
        })()
        """.trimIndent(),
)

private suspend fun WebView.readPosition(script: String): Int? = suspendCancellableCoroutine { result ->
    evaluateJavascript(script) { if (result.isActive) result.resume(it?.toIntOrNull()?.coerceAtLeast(0)) }
}

private fun Modifier.episodeFrame() = aspectRatio(16f / 9f)
