package com.tpn.displaylauncher.esphome.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.tpn.displaylauncher.Cancellable
import com.tpn.displaylauncher.Scheduler
import com.tpn.displaylauncher.esphome.DeviceIdentity

/**
 * The Android side of discovery (CP7 of #38): `NsdManager` publishes the record and
 * `ConnectivityManager` says which network the device is on. The logic is in [EsphomeAdvertiser],
 * which has no Android types and is tested on the JVM; these adapters are checked by the build and
 * by hand on a real network in CP9.
 *
 * `NsdManager` cannot set the SRV host name: Android publishes its own. Home Assistant reads the
 * node name from that host name and only the friendly name and MAC address from the TXT records
 * (docs/design/esphome-discovery.md), so what it shows is checked in CP9.
 */
object AndroidDiscovery {
    /** An advertiser for this device, or null when the system has no `NsdManager`. */
    fun advertiser(
        context: Context,
        identity: DeviceIdentity,
        port: Int,
        scheduler: Scheduler,
        log: (String) -> Unit
    ): EsphomeAdvertiser? {
        val nsd = context.getSystemService(NsdManager::class.java)
        if (nsd == null) {
            log("mDNS is not available on this device")
            return null
        }
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network: NetworkSource = if (connectivity != null) {
            ConnectivityNetworkSource(connectivity, log)
        } else {
            NoNetworkSource
        }
        return EsphomeAdvertiser(identity, port, NsdServiceRegistrar(nsd), network, scheduler, log)
    }
}

/** Publishes a record with `NsdManager`. One listener for each registration, as the platform asks. */
class NsdServiceRegistrar(private val nsd: NsdManager) : ServiceRegistrar {
    override fun register(record: ServiceRecord, callback: ServiceRegistrar.Callback): ServiceRegistrar.Registration {
        val info = NsdServiceInfo()
        info.serviceName = record.serviceName
        info.serviceType = record.serviceType
        info.port = record.port
        for ((key, value) in record.txt) info.setAttribute(key, value)

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = callback.onRegistered(serviceInfo.serviceName)

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = callback.onFailed(errorCode)

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = callback.onUnregistered()

            // A removal that failed leaves nothing the app can do; the advertiser moves on.
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = callback.onUnregistered()
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return ServiceRegistrar.Registration {
            try {
                nsd.unregisterService(listener)
            } catch (e: IllegalArgumentException) {
                // The platform does not know this listener (older extensions throw): it is already gone.
                callback.onUnregistered()
            }
        }
    }
}

/**
 * The default network: `ethernet` or `wifi`, from its capabilities. Needs ACCESS_NETWORK_STATE. A
 * change is reported when the default network or its kind changes; the many capability updates of
 * one network (signal strength, say) are not. The state when [watch] is called is the baseline, so
 * Android's first callback does not count as a change.
 */
class ConnectivityNetworkSource(
    private val manager: ConnectivityManager,
    private val log: (String) -> Unit = {}
) : NetworkSource {

    override fun current(): NetworkKind? = try {
        val network = manager.activeNetwork
        if (network == null) null else kindOf(manager.getNetworkCapabilities(network))
    } catch (e: SecurityException) {
        null
    }

    private fun activeNetwork(): Network? = try {
        manager.activeNetwork
    } catch (e: SecurityException) {
        null
    }

    override fun watch(onChange: () -> Unit): Cancellable {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var network: Network? = activeNetwork()
            private var kind: NetworkKind? = current()

            override fun onCapabilitiesChanged(changed: Network, capabilities: NetworkCapabilities) {
                update(changed, kindOf(capabilities))
            }

            override fun onLost(lost: Network) {
                // Only the loss of the network we know of: switching networks can report the old one after the new.
                synchronized(this) { if (lost != network) return }
                update(null, null)
            }

            private fun update(newNetwork: Network?, newKind: NetworkKind?) {
                synchronized(this) {
                    if (newNetwork == network && newKind == kind) return
                    network = newNetwork
                    kind = newKind
                }
                onChange()
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            log("The network could not be watched: ${e.javaClass.simpleName}")
            return Cancellable { }
        }
        return Cancellable {
            try {
                manager.unregisterNetworkCallback(callback)
            } catch (e: IllegalArgumentException) {
                // Already unregistered.
            }
        }
    }

    private companion object {
        fun kindOf(capabilities: NetworkCapabilities?): NetworkKind? = when {
            capabilities == null -> null
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkKind.ETHERNET
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.WIFI
            else -> null
        }
    }
}

/** For a device with no `ConnectivityManager`: the network is not known and never changes. */
private object NoNetworkSource : NetworkSource {
    override fun current(): NetworkKind? = null

    override fun watch(onChange: () -> Unit): Cancellable = Cancellable { }
}
