package app.anixtune

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

internal data class AnimeRelease(
    val id: Long, val title: String, val original: String, val year: String,
    val description: String, val poster: String,
    val genres: Set<String> = emptySet(), val watching: Int = 0, val votes: Int = 0,
    val airedOn: Long = 0,
    val episodes: Int = 0, val totalEpisodes: Int = 0,
) {
    val subtitle get() = listOf(original.takeUnless { it == title }.orEmpty(), year)
        .filter(String::isNotBlank).joinToString(" · ")

    fun encode(): JSONObject = JSONObject().put("id", id).put("title_ru", title)
        .put("title_original", original).put("year", year).put("description", description)
        .put("image", poster).put("genres", genres.joinToString(", "))
        .put("watching_count", watching).put("vote_count", votes).put("aired_on_date", airedOn)
        .put("episodes_released", episodes).put("episodes_total", totalEpisodes)
}

internal fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)

internal fun JSONObject.toRelease() = AnimeRelease(
    getLong("id"), string("title_ru").ifBlank { string("title_original") },
    string("title_original"), string("year"), string("description"), string("image"),
    string("genres").split(',').map { it.trim().lowercase(java.util.Locale.ROOT) }
        .filter { it.isNotBlank() && it != "удостоено наград" }.toSet(),
    optInt("watching_count"), optInt("vote_count"), optLong("aired_on_date"),
    optInt("episodes_released"), optInt("episodes_total"),
)

internal fun JSONArray?.releases(): List<AnimeRelease> {
    val entries = this ?: return emptyList()
    return (0 until entries.length()).mapNotNull { index ->
        entries.optJSONObject(index)?.takeIf { it.optLong("id") > 0 }?.toRelease()
            ?.takeIf { it.title.isNotBlank() }
    }.distinctBy { it.id }
}

internal fun JSONObject.animeReleases() = (optJSONArray("releases") ?: getJSONArray("content")).releases()

internal fun requestAnixart(path: String, request: JSONObject? = null): JSONObject {
    return try {
        requestAnixartHost("api.anixsekai.com", path, request)
    } catch (_: IOException) {
        requestAnixartHost("api-s.anixsekai.com", path, request)
    }
}

private fun requestAnixartHost(host: String, path: String, request: JSONObject?): JSONObject {
    val connection = URI("https://$host$path").toURL().openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 12_000
        connection.readTimeout = 12_000
        connection.setRequestProperty("Api-Version", "v2")
        if (request != null) {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.doOutput = true
            connection.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
        }
        val answer = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        if (answer.optInt("code", -1) != 0) throw IOException("Anixart returned a catalog error")
        return answer
    } finally {
        connection.disconnect()
    }
}

private suspend fun searchAnixart(query: String, byGenre: Boolean) = withContext(Dispatchers.IO) {
    val request = JSONObject().put("query", query).put("searchBy", if (byGenre) 4 else 0)
    requestAnixart("/search/releases/0", request).animeReleases()
}

@OptIn(ExperimentalMaterial3Api::class)
internal class AnimeTabState {
    var savedEpisodeCounts = emptyMap<Long, Int>()
    var savedEpisodeCheckedAt = 0L
    val feed = mutableStateOf(AnimeFeed())
    val searched = mutableStateOf(false)
    val results = mutableStateOf(emptyList<AnimeRelease>())
    val searchCaption = mutableStateOf("")
    val genreSearch = mutableStateOf(false)
    val status = mutableStateOf<String?>(null)
    var cacheLoaded = false
    var catalogFilter: List<Any>? = null
}

