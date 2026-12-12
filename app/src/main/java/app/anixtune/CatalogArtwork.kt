package app.anixtune

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI

private val artworkCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

@Composable
internal fun CatalogArtwork(
    url: String, icon: ImageVector, tint: Color, modifier: Modifier,
    placeholderSize: Dp = 24.dp, large: Boolean = false,
) {
    val artworkUrl = remember(url, large) { if (large) largeArtworkUrl(url) else url }
    val bitmap by produceState<Bitmap?>(null, artworkUrl, url) {
        val cached = artworkCache.get(artworkUrl)
        value = cached ?: artworkCache.get(url)
        if (cached == null && artworkUrl.isNotBlank()) {
            value = withContext(Dispatchers.IO) {
                loadArtwork(artworkUrl) ?: if (artworkUrl != url) artworkCache.get(url) ?: loadArtwork(url) else null
            }
        }
    }
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = tint.copy(alpha = .14f)) {
        val image = bitmap
        if (image == null) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(placeholderSize))
            }
        } else {
            Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

private val artworkDimensions = Regex("=w\\d+-h\\d+(?=[-?#]|$)")

private fun largeArtworkUrl(url: String): String {
    val host = runCatching { URI(url).host }.getOrNull().orEmpty()
    if (!host.endsWith(".googleusercontent.com") && !host.endsWith(".ggpht.com")) return url
    return artworkDimensions.replaceFirst(url, "=w600-h600")
}

private fun loadArtwork(url: String): Bitmap? = runCatching {
    val uri = URI(url)
    if (uri.scheme != "https" || uri.host == null) return null
    val connection = uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        val bytes = connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 3 * 1024 * 1024) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 600) {
            options.inSampleSize *= 2
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { artworkCache.put(url, it) }
    } finally {
        connection.disconnect()
    }
}.getOrNull()
