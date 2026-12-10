package app.anixtune

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class AnimeCollection(
    val id: Long, val title: String, val creator: String, val count: Int, val description: String, val image: String,
)

internal data class AnimeComment(val id: Long, val author: String, val message: String, val likes: Int, val spoiler: Boolean)

private data class AnimePage<T>(val items: List<T>, val more: Boolean)

private suspend fun <T> readAnimePage(
    path: String, index: Int, parse: (JSONObject) -> T?,
): AnimePage<T> = withContext(Dispatchers.IO) {
    val answer = requestAnixart(path)
    val rows = answer.getJSONArray("content")
    val items = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(parse) }
    val total = answer.optInt("total_count", 0)
    val lastPage = answer.optInt("total_page_count", 0)
    val more = rows.length() > 0 && (index < lastPage || (index + 1L) * rows.length() < total && index == 0)
    AnimePage(items, more)
}

private fun JSONObject.toCollection(): AnimeCollection? {
    val title = string("title")
    val id = optLong("id")
    if (id <= 0 || title.isBlank()) return null
    return AnimeCollection(id, title, optJSONObject("creator")?.string("login").orEmpty(),
        optInt("release_count"), string("description"), string("image"))
}

@Composable
private fun <T> rememberAnimePages(source: String, identity: (T) -> Long, load: suspend (Int) -> AnimePage<T>): AnimePages<T> {
    val pages = remember(source) { AnimePages<T>() }
    LaunchedEffect(pages, pages.index, pages.attempt) {
        pages.loading = true
        pages.failed = false
        try {
            val result = load(pages.index)
            pages.items = (pages.items + result.items).distinctBy(identity)
            pages.more = result.more
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            pages.failed = true
        } finally {
            pages.loading = false
        }
    }
    return pages
}

private class AnimePages<T> {
    var items by mutableStateOf(emptyList<T>())
    var index by mutableIntStateOf(0)
    var attempt by mutableIntStateOf(0)
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
    var more by mutableStateOf(false)
}

@Composable
private fun <T> PageAction(pages: AnimePages<T>, empty: String) {
    when {
        pages.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        pages.failed -> TextButton(onClick = { pages.attempt++ }) { Text("Загрузить ещё раз") }
        pages.items.isEmpty() -> Text(empty, color = Muted)
        pages.more -> TextButton(onClick = { pages.index++ }) { Text("Показать ещё") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnimeCollections(releaseId: Long? = null, close: () -> Unit, openRelease: (AnimeRelease) -> Unit) {
    var selected by remember { mutableStateOf<AnimeCollection?>(null) }
    var sort by remember { mutableIntStateOf(4) }
    val collection = selected
    val path = if (releaseId == null) "/collection/all" else "/collection/all/release/$releaseId"
    val collections = rememberAnimePages("$path:$sort", AnimeCollection::id) { index ->
        readAnimePage("$path/$index?sort=$sort", index) { it.toCollection() }
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = Ink) {
        if (collection == null) {
            LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.9f), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text(if (releaseId == null) "Подборки Anixart" else "Тайтл в подборках",
                        style = MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(sort == 4, { sort = 4 }, label = { Text("За неделю") })
                        FilterChip(sort == 1, { sort = 1 }, label = { Text("Популярные") })
                        FilterChip(sort == 5, { sort = 5 }, label = { Text("Новые") })
                    }
                }
                items(collections.items, key = { it.id }) { item ->
                    Surface(onClick = { selected = item }, shape = RoundedCornerShape(18.dp), color = Panel) {
                        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CatalogArtwork(item.image, Icons.Rounded.Collections, Peach, Modifier.size(58.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOf(item.creator, "Релизов: ${item.count}").filter(String::isNotBlank).joinToString(" · "),
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(Icons.Rounded.ChevronRight, null)
                        }
                    }
                }
                item { PageAction(collections, "Подборки не найдены.") }
            }
        } else {
            val releases = rememberAnimePages("collection:${collection.id}", AnimeRelease::id) { index ->
                readAnimePage("/collection/${collection.id}/releases/$index", index) {
                    it.takeIf { row -> row.optLong("id") > 0 }?.toRelease()?.takeIf { row -> row.title.isNotBlank() }
                }
            }
            LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.9f), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    TextButton(onClick = { selected = null }) { Text("Все подборки") }
                    Text(collection.title, style = MaterialTheme.typography.headlineSmall)
                    if (collection.description.isNotBlank()) Text(collection.description, maxLines = 5, color = Muted)
                }
                items(releases.items, key = { it.id }) { item ->
                    AnimeCatalogCard(AnimeRecommendation(item, "")) { openRelease(item) }
                }
                item { PageAction(releases, "В подборке нет релизов.") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnimeComments(release: AnimeRelease, close: () -> Unit) {
    var sort by remember { mutableIntStateOf(1) }
    val comments = rememberAnimePages("comments:${release.id}:$sort", AnimeComment::id) { index ->
        readAnimePage("/release/comment/all/${release.id}/$index?sort=$sort", index) { row ->
            val id = row.optLong("id")
            val message = row.string("message")
            if (id <= 0 || message.isBlank() || row.optBoolean("is_deleted")) null
            else AnimeComment(id, row.optJSONObject("profile")?.string("login").orEmpty(),
                message, row.optInt("likes_count"), row.optBoolean("is_spoiler"))
        }
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = Ink) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.88f), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Комментарии", style = MaterialTheme.typography.headlineSmall)
                Text(release.title, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(sort == 1, { sort = 1 }, label = { Text("Новые") })
                    FilterChip(sort == 3, { sort = 3 }, label = { Text("Популярные") })
                }
            }
            items(comments.items, key = { it.id }) { comment ->
                var revealed by remember(comment.id) { mutableStateOf(!comment.spoiler) }
                Surface(color = Panel, shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(comment.author.ifBlank { "Пользователь Anixart" }, style = MaterialTheme.typography.titleSmall)
                        if (revealed) Text(comment.message)
                        else TextButton(onClick = { revealed = true }) { Text("Показать спойлер") }
                        if (comment.likes > 0) Text("♥ ${comment.likes}", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                }
            }
            item { PageAction(comments, "Комментариев пока нет.") }
        }
    }
}
