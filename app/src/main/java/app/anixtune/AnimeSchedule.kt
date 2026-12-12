package app.anixtune

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val scheduleDays = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

internal data class ScheduledAnimeDay(val date: LocalDate, val releases: List<AnimeRelease>)

internal fun scheduledAnime(response: JSONObject, savedIds: Set<Long>, today: LocalDate): List<ScheduledAnimeDay> {
    require(scheduleDays.any { response.optJSONArray(it) != null }) { "Missing schedule data" }
    return (0L..6L).mapNotNull { offset ->
        val date = today.plusDays(offset)
        val releases = response.optJSONArray(scheduleDays[date.dayOfWeek.value - 1]).releases()
            .filter { it.id in savedIds }
        releases.takeIf { it.isNotEmpty() }?.let { ScheduledAnimeDay(date, it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnimeSchedule(saved: List<AnimeRelease>, close: () -> Unit, open: (AnimeRelease) -> Unit) {
    var days by remember { mutableStateOf<List<ScheduledAnimeDay>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val today = remember { LocalDate.now() }
    LaunchedEffect(saved, attempt) {
        if (saved.isEmpty()) return@LaunchedEffect
        failed = false
        try {
            days = withContext(Dispatchers.IO) {
                scheduledAnime(requestAnixart("/schedule"), saved.mapTo(hashSetOf()) { it.id }, today)
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            failed = true
        }
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = Ink) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Календарь серий", style = MaterialTheme.typography.headlineSmall)
            when {
                saved.isEmpty() -> Text("Добавь аниме в «Мой список», чтобы увидеть его в календаре.", color = Muted)
                failed -> TextButton(onClick = { attempt++ }) { Text("Расписание недоступно · Повторить") }
                days == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                days.isNullOrEmpty() -> Text("В расписании на ближайшую неделю нет аниме из твоего списка.", color = Muted)
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    for (day in days.orEmpty()) {
                        item(day.date.toString()) {
                            val format = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.forLanguageTag("ru"))
                            val label = if (day.date == today) "Сегодня" else format.format(day.date)
                            Text(label, color = Peach, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(vertical = 10.dp))
                        }
                        items(day.releases, key = { "${day.date}-${it.id}" }) { release ->
                            ListItem(
                                modifier = Modifier.clickable { open(release) },
                                headlineContent = { Text(release.title) },
                                supportingContent = {
                                    if (release.episodes > 0) Text("Доступно серий: ${release.episodes}")
                                },
                                leadingContent = {
                                    CatalogArtwork(release.poster, Icons.Rounded.Movie, Peach, Modifier.size(44.dp, 58.dp))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
