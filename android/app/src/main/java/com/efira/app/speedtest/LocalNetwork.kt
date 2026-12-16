package com.efira.app.speedtest

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Android 17 local network protection. An app that targets API 37 without ACCESS_LOCAL_NETWORK may not reach the
 * prefixes of a network's own addresses (the IPv4 subnet, the IPv6 /64, fe80::/64 where listed), multicast or
 * 255.255.255.255 on it. IPv4 sends then fail with EPERM, but IPv6 pings and TCP connects are dropped without an error,
 * so steps check the address before sending. The network's DNS servers stay open on ports 53 and 853; no step tests
 * DNS, so that exception is not modelled.
 */
object LocalNetwork {
    /** Step error for an address Android closes to the app. */
    const val BLOCKED = "Android blocks the local network: allow Nearby devices in the app's permissions"

    /** True if the app may reach local addresses: always before Android 17. */
    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** [addresses] without those closed to the app on [network] (null: the default one); [BLOCKED] if none is left. */
    fun open(context: Context, network: Network?, addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.isEmpty() || allowed(context)) return addresses
        val own = prefixes(context, network)
        return addresses.filterNot { closed(own, it) }.ifEmpty { throw IOException(BLOCKED) }
    }

    /** Throws [BLOCKED] if [host] is a literal address Android closes to the app on [network]. */
    fun checkLiteral(context: Context, network: Network?, host: String) {
        literal(bare(host))?.let { open(context, network, listOf(it)) }
    }

    /** The network's own addresses with their prefix lengths. */
    private fun prefixes(context: Context, network: Network?): List<Prefix> {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val properties = connectivity.getLinkProperties(network ?: connectivity.activeNetwork ?: return emptyList()) ?: return emptyList()
        return properties.linkAddresses.map { Prefix(it.address, it.prefixLength) }
    }

    /** True if Android closes [address] on a network with the addresses [own]: multicast, broadcast, their prefixes. */
    internal fun closed(own: List<Prefix>, address: InetAddress): Boolean {
        if (address.isMulticastAddress) return true
        if (address is Inet4Address && address.address.all { it == BROADCAST }) return true
        // The network's own address goes through loopback, where nothing is closed.
        if (own.any { it.address.address.contentEquals(address.address) }) return false
        return own.any { it.contains(address) }
    }

    /** An address and the length of its prefix. */
    internal class Prefix(val address: InetAddress, private val length: Int) {
        fun contains(other: InetAddress): Boolean {
            if (length <= 0) return false
            val a = address.address
            val b = other.address
            if (a.size != b.size) return false
            val whole = minOf(length, a.size * 8) / 8
            for (i in 0 until whole) if (a[i] != b[i]) return false
            val bits = minOf(length, a.size * 8) % 8
            if (bits == 0) return true
            val mask = (0xFF shl (8 - bits)) and 0xFF
            return (a[whole].toInt() and mask) == (b[whole].toInt() and mask)
        }
    }

    /**
     * True if [host] names a local network as typed: a literal private (RFC 1918), link-local, site- or unique-local or
     * multicast address, or a name under a private-use suffix. A script that may run over Wi-Fi asks for the permission
     * before a run when a step aims at one. No lookup: a name is judged by its suffix only.
     */
    fun localHost(host: String): Boolean {
        val name = bare(host)
        if (name.isEmpty()) return false
        if (LOCAL_SUFFIXES.any { name.endsWith(it) }) return true
        val address = literal(name) ?: return false
        return when (address) {
            is Inet4Address -> address.isSiteLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress || address.address.all { it == BROADCAST }
            is Inet6Address -> address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress || (address.address[0].toInt() and 0xFE) == 0xFC
            else -> false
        }
    }

    /** True if a step among [steps] (in groups too) aims at a [localHost]: its host, a URL's or a typed server's. */
    fun inSteps(steps: List<ScriptStep>): Boolean = steps.any { step ->
        when (step.kind) {
            StepKind.GROUP -> inSteps(step.steps)
            StepKind.PING, StepKind.IPERF, StepKind.ECHO -> localHost(step.host)
            StepKind.HTTP_GET, StepKind.HTTP_POST, StepKind.FTP_DOWNLOAD, StepKind.FTP_UPLOAD -> step.urls.any { url -> hostOf(url)?.let(::localHost) == true }
            StepKind.DOWNLOAD, StepKind.UPLOAD, StepKind.SPEEDTEST -> step.server?.let { localHost(it.base.host) } == true
            else -> false
        }
    }

    /** The host of a step's URL (HTTP, FTP), null if it has none. */
    internal fun hostOf(url: String): String? = runCatching { URI(url.trim()).host }.getOrNull()?.ifEmpty { null }

    /** [host] without brackets, an IPv6 zone and a trailing dot, in lower case. */
    private fun bare(host: String): String = host.trim().removeSurrounding("[", "]").substringBefore('%').trimEnd('.').lowercase()

    /** [name] as an address if it is a literal one (InetAddress.getByName then does no lookup), else null. */
    private fun literal(name: String): InetAddress? {
        val v4 = IPV4.matches(name) && name.split('.').all { it.toInt() <= 255 }
        val v6 = name.count { it == ':' } >= 2 && name.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' }
        if (!v4 && !v6) return null
        return runCatching { InetAddress.getByName(name) }.getOrNull()
    }

    private const val BROADCAST = 0xFF.toByte()
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /** mDNS (.local), RFC 8375 (.home.arpa), ICANN's private-use .internal, and the .lan many routers use. */
    private val LOCAL_SUFFIXES = listOf(".local", ".home.arpa", ".internal", ".lan")
}
