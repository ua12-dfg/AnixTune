package app.anixtune

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import io.nekohasekai.libbox.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface as JavaInterface
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

internal enum class TunnelState { Stopped, Starting, Running, Stopping, Failed }

class TunnelService : VpnService(), PlatformInterface, CommandServerHandler {
    companion object {
        internal const val START = "app.anixtune.CONNECT"
        internal const val STOP = "app.anixtune.DISCONNECT"
        internal const val CONFIG = "sing-box.json"
        internal const val COVERAGE = "coverage"
        private const val CHANNEL = "tunnel"
        private const val NOTIFICATION_ID = 103
        private val mutableState = MutableStateFlow(TunnelState.Stopped)
        internal val state = mutableState.asStateFlow()
    }

    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var server: CommandServer? = null
    private var descriptor: ParcelFileDescriptor? = null
    @Volatile private var monitor: ConnectivityManager.NetworkCallback? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    @Volatile private var stopping = false
    @Volatile private var coverage = VpnCoverage.Device
    @Volatile private var latestCommandId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestCommandId = startId
        when (intent?.action) {
            START -> if (mutableState.value !in listOf(TunnelState.Starting, TunnelState.Running, TunnelState.Stopping)) {
                stopping = false
                coverage = intent.getStringExtra(COVERAGE)?.let { value ->
                    VpnCoverage.entries.firstOrNull { it.name == value }
                } ?: VpnCoverage.Device
                mutableState.value = TunnelState.Starting
                val notification = notification("Подключаем VPN…")
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                worker.execute { startTunnel(startId) }
            }
            STOP -> requestStop()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(commandId: Int) {
        try {
            initializeLibbox(this)
            val saved = android.util.AtomicFile(File(filesDir, CONFIG)).readFully().toString(Charsets.UTF_8)
            val preferred = getSharedPreferences("vpn", 0).getString("preferredServer", null)
            val config = vpnConfigWithPreferredServer(saved, preferred)
            Libbox.checkConfig(config)
            val engine = CommandServer(this, this)
            server = engine
            engine.start()
            engine.startOrReloadService(config, OverrideOptions())
            check(descriptor != null) { "Профилю нужен TUN inbound" }
            if (!stopping) {
                mutableState.value = TunnelState.Running
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, notification("VPN подключён · ${coverage.label}"))
            }
        } catch (_: Exception) {
            if (!stopping) finish(TunnelState.Failed, commandId)
        } catch (_: LinkageError) {
            if (!stopping) finish(TunnelState.Failed, commandId)
        }
    }

    private fun requestStop() {
        if (stopping) return
        stopping = true
        mutableState.value = TunnelState.Stopping
        val commandId = latestCommandId
        worker.execute { finish(TunnelState.Stopped, commandId) }
    }

    private fun finish(result: TunnelState, commandId: Int) {
        stopping = true
        closeTunnel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(commandId)
        mutableState.value = result
    }

    private fun closeTunnel() {
        val engine = server
        server = null
        if (engine != null) {
            runCatching { engine.closeService() }
            runCatching { engine.close() }
        }
        unregisterMonitor()
        runCatching { descriptor?.close() }
        descriptor = null
    }

    override fun onRevoke() = requestStop()

    override fun onDestroy() {
        stopping = true
        worker.execute { closeTunnel() }
        worker.shutdown()
        if (mutableState.value in listOf(TunnelState.Running, TunnelState.Starting, TunnelState.Stopping)) {
            mutableState.value = TunnelState.Stopped
        }
        super.onDestroy()
    }

