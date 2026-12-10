package app.anixtune

import android.content.Context
import android.net.ConnectivityManager
import app.anixtune.potoken.BotGuardTokenGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.innertube.NewPipeUtils
import moe.rukamori.archivetune.innertube.PlaybackAuthState
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.YouTubeClient
import moe.rukamori.archivetune.morideobfuscator.youtubei.*
import java.io.IOException
import java.net.URI
import java.util.TimeZone

internal data class Stream(val url: String, val headers: Map<String, String>, val mimeType: String)
internal class MusicStreamFailure(val reason: YoutubeiFailureKind) : IOException(reason.name)

internal class MusicStreamResolver(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val appContext = context.applicationContext
    private val resolver = YoutubeiResolver(appContext) { playbackNetworkConfiguration(appContext) }

    init {
        BotGuardTokenGenerator.initialize(appContext)
    }

    private suspend fun primary(id: String, auth: PlaybackAuthState, withToken: Boolean): Stream? {
        val locale = YouTube.locale
        var session = auth
        if (withToken && !session.hasLoginCookie && session.visitorData.isNullOrBlank()) {
            val visitor = YouTube.visitorData().getOrThrow()
            session = session.copy(visitorData = visitor)
            YouTube.updateAuthState { current ->
                if (current.cookie == null && current.visitorData.isNullOrBlank()) current.copy(visitorData = visitor)
                else current
            }
        }
        val binding = if (session.hasLoginCookie) session.dataSyncId?.let { if ("||" in it) it else "$it||" }
            else session.visitorData
        val token = if (withToken && !binding.isNullOrBlank()) BotGuardTokenGenerator.mintRequiredToken(id, binding)
            else null
        val stream = resolver.resolve(
            YoutubeiStreamRequest(
                mediaId = id, quality = YoutubeiAudioQuality.AUTO,
                networkMetered = connectivity.isActiveNetworkMetered,
                authFingerprint = session.streamCacheFingerprint,
                cookie = session.cookie, accountIndex = session.accountIndex, dataSyncId = session.dataSyncId,
                visitorData = session.visitorData, language = locale.hl, location = locale.gl,
                timezone = TimeZone.getDefault().id,
                sessionPoToken = token?.sessionToken, videoPoToken = token?.playerToken,
            ), YoutubeiResolutionPriority.FOREGROUND,
            videoPoTokenProvider = { replacement ->
                if (binding.isNullOrBlank()) null
                else BotGuardTokenGenerator.mintRequiredToken(replacement, binding).playerToken
            },
        )
        if (!stream.mimeType.startsWith("audio/") || !isYouTubeAudioUrl(stream.url)) return null
        val headers = stream.requestHeaders.filterKeys { it.equals("User-Agent", true) || it.equals("Referer", true) ||
            it.equals("Origin", true) }
        return Stream(stream.url, headers, stream.mimeType.substringBefore(';'))
    }

    fun streams(id: String) = flow {
        val auth = YouTube.currentPlaybackAuthState()
        val attempted = mutableSetOf<String>()
        var reason = YoutubeiFailureKind.NO_FORMAT
        var answered = false
        suspend fun attempt(account: PlaybackAuthState, withToken: Boolean, timeout: Long): Stream? =
            try {
                val result = withTimeoutOrNull(timeout) { primary(id, account, withToken) }
                if (result == null && attempted.isEmpty()) reason = YoutubeiFailureKind.TIMEOUT
                result?.takeIf { attempted.add(it.url) }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                reason = (failure as? YoutubeiException)?.kind ?: if (failure is IOException) YoutubeiFailureKind.NETWORK
                    else YoutubeiFailureKind.INTERNAL
                android.util.Log.d("AnixTune", "ArchiveTune audio resolver: $reason")
                null
            }

        val received = mutableSetOf<String>()
        channelFlow {
            launch {
                attempt(auth, false, 10_000)?.let { send(it) }
                if (reason == YoutubeiFailureKind.NETWORK || reason == YoutubeiFailureKind.TIMEOUT) {
                    musicDns.preferEncrypted()
                    attempt(auth, false, 7_000)?.let { send(it) }
                }
                attempt(auth, true, 21_000)?.let { send(it) }
                if (auth.hasLoginCookie) attempt(PlaybackAuthState(), false, 6_000)?.let { send(it) }
            }
            launch {
                delay(700)
                legacyMusicStreams(id) { status ->
                    answered = true
                    if (status == "LOGIN_REQUIRED") reason = YoutubeiFailureKind.LOGIN_REQUIRED
                }.collect { send(it) }
            }
            launch {
                delay(1_500)
                try {
                    NewPipeUtils.publicAudio(id).filter { isYouTubeAudioUrl(it.url) }.forEach {
                        send(Stream(it.url, mapOf("User-Agent" to YouTubeClient.USER_AGENT_WEB), it.mimeType))
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    android.util.Log.d("AnixTune", "Public audio lookup: ${failure.javaClass.simpleName}")
                }
            }
        }.collect { candidate -> if (received.add(candidate.url)) emit(candidate) }
        throw MusicStreamFailure(if (answered && reason == YoutubeiFailureKind.NETWORK) YoutubeiFailureKind.NO_FORMAT else reason)
    }
}

private fun legacyMusicStreams(id: String, onResponse: (String) -> Unit) = flow {
    val auth = YouTube.currentPlaybackAuthState()
    val remix = YouTubeClient.WEB_REMIX
    val clients = listOf(YouTubeClient.VISIONOS, YouTubeClient.ANDROID_VR_1_65_10,
        YouTubeClient.ANDROID_VR_NO_AUTH, remix, YouTubeClient.WEB, YouTubeClient.MWEB, YouTubeClient.WEB_CREATOR)
    val attempted = mutableSetOf<String>()
    var timestamp: Int? = null
    var timestampRequested = false
    for (client in clients) {
        val canLogin = auth.hasPlaybackLoginContext && client.supportsCookieAuthentication
        if (client.loginRequired && !canLogin) continue
        val result = withContext(Dispatchers.IO) {
            withTimeoutOrNull(3_500) {
                if (client.useSignatureTimestamp && !timestampRequested) {
                    timestampRequested = true
                    timestamp = NewPipeUtils.getSignatureTimestamp(id).getOrNull()
                }
                YouTube.player(id, client = client, signatureTimestamp = timestamp.takeIf { client.useSignatureTimestamp },
                    setLogin = canLogin, authState = auth)
            }
        } ?: continue
        val response = result.getOrElse {
            android.util.Log.d("AnixTune", "Music player request failed: ${it.javaClass.simpleName}")
            continue
        }
        val status = response.playabilityStatus.status
        onResponse(status)
        if (status != "OK") {
            android.util.Log.d("AnixTune", "${client.clientName} audio status: $status")
        }
        val formats = response.streamingData?.adaptiveFormats.orEmpty()
        for (mimeType in listOf("audio/mp4", "audio/webm")) {
            val format = formats.filter { it.mimeType.substringBefore(';').trim() == mimeType }.maxByOrNull { it.bitrate }
                ?: continue
            val url = withContext(Dispatchers.IO) {
                NewPipeUtils.getStreamUrl(format, id, client, auth).getOrNull()
            } ?: continue
            if (!isYouTubeAudioUrl(url) || !attempted.add(url)) continue
            emit(Stream(url, mapOf("User-Agent" to client.userAgent, "Referer" to client.requestReferer()), mimeType))
        }
    }
}

internal fun isYouTubeAudioUrl(value: String): Boolean {
    val url = runCatching { URI(value) }.getOrNull() ?: return false
    return url.scheme == "https" && url.rawUserInfo == null && (url.port == -1 || url.port == 443) &&
        url.host.orEmpty().lowercase().let { it == "googlevideo.com" || it.endsWith(".googlevideo.com") }
}
