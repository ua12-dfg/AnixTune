package app.anixtune

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.Artist
import moe.rukamori.archivetune.innertube.models.AlbumItem
import moe.rukamori.archivetune.innertube.models.PlaylistItem
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.innertube.pages.HomePage
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI

internal data class MusicCollection(
    val id: String, val title: String, val author: String, val thumbnail: String, val album: Boolean,
)

internal data class MusicShelf(
    val title: String, val songs: List<SongItem>, val publicChart: Boolean = false,
    val collections: List<MusicCollection> = emptyList(),
)

private const val PUBLIC_CHART_URL = "https://kworb.net/youtube/"
private val videoIdFormat = Regex("[A-Za-z0-9_-]{11}")

internal fun HomePage.shelves(): List<MusicShelf> =
    sections.mapNotNull { section ->
        val songs = section.items.filterIsInstance<SongItem>().distinctBy { it.id }.take(12)
        val collections = section.items.mapNotNull { item ->
            when (item) {
                is PlaylistItem -> item.toCollection()
                is AlbumItem -> MusicCollection(item.browseId, item.title, item.artists.orEmpty().joinToString { it.name },
                    item.thumbnail.orEmpty(), true)
                else -> null
            }
        } + section.featuredCards.mapNotNull { card ->
            val id = card.endpoint?.browseId?.takeIf { it.startsWith("VL") }?.removePrefix("VL")
                ?: card.playEndpoint?.playlistId ?: return@mapNotNull null
            MusicCollection(id, card.title, card.subtitle.orEmpty(), card.thumbnail.orEmpty(), false)
        }
        if (songs.isEmpty() && collections.isEmpty()) null
        else MusicShelf(section.title, songs, collections = collections.distinctBy { it.id }.take(16))
    }

private fun PlaylistItem.toCollection() =
    MusicCollection(id, title, author?.name.orEmpty(), thumbnail.orEmpty(), false)

internal suspend fun loadAccountPlaylists(): List<MusicCollection> {
    val page = YouTube.library("FEmusic_liked_playlists").getOrThrow()
    val items = page.items.toMutableList()
    var next = page.continuation
    val seen = mutableSetOf<String>()
    while (next != null && seen.size < 12 && seen.add(next)) {
        val result = YouTube.libraryContinuation(next).getOrThrow()
        items.addAll(result.items)
        next = result.continuation
    }
    return items.filterIsInstance<PlaylistItem>().distinctBy { it.id }.map { it.toCollection() }
}

internal suspend fun loadMusicShelves(onChips: (List<HomePage.Chip>) -> Unit): List<MusicShelf> {
    val home = YouTube.anonymousHome()
    (home.exceptionOrNull() as? CancellationException)?.let { throw it }
    home.getOrNull()?.chips?.let(onChips)
    val shelves = home.getOrNull()?.shelves().orEmpty()
    if (shelves.isNotEmpty()) return shelves.take(5)
    val charts = YouTube.getChartsPage().getOrThrow()
    return charts.sections.mapNotNull { section ->
        section.items.filterIsInstance<SongItem>().distinctBy { it.id }.take(12)
            .takeIf { it.isNotEmpty() }?.let { MusicShelf(section.title, it) }
    }.take(5)
}

@Composable
internal fun MusicQuickPicks(
    songs: List<SongItem>, resolving: String?, favorites: Set<String>, play: (SongItem) -> Unit, like: (SongItem) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        items(songs, key = { it.id }) { song ->
            Surface(shape = RoundedCornerShape(30.dp), color = Panel,
                modifier = Modifier.fillParentMaxWidth(0.83f).widthIn(max = 380.dp).aspectRatio(1f)) {
                Box(Modifier.fillMaxSize()) {
                    CatalogArtwork(song.thumbnail, Icons.Rounded.MusicNote, Lime, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to Color.Transparent, .5f to Color.Transparent, 1f to Color.Black.copy(alpha = .9f))))
                    IconButton(onClick = { like(song) }, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                        colors = IconButtonDefaults.iconButtonColors(containerColor = Ink.copy(alpha = .7f), contentColor = White)) {
                        val liked = song.id in favorites
                        Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (liked) "Убрать из избранного" else "В избранное")
                    }
                    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(song.title, style = MaterialTheme.typography.titleLarge, color = Color.White,
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (song.artists.isNotEmpty()) Text(song.artists.joinToString { it.name }, color = Muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        }
                        FilledIconButton(onClick = { play(song) }, enabled = resolving == null, modifier = Modifier.size(54.dp)) {
                            if (resolving == song.id) CircularProgressIndicator(Modifier.size(18.dp), color = Lime, strokeWidth = 2.dp)
                            else Icon(Icons.Rounded.PlayArrow, "Слушать")
                        }
                    }
                }
            }
        }
    }
}