@Composable
internal fun AnimeScreen(tab: AnimeTabState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("anime", 0) }
    val watched = remember(prefs) { AnimeWatched(prefs) }
    var watchedRevision by remember { mutableIntStateOf(0) }
    val cache = remember(context) { AnimeFeedCache(context) }
    var query by rememberSaveable { mutableStateOf("") }
    var searched by tab.searched
    var results by tab.results
    var saved by remember {
        mutableStateOf(runCatching { JSONArray(prefs.getString("watchlist", "[]")).releases() }
            .getOrDefault(emptyList()))
    }
    var selected by remember { mutableStateOf<AnimeRelease?>(null) }
    var commenting by remember { mutableStateOf<AnimeRelease?>(null) }
    var collectionSource by remember { mutableStateOf<Long?>(null) }
    var showCollections by remember { mutableStateOf(false) }
    var showCalendar by remember { mutableStateOf(false) }
    var randomBusy by remember { mutableStateOf(false) }
    var randomFailed by remember { mutableStateOf(false) }
    var showDiscussing by rememberSaveable { mutableStateOf(false) }
    var discussing by remember { mutableStateOf<List<AnimeRelease>?>(null) }
    var discussingFailed by remember { mutableStateOf(false) }
    var discussingBusy by remember { mutableStateOf(false) }
    var discussingAttempt by remember { mutableIntStateOf(0) }
    var playback by rememberSaveable(stateSaver = watchRequestSaver) { mutableStateOf<WatchRequest?>(null) }
    var playbackOrigin by remember { mutableStateOf<AnimeRelease?>(null) }
    var lastWatched by remember {
        mutableStateOf(WatchProgress.decode(prefs.getString("lastWatched", null)))
    }
    var watchHistory by remember {
        mutableStateOf(runCatching {
            val entries = JSONArray(prefs.getString("watchedTitles", "[]"))
            (listOfNotNull(lastWatched?.releaseId) +
                (0 until entries.length()).map { entries.optLong(it) }.filter { it > 0 }).distinct().take(24)
        }.getOrDefault(listOfNotNull(lastWatched?.releaseId)))
    }
    var showSaved by rememberSaveable { mutableStateOf(false) }
    var onlyUnwatched by rememberSaveable { mutableStateOf(false) }
    var savedRefresh by remember { mutableIntStateOf(0) }
    var savedRefreshing by remember { mutableStateOf(false) }
    var episodeCounts by remember { mutableStateOf(tab.savedEpisodeCounts) }
    var loading by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var searchCaption by tab.searchCaption
    var genreSearch by tab.genreSearch
    var status by tab.status
    var order by rememberSaveable { mutableStateOf(RecommendationOrder.Personal) }
    var feed by tab.feed
    var feedBusy by remember { mutableStateOf(false) }
    var feedFailed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var listLayout by rememberSaveable { mutableStateOf(prefs.getBoolean("catalogListLayout", false)) }
    val savedIds = saved.asReversed().map { it.id }
    val seedIds = (watchHistory.take(2) + savedIds.take(1) + watchHistory + savedIds).distinct().take(3)

    LaunchedEffect(showSaved, savedRefresh) {
        if (!showSaved || saved.isEmpty()) return@LaunchedEffect
        val now = android.os.SystemClock.elapsedRealtime()
        if (savedRefresh == 0 && tab.savedEpisodeCheckedAt != 0L && now - tab.savedEpisodeCheckedAt < 600_000L)
            return@LaunchedEffect
        savedRefreshing = true
        try {
            episodeCounts = withContext(Dispatchers.IO) { scheduledEpisodeCounts(requestAnixart("/schedule")) }
            tab.savedEpisodeCounts = episodeCounts
            tab.savedEpisodeCheckedAt = android.os.SystemClock.elapsedRealtime()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // Locally saved episode counts remain available.
        } finally {
            savedRefreshing = false
        }
    }

    LaunchedEffect(seedIds, refresh) {
        if (!tab.cacheLoaded) {
            feed = withContext(Dispatchers.IO) { cache.load() }
            tab.cacheLoaded = true
        }
        if (refresh == 0 && feed.isFresh(seedIds)) return@LaunchedEffect
        feedBusy = true
        feedFailed = false
        try {
            val loaded = loadAnimeFeed(seedIds, feed)
            feed = loaded
            withContext(Dispatchers.IO) { cache.save(loaded) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            feedFailed = true
        } finally {
            feedBusy = false
        }
    }

    LaunchedEffect(showDiscussing, discussingAttempt) {
        if (!showDiscussing) return@LaunchedEffect
        discussingFailed = false
        discussingBusy = true
        try {
            discussing = withContext(Dispatchers.IO) { requestAnixart("/discover/discussing").animeReleases() }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            discussingFailed = true
        } finally {
            discussingBusy = false
        }
    }

    fun randomRelease() {
        randomBusy = true
        randomFailed = false
        scope.launch {
            try {
                selected = withContext(Dispatchers.IO) {
                    requestAnixart("/release/random").getJSONObject("release").toRelease()
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                randomFailed = true
            } finally {
                randomBusy = false
            }
        }
    }

    fun submitSearch(requested: String, byGenre: Boolean = false) {
        if (requested.isEmpty() || loading) return
        searchCaption = requested
        genreSearch = byGenre
        showSaved = false
        searched = true
        loading = true
        status = null
        results = emptyList()
        searchJob = scope.launch {
            try {
                results = searchAnixart(requested, byGenre)
                if (results.isEmpty()) status = "По этому запросу ничего не найдено."
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                android.util.Log.w("AnixTune", "Anixart search failed: ${failure.javaClass.simpleName}")
                status = "Каталог Anixart недоступен. Попробуй ещё раз."
            } finally {
                loading = false
            }
        }
    }

    val recommendations = remember(feed, watchHistory, saved, order) {
        rankAnime(feed, watchHistory, saved, order)
    }
    val inFeed = !showSaved && !searched
    val featured = recommendations.firstOrNull()?.takeIf {
        inFeed && !showDiscussing && order == RecommendationOrder.Personal && !listLayout
    }
    val savedUnwatched = if (showSaved) remember(saved, episodeCounts, watchedRevision) {
        saved.associate { release ->
            val released = episodeCounts[release.id] ?: release.episodes
            release.id to (released - watched.ids(release.id).count { it in 1L..released.toLong() }).coerceAtLeast(0)
        }
    } else emptyMap()
    val shown = when {
        showSaved -> saved.asReversed().filter { !onlyUnwatched || savedUnwatched.getValue(it.id) > 0 }
            .map { AnimeRecommendation(it, "") }
        searched -> results.map { AnimeRecommendation(it, "") }
        showDiscussing -> discussing.orEmpty().map { AnimeRecommendation(it, "") }
        else -> recommendations.filterNot { it.release.id == featured?.release?.id }
    }
    val useList = showSaved || searched || listLayout
    val gridState = rememberLazyGridState()

    fun returnToFeed() {
        searchJob?.cancel()
        searched = false
        showSaved = false
        query = ""
    }

    BackHandler((showSaved || query.isNotBlank()) && selected == null && playback == null &&
        commenting == null && !showCollections) { returnToFeed() }
    val catalogFilter = listOf(showSaved, onlyUnwatched, searched, order, showDiscussing, useList, searchCaption)
    LaunchedEffect(catalogFilter) {
        if (tab.catalogFilter != null && tab.catalogFilter != catalogFilter) gridState.scrollToItem(0)
        tab.catalogFilter = catalogFilter
    }
    Column(Modifier.fillMaxSize()) {
        AnimeSearchToolbar(query, change = {
            query = it
            if (it.isBlank()) {
                searchJob?.cancel()
                searched = false
            }
        }, saved = showSaved, loading = loading, search = { submitSearch(query.trim()) },
            back = ::returnToFeed, openSaved = {
                searchJob?.cancel()
                showSaved = true
            }, openCalendar = { showCalendar = true })

        if (inFeed) {
            Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp)) {
                AnimeFeedTabs(order, showDiscussing, selectOrder = {
                    showDiscussing = false
                    order = it
                }, discuss = { showDiscussing = true })
            }
        }

        PullToRefreshBox(
            isRefreshing = if (showSaved) savedRefreshing else inFeed && (if (showDiscussing) discussingBusy else feedBusy),
            onRefresh = {
                when {
                    showSaved -> savedRefresh++
                    searched -> submitSearch(searchCaption, genreSearch)
                    showDiscussing -> discussingAttempt++
                    else -> refresh++
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            LazyVerticalGrid(
                columns = if (useList) GridCells.Fixed(1) else GridCells.Adaptive(108.dp),
                state = gridState, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (inFeed && !showDiscussing) {
                    lastWatched?.let { last ->
                        val poster = feed.seeds.firstOrNull { it.release.id == last.releaseId }?.release?.poster
                            ?: saved.firstOrNull { it.id == last.releaseId }?.poster.orEmpty()
                        item(key = "resume", span = { GridItemSpan(maxLineSpan) }) {
                            AnimeResumeCard(last, poster) { playback = WatchRequest(last.releaseId, last.title, last) }
                        }
                    }
                    item(key = "shortcuts", span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AnimeShortcuts(openCollections = { collectionSource = null; showCollections = true },
                                random = ::randomRelease, busy = randomBusy)
                            if (randomFailed) Text("Случайный тайтл недоступен. Попробуй ещё раз.", color = Muted)
                        }
                    }
                    featured?.let { item ->
                        item(key = "feature", span = { GridItemSpan(maxLineSpan) }) {
                            AnimeFeature(item) { selected = item.release }
                        }
                    }
                }

                item(key = "heading", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val heading = when {
                                showSaved -> "Сохранённые · " + saved.size
                                searched -> searchCaption
                                showDiscussing -> "Обсуждают сейчас"
                                order == RecommendationOrder.Popular -> "Сейчас смотрят"
                                order == RecommendationOrder.Recent -> "Недавние премьеры"
                                else -> "Рекомендации"
                            }
                            Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!searched && !showSaved && shown.isNotEmpty()) {
                                IconButton(onClick = {
                                    listLayout = !listLayout
                                    prefs.edit().putBoolean("catalogListLayout", listLayout).apply()
                                }) {
                                    Icon(if (listLayout) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList,
                                        if (listLayout) "Показать сеткой" else "Показать списком")
                                }
                            }
                        }
                        if (showSaved && saved.isNotEmpty()) {
                            FilterChip(onlyUnwatched, { onlyUnwatched = !onlyUnwatched }, label = { Text("Непросмотренные") })
                        }
                        when {
                            showSaved && saved.isEmpty() -> Text("Сохрани тайтл, чтобы вернуться к нему позже.", color = Muted)
                            showSaved && shown.isEmpty() -> Text("В списке нет непросмотренных серий.", color = Muted)
                            searched && loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            searched -> status?.let { Text(it, color = Muted) }
                            showDiscussing && discussingFailed -> TextButton(onClick = { discussingAttempt++ }) {
                                Text("Загрузить обсуждения ещё раз")
                            }
                            showDiscussing && (discussingBusy || discussing == null) -> Unit
                            showDiscussing && shown.isEmpty() -> Text("Лента обсуждений пуста.", color = Muted)
                            showDiscussing -> Unit
                            inFeed -> {
                                if (order == RecommendationOrder.Recent) {
                                    Text("Премьеры за последние 90 дней", color = Muted, style = MaterialTheme.typography.bodySmall)
                                }
                                if (feedFailed) {
                                    if (shown.isNotEmpty() || featured != null) Text("Показываем сохранённые рекомендации.", color = Muted)
                                    TextButton(onClick = { refresh++ }) { Text("Загрузить рекомендации ещё раз") }
                                } else if (!feedBusy && shown.isEmpty() && featured == null) {
                                    Text(if (order == RecommendationOrder.Recent) "В каталоге пока нет свежих премьер."
                                        else "Подборка пока пуста.", color = Muted)
                                }
                            }
                        }
                    }
                }
                items(shown, key = { it.release.id }) { item ->
                    val open = { selected = item.release }
                    if (showSaved) {
                        val release = item.release
                        val count = savedUnwatched.getValue(release.id)
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            AnimeCatalogCard(item, open)
                            if (count > 0) TextButton(onClick = {
                                val previous = WatchProgress.decode(prefs.getString("progress_${release.id}", null))
                                playbackOrigin = release
                                playback = WatchRequest(release.id, release.title, previous, firstUnseen = true)
                            }) { Text("Смотреть · непросмотрено $count") }
                        }
                    } else if (useList) AnimeCatalogCard(item, open) else AnimePosterCard(item, open)
                }
            }
        }
    }

    selected?.let { release ->
        val bookmarked = saved.any { it.id == release.id }
        val previous = lastWatched?.takeIf { it.releaseId == release.id }
            ?: WatchProgress.decode(prefs.getString("progress_${release.id}", null))
        fun openPlayback(autoStart: Boolean) {
            playbackOrigin = release
            selected = null
            playback = WatchRequest(release.id, release.title, previous, autoStart)
        }
        AnimeDetails(
            release, bookmarked, previous, close = { selected = null },
            watch = { openPlayback(false) }, resume = { openPlayback(true) },
            bookmark = {
                saved = if (bookmarked) saved.filterNot { it.id == release.id } else saved + release
                prefs.edit().putString("watchlist", JSONArray(saved.map { it.encode() }).toString()).apply()
            },
            relatedClick = { selected = it },
            genreClick = {
                selected = null
                query = it
                submitSearch(it, byGenre = true)
            },
            comments = { commenting = release; selected = null },
            collections = {
                collectionSource = release.id
                showCollections = true
                selected = null
            },
        )
    }
    if (showCalendar) AnimeSchedule(saved, close = { showCalendar = false }) {
        showCalendar = false
        selected = it
    }
    if (showCollections) AnimeCollections(collectionSource, close = { showCollections = false }) {
        showCollections = false
        selected = it
    }
    commenting?.let { release -> AnimeComments(release, close = { commenting = null; selected = release }) }
    playback?.let { request ->
        EpisodeBrowser(
            request.releaseId, request.title, request.resume, lastWatched?.takeIf { it.releaseId == request.releaseId }
                ?: request.resume, request.autoStart, request.firstUnseen,
            watchedIds = remember(request.releaseId, watchedRevision) { watched.ids(request.releaseId) },
            markWatched = { episode, seen ->
                watched.set(request.releaseId, episode, seen)
                watchedRevision++
            },
            save = { progress ->
                if (progress != lastWatched) {
                    playback = playback?.copy(resume = progress)
                    lastWatched = progress
                    val encoded = progress.encode()
                    val editor = prefs.edit().putString("lastWatched", encoded).putString("progress_${progress.releaseId}", encoded)
                    if (watchHistory.firstOrNull() != progress.releaseId) {
                        watchHistory = (listOf(progress.releaseId) + watchHistory).distinct().take(24)
                        editor.putString("watchedTitles", JSONArray(watchHistory).toString())
                    }
                    editor.apply()
                }
            },
            close = {
                playback = null
                selected = playbackOrigin
                playbackOrigin = null
            },
        )
    }
}

