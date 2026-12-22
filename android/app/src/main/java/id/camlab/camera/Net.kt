package id.camlab.camera

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object Net {
    /** 100.64.0.0/10, the range Tailscale uses. Mobile carriers use it too, so also check the interface. */
    fun isTailscaleRange(a: InetAddress): Boolean {
        val b = a.address
        return a is Inet4Address && (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 0x40
    }

    fun mayBind(a: InetAddress) = a.isLoopbackAddress || isTailscaleRange(a)

    /** Address of an active VPN (tun) interface in the Tailscale range. A carrier address sits on rmnet, not tun. */
    fun tailscaleAddress(): InetAddress? = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && it.name.startsWith("tun") }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull(::isTailscaleRange)
    }.getOrNull()
}