internal suspend fun loadMusicCollection(collection: MusicCollection): List<SongItem> {
    if (collection.album) return YouTube.album(collection.id).getOrThrow().songs
    val page = YouTube.playlist(collection.id).getOrThrow()
    val tracks = page.songs.toMutableList()
    val seen = mutableSetOf<String>()
    var next = page.songsContinuation ?: page.continuation
    while (next != null && seen.size < 8 && seen.add(next)) {
        val more = YouTube.playlistContinuation(next, collection.id).getOrThrow()
        tracks.addAll(more.songs)
        next = more.continuation
    }
    return tracks
}

internal suspend fun loadPublicYouTubeChart(): MusicShelf? = withContext(Dispatchers.IO) {
    val response = Jsoup.connect(PUBLIC_CHART_URL).timeout(8_000).maxBodySize(768_000).execute()
    parsePublicYouTubeChart(response.body())
}

internal fun parsePublicYouTubeChart(html: String): MusicShelf? {
    val tracks = Jsoup.parse(html, PUBLIC_CHART_URL).select("tbody tr td.text a").asSequence()
        .mapNotNull { link ->
            val target = runCatching { URI(link.absUrl("href")) }.getOrNull() ?: return@mapNotNull null
            val id = when {
                target.host == "kworb.net" -> target.path.substringAfterLast('/').removeSuffix(".html")
                    .takeIf { target.path == "/youtube/video/$it.html" }
                target.host == "www.youtube.com" && target.path == "/watch" ->
                    target.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("v=") }?.substring(2)
                else -> null
            }?.takeIf(videoIdFormat::matches) ?: return@mapNotNull null
            val title = link.text().trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
            SongItem(id, title, emptyList(), thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
        }.distinctBy { it.id }.take(16).toList()
    return tracks.takeIf { it.isNotEmpty() }?.let {
        MusicShelf("Популярное на YouTube · Kworb", it, publicChart = true)
    }
}

internal data class RecentAudio(val uri: Uri, val name: String)

