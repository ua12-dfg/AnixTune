/*
* ArchiveTune (2026)
* © Rukamori — github.com/rukamori
* GPL-3.0 License | Contributors: see git history
* Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
*/

package moe.rukamori.archivetune.innertube

import io.ktor.http.URLBuilder
import io.ktor.http.parseQueryString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import moe.rukamori.archivetune.innertube.models.Artist
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.innertube.models.YouTubeClient
import moe.rukamori.archivetune.innertube.models.response.PlayerResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

private class NewPipeDownloaderImpl(
    proxy: Proxy?,
) : Downloader() {
    private val client =
        OkHttpClient
            .Builder()
            .proxy(proxy)
            .dns { host -> YouTube.dns.lookup(host) }
            .retryOnConnectionFailure(true)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val requestBuilder =
            okhttp3.Request
                .Builder()
                .method(httpMethod, dataToSend?.toRequestBody())
                .url(url)

        var hasUserAgent = false
        headers.forEach { (headerName, headerValueList) ->
            if (headerName.equals("User-Agent", ignoreCase = true) && headerValueList.isNotEmpty()) {
                hasUserAgent = true
            }

            if (headerValueList.size > 1) {
                requestBuilder.removeHeader(headerName)
                headerValueList.forEach { headerValue ->
                    requestBuilder.addHeader(headerName, headerValue)
                }
            } else if (headerValueList.size == 1) {
                requestBuilder.header(headerName, headerValueList[0])
            }
        }

        if (!hasUserAgent) {
            requestBuilder.header("User-Agent", YouTubeClient.USER_AGENT_WEB)
        }

        val response = client.newCall(requestBuilder.build()).execute()

        if (response.code == 429) {
            response.close()
            throw ReCaptchaException("reCaptcha Challenge requested", url)
        }

        val responseBodyToReturn = response.body.string()
        val latestUrl = response.request.url.toString()
        return Response(response.code, response.message, response.headers.toMultimap(), responseBodyToReturn, latestUrl)
    }
}

object NewPipeUtils {
    init {
        NewPipe.init(NewPipeDownloaderImpl(YouTube.streamProxy))
    }

    data class DirectAudio(val url: String, val mimeType: String)

    suspend fun searchPublicVideos(query: String): List<SongItem> = runInterruptible(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(query)
        SearchInfo.getInfo(service, handler).relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
            val id = runCatching { service.streamLHFactory.fromUrl(item.url).id }.getOrNull()
                ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return@mapNotNull null
            if (item.name.isNullOrBlank() || item.duration <= 0) return@mapNotNull null
            SongItem(id, item.name, listOfNotNull(item.uploaderName?.takeIf(String::isNotBlank)?.let { Artist(it, null) }),
                duration = item.duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
        }.distinctBy { it.id }.take(18)
    }

    suspend fun publicAudio(id: String): List<DirectAudio> = runInterruptible(Dispatchers.IO) {
        StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id").audioStreams
            .filter { it.isUrl }
            .sortedByDescending { it.averageBitrate }
            .mapNotNull { audio ->
                val mimeType = audio.format?.mimeType?.takeIf { it.startsWith("audio/") } ?: return@mapNotNull null
                DirectAudio(audio.content, mimeType)
            }
            .distinctBy { it.mimeType }
    }

    suspend fun getSignatureTimestamp(videoId: String): Result<Int> =
        runCatching {
            withJavaScriptPlayerCacheRecovery {
                YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
            }
        }

    suspend fun getStreamUrl(
        format: PlayerResponse.StreamingData.Format,
        videoId: String,
        client: YouTubeClient? = null,
        authState: PlaybackAuthState = YouTube.currentPlaybackAuthState(),
    ): Result<String> {
        try {
            val directUrl = format.url
            if (directUrl != null) {
                val resolvedDirectUrl =
                    if (directUrl.toHttpUrlOrNull()?.queryParameter("n")?.isNotBlank() == true) {
                        getUrlWithThrottlingParameterDeobfuscated(videoId, directUrl)
                    } else {
                        directUrl
                    }

                return Result.success(
                    YouTube.appendGvsPoToken(
                        url = resolvedDirectUrl,
                        client = client,
                        videoId = videoId,
                        authState = authState,
                    ),
                )
            }

            val cipherString =
                format.signatureCipher ?: format.cipher
                    ?: return Result.failure(ParsingException("Could not find format url"))

            val params = parseQueryString(cipherString)
            val obfuscatedSignature = params["s"] ?: throw ParsingException("Could not parse cipher signature")
            val signatureParam = params["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
            val urlString = params["url"] ?: throw ParsingException("Could not parse cipher url")

            val urlBuilder = URLBuilder(urlString)

            val deobfuscatedSig =
                withJavaScriptPlayerCacheRecovery {
                    YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, obfuscatedSignature)
                }

            urlBuilder.parameters[signatureParam] = deobfuscatedSig

            val resolvedUrl = getUrlWithThrottlingParameterDeobfuscated(videoId, urlBuilder.buildString())

            return Result.success(
                YouTube.appendGvsPoToken(
                    url = resolvedUrl,
                    client = client,
                    videoId = videoId,
                    authState = authState,
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            return Result.failure(error)
        }
    }

    private fun getUrlWithThrottlingParameterDeobfuscated(
        videoId: String,
        url: String,
    ): String =
        withJavaScriptPlayerCacheRecovery {
            YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, url)
        }

    private inline fun <T> withJavaScriptPlayerCacheRecovery(block: () -> T): T {
        try {
            return block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            if (!error.isStalePlayerJavaScriptFailure()) {
                throw error
            }

            runCatching { YoutubeJavaScriptPlayerManager.clearAllCaches() }
            try {
                return block()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (retryFailure: Exception) {
                retryFailure.addSuppressed(error)
                throw retryFailure
            }
        }
    }

    private fun Throwable.isStalePlayerJavaScriptFailure(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            if (
                current is ParsingException &&
                current.message?.contains("deobfuscation function", ignoreCase = true) == true
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }
}