    private fun notification(message: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "VPN", NotificationManager.IMPORTANCE_LOW),
        )
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunnelService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_anixtune)
            .setContentTitle("AnixTune").setContentText(message).setOngoing(true)
            .setContentIntent(launch)
            .addAction(Notification.Action.Builder(null, "Отключить", stop).build())
            .build()
    }

    override fun openTun(options: TunOptions): Int {
        check(prepare(this) == null)
        val builder = Builder().setSession("AnixTune · sing-box").setMtu(options.mtu)
        if (coverage == VpnCoverage.App) builder.addAllowedApplication(packageName)
        val ipv4 = options.inet4Address.prefixes()
        val ipv6 = options.inet6Address.prefixes()
        for (prefix in ipv4 + ipv6) builder.addAddress(prefix.address(), prefix.prefix())
        if (options.autoRoute) {
            if (options.dnsMode.value != Libbox.DNSModeDisabled) {
                options.dnsServerAddress.values().forEach { builder.addDnsServer(it) }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                val routesV4 = options.inet4RouteAddress.prefixes()
                val routesV6 = options.inet6RouteAddress.prefixes()
                if (routesV4.isEmpty() && ipv4.isNotEmpty()) builder.addRoute("0.0.0.0", 0)
                if (routesV6.isEmpty() && ipv6.isNotEmpty()) builder.addRoute("::", 0)
                for (route in routesV4 + routesV6) builder.addRoute(route.address(), route.prefix())
                for (excluded in options.inet4RouteExcludeAddress.prefixes() + options.inet6RouteExcludeAddress.prefixes()) {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(excluded.address()), excluded.prefix()))
                }
            } else {
                for (route in options.inet4RouteRange.prefixes() + options.inet6RouteRange.prefixes()) {
                    builder.addRoute(route.address(), route.prefix())
                }
            }
        }
        if (options.isHTTPProxyEnabled && Build.VERSION.SDK_INT >= 29) {
            builder.setHttpProxy(ProxyInfo.buildDirectProxy(
                options.httpProxyServer, options.httpProxyServerPort, options.httpProxyBypassDomain.values(),
            ))
        }
        val tun = checkNotNull(builder.establish()) { "Android отказал в создании TUN" }
        descriptor?.close()
        descriptor = tun
        return tun.fd
    }

    override fun usePlatformAutoDetectInterfaceControl() = true
    override fun autoDetectInterfaceControl(fd: Int) { check(protect(fd)) }
    override fun useProcFS() = Build.VERSION.SDK_INT < 29
    override fun includeAllNetworks() = false
    override fun underNetworkExtension() = false

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        unregisterMonitor()
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var activeNetwork: Network? = null
            private var hasConnected = false
            @Volatile private var interfaceRevision = 0

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (monitor !== this || stopping) return
                val name = properties.interfaceName ?: return
                val index = JavaInterface.getByName(name)?.index ?: return
                val changed = activeNetwork != network
                val reconnect = changed && hasConnected
                activeNetwork = network
                hasConnected = true
                val metered = connectivity.getNetworkCapabilities(network)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
                listener.updateDefaultInterface(name, index, metered, false)
                setUnderlyingNetworks(arrayOf(network))
                if (reconnect && getSharedPreferences("vpn", 0).getBoolean("reconnectOnNetworkChange", true)) {
                    val revision = ++interfaceRevision
                    try {
                        worker.schedule({
                            if (monitor === this && !stopping && revision == interfaceRevision &&
                                mutableState.value == TunnelState.Running &&
                                getSharedPreferences("vpn", 0).getBoolean("reconnectOnNetworkChange", true)
                            ) server?.let {
                                it.resetNetwork()
                                android.util.Log.i("AnixTune", "VPN transport reset after network change")
                            }
                        }, 750, TimeUnit.MILLISECONDS)
                    } catch (_: RejectedExecutionException) {
                        // The service was closed while Android delivered this callback.
                    }
                }
            }
            override fun onLost(network: Network) {
                if (monitor !== this || stopping || activeNetwork != network) return
                activeNetwork = null
                interfaceRevision++
                listener.updateDefaultInterface("", -1, false, false)
                setUnderlyingNetworks(null)
            }
        }
        monitor = callback
        try {
            connectivity.requestNetwork(NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback)
        } catch (failure: RuntimeException) {
            monitor = null
            throw failure
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) = unregisterMonitor()

    private fun unregisterMonitor() {
        val active = monitor
        monitor = null
        active?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val interfaces = connectivity.allNetworks.mapNotNull { network ->
            val props = connectivity.getLinkProperties(network) ?: return@mapNotNull null
            val caps = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
            val iface = JavaInterface.getByName(props.interfaceName) ?: return@mapNotNull null
            NetworkInterface().apply {
                name = iface.name
                index = iface.index
                mtu = iface.mtu
                type = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                addresses = props.linkAddresses.map { it.toString() }.boxIterator()
                dnsServer = props.dnsServers.mapNotNull { it.hostAddress }.boxIterator()
                gateway = props.routes.filter { it.isDefaultRoute }
                    .mapNotNull { it.gateway?.hostAddress }.boxIterator()
            }
        }.distinctBy { it.index }.iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext() = interfaces.hasNext()
            override fun next() = interfaces.next()
        }
    }

    override fun findConnectionOwner(protocol: Int, source: String, sourcePort: Int, dest: String, destPort: Int): ConnectionOwner {
        check(Build.VERSION.SDK_INT >= 29)
        val uid = connectivity.getConnectionOwnerUid(protocol, InetSocketAddress(source, sourcePort),
            InetSocketAddress(dest, destPort))
        check(uid >= 0)
        val packages = packageManager.getPackagesForUid(uid).orEmpty().toList()
        return ConnectionOwner().apply {
            userId = uid
            userName = packages.firstOrNull().orEmpty()
            setAndroidPackageNames(packages.boxIterator())
        }
    }

    override fun readWIFIState(): WIFIState? = null
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun clearDNSCache() = Unit
    override fun registerMyInterface(name: String) = Unit
    override fun sendNotification(notification: io.nekohasekai.libbox.Notification) = Unit
    override fun cancelNotification(identifier: String, typeId: Int) = Unit
    override fun usePlatformBridge() = false
    override fun createBridge(options: BridgeOptions): BridgeSession = error("Нет поддержки bridge")
    override fun usePlatformShell() = false
    override fun checkPlatformShell() = error("Нет поддержки shell")
    override fun lookupSFTPServer() = error("Нет поддержки SFTP")
    override fun lookupUser(user: String): PlatformUser = error("Нет поддержки shell")
    override fun openShellSession(user: PlatformUser, directory: String, env: StringIterator, term: String,
        width: Int, height: Int): ShellSession = error("Нет поддержки shell")
    override fun readSystemSSHHostKey() = error("Нет поддержки SSH-сервера")
    override fun startNeighborMonitor(listener: NeighborUpdateListener) = Unit
    override fun closeNeighborMonitor(listener: NeighborUpdateListener) = Unit
    override fun tailscaleHostname() = "anixtune"
    override fun connectSSHAgent() = error("Нет поддержки SSH-агента")
    override fun getSystemProxyStatus() = SystemProxyStatus()
    override fun setSystemProxyEnabled(enabled: Boolean) = Unit
    override fun serviceReload() = Unit
    override fun serviceStop() = requestStop()
    override fun triggerNativeCrash() = Unit
    override fun writeDebugMessage(message: String) = Unit
}

private fun RoutePrefixIterator.prefixes(): List<RoutePrefix> = buildList {
    while (hasNext()) add(next())
}

private fun StringIterator.values(): List<String> = buildList {
    while (hasNext()) add(next())
}

private fun List<String>.boxIterator(): StringIterator {
    val source = iterator()
    return object : StringIterator {
        override fun len() = size
        override fun hasNext() = source.hasNext()
        override fun next() = source.next()
    }
}
