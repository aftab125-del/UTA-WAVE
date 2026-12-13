package com.uta.wave.data.innertube

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale

enum class IpVersion {
    AUTO,
    IPV4,
    IPV6;

    companion object {
        fun fromPreference(raw: String?): IpVersion {
            return when (raw?.trim()?.uppercase(Locale.ROOT)) {
                "IPV4" -> IPV4
                "IPV6" -> IPV6
                else -> AUTO
            }
        }
    }
}

object StreamNetworkConfig {
    @Volatile
    var proxy: Proxy? = null

    @Volatile
    var proxyAuth: String? = null

    @Volatile
    var ipVersion: IpVersion = IpVersion.AUTO

    fun parseProxySpec(rawSpec: String?): Proxy? {
        val cleaned = rawSpec?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val isSocks = cleaned.startsWith("socks://", ignoreCase = true) ||
            cleaned.startsWith("socks5://", ignoreCase = true)
        val withoutScheme = cleaned
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("socks5://")
            .removePrefix("socks://")
            .substringAfter("@")
            .trim()
        val host = withoutScheme.substringBeforeLast(':', "").trim()
        val port = withoutScheme.substringAfterLast(':', "").toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) return null
        val type = if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return Proxy(type, InetSocketAddress.createUnresolved(host, port))
    }

    fun applyToOkHttp(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        return builder
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val addresses = Dns.SYSTEM.lookup(hostname)
                        return when (ipVersion) {
                            IpVersion.IPV4 -> addresses.filter { it is Inet4Address }.ifEmpty { addresses }
                            IpVersion.IPV6 -> addresses.filter { it is Inet6Address }.ifEmpty { addresses }
                            IpVersion.AUTO -> addresses
                        }
                    }
                }
            )
            .proxySelector(
                object : ProxySelector() {
                    override fun select(uri: URI?): List<Proxy> = listOf(proxy ?: Proxy.NO_PROXY)
                    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {}
                }
            )
            .proxyAuthenticator { _, response ->
                val auth = proxyAuth?.takeIf { it.isNotBlank() }
                if (auth != null) {
                    response.request.newBuilder().header("Proxy-Authorization", auth).build()
                } else {
                    null
                }
            }
    }
}
