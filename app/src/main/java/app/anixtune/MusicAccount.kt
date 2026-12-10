package app.anixtune

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.innertube.PlaybackAuthState
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.utils.hasCompleteYouTubeLoginCookies
import moe.rukamori.archivetune.innertube.utils.parseCookieString
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEY_ALIAS = "YouTubeMusicSession"
private const val MUSIC_ORIGIN = "https://music.youtube.com"
private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F"
private val youtubeOrigins = listOf("https://www.youtube.com", "https://youtube.com", MUSIC_ORIGIN)
private val youtubeHosts = youtubeOrigins.map { Uri.parse(it).host }.toSet()
private val loginHosts = youtubeHosts + setOf("accounts.google.com", "accounts.youtube.com")

internal class MusicAccount(context: Context) {
    private val prefs = context.getSharedPreferences("youtube_session", Context.MODE_PRIVATE)

    fun restore(): String? {
        val saved = prefs.getString("session", null) ?: return null
        return runCatching {
            val (iv, encrypted) = saved.split('.', limit = 2).map(Base64.getDecoder()::decode)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            val data = JSONObject(cipher.doFinal(encrypted).toString(Charsets.UTF_8))
            val auth = PlaybackAuthState(cookie = data.getString("cookie"), dataSyncId = data.getString("channel"),
                accountIndex = data.getInt("index")).normalized()
            check(auth.hasPlaybackLoginContext)
            YouTube.authState = auth
            data.getString("name")
        }.getOrElse {
            prefs.edit().remove("session").apply()
            YouTube.authState = PlaybackAuthState()
            null
        }
    }

    suspend fun connect(cookie: String): String {
        val previous = YouTube.currentPlaybackAuthState()
        var saved = false
        try {
            val candidate = PlaybackAuthState(cookie = cookie)
            val index = YouTube.accountSessionIndex(candidate).getOrElse {
                if (it is CancellationException) throw it
                0
            }
            YouTube.authState = candidate.copy(accountIndex = index)
            val account = YouTube.accountInfo().getOrThrow()
            val auth = candidate.copy(accountIndex = index, dataSyncId = YouTube.accountDataSyncId().getOrThrow()).normalized()
            check(auth.hasPlaybackLoginContext)
            val name = account.name.ifBlank { "YouTube Music" }
            val data = JSONObject().put("cookie", cookie).put("channel", auth.dataSyncId).put("index", index).put("name", name)
            withContext(Dispatchers.IO) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                val encoder = Base64.getEncoder()
                val value = encoder.encodeToString(cipher.iv) + "." +
                    encoder.encodeToString(cipher.doFinal(data.toString().toByteArray(Charsets.UTF_8)))
                ensureActive()
                check(prefs.edit().putString("session", value).commit())
            }
            YouTube.authState = auth
            saved = true
            return name
        } finally {
            if (!saved) YouTube.authState = previous
        }
    }

    fun disconnect() {
        prefs.edit().remove("session").apply()
        YouTube.authState = PlaybackAuthState()
        val manager = CookieManager.getInstance()
        for (origin in youtubeOrigins + "https://accounts.google.com") {
            val host = Uri.parse(origin).host ?: continue
            val domains = listOf(host, host.substringAfter('.', host)).distinct()
            for (name in parseCookieString(manager.getCookie(origin).orEmpty()).keys) {
                manager.setCookie(origin, "$name=; Max-Age=0; Path=/; Secure")
                for (domain in domains) manager.setCookie(origin, "$name=; Max-Age=0; Domain=$domain; Path=/; Secure")
            }
        }
        manager.flush()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
}

@Composable
internal fun MusicSignIn(account: MusicAccount, close: () -> Unit, connected: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var lastCookie by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val success by rememberUpdatedState(connected)

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ink) {
            Column {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Вход в Google", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("Закрыть") }
                }
                if (pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failed) Text("YouTube Music не подтвердил сеанс.", Modifier.padding(horizontal = 12.dp), color = Muted)
                key(attempt) {
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        factory = { viewContext ->
                            WebView(viewContext).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                val cookies = CookieManager.getInstance()
                                cookies.setAcceptThirdPartyCookies(this, false)
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                        request.isForMainFrame && (request.url.scheme != "https" || request.url.host !in loginHosts)

                                    override fun onPageFinished(view: WebView, url: String) {
                                        val page = Uri.parse(url)
                                        if (page.scheme != "https" || page.host !in youtubeHosts) return
                                        val values = youtubeOrigins.flatMap { parseCookieString(cookies.getCookie(it).orEmpty()).entries }
                                            .associate { it.key to it.value }
                                        val cookie = values.entries.joinToString("; ") { "${it.key}=${it.value}" }
                                        if (pending || cookie == lastCookie || !hasCompleteYouTubeLoginCookies(cookie)) return
                                        lastCookie = cookie
                                        scope.launch {
                                            pending = true
                                            failed = false
                                            try {
                                                success(account.connect(cookie))
                                            } catch (failure: CancellationException) {
                                                throw failure
                                            } catch (_: Exception) {
                                                failed = true
                                            } finally {
                                                pending = false
                                            }
                                        }
                                    }
                                }
                                loadUrl(LOGIN_URL)
                            }
                        },
                        onRelease = { it.stopLoading(); it.destroy() },
                    )
                }
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !pending, onClick = { lastCookie = null; failed = false; attempt++ }) { Text("Повторить") }
                    TextButton(onClick = { context.openWeb(MUSIC_ORIGIN) }) { Text("YouTube Music в браузере") }
                }
            }
        }
    }
}
