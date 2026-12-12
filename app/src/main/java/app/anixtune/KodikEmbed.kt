package app.anixtune

import java.net.URI

internal const val EMBEDDED_PLAYER_URL = "https://appassets.androidplatform.net/anixtune/player"

internal fun kodikOrigin(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host != "kodikplayer.com" || uri.userInfo != null ||
        uri.port !in listOf(-1, 443)) return null
    if (uri.path.orEmpty().split('/').getOrNull(1) !in setOf("seria", "serial", "video")) {
        return null
    }
    return "https://${uri.host}"
}

internal fun kodikDocument(url: String, startPositionMs: Int): String {
    val origin = requireNotNull(kodikOrigin(url))
    val restoreSeconds = startPositionMs.coerceAtLeast(0) / 1000.0
    return embeddedEpisodeDocument(url, """
          const origin = '$origin';
          let resume = $restoreSeconds;
          let seekingUntil = 0;
          window.addEventListener('message', (event) => {
            if (event.origin !== origin || event.source !== frame.contentWindow) return;
            let message = event.data;
            if (typeof message === 'string') {
              try { message = JSON.parse(message); } catch { return; }
            }
            if (!message || typeof message !== 'object') return;
            if (resume > 0 && message.key === 'kodik_player_video_started') {
              frame.contentWindow.postMessage({
                key: 'kodik_player_api', value: {method: 'seek', seconds: resume}
              }, origin);
              seekingUntil = Date.now() + 8000;
            }
            if (message.key === 'kodik_player_video_ended') {
              resume = 0;
              window.anixtuneKodikEnded = true;
              window.anixtuneKodikPosition = 0;
            } else if (message.key === 'kodik_player_time_update') {
              const seconds = message.value;
              if (typeof seconds !== 'number' || !Number.isFinite(seconds) || seconds < 0) return;
              if (resume > 0) {
                if (!seekingUntil || (Math.abs(seconds - resume) > 5 && Date.now() < seekingUntil)) return;
                resume = 0;
              }
              if (seconds > 0) window.anixtuneKodikEnded = false;
              window.anixtuneKodikPosition = Math.round(seconds * 1000);
            }
          });
    """.trimIndent())
}

internal fun embeddedEpisodeDocument(url: String, playerScript: String = ""): String {
    val source = url.replace("&", "&amp;").replace("\"", "&quot;")
        .replace("<", "&lt;").replace(">", "&gt;")
    return """
        <!doctype html><html lang="ru"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>html,body{margin:0;background:#000}iframe{display:block;width:100vw;height:56.25vw;border:0}</style>
        </head><body>
        <iframe id="episode" title="Видеоплеер" data-source="$source"
          sandbox="allow-same-origin allow-scripts allow-forms allow-presentation"
          allow="autoplay; fullscreen; picture-in-picture"></iframe>
        <script>
        (() => {
          const frame = document.getElementById('episode');
          $playerScript
          frame.src = frame.dataset.source;
        })();
        </script>
        </body></html>
    """.trimIndent()
}