@Composable
internal fun AnimeCatalogCard(item: AnimeRecommendation, onClick: () -> Unit) {
    val release = item.release
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        color = Panel, shape = RoundedCornerShape(22.dp),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CatalogArtwork(release.poster, Icons.Rounded.Movie, Peach, Modifier.size(61.dp, 80.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(release.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val info = (listOf(release.year) + release.genres.take(2)).filter { it.isNotBlank() }
                if (info.isNotEmpty()) Text(info.joinToString(" · "), color = Muted,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.reason.isNotBlank()) Text(item.reason, color = Peach,
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = Muted)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnimeDetails(
    release: AnimeRelease, bookmarked: Boolean, progress: WatchProgress?, close: () -> Unit,
    watch: () -> Unit, resume: () -> Unit, bookmark: () -> Unit,
    relatedClick: (AnimeRelease) -> Unit, genreClick: (String) -> Unit,
    comments: () -> Unit, collections: () -> Unit,
) {
    var facts by remember(release.id) { mutableStateOf(emptyList<String>()) }
    var related by remember(release.id) { mutableStateOf<Franchise?>(null) }
    var showFranchise by remember(release.id) { mutableStateOf(false) }
    var relatedFailed by remember(release.id) { mutableStateOf(false) }
    var relatedLoading by remember(release.id) { mutableStateOf(true) }
    var attempt by remember(release.id) { mutableIntStateOf(0) }
    LaunchedEffect(release.id, attempt) {
        relatedFailed = false
        relatedLoading = true
        try {
            val details = withContext(Dispatchers.IO) {
                requestAnixart("/release/${release.id}?extended_mode=true").getJSONObject("release")
            }
            facts = listOfNotNull(
                details.optJSONObject("status")?.string("name")?.takeIf(String::isNotBlank),
                details.optJSONObject("category")?.string("name")?.takeIf(String::isNotBlank),
                details.string("studio").takeIf(String::isNotBlank),
                details.optInt("duration").takeIf { it > 0 }?.let { "$it мин" },
                details.optDouble("grade").takeIf { it > 0 }?.let { "★ ${String.format(java.util.Locale.US, "%.1f", it)}" },
            )
            loadFranchise(details, release.id, onPage = { related = it })
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            relatedFailed = true
        } finally {
            relatedLoading = false
        }
    }
    Dialog(onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад к каталогу") }
                    Spacer(Modifier.weight(1f))
                    FilledTonalIconButton(onClick = bookmark) {
                        Icon(if (bookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            if (bookmarked) "Убрать из списка" else "В мой список")
                    }
                }
                key(release.id) {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        item(key = "title") {
                            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                AnimeDetailHeader(release, facts, progress, watch, resume)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item { AssistChip(onClick = comments, label = { Text("Комментарии") },
                                        leadingIcon = { Icon(Icons.Rounded.Forum, null) }) }
                                    item { AssistChip(onClick = collections, label = { Text("В подборках") },
                                        leadingIcon = { Icon(Icons.Rounded.Collections, null) }) }
                                }
                            }
                        }
                        item(key = "franchise") {
                            FranchisePreview(related, relatedLoading, relatedFailed, retry = { attempt++ },
                                showAll = { showFranchise = true }, open = relatedClick)
                        }
                        if (release.genres.isNotEmpty() || release.description.isNotBlank()) item(key = "synopsis") {
                            Surface(color = Panel, shape = RoundedCornerShape(23.dp)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("О тайтле", style = MaterialTheme.typography.titleMedium)
                                    if (release.genres.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(release.genres.toList()) { genre ->
                                            AssistChip(onClick = { genreClick(genre) }, label = { Text(genre) })
                                        }
                                    }
                                    if (release.description.isNotBlank()) {
                                        var expandedDescription by remember { mutableStateOf(false) }
                                        Text(release.description, style = MaterialTheme.typography.bodyMedium,
                                            maxLines = if (expandedDescription) Int.MAX_VALUE else 4,
                                            overflow = TextOverflow.Ellipsis, color = Muted)
                                        if (release.description.length > 150) TextButton(onClick = {
                                            expandedDescription = !expandedDescription
                                        }) { Text(if (expandedDescription) "Свернуть описание" else "Читать описание") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (showFranchise) related?.let { franchise ->
        FranchiseDialog(franchise, close = { showFranchise = false }) {
            showFranchise = false
            relatedClick(it)
        }
    }
}

private data class WatchRequest(
    val releaseId: Long, val title: String, val resume: WatchProgress? = null, val autoStart: Boolean = true,
    val firstUnseen: Boolean = false,
)
private val watchRequestSaver = Saver<WatchRequest?, String>(
    save = { request ->
        request?.let { JSONObject().put("id", it.releaseId).put("title", it.title)
            .put("resume", it.resume?.encode()).put("autoStart", it.autoStart).put("firstUnseen", it.firstUnseen).toString() }
    },
    restore = { raw ->
        val data = JSONObject(raw)
        WatchRequest(data.getLong("id"), data.getString("title"),
            WatchProgress.decode(data.string("resume").ifBlank { null }), data.optBoolean("autoStart", true),
            data.optBoolean("firstUnseen"))
    },
)

@Composable
internal fun SearchField(value: String, change: (String) -> Unit, label: String, enabled: Boolean, search: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = {
        keyboard?.hide()
        search()
    }
    OutlinedTextField(
        value = value, onValueChange = change, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            if (enabled && value.isNotBlank()) submit()
        }),
        trailingIcon = {
            IconButton(onClick = submit, enabled = enabled && value.isNotBlank()) {
                Icon(Icons.Rounded.Search, "Поиск")
            }
        },
    )
}

internal fun Context.openWeb(url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme != "https") return
    try {
        startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: android.content.ActivityNotFoundException) {
        Toast.makeText(this, "На устройстве нет приложения для ссылки.", Toast.LENGTH_SHORT).show()
    }
}
