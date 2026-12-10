package app.anixtune

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

internal data class Franchise(val name: String, val items: List<AnimeRelease>)

internal suspend fun loadFranchise(
    details: JSONObject, currentId: Long, onPage: (Franchise) -> Unit,
    request: (String) -> JSONObject = { requestAnixart(it) },
) {
    val releases = linkedMapOf<Long, AnimeRelease>()
    val preview = details.optJSONArray("related_releases")
    preview.releases().associateByTo(releases) { it.id }
    val group = details.optJSONObject("related")
    val name = group?.string("name_ru").orEmpty().ifBlank { group?.string("name").orEmpty() }
    fun show() {
        val chronological = compareBy<AnimeRelease> { it.year.toIntOrNull() ?: Int.MAX_VALUE }
            .thenBy { it.airedOn.takeIf { date -> date > 0 } ?: Long.MAX_VALUE }
        onPage(Franchise(name, releases.values.filter { it.id != currentId }.sortedWith(chronological)))
    }
    val groupId = group?.optLong("id")?.takeIf { it > 0 }
        ?: details.optLong("related_id").takeIf { it > 0 }
    show()
    if (groupId == null) {
        for (id in releases.keys.filterNot { it == currentId }) {
            val linked = withContext(Dispatchers.IO) { request("/release/$id?extended_mode=true").getJSONObject("release") }
            val linkedGroup = linked.optJSONObject("related")
            if ((linkedGroup?.optLong("id") ?: 0L) > 0L) {
                loadFranchise(JSONObject().put("related", linkedGroup).put("related_releases", preview),
                    currentId, onPage, request)
                return
            }
        }
        return
    }
    val encountered = mutableSetOf<Long>()
    var page = 0
    while (true) {
        val response = withContext(Dispatchers.IO) { request("/related/$groupId/$page") }
        val records = response.optJSONArray("content") ?: response.getJSONArray("releases")
        val entries = records.releases()
        val newIds = (0 until records.length()).count { index ->
            val id = records.optJSONObject(index)?.optLong("id") ?: 0L
            id > 0 && encountered.add(id)
        }
        entries.associateByTo(releases) { it.id }
        show()
        val total = response.optInt("total_count").takeIf { it > 0 } ?: details.optInt("related_count")
        if (total > 0 && encountered.size >= total) return
        if (newIds == 0) {
            if (total > encountered.size) throw IOException("Related list ended before the reported total")
            return
        }
        page++
    }
}

@Composable
internal fun FranchisePreview(
    franchise: Franchise?, loading: Boolean, failed: Boolean, retry: () -> Unit,
    showAll: () -> Unit, open: (AnimeRelease) -> Unit,
) {
    val titles = franchise?.items.orEmpty()
    if (titles.isEmpty() && !loading && !failed) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Связанные релизы", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (titles.isNotEmpty()) TextButton(onClick = showAll) {
                Text("Все · ${titles.size}")
                Spacer(Modifier.width(4.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp))
            }
        }
        franchise?.name?.takeIf(String::isNotBlank)?.let {
            Text(it, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (titles.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(titles.take(8), key = { it.id }) { title ->
                Surface(onClick = { open(title) }, modifier = Modifier.width(114.dp),
                    shape = RoundedCornerShape(18.dp), color = Ink) {
                    Column {
                        CatalogArtwork(title.poster, Icons.Rounded.Movie, Peach, Modifier.fillMaxWidth().aspectRatio(.76f))
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(franchiseCardTitle(title.title, franchise?.name.orEmpty()), style = MaterialTheme.typography.labelLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, minLines = 2)
                            if (title.year.isNotBlank()) Text(title.year, color = Muted,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) TextButton(onClick = retry) { Text("Повторить загрузку") }
    }
}

internal fun franchiseCardTitle(title: String, franchise: String): String {
    if (franchise.isBlank() || !title.startsWith(franchise, ignoreCase = true)) return title
    val remaining = title.substring(franchise.length)
    val normalized = remaining.trimStart { it.isWhitespace() || it in ":/–—-" }
    if (normalized.isEmpty() || normalized == remaining) return title
    return if (normalized.all(Char::isDigit)) "Сезон $normalized" else normalized
}

@Composable
internal fun FranchiseDialog(
    franchise: Franchise, close: () -> Unit, open: (AnimeRelease) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var reversed by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(query, reversed) { listState.scrollToItem(0) }
    val items = remember(franchise.items, reversed, query) {
        val order = if (reversed) franchise.items.asReversed() else franchise.items
        val term = query.trim()
        order.filter { term.isEmpty() || it.title.contains(term, true) ||
            it.original.contains(term, true) || it.year.contains(term) }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
                    Column(Modifier.weight(1f)) {
                        Text(franchise.name.ifBlank { "Связанные релизы" }, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                        Text("Связанные релизы · ${franchise.items.size}", color = Muted,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    shape = RoundedCornerShape(22.dp), label = { Text("Название или год") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!reversed, { reversed = false }, label = { Text("Сначала ранние") })
                    FilterChip(reversed, { reversed = true }, label = { Text("Сначала новые") })
                }
                if (items.isEmpty()) Text("Релизы не найдены.", color = Muted)
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(items, key = { it.id }) { title -> AnimeCatalogCard(AnimeRecommendation(title, "")) { open(title) } }
                }
            }
        }
    }
}
