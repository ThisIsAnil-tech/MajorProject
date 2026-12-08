package com.guardiantour.app.mesh

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The mesh radio: Google Nearby Connections (Bluetooth, BLE and Wi-Fi, no internet
 * needed). Every phone advertises and discovers at the same time (P2P_CLUSTER = M-to-N).
 * Connections are accepted automatically: packets are signed SOS, which relays only
 * pass on, so no pairing step is needed in an emergency.
 */
class NearbyMesh(private val ctx: Context, private val scope: CoroutineScope) : MeshLink {
    companion object {
        const val SERVICE_ID = "com.guardiantour.mesh.v1"
        private const val TAG = "NearbyMesh"

        /** Runtime permissions Nearby Connections needs on this Android version. */
        fun requiredPermissions(): List<String> = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        fun hasPermissions(ctx: Context) = requiredPermissions().all {
            ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private val client = Nearby.getConnectionsClient(ctx)
    private val connected = ConcurrentHashMap.newKeySet<String>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private var router: MeshRouter? = null
    @Volatile var running = false
        private set
    @Volatile var lastError: String? = null
        private set

    val neighbourCount get() = connected.size

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return // only BYTES payloads are used
            scope.launch { router?.onPacket(endpointId, bytes) }
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            client.acceptConnection(endpointId, payloads)
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            pending.remove(endpointId)
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                connected.add(endpointId)
                scope.launch { router?.onConnected(endpointId) }
            }
        }
        override fun onDisconnected(endpointId: String) {
            connected.remove(endpointId)
            scope.launch { router?.onDisconnected(endpointId) }
        }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val r = router ?: return
            if (info.serviceId != SERVICE_ID || endpointId in connected || !pending.add(endpointId)) return
            // Both phones discover each other; only the one with the smaller node id dials,
            // so they do not race two connection requests.
            if (r.nodeId > info.endpointName) { pending.remove(endpointId); return }
            client.requestConnection(r.nodeId, endpointId, lifecycle)
                .addOnFailureListener { e -> pending.remove(endpointId); Log.w(TAG, "connect failed: ${e.message}") }
        }
        override fun onEndpointLost(endpointId: String) { pending.remove(endpointId) }
    }

    /** Start advertising and discovering. Returns false (and sets [lastError]) if Nearby refused. */
    suspend fun start(router: MeshRouter): Boolean {
        if (running) return true
        if (!hasPermissions(ctx)) { lastError = "Nearby devices permission not granted"; return false }
        this.router = router
        if (!bluetoothOn(ctx)) { lastError = BLUETOOTH_OFF; return false }
        val strategy = Strategy.P2P_CLUSTER
        for (attempt in 1..2) {
            try {
                client.startAdvertising(router.nodeId, SERVICE_ID, lifecycle, AdvertisingOptions.Builder().setStrategy(strategy).build()).await()
                client.startDiscovery(SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(strategy).build()).await()
                running = true
                lastError = null
                return true
            } catch (e: Exception) {
                client.stopAdvertising(); client.stopDiscovery()
                val code = (e as? ApiException)?.statusCode
                // A previous run of the service may still hold Nearby; stopping both and retrying once clears it.
                val stale = code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING ||
                    code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING ||
                    code == ConnectionsStatusCodes.STATUS_ALREADY_HAVE_ACTIVE_STRATEGY
                if (stale && attempt == 1) continue
                lastError = explain(code, e)
                Log.w(TAG, "Nearby start failed: ${e.message}")
                return false
            }
        }
        return false
    }

    /** Turns a Nearby failure into something the user can act on. */
    private fun explain(code: Int?, e: Exception): String = when (code) {
        ConnectionsStatusCodes.STATUS_RADIO_ERROR ->
            if (!bluetoothOn(ctx)) BLUETOOTH_OFF
            else "Bluetooth / Wi-Fi radio busy. Turn OFF this phone's mobile hotspot, turn Wi-Fi and Bluetooth ON, then tap Try again. (code 8007)"
        ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR -> "Bluetooth error. Turn Bluetooth off and on again, then tap Try again."
        ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_SCAN,
        ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADVERTISE,
        ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_CONNECT,
        ConnectionsStatusCodes.MISSING_PERMISSION_NEARBY_WIFI_DEVICES,
        ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_FINE_LOCATION,
        ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_COARSE_LOCATION ->
            "Permission missing. Allow \"Nearby devices\" and Location for GuardianTour in phone Settings → Apps."
        else -> (e.message ?: e.javaClass.simpleName) + " — check that Google Play services is up to date."
    }

    fun stop() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        connected.clear(); pending.clear()
        running = false
    }

    override suspend fun send(endpoint: String, bytes: ByteArray): Boolean {
        if (endpoint !in connected) return false
        return withTimeoutOrNull(10_000) {
            runCatching { client.sendPayload(endpoint, Payload.fromBytes(bytes)).await() }.isSuccess
        } ?: false
    }
}

const val BLUETOOTH_OFF = "Bluetooth is off. Turn it on to use the mesh."

fun bluetoothOn(ctx: Context): Boolean =
    ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