internal class MusicLibrary(context: Context) {
    private val prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)
    private val documents = context.contentResolver
    private val assets = context.assets

    fun recent(): List<RecentAudio> = runCatching {
        val list = JSONArray(prefs.getString("recent", "[]"))
        (0 until list.length()).map { index ->
            val item = list.getJSONObject(index)
            RecentAudio(Uri.parse(item.getString("uri")), item.getString("name"))
        }
    }.getOrDefault(emptyList())

    fun addRecent(audio: RecentAudio): List<RecentAudio> {
        val ordered = listOf(audio) + recent().filterNot { it.uri == audio.uri }
        val items = ordered.take(8)
        val encoded = JSONArray()
        items.forEach { encoded.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name)) }
        prefs.edit().putString("recent", encoded.toString()).apply()
        ordered.drop(8).forEach {
            runCatching { documents.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        return items
    }

    fun shelves(): List<MusicShelf> {
        val saved = decodeShelves(prefs.getString("shelves", "[]").orEmpty())
        if (saved.isNotEmpty()) return saved
        val bundled = runCatching {
            assets.open("starter-music.json").bufferedReader().use { it.readText() }
        }.getOrDefault("[]")
        return decodeShelves(bundled)
    }

    private fun decodeShelves(json: String): List<MusicShelf> = runCatching {
        val entries = JSONArray(json)
        (0 until entries.length()).map { index ->
            val shelf = entries.getJSONObject(index)
            val collections = shelf.optJSONArray("collections") ?: JSONArray()
            MusicShelf(shelf.getString("title"), readSongs(shelf.getJSONArray("songs")),
                publicChart = shelf.optBoolean("publicChart"), collections = (0 until collections.length()).map { item ->
                    val entry = collections.getJSONObject(item)
                    MusicCollection(entry.getString("id"), entry.getString("title"), entry.string("author"),
                        entry.string("thumbnail"), entry.optBoolean("album"))
                })
        }
    }.getOrDefault(emptyList())

    fun isFresh() = System.currentTimeMillis() - prefs.getLong("shelvesAt", 0) in 0 until 3_600_000L

    fun saveShelves(shelves: List<MusicShelf>) {
        val entries = JSONArray()
        shelves.forEach { shelf ->
            entries.put(JSONObject().put("title", shelf.title).put("songs", writeSongs(shelf.songs))
                .put("publicChart", shelf.publicChart).put("collections", JSONArray(shelf.collections.map {
                    JSONObject().put("id", it.id).put("title", it.title).put("author", it.author)
                        .put("thumbnail", it.thumbnail).put("album", it.album)
                })))
        }
        prefs.edit().putString("shelves", entries.toString())
            .putLong("shelvesAt", System.currentTimeMillis()).apply()
    }

    fun likedSongs(): List<SongItem> = userSongs("liked")
    fun playedSongs(): List<SongItem> = userSongs("played")

    fun toggleLiked(song: SongItem): List<SongItem> {
        val old = likedSongs()
        val next = if (old.any { it.id == song.id }) old.filterNot { it.id == song.id }
            else (listOf(song) + old).take(100)
        prefs.edit().putString("liked", writeSongs(next).toString()).apply()
        return next
    }

    fun recordPlayed(song: SongItem) {
        val next = (listOf(song) + playedSongs()).distinctBy { it.id }.take(24)
        prefs.edit().putString("played", writeSongs(next).toString()).apply()
    }

    private fun userSongs(key: String) = runCatching {
        readSongs(JSONArray(prefs.getString(key, "[]")))
    }.getOrDefault(emptyList())

    private fun readSongs(songs: JSONArray): List<SongItem> =
        (0 until songs.length()).map { songIndex ->
            val song = songs.getJSONObject(songIndex)
            val artists = song.getJSONArray("artists")
            val id = song.getString("id")
            SongItem(id, song.getString("title"),
                (0 until artists.length()).map { Artist(artists.getString(it), null) },
                duration = song.optInt("duration").takeIf { it > 0 },
                thumbnail = song.string("thumbnail").ifBlank { "https://i.ytimg.com/vi/$id/hqdefault.jpg" })
        }

    private fun writeSongs(songs: List<SongItem>) = JSONArray(songs.map { song ->
        JSONObject().put("id", song.id).put("title", song.title)
            .put("artists", JSONArray(song.artists.map { it.name }))
            .put("thumbnail", song.thumbnail).put("duration", song.duration ?: 0)
    })
}

@Composable
internal fun MusicShelfRow(
    shelf: MusicShelf, resolving: String?, play: (SongItem) -> Unit, openCollection: (MusicCollection) -> Unit,
) {
    if (shelf.title.isNotBlank()) Text(shelf.title, style = MaterialTheme.typography.titleLarge)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(shelf.songs, key = { it.id }) { song ->
            Surface(shape = RoundedCornerShape(22.dp), color = Panel, modifier = Modifier.width(144.dp)) {
                Column(
                    Modifier.clickable(enabled = resolving == null) { play(song) }.padding(9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box {
                        CatalogArtwork(song.thumbnail, Icons.Rounded.MusicNote, Lime,
                            Modifier.fillMaxWidth().aspectRatio(1f))
                        Surface(
                            modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).size(34.dp),
                            shape = RoundedCornerShape(50), color = Lime, contentColor = Ink,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (resolving == song.id) {
                                    CircularProgressIndicator(Modifier.size(16.dp), color = Ink, strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(21.dp))
                                }
                            }
                        }
                    }
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    if (song.artists.isNotEmpty()) {
                        Text(song.artists.joinToString { it.name }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        items(shelf.collections, key = { "collection-${it.id}" }) { entry ->
            Surface(
                onClick = { openCollection(entry) }, shape = RoundedCornerShape(22.dp), color = Panel,
                modifier = Modifier.width(144.dp),
            ) {
                Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CatalogArtwork(entry.thumbnail, Icons.Rounded.MusicNote, Lime, Modifier.fillMaxWidth().aspectRatio(1f))
                    Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(entry.author.ifBlank { if (entry.album) "Альбом" else "Плейлист" }, color = Muted,
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
