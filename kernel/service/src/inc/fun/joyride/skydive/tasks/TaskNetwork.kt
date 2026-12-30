package inc.`fun`.joyride.skydive

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

internal val taskLoopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

internal fun taskTailnet(address: InetAddress): Boolean {
    if (address !is Inet4Address) return false
    val bytes = address.address
    return bytes[0].toInt() == 100 && bytes[1].toInt() in 64..127
}

/** An address alone can survive replacement of the tunnel that owned it. */
internal class TaskLink private constructor(val address: InetAddress, private val name: String, private val index: Int) {
    fun matches(other: TaskLink?) = other != null && name == other.name && index == other.index && address == other.address

    companion object {
        fun select(vpn: Boolean, name: String?, addresses: List<InetAddress>, index: Int,
                   up: Boolean, assigned: List<InetAddress>): TaskLink? {
            if (!vpn || name.isNullOrBlank() || index <= 0 || !up) return null
            val address = addresses.singleOrNull(::taskTailnet) ?: return null
            return if (assigned.singleOrNull(::taskTailnet) == address) TaskLink(address, name, index) else null
        }
    }
}

internal interface TaskNetwork {
    fun current(): Boolean
    fun watch(invalidate: () -> Unit): Closeable
}

private fun NetworkCapabilities?.isVpn() = this != null && hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
    !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

private fun LinkProperties?.link(vpn: Boolean): TaskLink? {
    if (this == null || !vpn) return null
    val name = interfaceName ?: return null
    val device = NetworkInterface.getByName(name) ?: return null
    return TaskLink.select(vpn, name, linkAddresses.map { it.address }, device.index,
        device.isUp && !device.isLoopback, device.inetAddresses.toList())
}

internal class TaskVpn private constructor(
    private val manager: ConnectivityManager,
    private val original: Network,
    private val link: TaskLink,
) : TaskNetwork {
    val address get() = link.address

    override fun current(): Boolean {
        val vpn = manager.getNetworkCapabilities(original).isVpn()
        return link.matches(manager.getLinkProperties(original).link(vpn)) && manager.activeNetwork == original
    }

    override fun watch(invalidate: () -> Unit): Closeable {
        // Use callback snapshots here, not a later synchronous query that could miss a brief loss.
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (network != original) invalidate()
            }

            override fun onLost(network: Network) = invalidate()

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (network != original || blocked) invalidate()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (network != original || !networkCapabilities.isVpn()) invalidate()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val same = try {
                    network == original && link.matches(linkProperties.link(vpn = true))
                } catch (_: SocketException) {
                    false
                } catch (_: RuntimeException) {
                    false
                }
                if (!same) invalidate()
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        return Closeable {
            try {
                manager.unregisterNetworkCallback(callback)
            } catch (_: RuntimeException) {
                // Connectivity service may itself have failed. The listener and peers are already closed.
            }
        }
    }

    companion object {
        fun active(context: Context): TaskVpn {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: throw IOException()
            val network = manager.activeNetwork ?: throw IOException()
            val vpn = manager.getNetworkCapabilities(network).isVpn()
            val link = manager.getLinkProperties(network).link(vpn) ?: throw IOException()
            return TaskVpn(manager, network, link)
        }
    }
}
