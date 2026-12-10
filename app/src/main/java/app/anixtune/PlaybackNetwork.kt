/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package app.anixtune

import android.content.Context
import android.net.ConnectivityManager
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.morideobfuscator.youtubei.YoutubeiNetworkConfiguration
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import timber.log.Timber
import java.net.Inet6Address
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal val musicDns = MusicDns()

internal class MusicDns : Dns {
    private val preferEncrypted = AtomicBoolean(false)
    private val fallback by lazy {
        DnsOverHttps.Builder()
            .client(OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build())
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)),
                InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4)))
            .build()
    }

    fun preferEncrypted() = preferEncrypted.set(true)

    override fun lookup(hostname: String): List<InetAddress> {
        val supported = hostname == "youtube.com" || hostname.endsWith(".youtube.com") ||
            hostname.isGoogleVideoHost() || hostname == "youtubei.googleapis.com" ||
            hostname == "www.gstatic.com" || hostname == "www.google.com"
        if (!supported) return Dns.SYSTEM.lookup(hostname)
        val encryptedFirst = preferEncrypted.get()
        val primary = if (encryptedFirst) fallback else Dns.SYSTEM
        val secondary = if (encryptedFirst) Dns.SYSTEM else fallback
        return try {
            primary.lookup(hostname)
        } catch (_: UnknownHostException) {
            secondary.lookup(hostname)
        }
    }
}

internal fun playbackNetworkConfiguration(context: Context): YoutubeiNetworkConfiguration {
    val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    val network = manager.activeNetwork
    val networkIdentity = "${network?.networkHandle}:${network?.let(manager::getLinkProperties)}"
    val proxy = YouTube.streamProxy
    return YoutubeiNetworkConfiguration(
        proxy = proxy,
        proxyUsername = YouTube.proxyUsername,
        proxyPassword = YouTube.proxyPassword,
        dns = if (proxy == null) playbackAddressFamilyFallback.dns(networkIdentity, YouTube.dns) else YouTube.dns,
        networkIdentity = networkIdentity,
    )
}

internal class PlaybackHttpClient(
    private val context: Context,
    private val baseClient: OkHttpClient,
    private val connectionPool: () -> ConnectionPool = { ConnectionPool() },
) : Call.Factory {
    private var configuration: YoutubeiNetworkConfiguration? = null
    private var client: OkHttpClient? = null
    private var streamIpv6: Boolean? = null

    @Synchronized
    override fun newCall(request: Request): Call {
        val current = playbackNetworkConfiguration(context)
        val requestedIpv6 = request.url.queryParameter("ip")
            ?.takeIf { it.isNotBlank() && request.url.host.isGoogleVideoHost() && current.proxy == null }
            ?.contains(':')
        if (current != configuration || requestedIpv6 != streamIpv6) {
            client?.connectionPool?.evictAll()
            val username = current.proxyUsername
            val password = current.proxyPassword
            val dns = if (requestedIpv6 == null) current.dns else Dns { hostname ->
                val addresses = current.dns.lookup(hostname)
                if (hostname.isGoogleVideoHost()) {
                    addresses.filter { (it is Inet6Address) == requestedIpv6 }
                        .ifEmpty { addresses }
                } else {
                    addresses
                }
            }
            client = baseClient.newBuilder()
                .connectionPool(connectionPool())
                .proxy(current.proxy)
                .dns(dns)
                .eventListener(
                    playbackAddressFamilyFallback.connectionListener(current.networkIdentity) {
                        Timber.w("IPv6 connection to YouTube media failed; using IPv4 on this network")
                    },
                )
                .proxyAuthenticator { _, response ->
                    if (current.proxy == null || username.isNullOrBlank() || password.isNullOrBlank() ||
                        response.request.header("Proxy-Authorization") != null
                    ) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", Credentials.basic(username, password))
                            .build()
                    }
                }
                .build()
            configuration = current
            streamIpv6 = requestedIpv6
        }
        return requireNotNull(client).newCall(request)
    }
}
