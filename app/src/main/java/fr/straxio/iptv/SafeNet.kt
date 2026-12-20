package fr.straxio.iptv

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Accès réseau qui résiste à un DNS défaillant (box ou box internet qui ne trouve pas un nom,
 * comme release-assets.githubusercontent.com) : si la résolution normale échoue, l'adresse est
 * demandée directement à Cloudflare (1.1.1.1) puis Google (8.8.8.8), par DNS chiffré.
 */
object SafeNet {
    private val bootstrap = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build()

    private val cloudflare = DnsOverHttps.Builder().client(bootstrap)
        .url(okhttp3.HttpUrl.Builder().scheme("https").host("cloudflare-dns.com").addPathSegments("dns-query").build())
        .bootstrapDnsHosts(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)), InetAddress.getByAddress(byteArrayOf(1, 0, 0, 1)))
        .build()

    private val google = DnsOverHttps.Builder().client(bootstrap)
        .url(okhttp3.HttpUrl.Builder().scheme("https").host("dns.google").addPathSegments("dns-query").build())
        .bootstrapDnsHosts(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)), InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4)))
        .build()

    private val fallbackDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            try { return Dns.SYSTEM.lookup(hostname) } catch (_: UnknownHostException) {}
            try { return cloudflare.lookup(hostname) } catch (_: Exception) {}
            return google.lookup(hostname)
        }
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(fallbackDns)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .build()

    fun get(url: String): Response {
        val r = client.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute()
        if (!r.isSuccessful) { r.close(); throw java.io.IOException("réponse ${r.code}") }
        return r
    }

    fun getText(url: String): String = get(url).use { it.body?.string() ?: "" }
}
