package app.anixtune

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.innertube.NewPipeUtils
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.SongItem
import java.io.IOException

internal data class MusicSearchResult(val songs: List<SongItem>, val source: String? = null)

internal suspend fun searchOnlineMusic(term: String): MusicSearchResult = coroutineScope {
    val completions = Channel<Result<MusicSearchResult>>(2)
    suspend fun report(load: suspend () -> MusicSearchResult) {
        val result = try {
            Result.success(load())
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        completions.send(result)
    }

    val music = launch {
        report {
            val initial = YouTube.search(term, YouTube.SearchFilter.FILTER_SONG, useAccountContext = false)
            val page = initial.getOrElse {
                if (it is CancellationException) throw it
                musicDns.preferEncrypted()
                YouTube.search(term, YouTube.SearchFilter.FILTER_SONG, useAccountContext = false).getOrThrow()
            }
            MusicSearchResult(page.items.filterIsInstance<SongItem>().distinctBy { it.id })
        }
    }
    val youtube = launch {
        delay(700)
        report { MusicSearchResult(NewPipeUtils.searchPublicVideos(term), "Результаты из поиска YouTube") }
    }
    try {
        var empty: MusicSearchResult? = null
        var failure: Throwable? = null
        withTimeoutOrNull(15_000) {
            repeat(2) {
                val response = completions.receive()
                response.onSuccess {
                    if (it.songs.isNotEmpty()) return@withTimeoutOrNull it
                    empty = it
                }.onFailure { failure = it }
            }
            empty
        } ?: empty ?: throw IOException("Music search unavailable", failure)
    } finally {
        music.cancel()
        youtube.cancel()
    }
}
